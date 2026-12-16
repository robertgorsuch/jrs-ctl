package com.jaspersoft.jrsctl.ops.upgrade;

import com.fasterxml.jackson.databind.JsonNode;
import com.jaspersoft.jrsctl.core.compat.CompatMatrix;
import com.jaspersoft.jrsctl.core.config.Config;
import com.jaspersoft.jrsctl.core.config.ConfigException;
import com.jaspersoft.jrsctl.core.config.ConfigLoader;
import com.jaspersoft.jrsctl.core.config.ConfigWriter;
import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.PlanFingerprint;
import com.jaspersoft.jrsctl.core.engine.PlanSummary;
import com.jaspersoft.jrsctl.core.engine.RunIds;
import com.jaspersoft.jrsctl.core.engine.RunRecord;
import com.jaspersoft.jrsctl.core.engine.Sleeper;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.json.Json;
import com.jaspersoft.jrsctl.core.platform.DiskSpace;
import com.jaspersoft.jrsctl.core.platform.ServiceConfig;
import com.jaspersoft.jrsctl.core.platform.TomcatLayout;
import com.jaspersoft.jrsctl.core.platform.UserPaths;
import com.jaspersoft.jrsctl.core.snapshot.SnapshotStore;
import com.jaspersoft.jrsctl.core.state.StoredPlan;
import com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import com.jaspersoft.jrsctl.jrs.rest.RestException;
import com.jaspersoft.jrsctl.jrs.service.ServiceRuntime;
import com.jaspersoft.jrsctl.jrs.service.ServiceSteps;
import com.jaspersoft.jrsctl.jrs.strategy.Sidecar;
import com.jaspersoft.jrsctl.jrs.vendor.Buildomatic;
import com.jaspersoft.jrsctl.jrs.vendor.VendorTools;
import com.jaspersoft.jrsctl.ops.AnalyticsJndi;
import com.jaspersoft.jrsctl.ops.ClusterNotice;
import com.jaspersoft.jrsctl.ops.Services;
import com.jaspersoft.jrsctl.ops.TomcatJavaOpts;
import com.jaspersoft.jrsctl.ops.TomcatVersion;
import com.jaspersoft.jrsctl.ops.db.DefaultJdbcConnector;
import com.jaspersoft.jrsctl.ops.hotfix.DefaultHotfixOperations;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixException;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixOperations;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Builds the upgrade and rollback plans of spec §10. Invariants: planning reads the installation,
 * the target package and the state store but mutates neither the server nor the installation (it
 * may re-pack a hotfix bundle copy under {@code runs/upgrade-reapply/} for embedding); the upgrade
 * plan always carries the five phases in spec order; {@code samedb} plans carry the {@code
 * confirm-db-backup} step and the files-only rollback sentence of spec §10.1, because the in-place
 * migration is not undone by an export, while {@code newdb} plans carry its own export as the
 * backup and say that {@code rollback --restore-database} rebuilds the database from it (ADR-0012,
 * ADR-0029); an upgrade path the compat matrix does not list is refused at planning time with exit
 * code 6 whenever the server is reachable; the fingerprint covers the server identity, the target
 * package contents, the resolved configuration and the target version and mode.
 */
public final class DefaultUpgradeOperations implements UpgradeOperations {

  static final String STRATEGY = "vendor-cli";
  static final String REAPPLY_DIR = "upgrade-reapply";

  /** Spec §10.1, quoted verbatim; carried by every upgrade and rollback plan (ADR-0012). */
  public static final String FILES_ONLY_WARNING =
      "Rollback restores files only. Restore the database from your own backup before running"
          + " rollback.";

  public static final String SAMEDB_WARNING =
      "js-upgrade-samedb migrates the existing repository database schema in place; jrsctl cannot"
          + " undo that migration.";

  public static final String NEWDB_WARNING =
      "js-upgrade-newdb drops and recreates the repository database named in"
          + " default_master.properties, then imports the point-B full export into it; upgrade"
          + " rollback --restore-database rebuilds the old database from the same export"
          + " (ADR-0012, ADR-0029).";

  /** ADR-0029: why newdb asks for no database backup, in the plan's own words. */
  public static final String NEWDB_ROLLBACK_WARNING =
      "jrsctl backs up the files, the keystore and a full export of the repository;"
          + " js-upgrade-newdb drops and recreates the database from that export, and upgrade"
          + " rollback --restore-database rebuilds it from the same export.";

  /** ADR-0029: what {@code --restore-database} does; {@code %s} is the export. */
  public static final String DATABASE_RESTORE_WARNING =
      "This rollback rebuilds the repository database from %s with the restored buildomatic:"
          + " js-ant init-js-db drops the database the upgrade created and initialises the old"
          + " schema, then js-import reloads the export. Nothing changed in the repository after"
          + " that export survives.";

  /**
   * Review §1.6, ADR-0025: nothing may change in the repository after the export newdb rebuilds it
   * from.
   */
  public static final String NEWDB_STAYS_STOPPED_WARNING =
      "The full export is taken after the service is stopped and the service stays stopped until"
          + " the vendor upgrade has run: a repository change made after that export (a scheduled"
          + " report, an edited user) would be lost when js-upgrade-newdb rebuilds the database"
          + " from it (ADR-0025).";

  /**
   * Upgrade guide 10.1 p.80 (issue #106): the vendor's newdb script does not carry the events over,
   * and the plan says so unless the operator asked for them.
   */
  public static final String EVENTS_LEFT_BEHIND_WARNING =
      "js-upgrade-newdb does not import the access, audit and monitoring events (since 7.9): the"
          + " full export holds them, but the rebuilt database will not. Pass --include-events to"
          + " import them after the vendor run with the new version's js-import, or run js-import"
          + " --include-access-events --include-audit-events --include-monitoring-events by hand.";

  /** Issue #108: the password migration is the samedb step; newdb rebuilds the database instead. */
  static final String MIGRATE_PASSWORDS_NEWDB_WARNING =
      "--migrate-passwords is ignored in newdb mode: js-upgrade-newdb rebuilds the database from"
          + " the full export; run js-ant migrate-passwords by hand afterwards if the new version's"
          + " js.password-storage-config.properties asks for the modern format.";

  /**
   * ADR-0044, ADR-0045: the backup may lack files (the command line's default since 2.5.0), so the
   * plan says so before the run; the step names each file it left out and records them next to the
   * archive.
   */
  public static final String SKIP_LOCKED_FILES_WARNING =
      "Locked files are always left out (ADR-0074): a file under the webapp or the installed"
          + " buildomatic that opens but cannot be read (one another process holds a lock on, such"
          + " as the Bitronix *.tlog files) is left out of the webapp backup instead of failing it."
          + " Each such file is named in the step's output and listed in a .skipped file next to"
          + " the archive, and a restore of that backup will not put it back.";

  /** The home of the user running jrsctl (HOME, USERPROFILE, else user.home), for the licence. */
  static Path defaultUserHome() {
    return Path.of(UserPaths.expand("~", System.getenv())).toAbsolutePath().normalize();
  }

  /** Review §2.1, ADR-0026: what the operator still owns when the webapp moves to a new Tomcat. */
  static final String TOMCAT_DIR_WARNING =
      "The webapp is copied into %s before the vendor run and the upgraded server starts there;"
          + " that Tomcat must listen on the same port as server.baseUrl, carry the JAVA_OPTS the"
          + " vendor requires for it (installation guide: --add-opens on Tomcat 11), and be"
          + " registered as the service afterwards. The old Tomcat is left as it was.";

