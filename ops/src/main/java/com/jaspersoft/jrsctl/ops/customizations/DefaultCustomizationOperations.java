package com.jaspersoft.jrsctl.ops.customizations;

import com.jaspersoft.jrsctl.core.platform.Platforms;
import com.jaspersoft.jrsctl.core.platform.Trees;
import com.jaspersoft.jrsctl.core.snapshot.Snapshot;
import com.jaspersoft.jrsctl.core.snapshot.SnapshotManifest;
import com.jaspersoft.jrsctl.core.snapshot.SnapshotStore;
import com.jaspersoft.jrsctl.core.state.AuditActor;
import com.jaspersoft.jrsctl.core.state.Customization;
import com.jaspersoft.jrsctl.core.state.SnapshotRecord;
import com.jaspersoft.jrsctl.core.state.StateStore;
import com.jaspersoft.jrsctl.ops.Services;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixException;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixPaths;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Default {@link CustomizationOperations} over the state store and the snapshot store. Invariants:
 * the snapshot of a customization lives under {@code snapshots/cust-<hash>/file} where {@code hash}
 * derives from the normalised path, so the same file always maps to the same snapshot; the {@code
 * customizations} row carries {@code original_sha256} and the snapshot ref; a matching {@code
 * snapshots} row with {@code referenced_by = 'customization'} keeps retention pruning away from it;
 * paths outside {@code installDir}/{@code tomcatDir} are refused before anything is written.
 */
public final class DefaultCustomizationOperations implements CustomizationOperations {

  public static final String RUN_PREFIX = "cust-";
  public static final String STEP = "file";
  public static final String REFERENCED_BY = "customization";
  static final String AUDIT_REGISTERED = "customizations.registered";
  static final String AUDIT_UNREGISTERED = "customizations.unregistered";
  private static final int HASH_CHARS = 16;

  private final Services services;
  private final SnapshotStore snapshots;

  public DefaultCustomizationOperations(Services services) {
    this(
        services,
        new SnapshotStore(services.home(), services.platform().files(), services.clock()));
  }

  public DefaultCustomizationOperations(Services services, SnapshotStore snapshots) {
    this.services = Objects.requireNonNull(services, "services");
    this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
  }

  @Override
  public Customization register(Path path, Optional<Path> pristineCopy) {
    Path file = accepted(path);
    StateStore store = services.stateStore().get();
    Optional<Customization> existing = find(store, file);
    if (existing.isPresent()) {
      throw new CustomizationException(
          file + " is already registered (original " + existing.get().originalSha256() + ")",
          "run jrsctl customizations unregister " + file + " first to re-register it");
    }
    if (pristineCopy.isPresent() && !Files.isRegularFile(pristineCopy.get())) {
      throw new CustomizationException(
          "pristine copy " + pristineCopy.get() + " is not a regular file",
          "point --original at the vendor's unmodified version of the file");
    }
    try {
      String sha =
          pristineCopy.isPresent()
              ? services.platform().files().sha256(pristineCopy.get())
              : services.platform().files().sha256(file);
      return record(file, sha, pristineCopy.map(p -> " (from " + p + ")").orElse(""));
    } catch (IOException e) {
      throw new CustomizationException(
          "cannot read " + pristineCopy.orElse(file) + ": " + e.getMessage(),
          "check that the file is readable",
          e);
    }
  }

  @Override
  public Scan scan(Path vendor) {
    Objects.requireNonNull(vendor, "vendor");
    HotfixPaths paths;
    try {
      paths = HotfixPaths.from(services.config(), services.platform());
    } catch (HotfixException e) {
      throw new CustomizationException(e.getMessage(), e.remediation(), e);
    }
    String webappName =
        services
            .config()
            .server()
            .webappName()
            .map(com.jaspersoft.jrsctl.core.config.Config.WebappName::yamlValue)
            .orElse("jasperserver-pro");
    Path installed = paths.tomcatDir().resolve("webapps").resolve(webappName);
    if (!Files.isDirectory(installed)) {
      throw new CustomizationException(
          "the installed webapp " + installed + " is not a directory",
          "check server.tomcatDir and server.webappName");
    }
    return compare(installed, webappName, vendor);
  }

