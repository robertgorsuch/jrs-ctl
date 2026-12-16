package com.jaspersoft.jrsctl.jrs.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** GHSA-vgrp group 61: a keystore rollback puts the file back with its own attributes. */
class ImportSourceKeystoreRestoreTest {

  @TempDir Path tmp;

  @Test
  void should_put_the_bytes_back_and_leave_nothing_beside_the_original_when_restoring()
      throws IOException {
    Path backup = Files.writeString(tmp.resolve("backup.jrsks"), "old", StandardCharsets.UTF_8);
    Path original =
        Files.writeString(
            Files.createDirectories(tmp.resolve("home")).resolve(".jrsks"),
            "imported",
            StandardCharsets.UTF_8);

    ImportSourceKeystore.restoreWithAttributes(backup, original);
    ImportSourceKeystore.restoreWithAttributes(backup, original);

    assertThat(original).hasContent("old");
    try (Stream<Path> listing = Files.list(original.getParent())) {
      assertThat(listing).containsExactly(original);
    }
  }

  @Test
  @EnabledOnOs(OS.LINUX)
  void should_restore_the_owner_only_mode_when_the_import_left_a_readable_keystore()
      throws IOException {
    Path original = Files.writeString(tmp.resolve(".jrsks"), "old", StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(original, PosixFilePermissions.fromString("rw-------"));
    Path backup = tmp.resolve("backup.jrsks");
    Files.copy(original, backup, StandardCopyOption.COPY_ATTRIBUTES);
    // the vendor import replaced the file with one readable by everyone
    Files.delete(original);
    Files.writeString(original, "imported", StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(original, PosixFilePermissions.fromString("rw-r--r--"));

    ImportSourceKeystore.restoreWithAttributes(backup, original);

    assertThat(original).hasContent("old");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(original)))
        .isEqualTo("rw-------");
  }
}
