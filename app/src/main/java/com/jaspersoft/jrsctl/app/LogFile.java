package com.jaspersoft.jrsctl.app;

import com.jaspersoft.jrsctl.core.platform.DefaultHome;
import com.jaspersoft.jrsctl.core.platform.HomeRedirect;
import com.jaspersoft.jrsctl.core.platform.UserPaths;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;

/**
 * Decides where the JSON log goes before any logger exists (spec §5.1: everything lives under
 * {@code $JRSCTL_HOME}). Invariants: the home is derived from the last {@code --home}, then {@code
 * JRSCTL_HOME}, then the platform default, using only the argument list and the environment so no
 * class that owns a logger is loaded first; an explicit {@code -Djrsctl.log.file} is never
 * overridden; a home that exists and is not a folder sets nothing, leaving logback's own default.
 * The platform default comes from {@link DefaultHome}, the same class the running {@link
 * com.jaspersoft.jrsctl.core.platform.Platform} uses, so the log and the state store cannot end up
 * in different homes.
 */
public final class LogFile {

  public static final String PROPERTY = "jrsctl.log.file";

  /**
   * Threshold of logback's console appender: {@code OFF} with {@code --json}, else {@code WARN}.
   */
  static final String CONSOLE_LEVEL_PROPERTY = "jrsctl.log.console";

  /**
   * The home this process found missing when it fixed the log location. Logback creates {@code
   * <home>/logs} on its first line, before {@link Bootstrap} runs, so by then the home exists with
   * inherited permissions; {@link Bootstrap#createHome} uses this to harden it anyway (GA review GA
   * review blocker 2).
   */
  private static volatile Path missingAtStart;

  private LogFile() {}

  /** True when {@code root} did not exist when the log location was fixed. */
  static boolean wasMissingAtStart(Path root) {
    Path m = missingAtStart;
    return m != null && m.toAbsolutePath().normalize().equals(root.toAbsolutePath().normalize());
  }

  /** Forgets the record once the home has been hardened. */
  static void clearMissingAtStart() {
    missingAtStart = null;
  }

  static void configure(String[] args, Map<String, String> env) {
    if (System.getProperty(CONSOLE_LEVEL_PROPERTY) == null) {
      System.setProperty(CONSOLE_LEVEL_PROPERTY, consoleLevel(args));
    }
    if (System.getProperty(PROPERTY) != null) {
      return;
    }
    Path home = home(args, env);
    if (Files.exists(home, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(home)) {
      // #351: Bootstrap refuses this home with exit 2; a log under it would only make logback
      // print its own failure first, so the log stays at logback's default in java.io.tmpdir
      return;
    }
    if (missingAtStart == null && !Files.exists(home, LinkOption.NOFOLLOW_LINKS)) {
      missingAtStart = home;
    }
    System.setProperty(PROPERTY, home.resolve("logs").resolve("jrsctl.log").toString());
  }

  /**
   * What may reach standard error from the loggers (review 4.5): nothing in {@code --json} mode,
   * where standard output carries exactly the documents and standard error must stay silent;
   * warnings and errors otherwise. INFO always goes to the JSON log file, never to the terminal.
   */
  static String consoleLevel(String[] args) {
    for (String arg : args) {
      if (arg.equals("--json")) {
        return "OFF";
      }
    }
    return "WARN";
  }

  static Path resolve(String[] args, Map<String, String> env) {
    return home(args, env).resolve("logs").resolve("jrsctl.log");
  }

  static Path home(String[] args, Map<String, String> env) {
    // #354: the last --home wins, as GlobalOptionsInheritance lets the subcommand's own override
    // one given before it, so the log and the state store agree on the home
    String given = null;
    for (int i = 0; i < args.length; i++) {
      String arg = args[i];
      if (arg.equals("--home") && i + 1 < args.length) {
        given = args[++i];
      } else if (arg.startsWith("--home=")) {
        given = arg.substring("--home=".length());
      }
    }
    if (given != null) {
      return HomeRedirect.follow(Path.of(UserPaths.expand(given, env)));
    }
    String fromEnv = env.get("JRSCTL_HOME");
    if (fromEnv != null && !fromEnv.isBlank()) {
      return HomeRedirect.follow(Path.of(UserPaths.expand(fromEnv.strip(), env)));
    }
    // ADR-0041: the same one-hop redirect Bootstrap follows, so logs land in the home state uses;
    // with an unwritable system home only its own redirect counts, as in JrsctlHomeResolver
    DefaultHome.Choice choice = DefaultHome.choose(env);
    if (choice.systemHomeUnwritable()) {
      return HomeRedirect.target(choice.systemHome()).orElse(choice.home());
    }
    return HomeRedirect.follow(choice.home());
  }
}
