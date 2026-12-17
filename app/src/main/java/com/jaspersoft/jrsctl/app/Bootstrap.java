package com.jaspersoft.jrsctl.app;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.compat.CompatMatrix;
import com.jaspersoft.jrsctl.core.config.Config;
import com.jaspersoft.jrsctl.core.config.ConfigException;
import com.jaspersoft.jrsctl.core.config.ConfigLoader;
import com.jaspersoft.jrsctl.core.config.JrsctlHomeResolver;
import com.jaspersoft.jrsctl.core.platform.HomeRedirect;
import com.jaspersoft.jrsctl.core.platform.NativeTempDir;
import com.jaspersoft.jrsctl.core.platform.OperatorPrompt;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.platform.Platforms;
import com.jaspersoft.jrsctl.core.redact.Redactor;
import com.jaspersoft.jrsctl.core.secrets.EncryptedSecretStore;
import com.jaspersoft.jrsctl.core.secrets.PassphraseSource;
import com.jaspersoft.jrsctl.core.secrets.Secret;
import com.jaspersoft.jrsctl.core.secrets.SecretException;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import com.jaspersoft.jrsctl.core.secrets.SecretResolver;
import com.jaspersoft.jrsctl.core.state.StateStore;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapterFactory;
import com.jaspersoft.jrsctl.ops.BuildomaticDefaults;
import com.jaspersoft.jrsctl.ops.Lazy;
import com.jaspersoft.jrsctl.ops.Services;
import java.io.Console;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds the {@link Services} bundle from the global options (spec §5.1, §5.2, §5.5). Invariants:
 * the home is {@code --home}, else {@code JRSCTL_HOME}, else the platform default; configuration
 * precedence is flag &gt; env &gt; file &gt; default; every {@code env:} and {@code file:} secret
 * reference in the configuration is resolved once here and registered with the global redactor
 * before any command output is written ({@code enc:} references too when a non-interactive
 * passphrase is available, so no command prompts merely to redact); the state store and adapter are
 * opened lazily and both are closed with this object (the adapter logs its session out); a {@link
 * com.jaspersoft.jrsctl.core.config.ConfigException} propagates so the command exits 2 without
 * touching anything.
 */
final class Bootstrap implements AutoCloseable {

  static final String PASSPHRASE_ENV = "JRSCTL_PASSPHRASE";
  private static final Logger LOG = LoggerFactory.getLogger(Bootstrap.class);

  private final Services services;
  private final Lazy<StateStore> store;
  private final Lazy<JrsAdapter> adapter;
  private final EncryptedSecretStore secretStore;
  private final Map<String, java.nio.file.Path> fromBuildomatic;

  private Bootstrap(
      Services services,
      Lazy<StateStore> store,
      Lazy<JrsAdapter> adapter,
      EncryptedSecretStore secretStore,
      Map<String, java.nio.file.Path> fromBuildomatic) {
    this.services = services;
    this.store = store;
    this.adapter = adapter;
    this.secretStore = secretStore;
    this.fromBuildomatic = Map.copyOf(fromBuildomatic);
  }