  /** The webapp names the vendor ships, commercial edition first (issue #266). */
  private static final List<String> WEBAPP_NAMES = List.of("jasperserver-pro", "jasperserver");

  @Override
  public Scan scan(Path installed, Path vendor) {
    Objects.requireNonNull(installed, "installed");
    Objects.requireNonNull(vendor, "vendor");
    Path webapp = explicitWebapp(installed);
    return compare(webapp, webapp.getFileName().toString(), vendor);
  }

  /**
   * The webapp directory an explicit {@code --installed} tree names: the directory itself when it
   * holds {@code WEB-INF/}, else {@code webapps/<name>} under it for the names the vendor ships.
   */
  private static Path explicitWebapp(Path installed) {
    if (Files.isDirectory(installed.resolve("WEB-INF"))) {
      return installed;
    }
    for (String name : WEBAPP_NAMES) {
      Path candidate = installed.resolve("webapps").resolve(name);
      if (Files.isDirectory(candidate.resolve("WEB-INF"))) {
        return candidate;
      }
    }
    throw new CustomizationException(
        installed
            + " is neither a webapp directory (no WEB-INF) nor a Tomcat tree holding webapps/"
            + String.join(" or webapps/", WEBAPP_NAMES),
        "point --installed at the webapp directory, or at the Tomcat tree extracted from the"
            + " image");
  }

  private Scan compare(Path installed, String webappName, Path vendor) {
    Path vendorWebapp = WebappScanner.vendorWebapp(vendor, webappName);
    java.util.Set<Path> registered = new java.util.HashSet<>();
    for (Customization c : list()) {
      registered.add(normalise(c.path()));
    }
    try {
      return new Scan(
          installed,
          vendorWebapp,
          WebappScanner.compare(installed, vendorWebapp, services.platform().files(), registered));
    } catch (IOException e) {
      throw new CustomizationException(
          "cannot compare " + installed + " with " + vendorWebapp + ": " + e.getMessage(),
          "check that both are readable",
          e);
    }
  }

  @Override
  public TargetScan classifyAgainstTarget(Scan scan, Path targetVendor, Optional<Path> out) {
    Objects.requireNonNull(scan, "scan");
    Objects.requireNonNull(targetVendor, "targetVendor");
    Objects.requireNonNull(out, "out");
    String webappName = scan.installedWebapp().getFileName().toString();
    Path target;
    try {
      target = WebappScanner.vendorWebapp(targetVendor, webappName);
    } catch (CustomizationException e) {
      throw new CustomizationException(
          "--target-vendor: " + e.getMessage(),
          "point --target-vendor at the unpacked distribution of the version you upgrade to, at"
              + " its "
              + webappName
              + " directory, or at "
              + webappName
              + ".war");
    }
    if (normalise(target).equals(normalise(scan.vendorWebapp()))) {
      throw new CustomizationException(
          "--vendor and --target-vendor name the same webapp " + target,
          "--vendor is the version the server runs, --target-vendor the version you upgrade to");
    }
    try {
      List<TargetEntry> entries =
          TargetClassifier.classifyAll(
              scan.entries(), scan.vendorWebapp(), target, services.platform().files());
      if (out.isPresent()) {
        entries = TargetClassifier.writeMerges(entries, scan.vendorWebapp(), target, out.get());
      }
      return new TargetScan(scan, target, entries, out.map(p -> p.toAbsolutePath().normalize()));
    } catch (IOException e) {
      throw new CustomizationException(
          "cannot compare " + scan.vendorWebapp() + " with " + target + ": " + e.getMessage(),
          "check that both vendor copies and --out are readable and writable",
          e);
    }
  }