  /**
   * Issue #343: an installation that holds its Tomcat (the bundled installer's layout) keeps naming
   * the old one after a run into a new Tomcat, and only the operator knows the new installation's
   * directory.
   */
  static final String INSTALL_DIR_WARNING =
      "server.installDir %s holds the old Tomcat %s and is not changed by the upgrade; once the"
          + " server runs from %s, set it with jrsctl config set server.installDir <dir>, or doctor"
          + " and the service steps of later commands keep judging the old Tomcat";

  /** ADR-0049: what a rollback of a run into a new Tomcat leaves out, and which Tomcat to start. */
  static final String SIDE_BY_SIDE_ROLLBACK_WARNING =
      "the upgrade ran in the new Tomcat %s: the old webapp and the installed buildomatic were not"
          + " changed by it and are left as they are, as is the new Tomcat; when asked to start the"
          + " server, start the old Tomcat, and move the service back to it if you had"
          + " re-registered it";

  /** ADR-0026 amendment (issue #109): the service switch stays the operator's, with the steps. */
  static final String SERVICE_SWITCH_WARNING = "Service switch, after the upgrade: ";

  /**
   * Installation guide 10.1 pp.84-86 (issue #109): the Java 17/21 options for a Tomcat 10 or 11.
   */
  static final String ADD_OPENS_WARNING =
      "%s carries no --add-opens: the installation guide 10.1 (pp.84-86) lists the --add-opens"
          + " java.base/... options for JAVA_OPTS on Java 17 and 21; add them to that file before"
          + " the first start if the server needs them (the vendor's bundled installer starts"
          + " without them).";

  private String reregistration(ServiceConfig.Kind kind, UpgradeInput in) {
    Config.Service service = rt.config().service();
    return ServiceSwitch.reregistration(
        kind,
        service.name(),
        service.scriptPath(),
        in.tomcatDir(),
        in.hostTomcatDir(),
        rt.services().platform().os());
  }

  static String tomcatRanges(CompatMatrix matrix, String version) {
    return matrix
        .find(version)
        .map(e -> e.tomcat().isEmpty() ? "(any)" : String.join(" or ", e.tomcat()))
        .orElse("(unknown version)");
  }

  /** Issue #339, ADR-0064: where the vendor scripts' database password comes from, and stays. */
  static final String PASSWORD_WARNING =
      "no password is copied from the installed default_master.properties (spec §7.4); dbPassword"
          + " in the target's default_master.properties comes from database.passwordRef unless"
          + " that file already has one, and after a successful run it stays there in plain text,"
          + " as the vendor's buildomatic expects: restrict who can read that file";

  private final UpgradeRuntime rt;
  private final Path userHome;

  public DefaultUpgradeOperations(Services services) {
    this(
        new UpgradeRuntime(
            services,
            new SnapshotStore(services.home(), services.platform().files(), services.clock()),
            s ->
                new VendorTools(
                    s.platform().processes(),
                    s.platform().files(),
                    s.redactor(),
                    s.config().vendor().toolTimeout(),
                    s.config().envSecretNames()),
            DefaultHotfixOperations::new,
            new DefaultJdbcConnector(),
            Sleeper.system()));
  }

  DefaultUpgradeOperations(UpgradeRuntime rt) {
    this(rt, defaultUserHome());
  }

  /** {@code userHome} is where the vendor scripts look for the licence file (issue #108). */
  DefaultUpgradeOperations(UpgradeRuntime rt, Path userHome) {
    this.rt = Objects.requireNonNull(rt, "rt");
    this.userHome = Objects.requireNonNull(userHome, "userHome").toAbsolutePath().normalize();
  }

  /** {@code %s} is the adopted export (ADR-0028). */
  public static final String EXISTING_EXPORT_WARNING =
      "js-upgrade-newdb rebuilds the repository from %s: every change made in the repository"
          + " after that export was taken is discarded";

  /**
   * ADR-0028: {@code --export} feeds the newdb script and nothing else; a key without an export
   * names nothing. Usage errors, since the operator asked for a combination that means nothing;
   * {@code --reapply-hotfixes} with {@code --tomcat-dir} is a combination not supported yet (exit
   * 6, GA review #72).
   */
  private static void refuseInconsistentOptions(UpgradeOptions options) {
    if (options.existingExport().isPresent() && options.mode() == Mode.SAMEDB) {
      throw new UpgradeException(
          UpgradeException.USAGE,
          "--export is only used by a newdb upgrade; samedb migrates the database in place and"
              + " imports nothing",
          "leave --export out, or use --mode newdb");
    }
    if ((options.keyAlias().isPresent() || options.keyPassword().isPresent())
        && options.existingExport().isEmpty()) {
      throw new UpgradeException(
          UpgradeException.USAGE,
          "--key-alias and --key-password-ref describe an export taken elsewhere; there is none",
          "pass the export with --export <file>");
    }
    if (options.reapplyHotfixes() && options.tomcatDir().isPresent()) {
      // GA review #72: the hotfix runtime writes to the configured installation, not to the
      // --tomcat-dir Tomcat, so the new server would lack hotfixes recorded as re-applied and the
      // old installation kept as fallback would be changed; refused until a hotfix plan can
      // target another Tomcat
      throw new UpgradeException(
          UpgradeException.UNSUPPORTED,
          "--reapply-hotfixes cannot be combined with --tomcat-dir: hotfixes are re-applied to the"
              + " configured installation, not to the new Tomcat",
          "upgrade without --reapply-hotfixes (the upgrade points server.tomcatDir at the new"
              + " Tomcat), then re-apply each hotfix with jrsctl hotfix apply");
    }
    if (options.keyPassword().isPresent() && options.keyAlias().isEmpty()) {
      throw new UpgradeException(
          UpgradeException.USAGE,
          "--key-password-ref needs --key-alias",
          "pass --key-alias <alias> with it");
    }
  }

  /**
   * What the operator must know about an adopted export: the vendor script discards every later
   * change, and, when the export's sidecar says so, it came from another server or version, which
   * is allowed (field test 2: an upgrade is not always linear) but worth a line.
   */
  private static List<String> existingExportWarnings(
      Path export, Optional<ServerIdentity> identity) {
    List<String> out = new ArrayList<>();
    out.add(EXISTING_EXPORT_WARNING.formatted(export));
    try {
      Optional<Sidecar> sidecar = Sidecar.read(Sidecar.pathFor(export));
      if (sidecar.isEmpty()) {
        out.add(
            "no "
                + Sidecar.pathFor(export).getFileName()
                + " beside "
                + export
                + ": where it was exported from cannot be checked; an export from another server"
                + " needs --key-alias when it was encrypted with the Legacy key");
      } else if (identity.isPresent()
          && (!sidecar.get().serverIdentity().equals(identity.get().fingerprintInput())
              || !sidecar.get().serverVersion().equals(identity.get().version()))) {
        out.add(
            export
                + " was exported from "
                + sidecar.get().serverIdentity()
                + " (version "
                + sidecar.get().serverVersion()
                + "); this server is "
                + identity.get().fingerprintInput()
                + " (version "
                + identity.get().version()
                + "): pass --key-alias when the export was encrypted with the Legacy key, since"
                + " the import otherwise decrypts it with this server's keystore");
      }
    } catch (IOException | IllegalArgumentException e) {
      out.add("sidecar beside " + export + " is unreadable (" + e.getMessage() + ")");
    }
    return out;
  }

