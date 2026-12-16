package com.jaspersoft.jrsctl.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.json.Json;
import com.jaspersoft.jrsctl.core.platform.DefaultFileOps;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import com.jaspersoft.jrsctl.jrs.api.BrokenDependencies;
import com.jaspersoft.jrsctl.jrs.api.ExportImportStrategy;
import com.jaspersoft.jrsctl.ops.exim.ExportImportOperations;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixOperations;
import com.jaspersoft.jrsctl.ops.jobs.JobsOperations;
import com.jaspersoft.jrsctl.ops.passwords.PasswordOperations;
import com.jaspersoft.jrsctl.ops.repository.RepositoryOperations;
import com.jaspersoft.jrsctl.ops.smoke.SmokeOperation;
import com.jaspersoft.jrsctl.ops.upgrade.UpgradeOperations;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Maps an operation name plus its JSON arguments back to a {@link Plan} builder so {@code runs
 * recover} can rebuild the plan of a pending run from {@code StoredPlan.argsJson()} (spec §6.6).
 * Invariants: the argument documents written by {@link #applyArgs}, {@link #rollbackArgs}, {@link
 * #exportArgs} and {@link #importArgs} are exactly what {@link #rebuild} reads, so a plan stored by
 * any mutating command always rebuilds; {@code uris, usersRoles, accessEvents, fullServer,
 * strategy, out} and {@code archive, update, skipUserUpdate, sourceKeystore,
 * sourceKeystorePassword, strategy, snapshotStopsService, noSnapshot} are the field names the
 * export and import argument documents use; an unknown operation fails with a message naming the
 * known ones; the operations are obtained lazily so listing the registry never touches the server.
 */
public final class PlanRegistry {

  public static final String HOTFIX_APPLY = "hotfix.apply";
  public static final String HOTFIX_ROLLBACK = "hotfix.rollback";
  public static final String EXPORT = "export";
  public static final String IMPORT = "import";

  public static final String UPGRADE = UpgradeOperations.UPGRADE_OPERATION;
  public static final String UPGRADE_ROLLBACK = UpgradeOperations.ROLLBACK_OPERATION;
  public static final String UPGRADE_TEST = UpgradeOperations.TEST_OPERATION;
  public static final String REPOSITORY_LOAD = RepositoryOperations.LOAD_OPERATION;
  public static final String PASSWORDS_MIGRATE = PasswordOperations.MIGRATE_OPERATION;
  public static final String JOBS_PAUSE = JobsOperations.PAUSE_OPERATION;
  public static final String JOBS_RESUME = JobsOperations.RESUME_OPERATION;
  public static final String SMOKE_MUTATING = SmokeOperation.MUTATING_OPERATION;

  private final Map<String, Function<JsonNode, Plan>> builders = new LinkedHashMap<>();
  private final Map<String, Function<JsonNode, Plan>> recoveryBuilders = new LinkedHashMap<>();

  /** As the full constructor, without {@code smoke --mutating}: rebuilding one fails. */
  public PlanRegistry(
      Supplier<HotfixOperations> hotfix,
      Supplier<ExportImportOperations> exim,
      Supplier<UpgradeOperations> upgrade,
      Supplier<RepositoryOperations> repository,
      Supplier<PasswordOperations> passwords,
      Supplier<JobsOperations> jobs) {
    this(
        hotfix,
        exim,
        upgrade,
        repository,
        passwords,
        jobs,
        () -> {
          throw new IllegalStateException("smoke --mutating is not available here");
        });
  }

  public PlanRegistry(
      Supplier<HotfixOperations> hotfix,
      Supplier<ExportImportOperations> exim,
      Supplier<UpgradeOperations> upgrade,
      Supplier<RepositoryOperations> repository,
      Supplier<PasswordOperations> passwords,
      Supplier<JobsOperations> jobs,
      Supplier<SmokeOperation> smoke) {
    Objects.requireNonNull(smoke, "smoke");
    Objects.requireNonNull(hotfix, "hotfix");
    Objects.requireNonNull(exim, "exim");
    Objects.requireNonNull(upgrade, "upgrade");
    Objects.requireNonNull(repository, "repository");
    Objects.requireNonNull(passwords, "passwords");
    Objects.requireNonNull(jobs, "jobs");
    builders.put(UPGRADE, args -> upgrade.get().planUpgrade(upgradeOptions(args)));
    builders.put(REPOSITORY_LOAD, args -> repository.get().planLoad(repositoryLoadOptions(args)));
    builders.put(
        PASSWORDS_MIGRATE,
        args ->
            passwords
                .get()
                .planMigrate(
                    new PasswordOperations.MigrateOptions(
                        args.path("dbBackupConfirmed").asBoolean(false),
                        args.path("cleanup").asBoolean(false))));
    builders.put(
        JOBS_PAUSE,
        args ->
            jobs.get()
                .planPause(new JobsOperations.PauseOptions(text(args, "from").map(Path::of))));
    builders.put(
        JOBS_RESUME,
        args ->
            jobs.get()
                .planResume(new JobsOperations.ResumeOptions(Path.of(required(args, "from")))));
    builders.put(UPGRADE_TEST, args -> upgrade.get().planTest(upgradeOptions(args)));
    builders.put(SMOKE_MUTATING, args -> smoke.get().planMutating(required(args, "key")));
    builders.put(
        UPGRADE_ROLLBACK,
        args ->
            upgrade
                .get()
                .planRollback(
                    required(args, "runId"),
                    new UpgradeOperations.RollbackOptions(
                        UpgradeOperations.RollbackPoint.valueOf(required(args, "point")),
                        args.path("restoreDatabase").asBoolean(false))));
    builders.put(
        HOTFIX_APPLY,
        args -> {
          verifyArtifact(args, "bundle", "bundleSha256", "hotfix bundle");
          return hotfix.get().planApply(Path.of(required(args, "bundle")), applyOptions(args));
        });
    builders.put(
        HOTFIX_ROLLBACK,
        args ->
            hotfix
                .get()
                .planRollback(
                    required(args, "id"),
                    new HotfixOperations.RollbackOptions(
                        args.path("cascade").asBoolean(false), rollbackChain(args))));
    builders.put(EXPORT, args -> exim.get().planExport(exportOptions(args)));
    builders.put(
        IMPORT,
        args -> {
          verifyArtifact(args, "archive", "archiveSha256", "import archive");
          return exim.get().planImport(importOptions(args));
        });
    recoveryBuilders.putAll(builders);
    recoveryBuilders.put(UPGRADE, args -> upgrade.get().rebuildUpgrade(upgradeOptions(args)));
    recoveryBuilders.put(
        IMPORT,
        args -> {
          verifyArtifact(args, "archive", "archiveSha256", "import archive");
          JsonNode recorded = args.path("serverInputs");
          // runs stored before the inputs were recorded plan against the live server, as before
          return recorded.isObject()
              ? exim.get().planImportRecovering(importOptions(args), recorded.toString())
              : exim.get().planImport(importOptions(args));
        });
  }

  /** The argument document of a {@code smoke --mutating} plan: its key. */
  public static String smokeMutatingArgs(String key) {
    ObjectNode args = Json.mapper().createObjectNode();
    args.put("key", Objects.requireNonNull(key, "key"));
    return args.toString();
  }

  public Plan rebuild(String operation, String argsJson) {
    return rebuild(builders, operation, argsJson);
  }

  /**
   * The plan of a run that already started, for {@code runs recover}: as {@link #rebuild}, except
   * that an upgrade is not re-judged against the live server, which may already run the target
   * version (GA review group 17).
   */
  public Plan rebuildForRecovery(String operation, String argsJson) {
    return rebuild(recoveryBuilders, operation, argsJson);
  }

  private static Plan rebuild(
      Map<String, Function<JsonNode, Plan>> builders, String operation, String argsJson) {
    Function<JsonNode, Plan> builder = builders.get(operation);
    if (builder == null) {
      throw new IllegalArgumentException(
          "unknown operation '"
              + operation
              + "'; this build can rebuild plans for: "
              + String.join(", ", builders.keySet()));
    }
    JsonNode args;
    try {
      args = Json.mapper().readTree(argsJson);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("stored arguments of " + operation + " are not JSON", e);
    }
    return builder.apply(args);
  }

  public static String applyArgs(Path bundle, boolean allowUnsigned) {
    return applyArgs(bundle, new HotfixOperations.ApplyOptions(allowUnsigned));
  }

  /**
   * {@code unsigned} records how an unsigned bundle was accepted (#159); {@code allowUnsigned} is
   * kept beside it so a build that predates the field still rebuilds the plan.
   */
  public static String applyArgs(Path bundle, HotfixOperations.ApplyOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("bundle", bundle.toAbsolutePath().normalize().toString());
    node.put("allowUnsigned", options.allowUnsigned());
    node.put("unsigned", options.unsigned().name());
    putArtifactHash(node, "bundleSha256", bundle);
    return Json.write(node);
  }

  /** Reads {@link #applyArgs}; arguments stored before #159 carry only {@code allowUnsigned}. */
  private static HotfixOperations.ApplyOptions applyOptions(JsonNode args) {
    JsonNode unsigned = args.path("unsigned");
    if (unsigned.isTextual()) {
      return new HotfixOperations.ApplyOptions(
          HotfixOperations.UnsignedAcceptance.valueOf(unsigned.asText()));
    }
    return new HotfixOperations.ApplyOptions(args.path("allowUnsigned").asBoolean(false));
  }

  /**
   * Records the SHA-256 of an input file when it is a readable regular file, so {@link #rebuild}
   * can refuse to rebuild a plan over a file that was replaced since (GA review #43). Arguments
   * stored without it (older runs, or a file that could not be read) are not checked.
   */
  private static void putArtifactHash(ObjectNode node, String field, Path file) {
    try {
      if (java.nio.file.Files.isRegularFile(file)) {
        node.put(field, new DefaultFileOps().sha256(file));
      }
    } catch (java.io.IOException | RuntimeException e) {
      // no hash recorded: the rebuild then has nothing to compare against
    }
  }

  private static void verifyArtifact(
      JsonNode args, String pathField, String hashField, String what) {
    Optional<String> expected = text(args, hashField);
    if (expected.isEmpty()) {
      return;
    }
    Path file = Path.of(required(args, pathField));
    String now;
    try {
      now = new DefaultFileOps().sha256(file);
    } catch (java.io.IOException | RuntimeException e) {
      throw new IllegalArgumentException(
          "the "
              + what
              + " "
              + file
              + " can no longer be read ("
              + e.getClass().getSimpleName()
              + "); recovery would rebuild the run from a file it cannot check",
          e);
    }
    if (!now.equalsIgnoreCase(expected.get())) {
      throw new IllegalArgumentException(
          "the "
              + what
              + " "
              + file
              + " changed since the run was planned (sha256 "
              + expected.get()
              + " then, "
              + now
              + " now); put the original file back, or close the run with `jrsctl runs abandon`");
    }
  }

  /** The stored arguments with {@code rollbackAll} added when the operator asked for it. */
  public static String withRollbackAll(String argsJson, boolean rollbackAll) {
    if (!rollbackAll) {
      return argsJson;
    }
    try {
      JsonNode tree = Json.mapper().readTree(argsJson);
      if (tree instanceof ObjectNode node) {
        node.put("rollbackAll", true);
        return Json.write(node);
      }
    } catch (java.io.IOException e) {
      // fall through: the arguments are not an object, so there is nowhere to put it
    }
    return argsJson;
  }

  /** True when the run was started with {@code --rollback-all} (GA review #39). */
  public static boolean rollbackAll(String argsJson) {
    try {
      return Json.mapper().readTree(argsJson).path("rollbackAll").asBoolean(false);
    } catch (java.io.IOException e) {
      return false;
    }
  }

  public static String rollbackArgs(String hotfixId, boolean cascade) {
    return rollbackArgs(hotfixId, cascade, List.of());
  }

  /** As above, with the resolved chain (newest first) so an interrupted run rebuilds from it. */
  public static String rollbackArgs(String hotfixId, boolean cascade, List<String> chain) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("id", hotfixId);
    node.put("cascade", cascade);
    if (!chain.isEmpty()) {
      ArrayNode ids = node.putArray("chain");
      chain.forEach(ids::add);
    }
    return Json.write(node);
  }

  private static List<String> rollbackChain(JsonNode args) {
    List<String> chain = new java.util.ArrayList<>();
    args.path("chain").forEach(n -> chain.add(n.asText()));
    return chain;
  }

  public static String exportArgs(ExportImportOperations.ExportOptions o) {
    ObjectNode node = Json.mapper().createObjectNode();
    ArrayNode uris = node.putArray("uris");
    o.uris().stream().sorted().forEach(uris::add);
    node.put("usersRoles", o.usersRoles());
    node.put("accessEvents", o.accessEvents());
    node.put("auditEvents", o.auditEvents());
    node.put("monitoring", o.monitoring());
    node.put("settings", o.settings());
    node.put("fullServer", o.fullServer());
    node.put("stopService", o.stopService());
    putStrategy(node, o.strategy());
    node.put("out", o.out().toAbsolutePath().normalize().toString());
    putText(node, "keyAlias", o.keyAlias());
    putText(node, "organization", o.organization());
    node.put("skipDependentResources", o.skipDependentResources());
    node.put("skipFavoriteResources", o.skipFavoriteResources());
    return Json.write(node);
  }

  public static String importArgs(ExportImportOperations.ImportOptions o) {
    return importArgs(o, Optional.empty());
  }

  /**
   * As above, with what the server answered while the plan was made ({@link
   * ExportImportOperations#recordedServerInputs}), so recovery can plan without the server.
   */
  public static String importArgs(
      ExportImportOperations.ImportOptions o, Optional<String> serverInputs) {
    ObjectNode node = Json.mapper().createObjectNode();
    if (serverInputs.isPresent()) {
      try {
        node.set("serverInputs", Json.mapper().readTree(serverInputs.get()));
      } catch (java.io.IOException e) {
        // not stored: recovery then plans against the live server, as for older runs
      }
    }
    node.put("archive", o.archive().toAbsolutePath().normalize().toString());
    putArtifactHash(node, "archiveSha256", o.archive());
    node.put("update", o.update());
    node.put("skipUserUpdate", o.skipUserUpdate());
    node.put("accessEvents", o.accessEvents());
    node.put("auditEvents", o.auditEvents());
    node.put("monitoring", o.monitoring());
    node.put("settings", o.settings());
    node.put("skipThemes", o.skipThemes());
    node.put("brokenDependencies", o.brokenDependencies().wire());
    if (o.sourceKeystore().isPresent()) {
      node.put("sourceKeystore", o.sourceKeystore().get().toAbsolutePath().normalize().toString());
    } else {
      node.putNull("sourceKeystore");
    }
    if (o.sourceKeystorePassword().isPresent()) {
      node.put("sourceKeystorePassword", o.sourceKeystorePassword().get().render());
    } else {
      node.putNull("sourceKeystorePassword");
    }
    putStrategy(node, o.strategy());
    putText(node, "keyAlias", o.keyAlias());
    putText(node, "organization", o.organization());
    node.put("mergeOrganization", o.mergeOrganization());
    node.put("forceVersion", o.forceVersion());
    node.put("keepThemes", o.keepThemes());
    node.put("snapshotStopsService", o.snapshotStopsService());
    node.put("noSnapshot", o.noSnapshot());
    node.put("pauseJobs", o.pauseJobs());
    return Json.write(node);
  }

  private static void putText(ObjectNode node, String field, Optional<String> value) {
    if (value.isPresent()) {
      node.put(field, value.get());
    } else {
      node.putNull(field);
    }
  }

  public static ExportImportOperations.ExportOptions exportOptions(JsonNode args) {
    Set<String> uris = new LinkedHashSet<>();
    for (JsonNode u : args.path("uris")) {
      if (u.isTextual() && !u.asText().isBlank()) {
        uris.add(u.asText());
      }
    }
    return new ExportImportOperations.ExportOptions(
        uris,
        args.path("usersRoles").asBoolean(false),
        args.path("accessEvents").asBoolean(false),
        args.path("auditEvents").asBoolean(false),
        args.path("monitoring").asBoolean(false),
        args.path("settings").asBoolean(false),
        args.path("fullServer").asBoolean(false),
        Path.of(required(args, "out")),
        strategy(args),
        // #67: arguments stored before the flag existed describe a plan that stopped the service
        args.path("stopService").asBoolean(true),
        text(args, "keyAlias"),
        text(args, "organization"),
        // arguments stored before the option existed describe an export made with neither
        args.path("skipDependentResources").asBoolean(false),
        args.path("skipFavoriteResources").asBoolean(false));
  }

  public static ExportImportOperations.ImportOptions importOptions(JsonNode args) {
    return new ExportImportOperations.ImportOptions(
        Path.of(required(args, "archive")),
        args.path("update").asBoolean(false),
        args.path("skipUserUpdate").asBoolean(false),
        args.path("accessEvents").asBoolean(false),
        args.path("auditEvents").asBoolean(false),
        args.path("monitoring").asBoolean(false),
        args.path("settings").asBoolean(false),
        args.path("skipThemes").asBoolean(false),
        text(args, "sourceKeystore").map(Path::of),
        text(args, "sourceKeystorePassword").map(SecretRef::parse),
        strategy(args),
        // arguments stored before the option existed describe a plan that used the server default
        text(args, "brokenDependencies")
            .map(BrokenDependencies::parse)
            .orElse(BrokenDependencies.FAIL),
        text(args, "keyAlias"),
        text(args, "organization"),
        args.path("mergeOrganization").asBoolean(false),
        // arguments stored before the option existed describe an import that was not forced
        args.path("forceVersion").asBoolean(false),
        // arguments stored before the option existed describe an import with the themes default
        args.path("keepThemes").asBoolean(false),
        // ADR-0040: arguments stored before the key existed describe a plan whose vendor snapshot
        // stopped and started the service, so a journaled run rebuilds the steps it recorded
        args.path("snapshotStopsService").asBoolean(true),
        // and one that took the pre-import snapshot
        args.path("noSnapshot").asBoolean(false),
        // issue #264: arguments stored before the option existed describe an import that paused
        // no jobs
        args.path("pauseJobs").asBoolean(false));
  }

  private static void putStrategy(ObjectNode node, Optional<ExportImportStrategy.Kind> kind) {
    if (kind.isPresent()) {
      node.put("strategy", StrategyFlag.render(kind.get()));
    } else {
      node.putNull("strategy");
    }
  }

  private static Optional<ExportImportStrategy.Kind> strategy(JsonNode args) {
    return text(args, "strategy").flatMap(StrategyFlag::parse);
  }

  public static UpgradeOperations.UpgradeOptions upgradeOptions(JsonNode args) {
    return new UpgradeOperations.UpgradeOptions(
        required(args, "to"),
        Path.of(required(args, "package")),
        UpgradeOperations.Mode.valueOf(required(args, "mode")),
        args.path("dbBackupConfirmed").asBoolean(false),
        args.path("reapplyHotfixes").asBoolean(false),
        // arguments stored before the option existed describe an upgrade in the same Tomcat
        text(args, "tomcatDir").map(Path::of),
        // and one that takes its own export with the server's own key (ADR-0028)
        text(args, "export").map(Path::of),
        text(args, "keyAlias"),
        text(args, "keyPasswordRef").map(SecretRef::parse),
        // and one that leaves the events where the vendor script leaves them (issue #106)
        args.path("includeEvents").asBoolean(false),
        // and one that leaves the stored passwords as they are (issue #108)
        args.path("migratePasswords").asBoolean(false),
        // and one whose webapp backup fails on a locked file (ADR-0044)
        args.path("skipLockedFiles").asBoolean(false));
  }

  public static String upgradeArgs(UpgradeOperations.UpgradeOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("to", options.toVersion());
    node.put("package", options.packageDir().toString());
    node.put("mode", options.mode().name());
    node.put("dbBackupConfirmed", options.dbBackupConfirmed());
    node.put("reapplyHotfixes", options.reapplyHotfixes());
    node.put("includeEvents", options.includeEvents());
    node.put("migratePasswords", options.migratePasswords());
    node.put("skipLockedFiles", options.skipLockedFiles());
    if (options.tomcatDir().isPresent()) {
      node.put("tomcatDir", options.tomcatDir().get().toAbsolutePath().normalize().toString());
    } else {
      node.putNull("tomcatDir");
    }
    if (options.existingExport().isPresent()) {
      node.put("export", options.existingExport().get().toString());
    } else {
      node.putNull("export");
    }
    if (options.keyAlias().isPresent()) {
      node.put("keyAlias", options.keyAlias().get());
    } else {
      node.putNull("keyAlias");
    }
    if (options.keyPassword().isPresent()) {
      node.put("keyPasswordRef", options.keyPassword().get().render());
    } else {
      node.putNull("keyPasswordRef");
    }
    return Json.write(node);
  }

  /** Spec §10.5: the stored arguments of a load run ({@code repositoryLoadArgs}). */
  public static String repositoryLoadArgs(RepositoryOperations.LoadOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("schema", options.schema());
    node.put("export", options.export().toString());
    node.put("includeEvents", options.includeEvents());
    if (options.keyAlias().isPresent()) {
      node.put("keyAlias", options.keyAlias().get());
    } else {
      node.putNull("keyAlias");
    }
    // absent in arguments stored before #317, which read back as empty
    options.sourceDatabase().ifPresent(d -> node.put("sourceDatabase", d));
    return Json.write(node);
  }

  /** Spec §10.6: the stored arguments of a password migration run. */
  public static String passwordsMigrateArgs(PasswordOperations.MigrateOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("dbBackupConfirmed", options.dbBackupConfirmed());
    node.put("cleanup", options.cleanup());
    return Json.write(node);
  }

  /** Spec §10.7: the stored arguments of a {@code jobs pause} run; {@code from} null for --all. */
  public static String jobsPauseArgs(JobsOperations.PauseOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    putText(node, "from", options.from().map(p -> p.toAbsolutePath().normalize().toString()));
    return Json.write(node);
  }

  /** Spec §10.7: the stored arguments of a {@code jobs resume} run. */
  public static String jobsResumeArgs(JobsOperations.ResumeOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("from", options.from().toAbsolutePath().normalize().toString());
    return Json.write(node);
  }

  static RepositoryOperations.LoadOptions repositoryLoadOptions(JsonNode args) {
    return new RepositoryOperations.LoadOptions(
        required(args, "schema"),
        Path.of(required(args, "export")),
        args.path("includeEvents").asBoolean(false),
        text(args, "keyAlias"),
        text(args, "sourceDatabase"));
  }

  public static String upgradeRollbackArgs(String runId, UpgradeOperations.RollbackPoint point) {
    return upgradeRollbackArgs(runId, new UpgradeOperations.RollbackOptions(point, false));
  }

  public static String upgradeRollbackArgs(
      String runId, UpgradeOperations.RollbackOptions options) {
    ObjectNode node = Json.mapper().createObjectNode();
    node.put("runId", runId);
    node.put("point", options.toPoint().name());
    node.put("restoreDatabase", options.restoreDatabase());
    return Json.write(node);
  }

  private static Optional<String> text(JsonNode args, String field) {
    JsonNode v = args.get(field);
    if (v == null || !v.isTextual() || v.asText().isBlank()) {
      return Optional.empty();
    }
    return Optional.of(v.asText());
  }

  private static String required(JsonNode args, String field) {
    return text(args, field)
        .orElseThrow(
            () -> new IllegalArgumentException("stored plan arguments lack '" + field + "'"));
  }
}