  @Override
  public Readiness readiness(ReadinessOptions options) {
    Objects.requireNonNull(options, "options");
    if (options.vendor().isEmpty() && options.jars().isEmpty()) {
      throw new CustomizationException(
          "nothing to check",
          "pass --vendor to check the site's changed and added files, or --jar");
    }
    ReadinessChecker checker = new ReadinessChecker();
    Optional<Path> installedWebapp = Optional.empty();
    if (options.vendor().isPresent()) {
      Scan scan =
          options.installed().isPresent()
              ? scan(options.installed().get(), options.vendor().get())
              : scan(options.vendor().get());
      installedWebapp = Optional.of(scan.installedWebapp());
      for (ScanEntry e : scan.entries()) {
        if ((e.change() == Change.CHANGED || e.change() == Change.ADDED)
            && e.installed().isPresent()
            && readinessCandidate(e.relativePath())) {
          checker.check(new ReadinessChecker.SiteFile(e.relativePath(), e.installed().get()));
        }
      }
    }
    for (Path jar : options.jars()) {
      Path p = jar.toAbsolutePath().normalize();
      if (!Files.exists(p)) {
        throw new CustomizationException(
            "--jar " + p + " does not exist", "name a jar, a class file or a directory of classes");
      }
      checker.check(new ReadinessChecker.SiteFile(p.toString(), p));
    }
    Optional<Path> target = Optional.empty();
    Optional<java.util.Set<String>> index = Optional.empty();
    if (options.targetVendor().isPresent()) {
      String webappName =
          installedWebapp.map(w -> w.getFileName().toString()).orElse("jasperserver-pro");
      Path t;
      try {
        t = WebappScanner.vendorWebapp(options.targetVendor().get(), webappName);
      } catch (CustomizationException e) {
        throw new CustomizationException(
            "--target-vendor: " + e.getMessage(),
            "point --target-vendor at the unpacked distribution of the version you upgrade to, at"
                + " its webapp directory, or at its .war");
      }
      try {
        index = Optional.of(ReadinessChecker.targetIndex(t));
      } catch (IOException e) {
        throw new CustomizationException(
            "cannot read " + t + ": " + e.getMessage(),
            "check that the target copy is readable",
            e);
      }
      target = Optional.of(t);
    }
    return new Readiness(
        options.targetVersion(),
        installedWebapp,
        target,
        checker.filesChecked(),
        checker.classesChecked(),
        checker.findings(index));
  }

  /** The site files readiness reads: classes, jars, and XML, JSP, tag and TLD files. */
  private static boolean readinessCandidate(String rel) {
    return (rel.startsWith("WEB-INF/classes/") && rel.endsWith(".class"))
        || (rel.startsWith("WEB-INF/lib/") && rel.endsWith(".jar"))
        || ReadinessRules.text(rel);
  }

  @Override
  public List<TomcatEntry> scanTomcat() {
    HotfixPaths paths;
    try {
      paths = HotfixPaths.from(services.config(), services.platform());
    } catch (HotfixException e) {
      throw new CustomizationException(e.getMessage(), e.remediation(), e);
    }
    return listTomcat(paths.tomcatDir(), "check that server.tomcatDir is readable");
  }

  @Override
  public List<TomcatEntry> scanTomcat(Path tree) {
    Objects.requireNonNull(tree, "tree");
    Path tomcatDir;
    if (Files.isDirectory(tree.resolve("webapps"))) {
      tomcatDir = tree;
    } else if (Files.isDirectory(tree.resolve("WEB-INF"))
        && tree.toAbsolutePath().normalize().getParent() != null
        && tree.toAbsolutePath().normalize().getParent().getParent() != null) {
      // webapps/<name> under the Tomcat directory
      tomcatDir = tree.toAbsolutePath().normalize().getParent().getParent();
    } else {
      throw new CustomizationException(
          tree + " is neither a Tomcat tree (no webapps/) nor a webapp directory under one",
          "point --installed at the Tomcat tree extracted from the image to list its files");
    }
    return listTomcat(tomcatDir, "check that " + tomcatDir + " is readable");
  }

  private List<TomcatEntry> listTomcat(Path tomcatDir, String remediation) {
    java.util.Set<Path> registered = new java.util.HashSet<>();
    for (Customization c : list()) {
      registered.add(normalise(c.path()));
    }
    try {
      return TomcatScanner.scan(tomcatDir.toAbsolutePath().normalize(), registered);
    } catch (IOException e) {
      throw new CustomizationException(
          "cannot list " + tomcatDir + ": " + e.getMessage(), remediation, e);
    }
  }

