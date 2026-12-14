package com.jaspersoft.jrsctl.core.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.jaspersoft.jrsctl.core.platform.TomcatProcessFinder.TomcatProcess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** GA review #49: a Tomcat under a symlinked install is still the Tomcat of that install. */
class TomcatProcessOwnershipTest {

  @Test
  void should_match_a_process_reporting_the_real_path_when_the_operator_names_a_link(
      @TempDir Path tmp) throws IOException {
    Path real = Files.createDirectories(tmp.resolve("real-install"));
    Path link = tmp.resolve("link-install");
    try {
      Files.createSymbolicLink(link, real);
    } catch (IOException | UnsupportedOperationException e) {
      assumeTrue(false, "symbolic links are not available here: " + e);
    }
    TomcatProcess process = FakeTomcatProcessFinder.tomcatUnder(real.toRealPath());

    assertThat(process.belongsTo(link)).isTrue();
  }

  @Test
  void should_match_a_process_reporting_a_link_when_the_operator_names_the_real_path(
      @TempDir Path tmp) throws IOException {
    Path real = Files.createDirectories(tmp.resolve("real-install"));
    Path link = tmp.resolve("link-install");
    try {
      Files.createSymbolicLink(link, real);
    } catch (IOException | UnsupportedOperationException e) {
      assumeTrue(false, "symbolic links are not available here: " + e);
    }
    Files.createDirectories(real.resolve("apache-tomcat"));
    TomcatProcess process = FakeTomcatProcessFinder.tomcatUnder(link);

    assertThat(process.belongsTo(real.toRealPath())).isTrue();
  }

  @Test
  void should_not_match_a_sibling_install(@TempDir Path tmp) throws IOException {
    Path a = Files.createDirectories(tmp.resolve("a"));
    Path b = Files.createDirectories(tmp.resolve("b"));

    assertThat(FakeTomcatProcessFinder.tomcatUnder(a).belongsTo(b)).isFalse();
  }
}