  /**
   * Where the run's backups and export land and how to move them (field test 2, U3: the tester
   * could not find either), with the volume's free space now.
   */
  private String backupsLine() {
    String free;
    try {
      free = DiskSpace.human(rt.files().freeSpaceBytes(rt.home().snapshots()));
    } catch (IOException e) {
      free = "an unknown amount";
    }
    return "backups and the full export go under "
        + rt.home().snapshots()
        + " ("
        + free
        + " free); to put them on another volume run with --home <dir> or JRSCTL_HOME";
  }

  /** What both the upgrade and its rehearsal are planned from. */
  private record Prepared(
      UpgradeInput in,
      TargetPackage target,
      Optional<ServerIdentity> identity,
      List<String> warnings) {}

  /**
   * The preflight every upgrade plan shares: the option consistency, the upgrade path in the
   * matrix, the installed buildomatic, the staged properties' invariants, the Tomcat and the
   * package; it throws for what cannot be planned and collects the warnings for what can.
   */
  private Prepared prepare(UpgradeOptions options) {
    return prepare(options, true);
  }

  private Prepared prepare(UpgradeOptions options, boolean judgePath) {
    Objects.requireNonNull(options, "options");
    Config config = rt.config();
    HotfixPaths paths = paths(config);
    String webappName = webappName(config, paths);
    TargetPackage target = TargetPackage.inspect(options.packageDir(), rt.locator());
    refuseInconsistentOptions(options);
    Optional<ServerIdentity> identity = identity();
    List<String> warnings = new ArrayList<>();
    if (identity.isPresent() && !judgePath) {
      // recovering a run that started: the server may already be the target version
    } else if (identity.isPresent()) {
      String current = identity.get().version();
      Optional<String> pathProblem =
          UpgradePaths.problem(
              rt.services().matrix(), current, options.toVersion(), options.mode());
      if (pathProblem.isPresent()) {
        throw new UpgradeException(
            UpgradeException.UNSUPPORTED,
            pathProblem.get(),
            "choose a supported target version or mode");
      }
    } else {
      warnings.add(
          "server unreachable at plan time; the upgrade path is verified by "
              + PreflightSteps.VERIFY_TARGET_PACKAGE);
    }
    Path installedBuildomatic =
        UpgradeInput.resolveInstalledBuildomatic(rt.locator(), config, paths);
    Path packageDir = options.packageDir().toAbsolutePath().normalize();
    // a run that started has pointed server.buildomaticDir at the package (point-config-at-target),
    // so that is expected when it is rebuilt for recovery
    if (judgePath && installedBuildomatic.startsWith(packageDir)) {
      throw new UpgradeException(
          UpgradeException.PRECHECK,
          "the installed buildomatic directory "
              + installedBuildomatic
              + " lies inside the target package "
              + packageDir,
          "set server.buildomaticDir to the buildomatic directory of the running installation,"
              + " not the one of the package being installed");
    }
    Map<String, String> installedMaster =
        rt.locator().at(installedBuildomatic).map(Buildomatic::masterProperties).orElse(Map.of());
    UpgradeInput in =
        new UpgradeInput(
            options,
            paths,
            webappName,
            target,
            identity,
            VendorSteps.masterOverrides(
                installedMaster,
                options
                    .tomcatDir()
                    .map(p -> p.toAbsolutePath().normalize())
                    .orElse(paths.tomcatDir()),
                options.keyAlias()),
            installedBuildomatic);
    // review §1.3: Compact and Split never cross in one upgrade; the target package's own
    // default_master.properties must not turn the installation into the other kind
    Optional<String> crossing =
        MasterInvariants.installTypeProblem(
            in.masterOverrides(), in.targetMasterProperties(rt.locator()));
    if (crossing.isPresent()) {
      throw new UpgradeException(
          UpgradeException.UNSUPPORTED,
          crossing.get(),
          "make installType and the audit.* keys in the target buildomatic's"
              + " default_master.properties match the installed ones, or remove them there");
    }
    warnings.add(backupsLine());
    // review §3.2 (issue #112): an upgrade run here upgrades this node's webapp only
    ClusterNotice.warning(rt.services()).ifPresent(warnings::add);
    options
        .existingExport()
        .ifPresent(export -> warnings.addAll(existingExportWarnings(export, identity)));
    if (options.tomcatDir().isPresent()) {
      // review §2.1, ADR-0026: a service registered for the old Tomcat would start the old
      // server after the vendor run; only an operator-started Tomcat can be switched in one run.
      // jrsctl does not re-register services (ADR-0026 amendment, issue #109): the refusal and
      // the summary carry the platform's own steps instead.
      Optional<ServiceConfig.Kind> kind = config.service().kind();
      if (kind.isEmpty() || kind.get() != ServiceConfig.Kind.MANUAL) {
        throw new UpgradeException(
            UpgradeException.PRECHECK,
            "--tomcat-dir needs service.kind manual: a "
                + kind.map(k -> k.name().toLowerCase(java.util.Locale.ROOT)).orElse("configured")
                + " service starts the Tomcat it was registered for, not "
                + in.hostTomcatDir(),
            "set service.kind to manual for this upgrade (jrsctl asks you to stop and start"
                + " Tomcat), then re-register the service for the new Tomcat afterwards: "
                + kind.map(k -> reregistration(k, in)).orElse("see the operator guide"));
      }
      warnings.add(TOMCAT_DIR_WARNING.formatted(in.hostTomcatDir()));
      if (!in.installDir().equals(in.tomcatDir())) {
        warnings.add(
            INSTALL_DIR_WARNING.formatted(in.installDir(), in.tomcatDir(), in.hostTomcatDir()));
      }
      warnings.add(SERVICE_SWITCH_WARNING + reregistration(ServiceConfig.Kind.MANUAL, in));
    }
    // installation guide 10.1 pp.84-86 (issue #109): the --add-opens list for Java 17/21 is the
    // operator's; the vendor's own bundled installer omits it, so this is advice, not a refusal
    TomcatJavaOpts.missingAddOpens(in.hostTomcatDir(), rt.services().platform().os())
        .ifPresent(setenv -> warnings.add(ADD_OPENS_WARNING.formatted(setenv)));
    Optional<String> hostTomcat = TomcatVersion.detect(in.hostTomcatDir());
    if (hostTomcat.isEmpty()) {
      warnings.add(
          "the Tomcat version at "
              + in.hostTomcatDir()
              + " could not be read (no lib/catalina.jar or RELEASE-NOTES); JasperReports Server "
              + options.toVersion()
              + " needs Tomcat "
              + tomcatRanges(rt.services().matrix(), options.toVersion()));
    }
    List<String> problems = target.problems(rt.locator().scriptExtension());
    if (!problems.isEmpty()) {
      warnings.add(
          "target package: "
              + String.join("; ", problems)
              + " ("
              + PreflightSteps.VERIFY_TARGET_PACKAGE
              + " will refuse)");
    }
    return new Prepared(in, target, identity, warnings);
  }

  /**
   * ADR-0047: the database js-upgrade-newdb drops is the one the installed
   * default_master.properties names, because its keys win over the target package's; with
   * --tomcat-dir the old Tomcat stays, but its server has no repository to run against afterwards.
   */
  static String droppedDatabaseWarning(UpgradeInput in) {
    List<String> where = new ArrayList<>();
    for (String key : List.of(JS_DB_NAME, DB_HOST, DB_PORT)) {
      String value = in.masterOverrides().get(key);
      where.add(key + "=" + (value == null || value.isBlank() ? "(not set)" : value.strip()));
    }
    String warning =
        "js-upgrade-newdb drops "
            + String.join(", ", where)
            + ", the database the installed server uses (the installed default_master.properties"
            + " wins over the target package's)";
    if (in.options().tomcatDir().isEmpty()) {
      return warning + ".";
    }
    return warning
        + "; the old server in "
        + in.paths().tomcatDir()
        + " cannot run against it after the upgrade, and a separate target database is not"
        + " supported (ADR-0047).";
  }

