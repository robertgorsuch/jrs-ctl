package com.jaspersoft.jrsctl.jrs.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.core.engine.Sleeper;
import com.jaspersoft.jrsctl.core.engine.StepFailure;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.platform.ProcessRunner;
import com.jaspersoft.jrsctl.core.platform.ServiceConfig;
import com.jaspersoft.jrsctl.core.platform.ServiceController;
import com.jaspersoft.jrsctl.core.platform.ServiceController.State;
import com.jaspersoft.jrsctl.jrs.CapturingRunner;
import com.jaspersoft.jrsctl.jrs.FakeServiceController;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Installation guide p.51 (issue #113): the bundled installer registers {@code
 * jasperreportsPostgreSQL} beside {@code jasperreportsTomcat} and starts the database first. The
 * start step does the same when the host has such a service, and names it when it will not come up.
 */
class CompanionDatabaseTest {

  private static CapturingRunner listing(String... lines) {
    return new CapturingRunner()
        .answer(
            (request, onLine) -> {
              for (String line : lines) {
                onLine.accept(
                    new ProcessRunner.OutputLine(ProcessRunner.OutputLine.Stream.STDOUT, line));
              }
              return new ProcessRunner.Result(0, false, Duration.ofMillis(1));
            });
  }

  private static final Path ROOT = Path.of("jasper-10").toAbsolutePath();

  /** Answers the listing command with {@code list} and every binary query with {@code binary}. */
  private static CapturingRunner host(List<String> list, String binaryLine) {
    return new CapturingRunner()
        .answer(
            (request, onLine) -> {
              boolean listing =
                  request.command().contains("query") || request.command().contains("list-units");
              for (String line : listing ? list : List.of(binaryLine)) {
                onLine.accept(
                    new ProcessRunner.OutputLine(ProcessRunner.OutputLine.Stream.STDOUT, line));
              }
              return new ProcessRunner.Result(0, false, Duration.ofMillis(1));
            });
  }

  @Test
  void should_pick_the_name_that_mentions_both_jasper_and_postgres() {
    assertThat(
            CompanionDatabase.pick(
                List.of(
                    "Spooler",
                    "jasperreportsTomcat",
                    "jasperreportsPostgreSQL",
                    "postgresql-x64-15"),
                name -> true))
        .contains("jasperreportsPostgreSQL");
    assertThat(
            CompanionDatabase.pick(List.of("jasperreportsTomcat", "postgresql-x64-15"), n -> true))
        .isEmpty();
  }

  @Test
  void should_list_windows_services_and_systemd_units_the_way_init_does() {
    String pgCtl = ROOT.resolve("postgresql").resolve("bin").resolve("pg_ctl.exe").toString();
    CapturingRunner sc =
        host(
            List.of(
                "SERVICE_NAME: jasperreportsTomcat",
                "DISPLAY_NAME: JasperReports Server Tomcat",
                "SERVICE_NAME: jasperreportsPostgreSQL"),
            "        BINARY_PATH_NAME   : \"" + pgCtl + "\" runservice -N jasperreportsPostgreSQL");
    assertThat(CompanionDatabase.find(sc, ServiceConfig.Kind.WINDOWS_SERVICE, Optional.of(ROOT)))
        .contains("jasperreportsPostgreSQL");

    String pgUnix = ROOT.resolve("postgresql").resolve("bin").resolve("pg_ctl").toString();
    CapturingRunner systemctl =
        host(
            List.of(
                "jasperreportsTomcat.service loaded active running JasperReports Server",
                "jasperreportsPostgreSQL.service loaded inactive dead PostgreSQL"),
            "{ path=" + pgUnix + " ; argv[]=" + pgUnix + " start ; ignore_errors=no }");
    assertThat(CompanionDatabase.find(systemctl, ServiceConfig.Kind.SYSTEMD, Optional.of(ROOT)))
        .contains("jasperreportsPostgreSQL.service");
  }

  /**
   * GA review #70: a leftover service of an older installation, or a foreign one that happens to
   * carry both words, is not this installation's database and is never stopped or started.
   */
  @Test
  void should_ignore_a_jasper_postgres_service_whose_binary_is_outside_this_installation() {
    String other =
        Path.of("jasper-8")
            .toAbsolutePath()
            .resolve("postgresql")
            .resolve("bin")
            .resolve("pg_ctl.exe")
            .toString();
    CapturingRunner sc =
        host(
            List.of("SERVICE_NAME: jasperreportsPostgreSQL"),
            "        BINARY_PATH_NAME   : \"" + other + "\" runservice");
    assertThat(CompanionDatabase.find(sc, ServiceConfig.Kind.WINDOWS_SERVICE, Optional.of(ROOT)))
        .isEmpty();
    assertThat(CompanionDatabase.find(sc, ServiceConfig.Kind.WINDOWS_SERVICE, Optional.empty()))
        .isEmpty();
    CapturingRunner unknown = host(List.of("SERVICE_NAME: jasperreportsPostgreSQL"), "");
    assertThat(
            CompanionDatabase.find(unknown, ServiceConfig.Kind.WINDOWS_SERVICE, Optional.of(ROOT)))
        .isEmpty();
  }

