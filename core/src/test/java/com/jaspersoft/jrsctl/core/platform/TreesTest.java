package com.jaspersoft.jrsctl.core.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class TreesTest {

  @TempDir Path tmp;

  @Test
  void should_delete_a_tree_and_ignore_a_missing_one() throws IOException {
    Path root = Files.createDirectories(tmp.resolve("tree/sub"));
    Files.writeString(root.resolve("a.txt"), "a", StandardCharsets.UTF_8);
    Files.writeString(root.getParent().resolve("b.txt"), "b", StandardCharsets.UTF_8);

    Trees.deleteRecursively(root.getParent());
    Trees.deleteRecursively(root.getParent());

    assertThat(root.getParent()).doesNotExist();
  }

  /**
   * Review finding 1.19: Windows refuses to delete a file carrying the read-only attribute, which
   * vendor archives set on some files, so a staging or snapshot tree could never be removed. The
   * attribute is cleared and the delete retried.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_delete_a_read_only_file_when_deleting_a_tree_on_windows() throws IOException {
    Path root = Files.createDirectories(tmp.resolve("tree/lib"));
    Path jar = Files.writeString(root.resolve("vendor.jar"), "bytes", StandardCharsets.UTF_8);
    Files.setAttribute(jar, "dos:readonly", true);

    Trees.deleteRecursively(root.getParent());

    assertThat(root.getParent()).doesNotExist();
  }

  /**
   * GHSA-qm83 group 47: a junction inside a tree being cleaned up points at a folder outside it.
   * Only the junction goes; the folder it points at keeps its files.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_remove_a_junction_without_emptying_its_target_when_deleting_a_tree()
      throws Exception {
    Path outside = Files.createDirectories(tmp.resolve("outside"));
    Path precious = Files.writeString(outside.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
    Path root = Files.createDirectories(tmp.resolve("tree/sub"));
    junction(root.resolve("link"), outside);

    Trees.deleteRecursively(root.getParent());

    assertThat(root.getParent()).doesNotExist();
    assertThat(precious).hasContent("keep");
  }

  /** The same when the root itself is a junction: the link goes, its target is untouched. */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_remove_only_the_link_when_the_root_is_a_junction() throws Exception {
    Path outside = Files.createDirectories(tmp.resolve("outside"));
    Path precious = Files.writeString(outside.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
    Path link = tmp.resolve("staging");
    junction(link, outside);

    Trees.deleteRecursively(link);

    assertThat(link).doesNotExist();
    assertThat(precious).hasContent("keep");
  }

  private static void junction(Path link, Path target) throws Exception {
    Process p =
        new ProcessBuilder(
                List.of(
                    WindowsTools.path("cmd.exe"),
                    "/c",
                    "mklink",
                    "/J",
                    link.toString(),
                    target.toString()))
            .redirectErrorStream(true)
            .start();
    p.getInputStream().readAllBytes();
    assertThat(p.waitFor(30, TimeUnit.SECONDS)).isTrue();
    assertThat(p.exitValue()).isZero();
    assertThat(Files.isDirectory(link)).isTrue();
  }
}