  static final String JS_DB_NAME = "js.dbName";
  static final String DB_HOST = "dbHost";
  static final String DB_PORT = "dbPort";

  @Override
  public Plan planUpgrade(UpgradeOptions options) {
    return buildUpgrade(options, true);
  }

  @Override
  public Plan rebuildUpgrade(UpgradeOptions options) {
    return buildUpgrade(options, false);
  }

  private Plan buildUpgrade(UpgradeOptions options, boolean judgePath) {
    Prepared prepared = prepare(options, judgePath);
    UpgradeInput in = prepared.in();
    TargetPackage target = prepared.target();
    Optional<ServerIdentity> identity = prepared.identity();
    List<String> warnings = prepared.warnings();
    warnings.add(
        switch (options.mode()) {
          case SAMEDB -> SAMEDB_WARNING;
          case NEWDB -> NEWDB_WARNING;
        });
    if (options.mode() == Mode.NEWDB) {
      warnings.add(droppedDatabaseWarning(in));
      warnings.add(NEWDB_STAYS_STOPPED_WARNING);
      if (!options.includeEvents()) {
        warnings.add(EVENTS_LEFT_BEHIND_WARNING);
      }
    }
    if (options.migratePasswords()) {
      // installation guide 10.1 pp.194-199 (issue #108): the migration utility ships with 10.1
      if (!VendorPreconditions.atLeast(
          options.toVersion(), VendorPreconditions.PASSWORD_MIGRATION_FROM)) {
        throw new UpgradeException(
            UpgradeException.PRECHECK,
            "--migrate-passwords needs a target of 10.1.0 or later; "
                + options.toVersion()
                + " has no js-ant migrate-passwords",
            "drop --migrate-passwords, or upgrade to 10.1.0 or later");
      }
      if (options.mode() == Mode.NEWDB) {
        warnings.add(MIGRATE_PASSWORDS_NEWDB_WARNING);
      }
    }
    if (options.skipLockedFiles()) {
      warnings.add(SKIP_LOCKED_FILES_WARNING);
    }
    warnings.add(options.mode() == Mode.SAMEDB ? FILES_ONLY_WARNING : NEWDB_ROLLBACK_WARNING);
    warnings.add(PASSWORD_WARNING);

    List<Step> steps = new ArrayList<>();
    steps.add(new PreflightSteps.Doctor(rt, in));
    steps.add(new PreflightSteps.VerifyTargetPackage(rt, in));
    // review §2.5 (issue #108): the vendor's own preconditions, before anything is stopped
    steps.add(new VendorPreconditionSteps.Verify(rt, in, userHome));
    // issue #413: a registered file edited since registration would be overwritten at reconcile
    steps.add(new CustomizationDriftSteps.Verify(rt, in));
    if (options.mode() == Mode.SAMEDB) {
      // newdb's own full export is the backup its rollback rebuilds the database from (ADR-0029);
      // samedb migrates the schema in place, which no export undoes, so it still asks
      steps.add(new PreflightSteps.ConfirmDbBackup(rt, in));
      // samedb migrates the database in place and the export is only a rollback aid, so the
      // server may serve again between the export and the vendor run
      steps.add(ServiceSteps.stop(rt, Phases.BACKUP, BackupSteps.FULL_EXPORT + "-stop-service"));
      steps.add(new BackupSteps.FullExport(rt, in));
      steps.add(ServiceSteps.start(rt, Phases.BACKUP, BackupSteps.FULL_EXPORT + "-start-service"));
      steps.add(
          ServiceSteps.waitForServer(
              rt, Phases.BACKUP, BackupSteps.FULL_EXPORT + "-wait-for-server"));
    }
    steps.add(new BackupSteps.BackupKeystore(rt, in));
    steps.add(new BackupSteps.BackupWebapp(rt, in));
    steps.add(new BackupSteps.BackupConfig(rt, in));
    steps.add(new VendorSteps.WriteMasterProperties(rt, in));
    steps.add(new VendorSteps.StageKeystoreInit(rt, in));
    steps.add(ServiceSteps.stop(rt, Phases.VENDOR_UPGRADE, VendorSteps.STOP_SERVICE));
    if (options.mode() == Mode.NEWDB) {
      // newdb rebuilds the database from this export, so it is taken once the service is down
      // and nothing restarts the server before the vendor run; the vendor's own order
      // (review §1.6, ADR-0025). A vendor-phase rollback restarts the service through the stop
      // step's compensation.
      if (options.existingExport().isPresent()) {
        steps.add(new BackupSteps.AdoptFullExport(rt, in));
      } else {
        steps.add(new BackupSteps.FullExport(rt, in, Phases.VENDOR_UPGRADE));
      }
    }
    if (options.tomcatDir().isPresent()) {
      steps.add(new TomcatSteps.CopyWebappToTomcat(rt, in));
    }
    steps.add(new VendorSteps.RunVendorUpgrade(rt, in));
    if (options.mode() == Mode.NEWDB && options.includeEvents()) {
      // the events js-upgrade-newdb leaves behind, imported while the server is still down
      // (upgrade guide 10.1 p.80, installation guide p.256; issue #106)
      steps.add(new EventSteps.ImportEvents(rt, in));
    }
    if (options.keyPassword().isPresent()) {
      // GHSA-vg6x group 165: the key password served the vendor run and the event import only
      steps.add(new VendorSteps.ScrubKeyPassword(rt, in));
    }
    if (options.mode() == Mode.SAMEDB && options.migratePasswords()) {
      // the vendor's password migration, while the server is still down (installation guide
      // 10.1 pp.194-199; issue #108); refused for a target below 10.1 in prepare()
      steps.add(new PasswordSteps.MigratePasswords(rt, in));
    }
    // the vendor's "Additional tasks", done while the server is still down (review §2.2)
    steps.add(new PostUpgradeSteps.ClearTomcatCaches(rt, in));
    steps.add(new PostUpgradeSteps.ClearRepositoryCache(rt));
    // issue #340, ADR-0062: from here on the upgraded server is the one in --tomcat-dir, so the
    // steps that start, stop or wait for it watch that Tomcat; the stop above (and its
    // compensation, which restarts the old server) stays on the configured installation
    ServiceRuntime upgraded =
        options.tomcatDir().isPresent() ? new HostTomcatServiceRuntime(rt, in.hostTomcatDir()) : rt;
    steps.add(ServiceSteps.start(upgraded, Phases.VENDOR_UPGRADE, VendorSteps.START_SERVICE));
    steps.add(
        ServiceSteps.waitForServer(upgraded, Phases.VENDOR_UPGRADE, VendorSteps.WAIT_FOR_SERVER));
    List<Step> embedded = new ArrayList<>();
    List<String> embeddedIds = new ArrayList<>();
    if (options.reapplyHotfixes()) {
      embed(in, identity, embedded, embeddedIds, warnings);
    }
    steps.add(new ReconcileSteps.PlanHotfixReapply(rt, in, embeddedIds));
    steps.addAll(embedded);
    // A customization under WEB-INF/lib or WEB-INF/classes is re-applied with the service stopped,
    // the same rule every hotfix obeys (spec §5.3); anything else is re-applied live.
    boolean stopForCustomizations =
        rt.store().customizations().stream()
            .anyMatch(c -> HotfixPaths.requiresServiceStop(c.path().toString()));
    String reapply = ReconcileSteps.PLAN_CUSTOMIZATION_REAPPLY;
    if (stopForCustomizations) {
      warnings.add(
          "a registered customization lives under WEB-INF; the service is stopped again while it"
              + " is re-applied");
      steps.add(ServiceSteps.stop(upgraded, Phases.RECONCILE, reapply + "-stop-service"));
    }
    steps.add(new ReconcileSteps.PlanCustomizationReapply(rt, in));
    if (stopForCustomizations) {
      steps.add(ServiceSteps.start(upgraded, Phases.RECONCILE, reapply + "-start-service"));
      steps.add(
          ServiceSteps.waitForServer(upgraded, Phases.RECONCILE, reapply + "-wait-for-server"));
    }
    if (AnalyticsJndi.requiredFor(options.toVersion())) {
      // release notes 9.0 p.15 (issue #108) and upgrade guide 10.1 p.93 (issue #268): the two
      // analytics JNDI resources, mandatory from 9.0 on, a WARN when missing
      steps.add(new AnalyticsJndiSteps.Check(rt, in));
    }
    steps.add(new VerifySteps.Smoke(rt, in));
    steps.add(new VerifySteps.RecordUpgrade(rt, in));
    steps.add(new JrsctlConfigSteps.PointConfigAtTarget(rt, in));
    Path sourceTomcat = in.tomcatDir().toAbsolutePath().normalize();
    if (!in.hostTomcatDir().equals(sourceTomcat)) {
      // GA review #87: the next upgrade must reconcile the files the server now runs from
      steps.add(
          new CustomizationRegistrySteps.Move(
              rt,
              sourceTomcat,
              in.hostTomcatDir(),
              CustomizationRegistrySteps.MOVE_TO_TARGET,
              Phases.VERIFY));
    }

    Path snapshotDir = SnapshotSet.placeholder(rt.home());
    Map<String, String> rollbackPoints = new LinkedHashMap<>();
    rollbackPoints.put(Phases.PREFLIGHT, "nothing mutated");
    rollbackPoints.put(
        Phases.BACKUP, "point B: backups written under " + snapshotDir + ", server untouched");
    rollbackPoints.put(
        Phases.VENDOR_UPGRADE,
        "point C = restore point B (webapp, buildomatic, configuration, keystore)"
            + (options.mode() != Mode.NEWDB
                ? ""
                // issue #341: an adopted export is neither taken here nor kept under the home
                : options
                    .existingExport()
                    .map(
                        e ->
                            "; the full export is the one adopted from "
                                + e.toAbsolutePath().normalize()
                                + " (not copied: keep it until the run has finished)")
                    .orElse(
                        "; the full export is taken here, after the stop, and kept under "
                            + snapshotDir)));
    rollbackPoints.put(Phases.RECONCILE, "restore point B");
    rollbackPoints.put(
        Phases.VERIFY,
        "smoke failure offers rollback to point B: " + VerifySteps.rollbackCommand("{runId}"));
    List<Path> touched = new ArrayList<>();
    touched.add(in.webappDir());
    touched.add(in.installedBuildomatic());
    in.targetBuildomatic().ifPresent(b -> touched.add(b.resolve(Buildomatic.MASTER_PROPERTIES)));
    touched.addAll(in.configFiles());
    PlanSummary summary =
        new PlanSummary(
            UPGRADE_OPERATION,
            identity.map(ServerIdentity::version).orElse("?")
                + " -> "
                + options.toVersion()
                + " ("
                + options.mode().name().toLowerCase(java.util.Locale.ROOT)
                + ")",
            touched,
            List.of(),
            true,
            List.of(snapshotDir),
            rollbackPoints,
            STRATEGY,
            warnings);
    Map<String, String> inputs = new LinkedHashMap<>();
    inputs.put("server", identity.map(ServerIdentity::fingerprintInput).orElse("unreachable"));
    inputs.put("package", target.contentHash());
    inputs.put("config", configHash(rt.config()));
    inputs.put("to", options.toVersion());
    inputs.put("mode", options.mode().name());
    inputs.put("reapplyHotfixes", Boolean.toString(options.reapplyHotfixes()));
    inputs.put("includeEvents", Boolean.toString(options.includeEvents()));
    // only when set, so the fingerprint of an unchanged plan stays what an earlier jrsctl computed
    if (options.skipLockedFiles()) {
      inputs.put("skipLockedFiles", "true");
    }
    // issue #341: options that change what the plan does are fingerprinted too (ADR-0028 said
    // they were), again only when set; a key password goes in as its reference, never its value
    options
        .tomcatDir()
        .ifPresent(t -> inputs.put("tomcatDir", t.toAbsolutePath().normalize().toString()));
    options
        .existingExport()
        .ifPresent(e -> inputs.put("export", e.toAbsolutePath().normalize().toString()));
    options.keyAlias().ifPresent(a -> inputs.put("keyAlias", a));
    options.keyPassword().ifPresent(r -> inputs.put("keyPasswordRef", r.render()));
    if (options.migratePasswords()) {
      inputs.put("migratePasswords", "true");
    }
    return new Plan(
        "upgrade-" + RunIds.next(rt.clock()), steps, summary, PlanFingerprint.of(inputs));
  }

