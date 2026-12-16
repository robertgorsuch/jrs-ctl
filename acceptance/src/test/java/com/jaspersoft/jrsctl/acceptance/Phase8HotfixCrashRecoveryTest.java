package com.jaspersoft.jrsctl.acceptance;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 8 crash injection for {@code hotfix apply} (#418, #93): the jar is killed with the
 * operating system's own command while the manifest postcheck, an {@code http} check against a stub
 * that never answers, is in flight. By then the files are swapped in, so the journal holds a
 * mutated run. The scenarios check that the run is pending and blocks mutations with exit 8 while
 * the OS lock is free, that {@code runs recover --resume} re-runs the postchecks and records the
 * hotfix as installed, and that {@code runs recover --rollback} puts the original files back and
 * leaves no pending run.
 */
@Tag("phase8")
class Phase8HotfixCrashRecoveryTest {

  private static final String WEBAPP = "/jasperserver-pro";
  private static final String HOTFIX_ID = "JRS-8.2.0-HF-0002";
  private static final String REPLACED = "webapps/jasperserver-pro/scripts/jrsctl-fix.js";
  private static final String ADDED = "webapps/jasperserver-pro/jrsctl/added.txt";
  private static final String ORIGINAL_JS = "// original\nconsole.log('before');\n";
  private static final String FIXED_JS = "// fixed by " + HOTFIX_ID + "\nconsole.log('after');\n";
  private static final String ADDED_TXT = "added by " + HOTFIX_ID + "\n";
  private static final String CHECK_PATH = "/jrsctl-postcheck.html";
  private static final String HANG_SCENARIO = "postcheck";
  private static final Duration STEP_TIMEOUT = Duration.ofMinutes(3);
  private static final boolean WINDOWS =
      System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SERVER_INFO =
      """
      {
        "version": "8.2.0",
        "edition": "PRO",
        "editionName": "Professional",
        "features": "Fusion AHD EXP DB AUD ANA MT ",
        "build": "20230315_1234",
        "licenseType": "Commercial",
        "expiration": "2099-01-01",
        "dateFormatPattern": "yyyy-MM-dd",
        "datetimeFormatPattern": "yyyy-MM-dd'T'HH:mm:ss"
      }
      """;

  @TempDir static Path tmp;

  private static WireMockServer server;
  private static Cli cli;
  private static Path bundle;
  private static int scenario;

  private static synchronized int next() {
    scenario++;
    return scenario;
  }

  @BeforeAll
  static void setUp() throws Exception {
    server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    server.start();
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/serverInfo")).willReturn(okJson(SERVER_INFO)));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/resources"))
            .willReturn(okJson("{\"resourceLookup\":[]}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/jobs")).willReturn(okJson("{\"jobsummary\":[]}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/organizations"))
            .willReturn(okJson("{\"organization\":[]}")));
    for (String kind : new String[] {"export", "import"}) {
      server.stubFor(
          get(urlPathEqualTo(WEBAPP + "/rest_v2/" + kind + "/jrsctl-probe/state"))
              .willReturn(
                  aResponse()
                      .withStatus(404)
                      .withHeader("Content-Type", "application/json")
                      .withBody(
                          "{\"errorCode\":\"no.such.export.process\",\"message\":\"No task\"}")));
    }
    server.stubFor(
        post(urlPathEqualTo(WEBAPP + "/rest_v2/login"))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Set-Cookie", "JSESSIONID=ABCDEF0123456789; Path=/; HttpOnly")));
    // the first probe of the postcheck never answers (the test kills the jar meanwhile); every
    // later one answers 200
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + CHECK_PATH))
            .inScenario(HANG_SCENARIO)
            .whenScenarioStateIs(Scenario.STARTED)
            .willSetStateTo("released")
            .willReturn(aResponse().withStatus(200).withFixedDelay(600_000)));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + CHECK_PATH))
            .inScenario(HANG_SCENARIO)
            .whenScenarioStateIs("released")
            .willReturn(aResponse().withStatus(200)));
    cli = new Cli(Map.of("JRS_PASSWORD", "jasperadmin"));

    Path keyHome = Files.createDirectories(tmp.resolve("keyhome"));
    Path privateKey = tmp.resolve("keys").resolve("customer.key");
    cli.run(
            "keys",
            "generate",
            "customer",
            "--private-out",
            privateKey.toString(),
            "--home",
            keyHome.toString())
        .assertExit(0);
    Path fixture = fixtureDir(tmp.resolve("fixture"));
    bundle = tmp.resolve(HOTFIX_ID + ".zip");
    cli.run(
            "hotfix",
            "build",
            fixture.toString(),
            "--key",
            "file:" + privateKey,
            "--out",
            bundle.toString(),
            "--home",
            keyHome.toString())
        .assertExit(0);
  }

  @AfterAll
  static void tearDown() {
    if (server != null) {
      server.stop();
    }
  }

  @BeforeEach
  void restartTheHang() {
    server.resetScenarios();
  }

  @Test
  void crash_during_the_postchecks_leaves_a_pending_run_that_blocks_mutations() throws Exception {
    Fixture f = new Fixture();

    Cli.Running run = f.start("hotfix", "apply", bundle.toString(), "--yes");
    String runId = crashMidPostchecks(f, run);

    assertThat(f.terminalState(runId)).isEqualTo("PENDING");
    assertThat(f.lastState(runId, "run-postchecks")).isEqualTo("RUNNING");
    assertThat(f.read(REPLACED)).as("the swap had happened before the kill").isEqualTo(FIXED_JS);
    Cli.Result blocked = f.jrsctl("hotfix", "apply", bundle.toString(), "--yes");
    blocked.assertExit(8);
    assertThat(blocked.stderr())
        .contains("jrsctl runs recover " + runId + " --resume")
        .contains("jrsctl runs recover " + runId + " --rollback");
    assertThat(lockIsFree(f.home.resolve("runs.lock"))).isTrue();
  }

  @Test
  void resume_after_the_crash_reruns_the_postchecks_and_records_the_hotfix() throws Exception {
    Fixture f = new Fixture();
    Cli.Running run = f.start("hotfix", "apply", bundle.toString(), "--yes");
    String runId = crashMidPostchecks(f, run);

    f.jrsctl("runs", "recover", runId, "--resume").assertExit(0);

    assertThat(f.terminalState(runId)).isEqualTo("SUCCEEDED");
    assertThat(f.runningCount(runId, "run-postchecks")).isEqualTo(2);
    assertThat(f.read(REPLACED)).isEqualTo(FIXED_JS);
    assertThat(f.read(ADDED)).isEqualTo(ADDED_TXT);
    JsonNode rows = JSON.readTree(f.jrsctl("hotfix", "list", "--json").assertExit(0).stdout());
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).get("id").asText()).isEqualTo(HOTFIX_ID);
    assertThat(rows.get(0).get("state").asText()).isEqualTo("INSTALLED");
    assertThat(f.pendingRuns()).isEmpty();
  }

  @Test
  void rollback_after_the_crash_puts_the_original_files_back() throws Exception {
    Fixture f = new Fixture();
    Cli.Running run = f.start("hotfix", "apply", bundle.toString(), "--yes");
    String runId = crashMidPostchecks(f, run);

    Cli.Result rolled = f.jrsctl("runs", "recover", runId, "--rollback");

    assertThat(rolled.exitCode()).as(rolled.stdout() + rolled.stderr()).isIn(3, 4);
    assertThat(f.read(REPLACED)).isEqualTo(ORIGINAL_JS);
    assertThat(f.tomcat.resolve(ADDED)).doesNotExist();
    assertThat(f.pendingRuns()).isEmpty();
    JsonNode rows = JSON.readTree(f.jrsctl("hotfix", "list", "--json").assertExit(0).stdout());
    assertThat(rows).isEmpty();
  }

  // ---------------------------------------------------------------- helpers

  /** Waits until the postcheck's request reached the stub and the journal says RUNNING; kills. */
  private static String crashMidPostchecks(Fixture f, Cli.Running running) throws Exception {
    try {
      return waitAndKill(f, running);
    } catch (AssertionError e) {
      // A bare "timed out" told nothing about why (CI, Windows): show what jrsctl printed, and
      // the last polling command that failed (the polls used to swallow their own failures).
      throw new AssertionError(
          e.getMessage()
              + "\nlast failed poll: "
              + f.lastPollFailure
              + "\n"
              + running.diagnostics(),
          e);
    }
  }

  private static String waitAndKill(Fixture f, Cli.Running running) throws Exception {
    // One poll answers both questions and the id is kept from it: a second `runs list` can come
    // back empty (a poll that fails reads as no runs), which made a later get(0) throw.
    String[] found = new String[1];
    waitUntil(
        "a pending run in " + f.home,
        STEP_TIMEOUT,
        () -> {
          List<String> pending = f.pendingRuns();
          if (!pending.isEmpty() && f.runningCount(pending.get(0), "run-postchecks") >= 1) {
            found[0] = pending.get(0);
            return true;
          }
          return false;
        });
    String runId = found[0];
    waitUntil(
        "the postcheck request",
        STEP_TIMEOUT,
        () -> !server.findAll(getRequestedFor(urlPathEqualTo(WEBAPP + CHECK_PATH))).isEmpty());
    assertThat(running.alive()).as("jrsctl still blocked in the postcheck").isTrue();
    killHard(running.pid());
    assertThat(running.process().waitFor(30, TimeUnit.SECONDS)).as("jrsctl died").isTrue();
    return runId;
  }

  private static void killHard(long pid) throws Exception {
    List<String> cmd =
        WINDOWS
            ? List.of("taskkill", "/F", "/PID", Long.toString(pid))
            : List.of("kill", "-9", Long.toString(pid));
    Process k = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    String out = new String(k.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(k.waitFor(30, TimeUnit.SECONDS)).isTrue();
    assertThat(k.exitValue()).as(String.join(" ", cmd) + ": " + out).isEqualTo(0);
  }

  private static boolean lockIsFree(Path lockFile) throws IOException {
    if (!Files.exists(lockFile)) {
      return true;
    }
    try (FileChannel ch =
        FileChannel.open(lockFile, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      FileLock lock = ch.tryLock(1L << 40, 1, false);
      if (lock == null) {
        return false;
      }
      lock.release();
      return true;
    }
  }

  private static void waitUntil(String what, Duration timeout, Check condition) throws Exception {
    Instant deadline = Instant.now().plus(timeout);
    while (!condition.test()) {
      if (Instant.now().isAfter(deadline)) {
        throw new AssertionError("timed out after " + timeout + " waiting for " + what);
      }
      Thread.sleep(250);
    }
  }

  private interface Check {
    boolean test() throws Exception;
  }

  /** One JRSCTL_HOME plus a fake install tree holding the original file. */
  private static final class Fixture {
    final Path home;
    final Path tomcat;

    /** The last `runs list` / `runs show` poll that exited non-zero; a timeout reports it. */
    volatile String lastPollFailure = "none";

    Fixture() throws Exception {
      Path dir = Files.createDirectories(tmp.resolve("scenario-" + next()));
      home = Files.createDirectories(dir.resolve("home"));
      Path install = dir.resolve("jrs");
      tomcat = install.resolve("apache-tomcat-9");
      layout(install);
      Files.writeString(
          home.resolve("config.yaml"),
          """
          server:
            baseUrl: http://localhost:%d%s
            webappName: jasperserver-pro
            installDir: %s
            tomcatDir: %s
            auth:
              mode: basic
              username: jasperadmin
              passwordRef: env:JRS_PASSWORD
          service:
            kind: manual
          network:
            mode: public
          """
              .formatted(server.port(), WEBAPP, unix(install), unix(tomcat)),
          StandardCharsets.UTF_8);
      // the signed bundle is verified against the key ring of this home
      Path keyHome = tmp.resolve("keyhome");
      for (String f : new String[] {"keys"}) {
        Path source = keyHome.resolve(f);
        if (Files.isDirectory(source)) {
          copyTree(source, home.resolve(f));
        }
      }
    }

    private static void layout(Path install) throws IOException {
      Path tomcat = install.resolve("apache-tomcat-9");
      Path webapp = tomcat.resolve("webapps").resolve("jasperserver-pro");
      Files.createDirectories(webapp.resolve("WEB-INF").resolve("lib"));
      Files.createDirectories(webapp.resolve("WEB-INF").resolve("classes"));
      Files.createDirectories(webapp.resolve("scripts"));
      Files.write(webapp.resolve("WEB-INF").resolve("lib").resolve("x.jar"), new byte[128]);
      Files.writeString(
          webapp.resolve("scripts").resolve("jrsctl-fix.js"), ORIGINAL_JS, StandardCharsets.UTF_8);
      Files.createDirectories(tomcat.resolve("conf"));
      Files.writeString(
          tomcat.resolve("conf").resolve("server.xml"),
          "<Server><Service><Connector port=\"8080\" protocol=\"HTTP/1.1\"/></Service></Server>",
          StandardCharsets.UTF_8);
      Path buildomatic = Files.createDirectories(install.resolve("buildomatic"));
      for (String ext : new String[] {".sh", ".bat"}) {
        Files.writeString(install.resolve("ctlscript" + ext), "", StandardCharsets.UTF_8);
        for (String script : new String[] {"js-export", "js-import", "js-ant"}) {
          Files.writeString(buildomatic.resolve(script + ext), "", StandardCharsets.UTF_8);
        }
      }
      Files.writeString(
          buildomatic.resolve("default_master.properties"),
          "dbType=postgresql\ndbHost=localhost\ndbPort=5432\ndbUsername=jasperdb\n"
              + "js.dbName=jasperserver\n",
          StandardCharsets.UTF_8);
    }

    String read(String relative) throws IOException {
      Path p = tomcat.resolve(relative);
      return Files.exists(p) ? Files.readString(p, StandardCharsets.UTF_8) : "";
    }

    Cli.Result jrsctl(String... args) throws Exception {
      return cli.run(withGlobals(args));
    }

    Cli.Running start(String... args) throws IOException {
      return cli.start(withGlobals(args));
    }

    private String[] withGlobals(String... args) {
      List<String> all = new ArrayList<>(List.of(args));
      all.addAll(List.of("--home", home.toString(), "--no-color", "--ascii"));
      return all.toArray(String[]::new);
    }

    List<String> pendingRuns() throws Exception {
      Cli.Result list = jrsctl("runs", "list", "--json");
      List<String> ids = new ArrayList<>();
      if (list.exitCode() != 0) {
        notePollFailure("runs list", list);
      } else {
        for (JsonNode row : JSON.readTree(list.stdout())) {
          if (row.path("pending").asBoolean(false)) {
            ids.add(row.get("runId").asText());
          }
        }
      }
      return ids;
    }

    String terminalState(String runId) throws Exception {
      for (JsonNode row : JSON.readTree(jrsctl("runs", "list", "--json").stdout())) {
        if (row.get("runId").asText().equals(runId)) {
          JsonNode state = row.path("terminalState");
          return state.isMissingNode() || state.isNull() ? "PENDING" : state.asText();
        }
      }
      throw new AssertionError("run " + runId + " not listed");
    }

    private List<JsonNode> transitions(String runId) throws Exception {
      Cli.Result show = jrsctl("runs", "show", runId, "--json");
      List<JsonNode> rows = new ArrayList<>();
      if (show.exitCode() == 0) {
        JSON.readTree(show.stdout()).path("transitions").forEach(rows::add);
      } else {
        notePollFailure("runs show " + runId, show);
      }
      return rows;
    }

    private void notePollFailure(String what, Cli.Result result) {
      lastPollFailure =
          what + " exited " + result.exitCode() + ": " + result.stdout() + result.stderr();
    }

    /** Journal step ids carry a phase prefix; match on the step's own name. */
    long runningCount(String runId, String step) throws Exception {
      return transitions(runId).stream()
          .filter(t -> t.path("stepId").asText().endsWith(step))
          .filter(t -> t.path("toState").asText().equals("RUNNING"))
          .count();
    }

    String lastState(String runId, String step) throws Exception {
      String last = "";
      for (JsonNode t : transitions(runId)) {
        if (t.path("stepId").asText().endsWith(step)) {
          last = t.path("toState").asText();
        }
      }
      return last;
    }
  }

  private static void copyTree(Path from, Path to) throws IOException {
    try (var walk = Files.walk(from)) {
      for (Path p : (Iterable<Path>) walk::iterator) {
        Path target = to.resolve(from.relativize(p).toString());
        if (Files.isDirectory(p)) {
          Files.createDirectories(target);
        } else {
          Files.createDirectories(target.getParent());
          Files.copy(p, target);
        }
      }
    }
  }

  private static String unix(Path p) {
    return p.toString().replace("\\", "/");
  }

  private static Path fixtureDir(Path dir) throws Exception {
    Path payload = dir.resolve("payload");
    Path replaced = payload.resolve(REPLACED);
    Path added = payload.resolve(ADDED);
    Files.createDirectories(replaced.getParent());
    Files.createDirectories(added.getParent());
    Files.writeString(replaced, FIXED_JS, StandardCharsets.UTF_8);
    Files.writeString(added, ADDED_TXT, StandardCharsets.UTF_8);
    Files.writeString(
        dir.resolve("manifest.json"),
        """
        {
          "id": "%s",
          "version": "1",
          "title": "Phase 8 crash fix",
          "applies": { "versions": [">=8.2.0 <8.3.0"], "editions": ["PRO"] },
          "requires": [],
          "conflicts": [],
          "files": [
            { "action": "replace", "path": "%s", "sha256": "%s" },
            { "action": "add", "path": "%s", "sha256": "%s" }
          ],
          "restart": "none",
          "prechecks": [ { "type": "fileExists", "path": "%s" } ],
          "postchecks": [ { "type": "http", "url": "%s", "expect": 200 } ],
          "rollback": "snapshot"
        }
        """
            .formatted(
                HOTFIX_ID, REPLACED, sha256(replaced), ADDED, sha256(added), REPLACED, CHECK_PATH),
        StandardCharsets.UTF_8);
    return dir;
  }

  private static String sha256(Path file) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    byte[] buf = new byte[8192];
    try (InputStream in = Files.newInputStream(file)) {
      int n;
      while ((n = in.read(buf)) != -1) {
        md.update(buf, 0, n);
      }
    }
    return HexFormat.of().formatHex(md.digest());
  }
}
