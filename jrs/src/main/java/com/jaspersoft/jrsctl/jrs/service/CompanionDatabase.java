package com.jaspersoft.jrsctl.jrs.service;

import com.jaspersoft.jrsctl.core.config.Config;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.platform.ProcessRunner;
import com.jaspersoft.jrsctl.core.platform.ServiceConfig;
import com.jaspersoft.jrsctl.core.platform.ServiceController;
import com.jaspersoft.jrsctl.core.platform.WindowsTools;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The PostgreSQL service the bundled installer registers beside the Tomcat one ({@code
 * jasperreportsPostgreSQL} next to {@code jasperreportsTomcat}); the vendor's start order is the
 * database first, then Tomcat (installation guide 10.1 p.51, issue #113). Invariants: detection
 * lists the host's services through the same commands {@code init} uses and picks a name that
 * mentions both jasper and postgres whose binary lies under this installation's directory ({@code
 * server.installDir}, else the parent of {@code server.tomcatDir}), so a leftover service of an
 * older installation or a database managed by someone else is never touched (GA review #70); with
 * neither directory configured there is no companion; only the Windows service and systemd kinds
 * have a companion, because {@code ctlscript.sh} starts both itself and a script or manual kind
 * names no service manager; listing that cannot run yields no companion rather than an error, so a
 * start never fails over a missing {@code sc.exe} or {@code systemctl}.
 */
public final class CompanionDatabase {

  /** Installation guide 10.1 p.51: the bundled database must be up before Tomcat starts. */
  public static final String VENDOR_NOTE =
      "the bundled PostgreSQL service starts before Tomcat (installation guide p.51)";

  private static final Pattern SC_SERVICE_NAME =
      Pattern.compile("^\\s*SERVICE_NAME:\\s*(\\S.*?)\\s*$");
  private static final Duration LIST_TIMEOUT = Duration.ofSeconds(20);

  private CompanionDatabase() {}

  /**
   * The companion's name on this host, for the configured kind, when there is one whose binary lies
   * under {@code installRoot}.
   */
  public static Optional<String> find(
      ProcessRunner runner, ServiceConfig.Kind kind, Optional<Path> installRoot) {
    if (installRoot.isEmpty()) {
      return Optional.empty();
    }
    Path root = installRoot.get().toAbsolutePath().normalize();
    return switch (kind) {
      case WINDOWS_SERVICE ->
          pick(windowsServices(runner), name -> under(windowsBinary(runner, name), root));
      case SYSTEMD -> pick(systemdUnits(runner), name -> under(systemdBinary(runner, name), root));
      case CTLSCRIPT, CATALINA, MANUAL -> Optional.empty();
    };
  }

  /** The directory a bundled database must live under: installDir, else tomcatDir's parent. */
  static Optional<Path> installRoot(Config config) {
    return config.server().installDir().or(() -> config.server().tomcatDir().map(Path::getParent));
  }

  /** A controller for the companion of the configured service, when the host has one. */
  public static Optional<ServiceController> controller(Platform platform, Config config) {
    ServiceConfig cfg = config.toServiceConfig();
    return find(platform.processes(), cfg.kind(), installRoot(config))
        .map(
            name ->
                platform.services(
                    new ServiceConfig(
                        cfg.kind(), Optional.of(name), Optional.empty(), cfg.stopTimeout())));
  }

  /**
   * The first name that mentions both jasper and postgres and that {@code belongs} accepts, in the
   * order listed.
   */
  static Optional<String> pick(List<String> names, java.util.function.Predicate<String> belongs) {
    for (String name : names) {
      String lower = name.toLowerCase(Locale.ROOT);
      if (lower.contains("jasper") && lower.contains("postgres") && belongs.test(name)) {
        return Optional.of(name);
      }
    }
    return Optional.empty();
  }

  /**
   * Whether {@code binary} is a path under {@code root}; an unknown binary never is. Both sides are
   * compared as written and as real paths too, because {@code sc qc} reports the 8.3 short form
   * ({@code C:\\JASPER~1\\...}) the bundled installer registered.
   */
  static boolean under(Optional<String> binary, Path root) {
    if (binary.isEmpty()) {
      return false;
    }
    Path candidate;
    try {
      candidate = Path.of(binary.get()).toAbsolutePath().normalize();
    } catch (InvalidPathException e) {
      return false;
    }
    return candidate.startsWith(root) || canonical(candidate).startsWith(canonical(root));
  }

  /** The real path when it resolves, else the path as given (read-only metadata lookup). */
  private static Path canonical(Path p) {
    try {
      return p.toRealPath();
    } catch (java.io.IOException | RuntimeException e) {
      return p;
    }
  }

  private static final Pattern SC_BINARY =
      Pattern.compile("^\\s*BINARY_PATH_NAME\\s*:\\s*(\\S.*?)\\s*$");
  private static final Pattern SYSTEMD_PATH = Pattern.compile("path=([^ ;]+)");

  /** The executable {@code sc qc} names for a service, without its arguments. */
  static Optional<String> windowsBinary(ProcessRunner runner, String name) {
    List<String> found = new ArrayList<>();
    run(
        runner,
        List.of(WindowsTools.path("sc.exe"), "qc", name),
        line -> {
          Matcher m = SC_BINARY.matcher(line);
          if (m.matches()) {
            found.add(executable(m.group(1)));
          }
        });
    return found.stream().findFirst();
  }

  /** The executable systemd's {@code ExecStart} names for a unit. */
  static Optional<String> systemdBinary(ProcessRunner runner, String unit) {
    List<String> found = new ArrayList<>();
    run(
        runner,
        List.of("systemctl", "show", "-p", "ExecStart", "--value", unit),
        line -> {
          Matcher m = SYSTEMD_PATH.matcher(line);
          if (m.find()) {
            found.add(m.group(1));
          }
        });
    return found.stream().findFirst();
  }

  /** The executable of a command line: the quoted first token, else up to the first space. */
  static String executable(String commandLine) {
    if (commandLine.startsWith("\"")) {
      int end = commandLine.indexOf('"', 1);
      return end < 0 ? commandLine.substring(1) : commandLine.substring(1, end);
    }
    int space = commandLine.indexOf(' ');
    return space < 0 ? commandLine : commandLine.substring(0, space);
  }

  static List<String> windowsServices(ProcessRunner runner) {
    List<String> names = new ArrayList<>();
    run(
        runner,
        List.of(WindowsTools.path("sc.exe"), "query", "state=", "all"),
        line -> {
          Matcher m = SC_SERVICE_NAME.matcher(line);
          if (m.matches()) {
            names.add(m.group(1));
          }
        });
    return names;
  }

  static List<String> systemdUnits(ProcessRunner runner) {
    List<String> names = new ArrayList<>();
    run(
        runner,
        List.of("systemctl", "list-units", "--type=service", "--all", "--no-legend", "--plain"),
        line -> {
          String stripped = line.strip();
          if (!stripped.isEmpty()) {
            int space = stripped.indexOf(' ');
            names.add(space < 0 ? stripped : stripped.substring(0, space));
          }
        });
    return names;
  }

  private static void run(
      ProcessRunner runner, List<String> command, java.util.function.Consumer<String> onStdout) {
    try {
      runner.run(
          new ProcessRunner.Request(command, Optional.empty(), Map.of(), LIST_TIMEOUT),
          line -> {
            if (line.stream() == ProcessRunner.OutputLine.Stream.STDOUT) {
              onStdout.accept(line.text());
            }
          });
    } catch (RuntimeException e) {
      // no listing, no companion: the start goes on as before
    }
  }
}