  /** Spec §10.2 "Rehearsal": what the plan says about itself, in one line. */
  public static final String REHEARSAL_WARNING =
      "Rehearsal: the vendor's own validation of the staged properties, the database connection"
          + " and the package. The service is not stopped, nothing is backed up and nothing is"
          + " changed; the staged files are removed at the end.";

  @Override
  public Plan planTest(UpgradeOptions options) {
    Prepared prepared = prepare(options);
    UpgradeInput in = prepared.in();
    TargetPackage target = prepared.target();
    Optional<ServerIdentity> identity = prepared.identity();
    List<String> warnings = new ArrayList<>();
    warnings.add(REHEARSAL_WARNING);
    for (String w : prepared.warnings()) {
      // the upgrade's own warnings about what it will do to the server do not apply; the ones
      // about what was found (server unreachable, package problems, Tomcat) do
      if (w.startsWith("server unreachable")
          || w.startsWith("target package:")
          || w.startsWith("the Tomcat version")) {
        warnings.add(w);
      }
    }
    VendorSteps.WriteMasterProperties master = new VendorSteps.WriteMasterProperties(rt, in);
    VendorSteps.StageKeystoreInit keystore = new VendorSteps.StageKeystoreInit(rt, in);
    List<Step> steps = new ArrayList<>();
    steps.add(new PreflightSteps.Doctor(rt, in));
    // issue #348: a rehearsal takes no point-B export, so the source JDK is not judged
    steps.add(new PreflightSteps.VerifyTargetPackage(rt, in, false));
    // review §2.5 (issue #108): the vendor's own preconditions, before anything is stopped
    steps.add(new VendorPreconditionSteps.Verify(rt, in, userHome));
    steps.add(master);
    steps.add(keystore);
    steps.add(new RehearsalSteps.RunVendorTest(rt, in));
    steps.add(new RehearsalSteps.UnstageTargetPackage(rt, master, keystore));
    Map<String, String> rollbackPoints = new LinkedHashMap<>();
    rollbackPoints.put(Phases.PREFLIGHT, "nothing mutated");
    rollbackPoints.put(
        Phases.VENDOR_UPGRADE,
        "only the target package's buildomatic is touched (staged files), and it is put back as"
            + " it was at the end or on failure");
    List<Path> touched = new ArrayList<>();
    in.targetBuildomatic().ifPresent(b -> touched.add(b.resolve(Buildomatic.MASTER_PROPERTIES)));
    PlanSummary summary =
        new PlanSummary(
            TEST_OPERATION,
            "rehearsal of "
                + identity.map(ServerIdentity::version).orElse("?")
                + " -> "
                + options.toVersion()
                + " ("
                + options.mode().name().toLowerCase(Locale.ROOT)
                + ")",
            touched,
            List.of(),
            false,
            List.of(),
            rollbackPoints,
            STRATEGY,
            warnings);
    Map<String, String> inputs = new LinkedHashMap<>();
    inputs.put("server", identity.map(ServerIdentity::fingerprintInput).orElse("unreachable"));
    inputs.put("package", target.contentHash());
    inputs.put("config", configHash(rt.config()));
    inputs.put("to", options.toVersion());
    inputs.put("mode", options.mode().name());
    inputs.put("test", "true");
    return new Plan(
        "upgrade-test-" + RunIds.next(rt.clock()), steps, summary, PlanFingerprint.of(inputs));
  }