  static Bootstrap open(GlobalOptions options, Map<String, String> env, Clock clock) {
    Objects.requireNonNull(options, "options");
    Objects.requireNonNull(env, "env");
    boolean interactive = !options.nonInteractive() && Terminal.present();
    OperatorPrompt prompt = interactive ? new ConsolePrompt() : OperatorPrompt.nonInteractive();
    Platform detected = Platforms.detect(prompt);
    JrsctlHome home =
        options
            .home()
            .map(h -> new JrsctlHome(HomeRedirect.follow(h)))
            .orElseGet(() -> JrsctlHomeResolver.resolve(env, detected));
    // review 4.1: the home holds secrets.enc, a 1.x console.token, state.db and the snapshots, so a
    // home jrsctl creates is private to its owner from the start. An existing home is left as the
    // operator set it up; it is only read, never re-permissioned.
    createHome(detected, home);
    // review 3.4: the SQLite driver runs its native library from java.io.tmpdir, which a
    // CIS-hardened Linux host mounts noexec; the home is the tool's own writable directory
    NativeTempDir.use(home.nativeTemp());
    Config loaded = new ConfigLoader().load(home, env, options.set());
    // The manual and systemd controllers judge Tomcat by the configured install directory and its
    // server.xml ports; without this they watched every Tomcat on the host (ADR-0014).
    Platform platform = loaded.server().installDir().map(detected::withInstallDir).orElse(detected);
    // #73: database settings config.yaml leaves out come from buildomatic's
    // default_master.properties
    BuildomaticDefaults.Result defaults = BuildomaticDefaults.apply(loaded, platform);
    Config config = defaults.config();

    List<PassphraseSource> sources = new ArrayList<>();
    options
        .passphraseFile()
        .ifPresent(f -> sources.add(new PassphraseSource.FromFile(f, platform.files())));
    sources.add(new PassphraseSource.FromEnv(env));
    if (interactive) {
      sources.add(new PassphraseSource.FromConsole());
    }
    boolean passphraseWithoutPrompt =
        options.passphraseFile().isPresent() || env.containsKey(PASSPHRASE_ENV);
    EncryptedSecretStore secretStore =
        new EncryptedSecretStore(
            home.secretsFile(),
            new PassphraseSource.Chain(sources),
            f -> OwnerOnlyFiles.restrictToOwner(platform, f));
    SecretResolver secrets = new SecretResolver(env, platform.files(), secretStore);
    Redactor redactor = Redactor.global();
    registerSecrets(config, secrets, redactor, passphraseWithoutPrompt);

    Lazy<StateStore> store = Lazy.of(() -> StateStore.open(home, clock));
    Lazy<JrsAdapter> adapter =
        Lazy.of(() -> JrsAdapterFactory.load().connect(config, secrets, redactor, platform));
    Services services =
        new Services(
            home,
            config,
            platform,
            secrets,
            redactor,
            CompatMatrix.load(),
            store,
            adapter,
            clock,
            interactive);
    return new Bootstrap(services, store, adapter, secretStore, defaults.filled());
  }

