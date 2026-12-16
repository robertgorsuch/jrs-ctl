package com.jaspersoft.jrsctl.ops.upgrade;

import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * Upgrade orchestration entry points (spec §10). Invariants: planning never mutates the server or
 * the installation (it may read the target package and the state store); every returned {@link
 * Plan} carries the five phases of spec §10.2 in order ({@code preflight}, {@code backup}, {@code
 * vendor-upgrade}, {@code reconcile}, {@code verify}) for an upgrade, or the single {@code
 * rollback} phase for a rollback; a samedb plan carries the spec §10.1 warning that rollback
 * restores files only, because the in-place migration is not undone by an export, and a newdb plan
 * says that {@code rollback --restore-database} rebuilds the database from the run's export
 * (ADR-0012, ADR-0029).
 */
public interface UpgradeOperations {

  /** Operation id recorded in the run journal for an upgrade. */
  String UPGRADE_OPERATION = "upgrade";

  /** Operation id recorded in the run journal for a rollback to point B or C. */
  String ROLLBACK_OPERATION = "upgrade.rollback";

  /** The rehearsal ({@code --test}): the vendor's validation, nothing changed (spec §10.2). */
  String TEST_OPERATION = "upgrade.test";

  /**
   * How the vendor script treats the repository database (spec §10.1, ADR-0012): {@code samedb}
   * migrates its schema in place, {@code newdb} drops it and recreates it from the point-B full
   * export. Neither can be undone by jrsctl, so both require {@code --db-backup-confirmed}.
   */
  enum Mode {
    NEWDB,
    SAMEDB;

    public String vendorSuffix() {
      return switch (this) {
        case NEWDB -> "newdb";
        case SAMEDB -> "samedb";
      };
    }
  }

  /**
   * Rollback points of spec §10.2: B is the state after the backup phase, C the state after the
   * vendor upgrade. Restoring to C means restoring the point-B backups, so both restore the same
   * snapshot set; the distinction is kept for the operator's vocabulary.
   */
  enum RollbackPoint {
    B,
    C
  }

  /**
   * What a rollback restores: the point-B files always, and with {@code restoreDatabase} the
   * repository database of a newdb run, rebuilt from the point-B export with the restored
   * buildomatic (ADR-0029). Refused at plan time for a samedb run (exit 6) and for a run whose
   * vendor script never started (exit 2).
   */
  record RollbackOptions(RollbackPoint toPoint, boolean restoreDatabase) {
    public RollbackOptions {
      Objects.requireNonNull(toPoint, "toPoint");
    }
  }