  private void embed(
      UpgradeInput in,
      Optional<ServerIdentity> identity,
      List<Step> embedded,
      List<String> embeddedIds,
      List<String> warnings) {
    if (identity.isEmpty()) {
      warnings.add("--reapply-hotfixes ignored: server unreachable at plan time");
      return;
    }
    ServerIdentity target = PreflightSteps.targetIdentity(identity.get(), in.options().toVersion());
    // Judged against the package's webapp, not the running one: apply already deleted what the
    // hotfix replaced there, so the installed tree would call every such hotfix superseded (U4).
    HotfixReconciler.NewWebapp packaged =
        HotfixReconciler.inPackage(in.target(), in.webappName(), in.paths());
    for (HotfixReconciler.Classification c : HotfixReconciler.classify(rt, in, target, packaged)) {
      if (c.status() != HotfixReconciler.Status.REAPPLICABLE) {
        warnings.add(c.describe());
        continue;
      }
      if (!c.bundleAvailable()) {
        warnings.add(c.hotfix().id() + ": bundle no longer available, re-apply manually");
        continue;
      }
      Path zip =
          rt.home()
              .runs()
              .resolve(REAPPLY_DIR)
              .resolve(HotfixReconciler.slug(c.hotfix().id()) + ".zip");
      try {
        Path bundleDir = c.bundleDir().orElseThrow();
        BundleZips.zip(bundleDir, zip);
        Plan apply;
        try {
          apply = rt.hotfixes().planApply(zip, new HotfixOperations.ApplyOptions(false));
        } finally {
          // Issue #49: planning is read-only; RepackHotfixBundle writes the ZIP when the run gets
          // there, and the embedded verify precheck re-checks it.
          Files.deleteIfExists(zip);
        }
        embedded.add(new EmbeddedStep(new RepackHotfixBundle(bundleDir, zip), c.hotfix().id()));
        for (Step s : apply.steps()) {
          embedded.add(new EmbeddedStep(s, c.hotfix().id()));
        }
        embeddedIds.add(c.hotfix().id());
        warnings.addAll(
            apply.summary().warnings().stream().map(w -> c.hotfix().id() + ": " + w).toList());
      } catch (IOException | HotfixException e) {
        warnings.add(
            c.hotfix().id()
                + ": cannot plan re-application ("
                + e.getMessage()
                + "); re-apply manually");
      }
    }
  }