  @Override
  public Optional<String> registrationAdvice(Path path) {
    Objects.requireNonNull(path, "path");
    HotfixPaths paths;
    try {
      paths = HotfixPaths.from(services.config(), services.platform());
    } catch (HotfixException e) {
      return Optional.empty();
    }
    String webappName =
        services
            .config()
            .server()
            .webappName()
            .map(com.jaspersoft.jrsctl.core.config.Config.WebappName::yamlValue)
            .orElse("jasperserver-pro");
    Path webapp = normalise(paths.tomcatDir().resolve("webapps").resolve(webappName));
    Path scripts = webapp.resolve("scripts");
    Path given = normalise(path);
    if (given.startsWith(scripts)) {
      return Optional.of(SCRIPTS_ADVICE);
    }
    // issue #267: an installer-written file may be registered, with a word on what to expect
    if (given.startsWith(webapp)
        && WebappScanner.INSTALLER_WRITTEN.contains(
            webapp.relativize(given).toString().replace('\\', '/'))) {
      return Optional.of(INSTALLER_ADVICE);
    }
    return Optional.empty();
  }

  @Override
  public List<Customization> registerScan(Scan scan) {
    Objects.requireNonNull(scan, "scan");
    List<Customization> out = new java.util.ArrayList<>();
    for (ScanEntry e : scan.entries()) {
      if (e.registered() || e.installed().isEmpty()) {
        continue;
      }
      Path file = accepted(e.installed().get());
      if (find(services.stateStore().get(), file).isPresent()) {
        continue;
      }
      try {
        switch (e.change()) {
          case CHANGED ->
              out.add(
                  record(
                      file,
                      e.vendorSha256().orElseThrow(),
                      " (vendor copy in " + scan.vendorWebapp() + ")"));
          case ADDED ->
              out.add(
                  record(file, services.platform().files().sha256(file), " (added by the site)"));
          case INSTALLER, REMOVED -> {
            // not a customization to carry across upgrades
          }
        }
      } catch (IOException ex) {
        throw new CustomizationException(
            "cannot read " + file + ": " + ex.getMessage(), "check that the file is readable", ex);
      }
    }
    return out;
  }

  /** Snapshots {@code file} and records {@code originalSha256} for it; {@code note} is audited. */
  private Customization record(Path file, String originalSha256, String note) {
    StateStore store = services.stateStore().get();
    String sha = originalSha256;
    String runId = runIdFor(file);
    try {
      Snapshot snapshot = snapshots.create(runId, STEP, List.of(file), file.getParent());
      String ref = runId + "/" + STEP;
      Customization customization =
          new Customization(file, sha, Optional.of(ref), services.clock().instant());
      store.registerCustomization(customization);
      store.recordSnapshot(
          new SnapshotRecord(
              ref,
              runId,
              STEP,
              snapshot.dir(),
              services.platform().files().sha256(snapshot.manifestFile()),
              Optional.of(REFERENCED_BY)));
      store.audit(actor(), AUDIT_REGISTERED, file + " original sha256 " + sha + note);
      return customization;
    } catch (IOException e) {
      throw new CustomizationException(
          "cannot snapshot " + file + ": " + e.getMessage(),
          "check that the file is readable and " + services.home().snapshots() + " is writable",
          e);
    }
  }

  @Override
  public boolean unregister(Path path) {
    Path file = normalise(path);
    StateStore store = services.stateStore().get();
    Optional<Customization> existing = find(store, file);
    if (existing.isEmpty()) {
      return false;
    }
    store.unregisterCustomization(existing.get().path());
    String runId = snapshotRunId(existing.get());
    try {
      Trees.deleteRecursively(services.home().snapshots().resolve(runId));
    } catch (IOException e) {
      throw new CustomizationException(
          "row removed but the snapshot under "
              + services.home().snapshots().resolve(runId)
              + " could not be deleted: "
              + e.getMessage(),
          "delete that directory by hand",
          e);
    }
    store.deleteSnapshotsOf(runId);
    store.audit(actor(), AUDIT_UNREGISTERED, file.toString());
    return true;
  }

  @Override
  public List<Customization> list() {
    return services.stateStore().get().customizations();
  }