  /**
   * Creates a missing home directory owner-only on both operating systems (review 4.1, issue #50);
   * an existing one is left alone. A home that exists but is not a folder (a file, or a link to
   * nothing or to a file) is refused here, before anything opens a file under it, with exit 2 and a
   * remedy (#351); it is inspected without following a link, so a dangling link is not taken for a
   * folder to create. A link to a folder is a folder.
   *
   * @throws ConfigException when the home exists and is not a folder
   */
  static void createHome(Platform platform, JrsctlHome home) {
    java.nio.file.Path root = home.root();
    if (java.nio.file.Files.isDirectory(root)) {
      // The log file's folder is created by logback before this runs, so a home that did not exist
      // when the process started exists now with inherited permissions: harden it (GA review
      // blocker 2).
      if (LogFile.wasMissingAtStart(root)) {
        LogFile.clearMissingAtStart();
        hardenHome(platform, root);
      }
      refuseWritableByOthers(platform, root);
      if (java.nio.file.Files.isDirectory(home.trustedKeys())) {
        refuseWritableByOthers(platform, home.trustedKeys());
      }
      return;
    }
    if (java.nio.file.Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      throw new ConfigException(
          java.nio.file.Files.exists(root)
              ? "the jrsctl home " + root.toAbsolutePath() + " is not a folder"
              : "the jrsctl home " + root.toAbsolutePath() + " is a link to nothing",
          "choose a folder with --home <dir> or JRSCTL_HOME, or move it aside; nothing was changed");
    }
    try {
      if (platform.os() == Platform.OsFamily.LINUX
          && java.nio.file.FileSystems.getDefault()
              .supportedFileAttributeViews()
              .contains("posix")) {
        java.nio.file.Files.createDirectories(
            root,
            java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
      } else {
        java.nio.file.Files.createDirectories(root);
        hardenHome(platform, root);
      }
    } catch (java.io.IOException e) {
      LOG.debug("cannot create {}: {}", root, e.getMessage());
    }
  }

  /**
   * GHSA-prvv group 52: whoever may write to the home or its {@code keys/trusted} folder can add a
   * signing key jrsctl trusts, or a {@code home.redirect}, so such a folder is refused before
   * anything is read from it, with exit 2 and the way to restrict it.
   *
   * @throws ConfigException when another account may write there
   */
  static void refuseWritableByOthers(Platform platform, java.nio.file.Path dir) {
    boolean open;
    try {
      open = platform.files().isWritableByOthers(dir);
    } catch (java.io.IOException | UnsupportedOperationException e) {
      LOG.debug("cannot read the access rules of {}: {}", dir, e.getMessage());
      return;
    }
    if (open) {
      throw new ConfigException(
          dir.toAbsolutePath()
              + " can be written by accounts other than its owner; they could add a key jrsctl"
              + " trusts or redirect its state",
          remediation(platform, dir));
    }
  }

  /**
   * #531: the way out of {@link #refuseWritableByOthers}. {@code jrsctl home harden} applies the
   * same owner-only rules jrsctl gives a new home. The manual alternative grants the folder's
   * owner, the account the check accepts (with SYSTEM and Administrators), removes the broad groups
   * an explicit entry may name ({@code /inheritance:r} drops only inherited ones, {@code /grant:r}
   * replaces only the named accounts), and quotes every argument so cmd and PowerShell run it
   * alike.
   */
  static String remediation(Platform platform, java.nio.file.Path dir) {
    String path = dir.toAbsolutePath().toString();
    if (platform.os() != Platform.OsFamily.WINDOWS) {
      return "run jrsctl home harden (with the same --home, if you gave one), or chmod 700 \""
          + path
          + "\" as its owner, or choose another home with --home; nothing was changed";
    }
    String owner;
    try {
      owner = platform.files().capturePermissions(dir).owner();
    } catch (java.io.IOException | RuntimeException e) {
      owner = "";
    }
    String grant = owner.isBlank() ? "<owner>" : owner;
    return "from an elevated prompt run jrsctl home harden (with the same --home, if you gave one),"
        + " or icacls \""
        + path
        + "\" /inheritance:r /grant:r \""
        + grant
        + ":(OI)(CI)F\" \"*S-1-5-18:(OI)(CI)F\" \"*S-1-5-32-544:(OI)(CI)F\" /remove:g \"*S-1-5-32-545\""
        + " \"*S-1-5-11\" \"*S-1-1-0\" (keeps the owner, SYSTEM and Administrators; removes Users,"
        + " Authenticated Users and Everyone, and any other account icacls still lists must go"
        + " too), or choose another home with --home; nothing was changed";
  }

  /**
   * Makes an existing home private to its owner: mode 0700 on Linux, a protected ACL on Windows.
   */
  private static void hardenHome(Platform platform, java.nio.file.Path root) {
    try {
      if (platform.os() == Platform.OsFamily.LINUX) {
        java.nio.file.Files.setPosixFilePermissions(
            root, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
      } else if (platform.os() == Platform.OsFamily.WINDOWS) {
        OwnerOnlyFiles.restrictDirectoryToOwner(platform, root);
      }
    } catch (java.io.IOException | UnsupportedOperationException e) {
      LOG.warn(
          "created {} but could not make it private to its owner: {}; restrict it before storing"
              + " secrets there",
          root,
          e.getMessage());
    }
  }

  Services services() {
    return services;
  }

  /**
   * The {@code secrets.enc} store behind every {@code enc:} reference, with the passphrase chain.
   */
  EncryptedSecretStore secretStore() {
    return secretStore;
  }

  /**
   * The configuration keys read from buildomatic's default_master.properties, with the file (#73).
   */
  Map<String, java.nio.file.Path> fromBuildomatic() {
    return fromBuildomatic;
  }

  @Override
  public void close() {
    // #114: end the server session a form login opened; an adapter never built is not built now
    adapter.peek().ifPresent(JrsAdapter::close);
    store.peek().ifPresent(StateStore::close);
  }

  /** Registers every resolvable configured secret so no output stream can leak it. */
  static void registerSecrets(
      Config config, SecretResolver secrets, Redactor redactor, boolean encWithoutPrompt) {
    for (SecretRef ref : config.secretRefs()) {
      if (ref instanceof SecretRef.Enc && !encWithoutPrompt) {
        continue;
      }
      try (Secret secret = secrets.resolve(ref)) {
        redactor.register(secret);
      } catch (SecretException e) {
        LOG.debug("secret {} not resolvable at startup: {}", ref.render(), e.getMessage());
      }
    }
  }

  /** Console-backed operator prompt: prints the instruction and waits for Enter. */
  static final class ConsolePrompt implements OperatorPrompt {
    @Override
    public void instruct(String message) {
      Console console =
          Terminal.console()
              .orElseThrow(
                  () -> new IllegalStateException("no console for operator prompt: " + message));
      console.printf("%s%n", Redactor.global().redact(message));
      console.printf("Press Enter when done... ");
      console.readLine();
    }

    @Override
    public boolean interactive() {
      return true;
    }
  }
}