  @Override
  public Plan planRollback(String runId, RollbackOptions options) {
    Objects.requireNonNull(runId, "runId");
    Objects.requireNonNull(options, "options");
    RollbackPoint point = options.toPoint();
    RunRecord run =
        rt.store()
            .run(runId)
            .orElseThrow(
                () ->
                    new UpgradeException(
                        UpgradeException.PRECHECK,
                        "unknown run " + runId,
                        "run jrsctl runs list to find the upgrade run id"));
    if (!run.operation().equals(UPGRADE_OPERATION)) {
      throw new UpgradeException(
          UpgradeException.PRECHECK,
          runId + " is a " + run.operation() + " run, not an upgrade",
          "pass the id of an upgrade run");
    }
    SnapshotSet set = SnapshotSet.of(rt.home(), runId, rt.services().platform().os());
    PointBIntegrity.Report pointB =
        PointBIntegrity.check(rt.store(), rt.snapshots(), rt.files(), set, runId);
    if (!pointB.whole()) {
      throw new UpgradeException(
          UpgradeException.PRECHECK,
          "rollback point B of run "
              + runId
              + " is incomplete: "
              + String.join("; ", pointB.problems()),
          "restore "
              + set.dir()
              + " from a backup, or roll this installation back by hand;"
              + " a partial restore would leave the old webapp against the new database");
    }
    Optional<String> started = vendorScriptStarted(set).or(() -> recordedScript(set));
    if (options.restoreDatabase()) {
      refuseDatabaseRestore(runId, started);
    }
    Config config = rt.config();
    HotfixPaths paths = paths(config);
    Path installedBuildomatic =
        recordedBuildomatic(set)
            .orElseGet(() -> UpgradeInput.resolveInstalledBuildomatic(rt.locator(), config, paths));
    String webappName = webappName(config, paths);
    RestoreSteps.Input in =
        new RestoreSteps.Input(
            runId,
            point,
            set,
            paths,
            webappName,
            installedBuildomatic,
            rollbackEdition(set, webappName),
            recordedFromVersion(set).or(() -> startedFromVersion(set)));
    if (options.restoreDatabase()) {
      // issue #348: the old buildomatic must be able to run before the server is even stopped
      Optional<CheckResult> jdk = DatabaseRestoreSteps.sourceJdkProblem(rt, in);
      if (jdk.isPresent() && jdk.get() instanceof CheckResult.Fail fail) {
        throw new UpgradeException(UpgradeException.PRECHECK, fail.message(), fail.remediation());
      }
    }
    Optional<Path> newTomcat = sideBySideTomcat(run).or(() -> retargetedTomcat(set, in));
    List<Step> steps = new ArrayList<>();
    // issue #340, ADR-0062: after a run into a new Tomcat the server to stop is the upgraded one
    // there; the start below brings back the old Tomcat the configuration names (ADR-0049)
    ServiceRuntime upgraded =
        newTomcat.<ServiceRuntime>map(t -> new HostTomcatServiceRuntime(rt, t)).orElse(rt);
    steps.add(ServiceSteps.stop(upgraded, Phases.ROLLBACK, RestoreSteps.STOP_SERVICE));
    ServiceRuntime restored = restoredRuntime(runId, set, newTomcat);
    if (newTomcat.isPresent() && options.restoreDatabase()) {
      // GA review #74: the old installation shares the database being rebuilt; nothing must run
      // against it while init-js-db drops it
      steps.add(ServiceSteps.stop(restored, Phases.ROLLBACK, RestoreSteps.STOP_RESTORED_SERVICE));
    }
    // ADR-0049: a run into a new Tomcat never changed the old webapp or the installed buildomatic
    if (newTomcat.isEmpty()) {
      steps.add(new RestoreSteps.RestoreWebapp(rt, in));
      steps.add(new RestoreSteps.RestoreBuildomatic(rt, in));
    }
    steps.add(new RestoreSteps.RestoreConfig(rt, in));
    steps.add(new RestoreSteps.RestoreKeystore(rt, in));
    steps.add(new JrsctlConfigSteps.RestoreJrsctlConfig(in));
    // GA review #87: the upgrade moved the customization registry into the new Tomcat
    Optional<Path> oldTomcat =
        newTomcat.flatMap(
            t -> previousTomcatDir(set).filter(o -> !o.equals(t.toAbsolutePath().normalize())));
    if (newTomcat.isPresent() && oldTomcat.isPresent()) {
      steps.add(
          new CustomizationRegistrySteps.Move(
              rt,
              newTomcat.get(),
              oldTomcat.get(),
              CustomizationRegistrySteps.MOVE_BACK,
              Phases.ROLLBACK));
    }
    if (options.restoreDatabase()) {
      steps.add(new DatabaseRestoreSteps.RebuildDatabase(rt, in));
      steps.add(new DatabaseRestoreSteps.ReimportFullExport(rt, in));
    }
    // GA review blocker 7: on a WAR install point-config-at-target moved server.installDir to the
    // new Tomcat, so `rt` names the server being rolled back FROM. The start and the wait belong to
    // the Tomcat config.yaml named before the upgrade, which RestoreJrsctlConfig puts back.
    steps.add(ServiceSteps.start(restored, Phases.ROLLBACK, RestoreSteps.START_SERVICE));
    steps.add(ServiceSteps.waitForServer(restored, Phases.ROLLBACK, RestoreSteps.WAIT_FOR_SERVER));
    steps.add(new RestoreSteps.RecordRollback(rt, in));
    List<String> warnings = new ArrayList<>();
    if (options.restoreDatabase()) {
      warnings.add(DATABASE_RESTORE_WARNING.formatted(set.resolveFullExport()));
    } else {
      warnings.add(FILES_ONLY_WARNING);
    }
    warnings.add(
        "point C restores the same point-B artefacts (spec §10.2: rollback point C = restore B)");
    newTomcat.ifPresent(t -> warnings.add(SIDE_BY_SIDE_ROLLBACK_WARNING.formatted(t)));
    Optional<String> mode =
        readMode(set).or(() -> started.map(DefaultUpgradeOperations::modeOfScript));
    mode.ifPresent(
        m ->
            warnings.add(
                "the upgrade ran in "
                    + m
                    + " mode; "
                    + (!m.equals(Mode.NEWDB.name())
                        ? "the vendor script migrated the repository database in place, which"
                            + " this rollback does not restore"
                        : options.restoreDatabase()
                            ? "the vendor script dropped and recreated the repository database;"
                                + " this rollback rebuilds the old one from "
                                + set.resolveFullExport()
                            : "the vendor script dropped and recreated the repository database,"
                                + " which this rollback does not restore: re-run with"
                                + " --restore-database to rebuild it from "
                                + set.resolveFullExport()
                                + ", or restore it from your own backup")));
    Map<String, String> rollbackPoints = new LinkedHashMap<>();
    rollbackPoints.put(
        Phases.ROLLBACK,
        "replaced trees are kept under runs/{runId}/"
            + PointB.ASIDE_DIR
            + " and put back by compensation");
    Optional<ServerIdentity> identity = identity();
    PlanSummary summary =
        new PlanSummary(
            ROLLBACK_OPERATION,
            "run "
                + runId
                + " to point "
                + point
                + (options.restoreDatabase() ? " with the database" : ""),
            newTomcat.isPresent() ? List.of() : List.of(in.webappDir(), in.installedBuildomatic()),
            List.of(),
            true,
            List.of(set.dir()),
            rollbackPoints,
            STRATEGY,
            warnings);
    Map<String, String> inputs = new LinkedHashMap<>();
    inputs.put("server", identity.map(ServerIdentity::fingerprintInput).orElse("unreachable"));
    inputs.put("config", configHash(config));
    inputs.put("run", runId);
    inputs.put("point", point.name());
    inputs.put("restoreDatabase", String.valueOf(options.restoreDatabase()));
    try {
      inputs.put("webappArchive", PointB.readSha(set.webappArchive()).orElse("unrecorded"));
    } catch (IOException e) {
      inputs.put("webappArchive", "unreadable");
    }
    return new Plan(
        "upgrade-rollback-" + RunIds.next(rt.clock()), steps, summary, PlanFingerprint.of(inputs));
  }

