package com.jaspersoft.jrsctl.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.platform.FileOps;
import com.jaspersoft.jrsctl.core.platform.OperatorPrompt;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.platform.Platforms;
import com.jaspersoft.jrsctl.core.platform.ProcessRunner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Issue #50: the Windows home jrsctl creates is private to its owner, and so is what it holds. */
@EnabledOnOs(OS.WINDOWS)
class BootstrapHomeTest {

  private final Platform platform = Platforms.detect(OperatorPrompt.nonInteractive());

  @Test
  void should_create_a_protected_owner_only_home_when_none_exists(@TempDir Path dir)
      throws IOException {
    JrsctlHome home = new JrsctlHome(dir.resolve("jrsctl"));

    Bootstrap.createHome(platform, home);
    Path file = Files.writeString(home.root().resolve("state.db"), "x", StandardCharsets.UTF_8);
    Path nested = Files.createDirectories(home.snapshots().resolve("r-1"));

    assertThat(icacls(home.root())).noneMatch(line -> line.contains("(I)"));
    assertThat(platform.files().isOwnerOnly(home.root())).isTrue();
    assertThat(platform.files().isOwnerOnly(file)).isTrue();
    assertThat(platform.files().isOwnerOnly(nested)).isTrue();
  }

  /** GA review blocker 2: logback creates {@code <home>/logs} before Bootstrap sees the home. */
  @Test
  void should_harden_a_home_the_log_file_created_first_when_it_was_missing_at_start(
      @TempDir Path dir) throws IOException {
    Path root = dir.resolve("jrsctl");
    LogFile.configure(new String[] {"--home", root.toString()}, Map.of());
    Files.createDirectories(root.resolve("logs"));

    Bootstrap.createHome(platform, new JrsctlHome(root));

    assertThat(platform.files().isOwnerOnly(root)).isTrue();
    assertThat(icacls(root)).noneMatch(line -> line.contains("(I)"));
  }

  @Test
  void should_leave_an_existing_home_alone_when_it_already_exists(@TempDir Path dir)
      throws IOException {
    Path root = Files.createDirectories(dir.resolve("existing"));
    FileOps.Permissions before = platform.files().capturePermissions(root);

    Bootstrap.createHome(platform, new JrsctlHome(root));

    assertThat(platform.files().capturePermissions(root)).isEqualTo(before);
  }

  /**
   * GHSA-prvv group 52: an existing home that the Users group (or anyone else) may write to is
   * refused with exit 2 before anything is read from it; the same for keys/trusted.
   */
  @Test
  void should_refuse_an_existing_home_that_others_can_write_to(@TempDir Path dir)
      throws IOException {
    Path root = Files.createDirectories(dir.resolve("shared"));
    Bootstrap.createHome(platform, new JrsctlHome(root));
    grantUsersWrite(root);

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> Bootstrap.createHome(platform, new JrsctlHome(root)))
        .isInstanceOf(com.jaspersoft.jrsctl.core.config.ConfigException.class)
        .hasMessageContaining("can be written by accounts other than its owner");

    Path other = Files.createDirectories(dir.resolve("other"));
    JrsctlHome home = new JrsctlHome(other);
    Files.createDirectories(home.trustedKeys());
    grantUsersWrite(home.trustedKeys());
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> Bootstrap.createHome(platform, home))
        .hasMessageContaining(home.trustedKeys().toAbsolutePath().toString());
  }

  /**
   * #531: the refusal names {@code jrsctl home harden}, and its manual alternative grants the
   * folder's owner (the account the check accepts) with every argument quoted, so cmd and
   * PowerShell run it alike; it no longer grants {@code %USERNAME%}.
   */
  @Test
  void should_name_home_harden_and_the_folder_owner_when_it_refuses_a_home(@TempDir Path dir)
      throws IOException {
    Path root = Files.createDirectories(dir.resolve("shared"));
    Bootstrap.createHome(platform, new JrsctlHome(root));
    grantUsersWrite(root);
    String owner = platform.files().capturePermissions(root).owner();

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> Bootstrap.createHome(platform, new JrsctlHome(root)))
        .isInstanceOfSatisfying(
            com.jaspersoft.jrsctl.core.config.ConfigException.class,
            e ->
                assertThat(e.remediation())
                    .contains("jrsctl home harden")
                    .contains("\"" + owner + ":(OI)(CI)F\"")
                    .contains("\"*S-1-5-18:(OI)(CI)F\"")
                    .contains("\"*S-1-5-32-544:(OI)(CI)F\"")
                    .contains("/remove:g \"*S-1-5-32-545\"")
                    .doesNotContain("%USERNAME%"));
  }

  /**
   * #531: a home that the Users group may write to, with a keys/trusted folder that has its own
   * "Users may write" entry, is made owner-only by {@code home harden} and then accepted.
   */
  @Test
  void should_accept_a_refused_home_again_after_it_is_hardened(@TempDir Path dir)
      throws IOException {
    Path root = Files.createDirectories(dir.resolve("shared"));
    JrsctlHome home = new JrsctlHome(root);
    Files.createDirectories(home.trustedKeys());
    grantUsersWrite(root);
    grantUsersWrite(home.trustedKeys());
    assertThat(platform.files().isWritableByOthers(root)).isTrue();

    InitCommandTest.Run harden = InitCommandTest.run("home", "harden", "--home", root.toString());

    assertThat(harden.code()).as(harden.out() + harden.err()).isZero();
    assertThat(harden.out()).contains("is now private to its owner");
    assertThat(platform.files().isWritableByOthers(root)).isFalse();
    assertThat(platform.files().isWritableByOthers(home.trustedKeys())).isFalse();
    assertThat(icacls(root)).noneMatch(line -> line.contains("(I)"));
    Bootstrap.createHome(platform, home);
  }

  /** Adds an explicit "Users may write" entry, by the group's well-known SID. */
  private void grantUsersWrite(Path path) {
    ProcessRunner.Result result =
        platform
            .processes()
            .run(
                new ProcessRunner.Request(
                    List.of("icacls", path.toString(), "/grant", "*S-1-5-32-545:(W)"),
                    Optional.empty(),
                    Map.of(),
                    Duration.ofSeconds(30)),
                line -> {});
    assertThat(result.ok()).isTrue();
  }

  /** {@code icacls} marks inherited entries with {@code (I)}. */
  private List<String> icacls(Path path) {
    List<String> lines = new ArrayList<>();
    platform
        .processes()
        .run(
            new ProcessRunner.Request(
                List.of("icacls", path.toString()),
                Optional.empty(),
                Map.of(),
                Duration.ofSeconds(20)),
            l -> lines.add(l.text()));
    return lines;
  }
}