  /**
   * What the operator asked for. {@code existingExport} is an export taken earlier, here or on
   * another server, that a newdb upgrade rebuilds the repository from instead of exporting now
   * (ADR-0028); {@code keyAlias} and {@code keyPassword} name the key that export was encrypted
   * with, written into the target buildomatic's properties for the vendor import; {@code
   * includeEvents} asks a newdb upgrade to import the access, audit and monitoring events the
   * vendor script leaves behind (issue #106), and means nothing for samedb; {@code
   * migratePasswords} asks a samedb upgrade to 10.1 or later to run the vendor's password migration
   * after the vendor run (issue #108), is refused for an older target and ignored with a warning
   * for newdb; {@code skipLockedFiles} lets the webapp backup leave out a file that opens but
   * cannot be read, one another process holds a lock on, recording what it left out (ADR-0044).
   * Every {@code with} method keeps the other fields as they are.
   */
  record UpgradeOptions(
      String toVersion,
      Path packageDir,
      Mode mode,
      boolean dbBackupConfirmed,
      boolean reapplyHotfixes,
      Optional<Path> tomcatDir,
      Optional<Path> existingExport,
      Optional<String> keyAlias,
      Optional<SecretRef> keyPassword,
      boolean includeEvents,
      boolean migratePasswords,
      boolean skipLockedFiles) {
    public UpgradeOptions {
      Objects.requireNonNull(toVersion, "toVersion");
      Objects.requireNonNull(packageDir, "packageDir");
      Objects.requireNonNull(mode, "mode");
      Objects.requireNonNull(tomcatDir, "tomcatDir");
      Objects.requireNonNull(existingExport, "existingExport");
      Objects.requireNonNull(keyAlias, "keyAlias");
      Objects.requireNonNull(keyPassword, "keyPassword");
      if (toVersion.isBlank()) {
        throw new IllegalArgumentException("toVersion must not be blank");
      }
      packageDir = packageDir.toAbsolutePath().normalize();
      existingExport = existingExport.map(p -> p.toAbsolutePath().normalize());
    }

    /** The options with every locked file failing the webapp backup, as before ADR-0044. */
    public UpgradeOptions(
        String toVersion,
        Path packageDir,
        Mode mode,
        boolean dbBackupConfirmed,
        boolean reapplyHotfixes,
        Optional<Path> tomcatDir,
        Optional<Path> existingExport,
        Optional<String> keyAlias,
        Optional<SecretRef> keyPassword,
        boolean includeEvents,
        boolean migratePasswords) {
      this(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          keyPassword,
          includeEvents,
          migratePasswords,
          false);
    }

    /** The options with the events and the passwords left where the vendor script leaves them. */
    public UpgradeOptions(
        String toVersion,
        Path packageDir,
        Mode mode,
        boolean dbBackupConfirmed,
        boolean reapplyHotfixes,
        Optional<Path> tomcatDir,
        Optional<Path> existingExport,
        Optional<String> keyAlias,
        Optional<SecretRef> keyPassword,
        boolean includeEvents) {
      this(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          keyPassword,
          includeEvents,
          false,
          false);
    }

    public UpgradeOptions withSkipLockedFiles(boolean skip) {
      return new UpgradeOptions(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          keyPassword,
          includeEvents,
          migratePasswords,
          skip);
    }

    /** The options with the events left where the vendor script leaves them. */
    public UpgradeOptions(
        String toVersion,
        Path packageDir,
        Mode mode,
        boolean dbBackupConfirmed,
        boolean reapplyHotfixes,
        Optional<Path> tomcatDir,
        Optional<Path> existingExport,
        Optional<String> keyAlias,
        Optional<SecretRef> keyPassword) {
      this(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          keyPassword,
          false,
          false);
    }

    public UpgradeOptions withMigratePasswords(boolean migrate) {
      return new UpgradeOptions(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          keyPassword,
          includeEvents,
          migrate,
          skipLockedFiles);
    }

    /** The options with this run's own export and the server's own key. */
    public UpgradeOptions(
        String toVersion,
        Path packageDir,
        Mode mode,
        boolean dbBackupConfirmed,
        boolean reapplyHotfixes,
        Optional<Path> tomcatDir) {
      this(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          Optional.empty(),
          Optional.empty(),
          Optional.empty());
    }

    public UpgradeOptions withIncludeEvents(boolean include) {
      return new UpgradeOptions(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          keyPassword,
          include,
          migratePasswords,
          skipLockedFiles);
    }

    /** The options with the webapp staying in the Tomcat the server runs in now. */
    public UpgradeOptions(
        String toVersion,
        Path packageDir,
        Mode mode,
        boolean dbBackupConfirmed,
        boolean reapplyHotfixes) {
      this(toVersion, packageDir, mode, dbBackupConfirmed, reapplyHotfixes, Optional.empty());
    }

    public UpgradeOptions withExistingExport(Path export) {
      return new UpgradeOptions(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          Optional.of(export),
          keyAlias,
          keyPassword,
          includeEvents,
          migratePasswords,
          skipLockedFiles);
    }

    public UpgradeOptions withKeyAlias(String alias) {
      return new UpgradeOptions(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          Optional.of(alias),
          keyPassword,
          includeEvents,
          migratePasswords,
          skipLockedFiles);
    }

    public UpgradeOptions withKeyPassword(SecretRef ref) {
      return new UpgradeOptions(
          toVersion,
          packageDir,
          mode,
          dbBackupConfirmed,
          reapplyHotfixes,
          tomcatDir,
          existingExport,
          keyAlias,
          Optional.of(ref),
          includeEvents,
          migratePasswords,
          skipLockedFiles);
    }

    public static UpgradeOptions newdb(String toVersion, Path packageDir) {
      return new UpgradeOptions(toVersion, packageDir, Mode.NEWDB, true, false);
    }
  }

  Plan planUpgrade(UpgradeOptions options);

  /**
   * The plan of a run that already started, rebuilt from its stored options for {@code runs
   * recover} (GA review group 17): the same steps as {@link #planUpgrade}, but without judging the
   * upgrade path against the live server, which after the vendor step already runs the target
   * version and would make every recovery fail with "10.0.0 -> 10.0.0 is not supported".
   */
  default Plan rebuildUpgrade(UpgradeOptions options) {
    return planUpgrade(options);
  }

  /**
   * The rehearsal of {@code options}: the same preflight and staging as the upgrade, then {@code
   * js-upgrade-<mode> test} (the vendor's validation of the properties, the database connection and
   * the package), then the package put back as it was. No stop, no backup, no export, nothing
   * changed; the same refusals as {@link #planUpgrade} (unsupported path, exit 6; inconsistent
   * options, exit 1).
   */
  Plan planTest(UpgradeOptions options);

  Plan planRollback(String runId, RollbackOptions options);

  default Plan planRollback(String runId, RollbackPoint point) {
    return planRollback(runId, new RollbackOptions(point, false));
  }
}