  @Override
  public Diff diff(Path path) {
    Path file = normalise(path);
    StateStore store = services.stateStore().get();
    Customization c =
        find(store, file)
            .orElseThrow(
                () ->
                    new CustomizationException(
                        file + " is not registered",
                        "run jrsctl customizations register " + file + " first"));
    try {
      Snapshot snapshot =
          snapshots
              .find(snapshotRunId(c), STEP)
              .orElseThrow(
                  () ->
                      new CustomizationException(
                          "snapshot of "
                              + file
                              + " is missing under "
                              + services.home().snapshots(),
                          "unregister and register the file again"));
      snapshots.verify(snapshot);
      SnapshotManifest.Entry entry = snapshot.manifest().entries().get(0);
      Path registered = snapshot.payloadFile(entry);
      if (!Files.isRegularFile(file)) {
        return new Diff(
            file,
            c.originalSha256(),
            entry.sha256(),
            "absent",
            false,
            List.of("--- " + registered, "+++ " + file + " (absent)"));
      }
      String current = services.platform().files().sha256(file);
      if (current.equals(entry.sha256())) {
        return new Diff(file, c.originalSha256(), entry.sha256(), current, true, List.of());
      }
      return new Diff(
          file,
          c.originalSha256(),
          entry.sha256(),
          current,
          false,
          diffLines(registered, file, "registered:" + file, "current:" + file));
    } catch (IOException e) {
      throw new CustomizationException(
          "cannot compare " + file + ": " + e.getMessage(), "check that the file is readable", e);
    }
  }

  /** Unified diff of two files, or a one-line notice when either is binary. */
  public static List<String> diffLines(Path a, Path b, String aName, String bName)
      throws IOException {
    if (binary(a) || binary(b)) {
      return List.of("Binary files " + aName + " and " + bName + " differ");
    }
    return UnifiedDiff.of(
        Files.readAllLines(a, StandardCharsets.UTF_8),
        Files.readAllLines(b, StandardCharsets.UTF_8),
        aName,
        bName);
  }

  static boolean binary(Path file) throws IOException {
    byte[] buffer = new byte[8192];
    try (InputStream in = Files.newInputStream(file)) {
      int read = in.read(buffer);
      for (int i = 0; i < read; i++) {
        if (buffer[i] == 0) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Where the registered content of {@code c} is kept: the run id of its stored snapshot reference,
   * or, for a row without one, the id derived from its path. A row moved to another Tomcat by an
   * upgrade with {@code --tomcat-dir} keeps the snapshot it was registered with (GA review #87).
   */
  public static String snapshotRunId(Customization c) {
    return c.snapshotRef()
        .map(r -> r.contains("/") ? r.substring(0, r.indexOf('/')) : r)
        .orElseGet(() -> runIdFor(c.path()));
  }

  /** {@code cust-<16 hex chars>} derived from the normalised path (case-folded on Windows). */
  public static String runIdFor(Path file) {
    String key = normalise(file).toString();
    if (Platforms.hostIsWindows()) {
      key = key.toLowerCase(Locale.ROOT);
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      String hex = HexFormat.of().formatHex(md.digest(key.getBytes(StandardCharsets.UTF_8)));
      return RUN_PREFIX + hex.substring(0, HASH_CHARS);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  private Path accepted(Path path) {
    Path file = normalise(path);
    if (!Files.isRegularFile(file)) {
      throw new CustomizationException(
          file + " is not a regular file", "register an existing file of the installation");
    }
    HotfixPaths paths;
    try {
      paths = HotfixPaths.from(services.config(), services.platform());
    } catch (HotfixException e) {
      throw new CustomizationException(e.getMessage(), e.remediation(), e);
    }
    if (!file.startsWith(paths.installDir()) && !file.startsWith(paths.tomcatDir())) {
      throw new CustomizationException(
          file
              + " is outside the installation ("
              + paths.installDir()
              + ", "
              + paths.tomcatDir()
              + ")",
          "only files under server.installDir or server.tomcatDir can be registered");
    }
    return file;
  }

  private static Optional<Customization> find(StateStore store, Path file) {
    for (Customization c : store.customizations()) {
      if (normalise(c.path()).equals(file)) {
        return Optional.of(c);
      }
    }
    return Optional.empty();
  }

  private static Path normalise(Path path) {
    return Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
  }

  private String actor() {
    return AuditActor.current();
  }
}
