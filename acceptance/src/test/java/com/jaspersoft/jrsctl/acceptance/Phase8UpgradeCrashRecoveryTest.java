package com.jaspersoft.jrsctl.acceptance;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 8 crash injection for {@code upgrade} (#418, #93): the target package's fake {@code js-ant}
 * hangs in {@code upgrade-minimal-pro} until a sentinel file appears, after jrsctl has stopped the
 * service and taken its backups. The jar is killed with the operating system's own command, then
 * the run must be pending and block every other mutation with exit 8 while the OS lock is free;
 * {@code runs recover --resume} must run the vendor upgrade again and end SUCCEEDED with the new
 * webapp in place; {@code runs recover --rollback} must put the previous webapp back and leave no
 * pending run. Every scenario builds its own home, install tree and package; the fake scripts
 * derive every path from their own location, so an orphaned script of a killed run can never touch
 * another scenario.
 */
@Tag("phase8")
class Phase8UpgradeCrashRecoveryTest {
  private static final String WEBAPP = "/jasperserver-pro";
  private static final String MARKER = "upgraded.marker";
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
  private static final Pattern BANNER = Pattern.compile("version \"(\\d+)(?:\\.(\\d+))?[^\"]*\"");

  private static final boolean WINDOWS =
      System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

  private static WireMockServer server;
  private static Cli cli;
  @TempDir static Path tmp;
  private static Path home;
  private static Path install;
  private static Path tomcat;
  private static Path webapp;
  private static Path pkg;
  private static Path userHome;
  private static String targetVersion;

  /**
   * The JDK for the installed 8.2.0's own tools (issue #338, ADR-0065) when the vendor JDK is the
   * 9.0.0 target's 17; empty when the vendor JDK suits both versions.
   */
  private static Optional<Path> sourceJdk = Optional.empty();

  private static final String UPGRADE_STEP = "run-vendor-upgrade";
  private static final Duration STEP_TIMEOUT = Duration.ofMinutes(3);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<Path> tomcats = new ArrayList<>();
  private static final List<Path> controls = new ArrayList<>();
  private static Path ctrl;
  private static Path jdk;
  private static int scenarios;

  @BeforeAll
  static void setUp() throws Exception {
    server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    server.start();
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/serverInfo")).willReturn(okJson(SERVER_INFO)));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/resources"))
            .willReturn(okJson("{\"resourceLookup\":[]}")));
    // field test 2, E3: export planning asks whether each --uri exists
    server.stubFor(
        get(urlPathMatching(WEBAPP + "/rest_v2/resources/.+"))
            .willReturn(okJson("{\"uri\":\"/public\",\"label\":\"Public\"}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/jobs")).willReturn(okJson("{\"jobsummary\":[]}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/organizations"))
            .willReturn(okJson("{\"organization\":[]}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/export/jrsctl-probe/state"))
            .willReturn(
                aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        "{\"errorCode\":\"no.such.export.process\",\"message\":\"No task jrsctl-probe\"}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/import/jrsctl-probe/state"))
            .willReturn(
                aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        "{\"errorCode\":\"no.such.export.process\",\"message\":\"No task jrsctl-probe\"}")));
    server.stubFor(
        post(urlPathEqualTo(WEBAPP + "/rest_v2/export"))
            .willReturn(okJson("{\"id\":\"e1\",\"phase\":\"inprogress\"}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/export/e1/state"))
            .willReturn(okJson("{\"id\":\"e1\",\"phase\":\"ready\",\"fileName\":\"export.zip\"}")));
    server.stubFor(
        get(urlPathEqualTo(WEBAPP + "/rest_v2/export/e1/export.zip"))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/zip")
                    .withBody("PK\u0003\u0004 fake export archive body")));
    server.stubFor(
        post(urlPathEqualTo(WEBAPP + "/rest_v2/login"))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Set-Cookie", "JSESSIONID=ABCDEF0123456789; Path=/; HttpOnly")));
    userHome = Files.createDirectories(tmp.resolve("user-home"));
    Files.writeString(userHome.resolve(".jrsks"), "keystore-bytes", StandardCharsets.UTF_8);
    Files.writeString(userHome.resolve(".jrsksp"), "keystore-props", StandardCharsets.UTF_8);
    jdk = vendorJdk();
    cli =
        new Cli(
            Map.of("JRS_PASSWORD", "jasperadmin", "JAVA_TOOL_OPTIONS", "-Duser.home=" + userHome));
  }

  @AfterAll
  static void tearDown() throws Exception {
    for (Path c : controls) {
      try {
        Files.writeString(c.resolve("abort"), "abort", StandardCharsets.UTF_8);
      } catch (IOException e) {
        // the tree is gone already
      }
    }
    if (server != null) {
      server.stop();
    }
    for (Path t : tomcats) {
      stopFakeTomcat(t);
    }
  }

  /** A new home, install tree and package; the statics point at them until the next call. */
  private static void freshScenario() throws Exception {
    scenarios++;
    Path dir = Files.createDirectories(tmp.resolve("scenario-" + scenarios));
    home = Files.createDirectories(dir.resolve("home"));
    install = fakeLayout(dir.resolve("jrs"));
    tomcat = install.resolve("apache-tomcat-9");
    webapp = tomcat.resolve("webapps").resolve("jasperserver-pro");
    pkg = fakePackage(dir.resolve("pkg"));
    ctrl = pkg.resolve("buildomatic").resolve("ctrl");
    tomcats.add(tomcat);
    controls.add(ctrl);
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
          kind: catalina
          scriptPath: %s
          stopTimeoutSeconds: 60
        vendor:
          javaHome: %s%s
        network:
          mode: public
        """
            .formatted(
                server.port(),
                WEBAPP,
                unix(install),
                unix(tomcat),
                unix(tomcat.resolve("bin").resolve(script("catalina"))),
                unix(jdk),
                sourceJdk.map(j -> "\n  sourceJavaHome: " + unix(j)).orElse("")),
        StandardCharsets.UTF_8);
  }

  private static String unix(Path p) {
    return p.toString().replace("\\", "/");
  }

  private static String script(String name) {
    return name + (WINDOWS ? ".bat" : ".sh");
  }

  private static void write(Path file, String content) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
    if (!WINDOWS
        && (file.toString().endsWith(".sh") || file.getFileName().toString().equals("java"))) {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  private static Path fakeLayout(Path install) throws IOException {
    Path tomcat = install.resolve("apache-tomcat-9");
    Path webapp = tomcat.resolve("webapps").resolve("jasperserver-pro");
    Files.createDirectories(webapp.resolve("WEB-INF").resolve("lib"));
    Files.createDirectories(webapp.resolve("WEB-INF").resolve("classes"));
    Files.write(webapp.resolve("WEB-INF").resolve("lib").resolve("x.jar"), new byte[128]);
    write(webapp.resolve("version.txt"), "8.2.0");
    write(webapp.resolve("META-INF").resolve("context.xml"), "<Context/>");
    write(
        tomcat.resolve("conf").resolve("server.xml"),
        "<Server><Service><Connector port=\"18080\" protocol=\"HTTP/1.1\"/></Service></Server>");
    write(
        tomcat
            .resolve("conf")
            .resolve("Catalina")
            .resolve("localhost")
            .resolve("jasperserver-pro.xml"),
        "<Context docBase=\"jasperserver-pro\"/>");
    Path buildomatic = install.resolve("buildomatic");
    vendorScripts(buildomatic, Optional.empty());
    write(
        buildomatic.resolve("default_master.properties"),
        "appServerType=tomcat\ndbType=postgresql\ndbHost=localhost\ndbPort=5432\ndbUsername=jasperdb\n"
            + "dbPassword=TopSecret\njs.dbName=jasperserver\n");
    catalinaScripts(tomcat);
    return install;
  }

  /** A fake {@code catalina} script whose "running" state a real service controller can see. */
  private static void catalinaScripts(Path tomcat) throws IOException {
    Path bin = Files.createDirectories(tomcat.resolve("bin"));
    if (WINDOWS) {
      Path exe = bin.resolve("tomcat9.exe");
      Files.copy(
          Path.of(System.getenv("SystemRoot"), "System32", "PING.EXE"),
          exe,
          StandardCopyOption.REPLACE_EXISTING);
      write(
          bin.resolve("catalina.bat"),
          "@echo off\r\n"
              + "set \"EXE=%~dp0tomcat9.exe\"\r\n"
              + "if \"%1\"==\"start\" (\r\n"
              + "  powershell -NoProfile -Command \"Start-Process -FilePath '%EXE%' -ArgumentList"
              + " '-n','900','127.0.0.1' -WindowStyle Hidden\"\r\n"
              + "  echo started\r\n"
              + "  exit /b 0\r\n"
              + ")\r\n"
              + "if \"%1\"==\"stop\" (\r\n"
              + "  powershell -NoProfile -Command \"Get-CimInstance Win32_Process -Filter"
              + " \\\"Name='tomcat9.exe'\\\" | Where-Object { $_.ExecutablePath -eq '%EXE%' } |"
              + " ForEach-Object { Stop-Process -Id $_.ProcessId -Force }\"\r\n"
              + "  echo stopped\r\n"
              + "  exit /b 0\r\n"
              + ")\r\n"
              + "exit /b 0\r\n");
    } else {
      String marker = "-Dcatalina.base=" + tomcat;
      write(
          bin.resolve("catalina.sh"),
          "#!/bin/sh\n"
              + "case \"$1\" in\n"
              + "  start) nohup sh -c 'sleep 900 # "
              + marker
              + "' >/dev/null 2>&1 </dev/null & ;;\n"
              + "  stop) pkill -f -- '"
              + marker
              + "' || true ;;\n"
              + "esac\n"
              + "exit 0\n");
    }
  }

  private static void stopFakeTomcat(Path tomcat) throws Exception {
    // the fake script's own "stop" branch knows how to find its stand-in process
    List<String> cmd =
        List.of(tomcat.resolve("bin").resolve(script("catalina")).toString(), "stop");
    Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    p.getInputStream().readAllBytes();
    p.waitFor(30, TimeUnit.SECONDS);
    if (WINDOWS) {
      // the stand-in process holds tomcat9.exe open until it is really gone; wait for that so the
      // JUnit temp directory can be deleted
      Path exe = tomcat.resolve("bin").resolve("tomcat9.exe");
      for (int i = 0; i < 50 && Files.exists(exe); i++) {
        try {
          Files.delete(exe);
        } catch (IOException e) {
          Thread.sleep(200);
        }
      }
    }
  }

  /** js-export writes a fake archive; js-ant in the package copies webapp-new over the webapp. */
  private static void vendorScripts(Path buildomatic, Optional<Path> webappNew) throws IOException {
    Files.createDirectories(buildomatic);
    write(
        buildomatic.resolve("js-export.bat"),
        "@echo off\r\n"
            + "echo Processing started\r\n"
            + "echo fake export > \"%2\"\r\n"
            + "echo Done\r\n"
            + "exit /b 0\r\n");
    write(
        buildomatic.resolve("js-export.sh"),
        "#!/bin/sh\necho Processing started\necho fake export > \"$2\"\necho Done\nexit 0\n");
    if (webappNew.isEmpty()) {
      // the installed buildomatic: what upgrade rollback --restore-database runs (ADR-0029); the
      // fakes log their arguments to vendor.log and say what the real ones say on success
      write(
          buildomatic.resolve("js-ant.bat"),
          "@echo off\r\necho %* >> \"%~dp0vendor.log\"\r\necho BUILD SUCCESSFUL\r\nexit /b 0\r\n");
      write(
          buildomatic.resolve("js-ant.sh"),
          "#!/bin/sh\necho \"$@\" >> \"$(dirname \"$0\")/vendor.log\"\necho BUILD SUCCESSFUL\n"
              + "exit 0\n");
      write(
          buildomatic.resolve("js-import.bat"),
          "@echo off\r\necho js-import %* >> \"%~dp0vendor.log\"\r\necho Processing started\r\n"
              + "echo VALIDATION COMPLETED\r\necho Done\r\nexit /b 0\r\n");
      write(
          buildomatic.resolve("js-import.sh"),
          "#!/bin/sh\necho \"js-import $@\" >> \"$(dirname \"$0\")/vendor.log\"\n"
              + "echo Processing started\necho VALIDATION COMPLETED\necho Done\nexit 0\n");
      return;
    }
    write(buildomatic.resolve("js-import.bat"), "@echo off\r\nexit /b 0\r\n");
    write(buildomatic.resolve("js-import.sh"), "#!/bin/sh\nexit 0\n");
    String target = webapp.toString();
    write(
        buildomatic.resolve("js-ant.bat"),
        "@echo off\r\n"
            + "echo js-ant fake target=%1 JAVA_HOME=%JAVA_HOME%\r\n"
            // bin/validation.xml:340 refuses without the repository password (issue #339)
            + "findstr /B /C:\"dbPassword=\" \"%~dp0default_master.properties\" >nul 2>&1 || (echo"
            + " BUILD FAILED & echo validation.xml:340: Error: dbPassword property is not set &"
            + " exit /b 0)\r\n"
            + "if \"%1\"==\"pre-upgrade-test-pro\" (echo BUILD SUCCESSFUL & exit /b 0)\r\n"
            // 10.0's setup.xml asks for consent on stdin unless SKIP_UPGRADE_CONSENT=true
            // (ADR-0046)
            + "if \"%1\"==\"upgrade-minimal-pro\" findstr /B /C:\"SKIP_UPGRADE_CONSENT=true\""
            + " \"%~dp0default_master.properties\" >nul 2>&1 || (echo BUILD FAILED & echo"
            + " setup.xml:1403: unexpected end of stream while reading input & exit /b 0)\r\n"
            + "if not \"%1\"==\"upgrade-minimal-pro\" goto copy\r\n"
            + "set \"CTRL=%~dp0ctrl\"\r\n"
            + "set /a N=0\r\n"
            + ":count\r\n"
            + "set /a N+=1\r\n"
            + "if exist \"%CTRL%\\invoked.%N%\" goto count\r\n"
            + "echo %N% > \"%CTRL%\\invoked.%N%\"\r\n"
            + ":wait\r\n"
            + "if exist \"%CTRL%\\abort\" exit /b 1\r\n"
            + "if exist \"%CTRL%\\release.%N%\" goto copy\r\n"
            + "ping -n 2 127.0.0.1 >nul\r\n"
            + "goto wait\r\n"
            + ":copy\r\n"
            + "xcopy /E /Y /I /Q \""
            + webappNew.get()
            + "\" \""
            + target
            + "\" >nul\r\n"
            + "if errorlevel 1 exit /b 1\r\n"
            // GA review #76: Ant ends a successful build with this banner, and jrsctl needs it
            + "echo BUILD SUCCESSFUL\r\n"
            + "exit /b 0\r\n");
    write(
        buildomatic.resolve("js-ant.sh"),
        "#!/bin/sh\n"
            + "echo \"js-ant fake target=$1 JAVA_HOME=$JAVA_HOME\"\n"
            // bin/validation.xml:340 refuses without the repository password (issue #339)
            + "if ! grep -q '^dbPassword=' \"$(dirname \"$0\")/default_master.properties\""
            + " 2>/dev/null; then echo BUILD FAILED; echo 'validation.xml:340: Error: dbPassword"
            + " property is not set'; exit 0; fi\n"
            + "if [ \"$1\" = \"pre-upgrade-test-pro\" ]; then echo BUILD SUCCESSFUL; exit 0; fi\n"
            + "if [ \"$1\" = \"upgrade-minimal-pro\" ] && ! grep -q '^SKIP_UPGRADE_CONSENT=true'"
            + " \"$(dirname \"$0\")/default_master.properties\" 2>/dev/null; then\n"
            + "  echo BUILD FAILED; echo 'setup.xml:1403: unexpected end of stream while reading"
            + " input'; exit 0\n"
            + "fi\n"
            + "if [ \"$1\" = \"upgrade-minimal-pro\" ]; then\n"
            + "  C=\"$(dirname \"$0\")/ctrl\"; N=0\n"
            + "  while :; do N=$((N+1)); [ -e \"$C/invoked.$N\" ] || break; done\n"
            + "  echo \"$N\" > \"$C/invoked.$N\"\n"
            + "  while :; do\n"
            + "    [ -e \"$C/abort\" ] && exit 1\n"
            + "    [ -e \"$C/release.$N\" ] && break\n"
            + "    sleep 1\n"
            + "  done\n"
            + "fi\n"
            + "cp -R \""
            + webappNew.get()
            + "/.\" \""
            + target
            + "/\" || exit 1\n"
            + "echo BUILD SUCCESSFUL\n"
            + "exit 0\n");
    // The wrappers a real package ships, with the vendor's argument contract (ADR-0012):
    // js-upgrade-newdb refuses to run without an existing export file.
    write(
        buildomatic.resolve("js-upgrade-newdb.bat"),
        "@echo off\r\n"
            + "if \"%~1\"==\"test\" (call \"%~dp0js-ant.bat\" pre-upgrade-test-pro"
            + " -Dstrategy=standard & exit /b %errorlevel%)\r\n"
            + "if \"%~1\"==\"\" (echo JasperReports Server import file[path-to-file-and-filename]"
            + " expected as input & exit /b 1)\r\n"
            + "if not exist \"%~1\" (echo import file %~1 does not exist & exit /b 1)\r\n"
            + "call \"%~dp0js-ant.bat\" upgrade-minimal-pro -Dstrategy=standard"
            + " \"-DimportFile=%~1\"\r\n"
            + "exit /b %errorlevel%\r\n");
    write(
        buildomatic.resolve("js-upgrade-newdb.sh"),
        "#!/bin/sh\n"
            + "if [ \"$1\" = \"test\" ]; then exec \"$(dirname \"$0\")/js-ant.sh\""
            + " pre-upgrade-test-pro -Dstrategy=standard; fi\n"
            + "if [ -z \"$1\" ]; then echo \"JasperReports Server import file expected as"
            + " input\"; exit 1; fi\n"
            + "if [ ! -f \"$1\" ]; then echo \"import file $1 does not exist\"; exit 1; fi\n"
            + "exec \"$(dirname \"$0\")/js-ant.sh\" upgrade-minimal-pro -Dstrategy=standard"
            + " \"-DimportFile=$1\"\n");
    write(
        buildomatic.resolve("js-upgrade-samedb.bat"),
        "@echo off\r\n"
            + "call \"%~dp0js-ant.bat\" upgrade-minimal-pro -Dstrategy=inDatabase\r\n"
            + "exit /b %errorlevel%\r\n");
    write(
        buildomatic.resolve("js-upgrade-samedb.sh"),
        "#!/bin/sh\n"
            + "exec \"$(dirname \"$0\")/js-ant.sh\" upgrade-minimal-pro -Dstrategy=inDatabase\n");
  }

  private static Path fakePackage(Path pkg) throws IOException {
    Path webappNew = pkg.resolve("webapp-new");
    write(webappNew.resolve(MARKER), "upgraded to " + targetVersion);
    write(webappNew.resolve("version.txt"), targetVersion);
    Files.createDirectories(pkg.resolve("jasperserver-pro").resolve("WEB-INF").resolve("lib"));
    write(
        pkg.resolve("jasperserver-pro").resolve("WEB-INF").resolve("lib").resolve("lib.jar"),
        "lib");
    vendorScripts(pkg.resolve("buildomatic"), Optional.of(webappNew));
    Files.createDirectories(pkg.resolve("buildomatic").resolve("ctrl"));
    // issue #339, ADR-0064: the operator prepared the target's file with the repository password;
    // jrsctl keeps it (the config names no database.passwordRef) and the fake validation needs it
    write(pkg.resolve("buildomatic").resolve("default_master.properties"), TARGET_MASTER);
    return pkg;
  }

  /** The target package's own {@code default_master.properties}, as the operator left it. */
  private static final String TARGET_MASTER = "dbPassword=OperatorChosen\n";

  /** Picks the vendor JDK and, from its major version, the target version of the upgrade. */
  private static Path vendorJdk() throws Exception {
    if (!WINDOWS) {
      Path fake = tmp.resolve("jdk17");
      write(
          fake.resolve("bin").resolve("java"),
          "#!/bin/sh\necho 'openjdk version \"17.0.2\" 2022-01-18' 1>&2\nexit 0\n");
      Path fake11 = tmp.resolve("jdk11");
      write(
          fake11.resolve("bin").resolve("java"),
          "#!/bin/sh\necho 'openjdk version \"11.0.21\" 2023-10-17' 1>&2\nexit 0\n");
      targetVersion = "9.0.0";
      sourceJdk = Optional.of(fake11);
      return fake;
    }
    List<Path> candidates = new ArrayList<>();
    for (String env : List.of("JRSCTL_VENDOR_JDK", "JAVA_HOME_17_X64", "JAVA_HOME_11_X64")) {
      String v = System.getenv(env);
      if (v != null && !v.isBlank()) {
        candidates.add(Path.of(v));
      }
    }
    for (String root :
        List.of(
            "C:\\Program Files\\Java",
            "C:\\Program Files\\Microsoft",
            "C:\\Program Files\\Eclipse Adoptium",
            "C:\\Program Files\\Amazon Corretto",
            "C:\\Program Files\\Zulu",
            "C:\\")) {
      Path dir = Path.of(root);
      if (!Files.isDirectory(dir)) {
        continue;
      }
      try (DirectoryStream<Path> children = Files.newDirectoryStream(dir, "*jdk*")) {
        for (Path child : children) {
          candidates.add(child);
        }
      }
    }
    Optional<Path> jdk17 = Optional.empty();
    Optional<Path> jdk11 = Optional.empty();
    for (Path candidate : candidates) {
      Optional<Integer> major = javaMajor(candidate);
      if (major.isEmpty()) {
        continue;
      }
      if (major.get() == 17 && jdk17.isEmpty()) {
        jdk17 = Optional.of(candidate);
      }
      if (major.get() == 11 && jdk11.isEmpty()) {
        jdk11 = Optional.of(candidate);
      }
    }
    // issue #338, ADR-0065: a 9.0.0 target runs on 17, but the installed 8.2.0's export and
    // rollback tools need 8 or 11, so the 17 path needs an 11 beside it as vendor.sourceJavaHome
    if (jdk17.isPresent() && jdk11.isPresent()) {
      targetVersion = "9.0.0";
      sourceJdk = jdk11;
      return jdk17.get();
    }
    if (jdk11.isPresent()) {
      targetVersion = "8.3.0";
      return jdk11.get();
    }
    Assumptions.abort(
        "no JDK 11 found for the vendor Java check: the installed 8.2.0's tools need one, as the"
            + " vendor JDK or (beside a JDK 17) as vendor.sourceJavaHome; install one, or set"
            + " JRSCTL_VENDOR_JDK or JAVA_HOME_11_X64 to it");
    throw new IllegalStateException("unreachable");
  }

  private static Optional<Integer> javaMajor(Path javaHome) {
    Path java = javaHome.resolve("bin").resolve("java.exe");
    if (!Files.isRegularFile(java)) {
      return Optional.empty();
    }
    try {
      Process p = new ProcessBuilder(java.toString(), "-version").redirectErrorStream(true).start();
      String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      p.waitFor(30, TimeUnit.SECONDS);
      Matcher m = BANNER.matcher(out);
      if (!m.find()) {
        return Optional.empty();
      }
      int major = Integer.parseInt(m.group(1));
      return Optional.of(major == 1 && m.group(2) != null ? Integer.parseInt(m.group(2)) : major);
    } catch (IOException | InterruptedException e) {
      return Optional.empty();
    }
  }

  private static Cli.Result jrsctl(String... args) throws Exception {
    // --ascii as well as --no-color: since review 3.5 the two are separate decisions, so a
    // UTF-8 terminal without colour still gets the tick glyphs. Assertions on the words need
    // to ask for the words.
    String[] all = new String[args.length + 4];
    System.arraycopy(args, 0, all, 0, args.length);
    all[args.length] = "--home";
    all[args.length + 1] = home.toString();
    all[args.length + 2] = "--no-color";
    all[args.length + 3] = "--ascii";
    return cli.run(all);
  }

  // ---------------------------------------------------------------- cases

  // ---------------------------------------------------------------- scenarios

  private static String[] upgradeArgs() {
    return new String[] {
      "upgrade",
      "--to",
      targetVersion,
      "--package",
      pkg.toString(),
      "--db-backup-confirmed",
      "--yes"
    };
  }

  @Test
  void crash_during_the_vendor_upgrade_leaves_a_pending_run_that_blocks_mutations()
      throws Exception {
    freshScenario();

    String runId = crashMidUpgrade(1, start(upgradeArgs()));

    assertThat(terminalState(runId)).isEqualTo("PENDING");
    assertThat(lastState(runId, UPGRADE_STEP)).isEqualTo("RUNNING");
    assertThat(webapp.resolve(MARKER)).as("the vendor copy had not happened").doesNotExist();
    Cli.Result blocked = jrsctl(upgradeArgs());
    blocked.assertExit(8);
    assertThat(blocked.stderr())
        .contains("jrsctl runs recover " + runId + " --resume")
        .contains("jrsctl runs recover " + runId + " --rollback");
    assertThat(lockIsFree(home.resolve("runs.lock"))).isTrue();
  }

  /**
   * The vendor upgrade is the one step that cannot be repeated: the script may already have
   * migrated or dropped and recreated the repository database. A run killed inside it is therefore
   * closed as failed on resume (exit 4) without running the script again, and nothing is rolled
   * back on the operator's behalf; the attempt marker stays as evidence.
   */
  @Test
  void resume_after_the_crash_refuses_to_repeat_the_vendor_upgrade() throws Exception {
    freshScenario();
    String runId = crashMidUpgrade(1, start(upgradeArgs()));

    Cli.Result resumed = jrsctl("runs", "recover", runId, "--resume");

    assertThat(resumed.exitCode()).as(resumed.stdout() + resumed.stderr()).isEqualTo(4);
    assertThat(resumed.stdout()).contains("never reported back").contains("cannot be resumed");
    assertThat(terminalState(runId)).isEqualTo("FAILED");
    assertThat(ctrl.resolve("invoked.2")).as("the script was not started again").doesNotExist();
    assertThat(home.resolve("runs").resolve(runId).resolve("run-vendor-upgrade.attempted"))
        .exists();
    assertThat(webapp.resolve(MARKER)).doesNotExist();
    assertThat(pendingRuns()).isEmpty();
  }

  @Test
  void rollback_after_the_crash_restores_the_webapp_from_the_backup() throws Exception {
    freshScenario();
    String runId = crashMidUpgrade(1, start(upgradeArgs()));

    Cli.Result rolled = jrsctl("runs", "recover", runId, "--rollback");

    assertThat(rolled.exitCode()).as(rolled.stdout() + rolled.stderr()).isEqualTo(3);
    assertThat(rolled.stdout()).contains("webapp restored from");
    assertThat(webapp.resolve(MARKER)).doesNotExist();
    assertThat(webapp.resolve("version.txt")).hasContent("8.2.0");
    assertThat(pendingRuns()).isEmpty();
  }

  // ---------------------------------------------------------------- helpers

  private static Cli.Running start(String... args) throws IOException {
    return cli.start(withGlobals(args));
  }

  private static String[] withGlobals(String... args) {
    List<String> all = new ArrayList<>(List.of(args));
    all.addAll(List.of("--home", home.toString(), "--no-color", "--ascii"));
    return all.toArray(String[]::new);
  }

  /** Waits until the vendor script's invocation n began and the journal says RUNNING; kills. */
  private static String crashMidUpgrade(int invocation, Cli.Running running) throws Exception {
    Path marker = ctrl.resolve("invoked." + invocation);
    waitUntil(
        "js-ant upgrade invocation " + invocation + " (jrsctl alive=" + running.alive() + ")",
        STEP_TIMEOUT,
        () -> Files.exists(marker));
    waitUntil(
        "a pending run with " + UPGRADE_STEP + " RUNNING",
        STEP_TIMEOUT,
        () ->
            !pendingRuns().isEmpty()
                && runningCount(pendingRuns().get(0), UPGRADE_STEP) >= invocation);
    String runId = pendingRuns().get(0);
    assertThat(running.alive()).as("jrsctl still blocked in " + UPGRADE_STEP).isTrue();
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

  private static List<String> pendingRuns() throws Exception {
    Cli.Result list = jrsctl("runs", "list", "--json");
    List<String> ids = new ArrayList<>();
    if (list.exitCode() == 0) {
      for (JsonNode row : JSON.readTree(list.stdout())) {
        if (row.path("pending").asBoolean(false)) {
          ids.add(row.get("runId").asText());
        }
      }
    }
    return ids;
  }

  private static String terminalState(String runId) throws Exception {
    for (JsonNode row : JSON.readTree(jrsctl("runs", "list", "--json").stdout())) {
      if (row.get("runId").asText().equals(runId)) {
        JsonNode state = row.path("terminalState");
        return state.isMissingNode() || state.isNull() ? "PENDING" : state.asText();
      }
    }
    throw new AssertionError("run " + runId + " not listed");
  }

  private static List<JsonNode> transitions(String runId) throws Exception {
    Cli.Result show = jrsctl("runs", "show", runId, "--json");
    List<JsonNode> rows = new ArrayList<>();
    if (show.exitCode() == 0) {
      JSON.readTree(show.stdout()).path("transitions").forEach(rows::add);
    }
    return rows;
  }

  private static long runningCount(String runId, String step) throws Exception {
    return transitions(runId).stream()
        .filter(t -> t.path("stepId").asText().endsWith(step))
        .filter(t -> t.path("toState").asText().equals("RUNNING"))
        .count();
  }

  private static String lastState(String runId, String step) throws Exception {
    String last = "";
    for (JsonNode t : transitions(runId)) {
      if (t.path("stepId").asText().endsWith(step)) {
        last = t.path("toState").asText();
      }
    }
    return last;
  }
}