  /** Issue #348: the version a run started from, as its vendor-started marker records it. */
  private static Optional<String> startedFromVersion(SnapshotSet set) {
    try {
      return set.vendorStartedFrom();
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  /**
   * The runtime that starts and waits for the server a rollback brings back. It is {@code rt}
   * unless the configuration already names the new Tomcat of a side-by-side run (a WAR install,
   * ADR-0063); then it is bound to the Tomcat the saved {@code config.yaml} names. When that Tomcat
   * cannot be determined the rollback is refused before anything changes, because starting and
   * waiting for the new Tomcat would report success against the wrong server.
   */
  private ServiceRuntime restoredRuntime(String runId, SnapshotSet set, Optional<Path> newTomcat) {
    Optional<Path> current =
        rt.config().server().installDir().map(p -> p.toAbsolutePath().normalize());
    if (newTomcat.isEmpty()
        || !current.equals(newTomcat.map(p -> p.toAbsolutePath().normalize()))) {
      return rt;
    }
    Optional<Path> previous = previousInstallDir(set);
    if (previous.isPresent() && !previous.equals(current)) {
      return new HostTomcatServiceRuntime(rt, previous.get());
    }
    throw new UpgradeException(
        UpgradeException.PRECHECK,
        "run "
            + runId
            + " upgraded into the new Tomcat "
            + newTomcat.get()
            + ", which server.installDir now names, and the Tomcat it replaced cannot be found in"
            + " the saved config.yaml; a rollback would start the new server and report success",
        "nothing was changed; stop "
            + newTomcat.get()
            + " and start the old Tomcat by hand, then run `jrsctl runs abandon "
            + runId
            + "`");
  }

  /** The Tomcat the config.yaml saved before the upgrade names, if it can be read. */
  private Optional<Path> previousTomcatDir(SnapshotSet set) {
    Path saved = JrsctlConfigSteps.saved(set);
    if (!Files.isRegularFile(saved)) {
      return Optional.empty();
    }
    try {
      Config config = new ConfigLoader().load(saved, Map.of(), Map.of());
      return Optional.of(paths(config).tomcatDir().toAbsolutePath().normalize());
    } catch (RuntimeException e) {
      return Optional.empty();
    }
  }

  /** {@code server.installDir} from the config.yaml saved before the upgrade, if it names one. */
  private static Optional<Path> previousInstallDir(SnapshotSet set) {
    Path saved = JrsctlConfigSteps.saved(set);
    if (!Files.isRegularFile(saved)) {
      return Optional.empty();
    }
    try {
      return new ConfigLoader()
          .load(saved, Map.of(), Map.of())
          .server()
          .installDir()
          .map(p -> p.toAbsolutePath().normalize());
    } catch (RuntimeException e) {
      return Optional.empty();
    }
  }

  /**
   * The new Tomcat an upgrade run went to, from the {@code tomcatDir} argument stored with its plan
   * (ADR-0049); empty for an in-place run, and for a run whose stored plan is missing or
   * unreadable, which {@link #retargetedTomcat} then covers.
   */
  private Optional<Path> sideBySideTomcat(RunRecord run) {
    Optional<StoredPlan> stored = run.planId().flatMap(id -> rt.store().loadPlan(id));
    if (stored.isEmpty()) {
      return Optional.empty();
    }
    try {
      JsonNode tomcatDir = Json.mapper().readTree(stored.get().argsJson()).path("tomcatDir");
      return tomcatDir.isTextual() && !tomcatDir.asText().isBlank()
          ? Optional.of(Path.of(tomcatDir.asText()))
          : Optional.empty();
    } catch (IOException | RuntimeException e) {
      return Optional.empty();
    }
  }

  /**
   * The new Tomcat of a side-by-side run whose stored plan cannot name it: point-config-at-target
   * moved {@code server.tomcatDir} there right after record-upgrade wrote the old webapp into the
   * manifest, so a recorded webapp that is not the one the configuration now gives means the
   * configuration names the new Tomcat. Empty for an in-place run and a run without a manifest (one
   * that never reached point-config-at-target either).
   */
  private static Optional<Path> retargetedTomcat(SnapshotSet set, RestoreSteps.Input in) {
    return recordedWebapp(set)
        .map(p -> p.toAbsolutePath().normalize())
        .filter(recorded -> !recorded.equals(in.webappDir().toAbsolutePath().normalize()))
        .map(recorded -> in.paths().tomcatDir());
  }

  private static Optional<String> vendorScriptStarted(SnapshotSet set) {
    try {
      return set.vendorScriptStarted();
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  /**
   * ADR-0029: a run recorded as successful counts as started even without {@code
   * vendor-upgrade.started} (a jrsctl from before the marker); its {@code upgrade.json} names the
   * mode, and so the script. The plan and the database steps' precheck both apply this rule.
   */
  static Optional<String> recordedScript(SnapshotSet set) {
    return readMode(set).map(m -> VendorSteps.SCRIPT_PREFIX + m.toLowerCase(Locale.ROOT));
  }

  private static String modeOfScript(String script) {
    return script.endsWith(Mode.NEWDB.vendorSuffix()) ? Mode.NEWDB.name() : Mode.SAMEDB.name();
  }

  /**
   * ADR-0029: the database is rebuilt only for a newdb run whose script actually started. An
   * untouched database must never be dropped, and a samedb migration is not undone by an export.
   */
  private static void refuseDatabaseRestore(String runId, Optional<String> started) {
    if (started.isEmpty()) {
      throw new UpgradeException(
          UpgradeException.PRECHECK,
          "the vendor script never started in run "
              + runId
              + ", so the repository database is still the old one and there is nothing to"
              + " rebuild",
          "run the rollback without --restore-database");
    }
    if (!started.get().endsWith(Mode.NEWDB.vendorSuffix())) {
      throw new UpgradeException(
          UpgradeException.UNSUPPORTED,
          "run "
              + runId
              + " was a samedb upgrade: "
              + started.get()
              + " migrated the schema in place, and an export cannot undo that",
          "restore the database from your own backup, then run the rollback without"
              + " --restore-database");
    }
  }

  private static Optional<String> readMode(SnapshotSet set) {
    if (!Files.isRegularFile(set.manifest())) {
      return Optional.empty();
    }
    try {
      for (String line : Files.readAllLines(set.manifest(), StandardCharsets.UTF_8)) {
        String t = line.strip();
        if (t.startsWith("\"mode\"")) {
          int q = t.indexOf(':');
          return Optional.of(t.substring(q + 1).replace("\"", "").replace(",", "").strip());
        }
      }
    } catch (IOException e) {
      return Optional.empty();
    }
    return Optional.empty();
  }

  /**
   * The buildomatic directory the upgrade run backed up, as {@code record-upgrade} wrote it into
   * the point-B manifest; empty for a run that never got that far or a manifest that cannot be
   * read.
   */
  static Optional<Path> recordedBuildomatic(SnapshotSet set) {
    return recordedPath(set, "buildomatic");
  }

  /** The webapp directory the upgrade run backed up, from the point-B manifest likewise. */
  static Optional<Path> recordedWebapp(SnapshotSet set) {
    return recordedPath(set, "webapp");
  }

  /**
   * The version the upgrade run started from, from the point-B manifest ({@code from}); empty
   * without a manifest or when it recorded "unknown".
   */
  static Optional<String> recordedFromVersion(SnapshotSet set) {
    return recordedString(set, "from").filter(v -> !v.equals("unknown"));
  }

  private static Optional<Path> recordedPath(SnapshotSet set, String key) {
    try {
      return recordedString(set, key).map(Path::of);
    } catch (InvalidPathException e) {
      // a manifest path this OS cannot parse falls back to resolving it from the configuration
      return Optional.empty();
    }
  }

  private static Optional<String> recordedString(SnapshotSet set, String key) {
    if (!Files.isRegularFile(set.manifest())) {
      return Optional.empty();
    }
    try {
      Map<?, ?> manifest =
          Json.read(Files.readString(set.manifest(), StandardCharsets.UTF_8), Map.class);
      if (manifest.get(key) instanceof String recorded && !recorded.isBlank()) {
        return Optional.of(recorded);
      }
    } catch (IOException | RuntimeException e) {
      // an unreadable manifest falls back to resolving the value from the configuration
    }
    return Optional.empty();
  }

  private HotfixPaths paths(Config config) {
    try {
      return HotfixPaths.from(config, rt.services().platform());
    } catch (HotfixException e) {
      throw new UpgradeException(UpgradeException.PRECHECK, e.getMessage(), e.remediation(), e);
    }
  }

  private String webappName(Config config, HotfixPaths paths) {
    return config
        .server()
        .webappName()
        .map(Config.WebappName::yamlValue)
        .or(
            () ->
                rt.services()
                    .platform()
                    .detectTomcat(paths.installDir())
                    .map(TomcatLayout::webappName))
        .orElseThrow(
            () ->
                new UpgradeException(
                    UpgradeException.PRECHECK,
                    "server.webappName is not set and no webapp was detected under "
                        + paths.installDir(),
                    "set server.webappName in config.yaml"));
  }

  private Optional<ServerIdentity> identity() {
    try {
      return Optional.of(rt.identity());
    } catch (JrsUnreachableException | RestException | ConfigException e) {
      return Optional.empty();
    }
  }

  /**
   * The edition whose schema a database rebuild initialises: the one record-upgrade wrote into the
   * point-B manifest, else the server's identity (an upgrade keeps the edition), else the webapp
   * name, the fallback {@link VendorSteps#edition} uses too. The name alone sent a Pro server
   * deployed as {@code jasperserver} to {@code init-js-db-ce} (review finding 3, 2026-10-29).
   */
  private String rollbackEdition(SnapshotSet set, String webappName) {
    return recordedEdition(set)
        .or(
            () ->
                identity()
                    .flatMap(
                        id ->
                            switch (id.edition()) {
                              case CE -> Optional.of("ce");
                              case PRO -> Optional.of("pro");
                              case UNKNOWN -> Optional.<String>empty();
                            }))
        .orElseGet(() -> webappName.endsWith("-pro") ? "pro" : "ce");
  }

  /** The {@code edition} record-upgrade wrote into the manifest; empty for older manifests. */
  private static Optional<String> recordedEdition(SnapshotSet set) {
    if (!Files.isRegularFile(set.manifest())) {
      return Optional.empty();
    }
    try {
      Map<?, ?> manifest =
          Json.read(Files.readString(set.manifest(), StandardCharsets.UTF_8), Map.class);
      if (manifest.get("edition") instanceof String recorded
          && (recorded.equals("pro") || recorded.equals("ce"))) {
        return Optional.of(recorded);
      }
    } catch (IOException | RuntimeException e) {
      // an unreadable manifest falls back to the server's identity
    }
    return Optional.empty();
  }

  static String configHash(Config config) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of()
          .formatHex(md.digest(ConfigWriter.render(config).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