  /** {@code sc qc} on a bundled install reports the 8.3 short form of the binary's path. */
  @Test
  void should_match_a_short_name_binary_to_its_long_installation_directory(
      @org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
    Path root = java.nio.file.Files.createDirectories(tmp.resolve("jasperreports-server-10.0.0"));
    Path bin = java.nio.file.Files.createDirectories(root.resolve("postgresql").resolve("bin"));
    Path pgCtl = java.nio.file.Files.writeString(bin.resolve("pg_ctl.exe"), "");
    Path shortForm = shortName(pgCtl);
    assertThat(CompanionDatabase.under(Optional.of(shortForm.toString()), root)).isTrue();
    assertThat(CompanionDatabase.under(Optional.of(pgCtl.toString()), root)).isTrue();
    assertThat(CompanionDatabase.under(Optional.of(tmp.resolve("other").toString()), root))
        .isFalse();
  }

  /** The 8.3 form Windows gives a path whose names are long; the path itself elsewhere. */
  private static Path shortName(Path p) throws Exception {
    if (!System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win")) {
      return p;
    }
    Process proc =
        new ProcessBuilder("cmd.exe", "/c", "for %I in (\"" + p + "\") do @echo %~sI")
            .redirectErrorStream(true)
            .start();
    String out =
        new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
            .strip();
    proc.waitFor();
    return out.isEmpty() ? p : Path.of(out);
  }

  @Test
  void should_take_the_executable_from_a_quoted_or_bare_command_line() {
    assertThat(CompanionDatabase.executable("\"C:\\a b\\pg_ctl.exe\" runservice"))
        .isEqualTo("C:\\a b\\pg_ctl.exe");
    assertThat(CompanionDatabase.executable("/opt/pg/bin/pg_ctl start"))
        .isEqualTo("/opt/pg/bin/pg_ctl");
  }

  @Test
  void should_have_no_companion_for_script_and_manual_kinds_or_when_listing_fails() {
    CapturingRunner failing =
        new CapturingRunner()
            .answer(
                (request, onLine) -> {
                  throw new IllegalStateException("no sc.exe");
                });
    assertThat(
            CompanionDatabase.find(failing, ServiceConfig.Kind.WINDOWS_SERVICE, Optional.of(ROOT)))
        .isEmpty();
    assertThat(
            CompanionDatabase.find(listing("x"), ServiceConfig.Kind.CTLSCRIPT, Optional.of(ROOT)))
        .isEmpty();
    assertThat(CompanionDatabase.find(listing("x"), ServiceConfig.Kind.CATALINA, Optional.of(ROOT)))
        .isEmpty();
    assertThat(CompanionDatabase.find(listing("x"), ServiceConfig.Kind.MANUAL, Optional.of(ROOT)))
        .isEmpty();
  }

  /** A runtime whose Tomcat and database controllers are the given fakes. */
  private static ServiceRuntime runtime(
      FakeServiceController tomcat, Optional<ServiceController> database) {
    return new ServiceRuntime() {
      @Override
      public ServiceController controller() {
        return tomcat;
      }

      @Override
      public Optional<ServiceController> databaseController() {
        return database;
      }

      @Override
      public Duration serviceTimeout() {
        return Duration.ofSeconds(1);
      }

      @Override
      public Clock clock() {
        return Clock.systemUTC();
      }

      @Override
      public Sleeper sleeper() {
        return Sleeper.none();
      }

      @Override
      public ServerIdentity refreshIdentity() {
        throw new UnsupportedOperationException();
      }
    };
  }

  @Test
  void should_start_the_database_service_before_tomcat_when_both_are_stopped() {
    FakeServiceController tomcat = new FakeServiceController(State.STOPPED);
    FakeServiceController database = new FakeServiceController(State.STOPPED);

    StepResult result = ServiceSteps.start(runtime(tomcat, Optional.of(database)), () -> false);

    assertThat(result).isInstanceOf(StepResult.Ok.class);
    assertThat(database.state()).isEqualTo(State.RUNNING);
    assertThat(tomcat.state()).isEqualTo(State.RUNNING);
    assertThat(database.calls()).contains("start");
    assertThat(tomcat.calls()).contains("start");
  }

  @Test
  void should_not_touch_a_database_service_that_is_already_running() {
    FakeServiceController tomcat = new FakeServiceController(State.STOPPED);
    FakeServiceController database = new FakeServiceController(State.RUNNING);

    assertThat(ServiceSteps.start(runtime(tomcat, Optional.of(database)), () -> false))
        .isInstanceOf(StepResult.Ok.class);
    assertThat(database.calls()).doesNotContain("start");
    assertThat(tomcat.state()).isEqualTo(State.RUNNING);
  }

  @Test
  void should_fail_recoverably_and_leave_tomcat_alone_when_the_database_will_not_start() {
    FakeServiceController tomcat = new FakeServiceController(State.STOPPED);
    FakeServiceController database = new FakeServiceController(State.STOPPED);
    database.refuse();

    StepResult result = ServiceSteps.start(runtime(tomcat, Optional.of(database)), () -> false);

    assertThat(result).isInstanceOf(StepResult.Failed.class);
    StepFailure failure = ((StepResult.Failed) result).failure();
    assertThat(failure.cause()).contains("database");
    assertThat(tomcat.calls()).doesNotContain("start");
  }
}
