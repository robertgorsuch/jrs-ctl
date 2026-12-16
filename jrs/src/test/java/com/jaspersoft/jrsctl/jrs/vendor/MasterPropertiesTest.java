package com.jaspersoft.jrsctl.jrs.vendor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class MasterPropertiesTest {

  private static final String ORIGINAL =
      "# vendor file\nappServerType=tomcat\ndbType=postgresql\ndbPassword=keep-me\n";

  @TempDir Path tmp;
  private Path buildomatic;
  private Path runDir;
  private Path file;

  @BeforeEach
  void setUp() throws IOException {
    buildomatic = tmp.resolve("buildomatic");
    Files.createDirectories(buildomatic);
    runDir = tmp.resolve("runs").resolve("r-1");
    file = buildomatic.resolve(Buildomatic.MASTER_PROPERTIES);
  }

  @Test
  void should_backup_append_overrides_and_restore_when_file_exists() throws IOException {
    Files.writeString(file, ORIGINAL, StandardCharsets.ISO_8859_1);

    MasterProperties.Staged staged =
        MasterProperties.stage(
            buildomatic, Map.of("dbHost", "db.example", "js.path", "C:\\jrs"), runDir);

    assertThat(staged.backup()).contains(MasterProperties.backupFor(runDir));
    assertThat(Files.readString(staged.backup().get(), StandardCharsets.ISO_8859_1))
        .isEqualTo(ORIGINAL);
    String content = Files.readString(file, StandardCharsets.ISO_8859_1);
    assertThat(content).startsWith(ORIGINAL).contains(MasterProperties.OVERRIDE_HEADER);
    Map<String, String> parsed = BuildomaticLocator.parseMasterProperties(file);
    assertThat(parsed)
        .containsEntry("dbHost", "db.example")
        .containsEntry("js.path", "C:\\jrs")
        .containsEntry("appServerType", "tomcat")
        .doesNotContainKey("dbPassword");
    assertThat(content).contains("dbPassword=keep-me");

    MasterProperties.restore(buildomatic, runDir);

    assertThat(Files.readString(file, StandardCharsets.ISO_8859_1)).isEqualTo(ORIGINAL);
    assertThat(Files.exists(MasterProperties.backupFor(runDir))).isFalse();
  }

  /** GHSA-vgrp group 67: a failed stage leaves no password-bearing temp file behind. */
  @Test
  void should_leave_no_temp_file_when_staging_fails() throws IOException {
    Files.createDirectories(file.resolve("child"));

    assertThatThrownBy(
            () ->
                MasterProperties.stage(
                    buildomatic,
                    Map.of("dbHost", "db.example"),
                    Map.of("dbPassword", "s3cret".toCharArray()),
                    runDir))
        .isInstanceOf(IOException.class);

    assertThat(buildomatic.resolve(Buildomatic.MASTER_PROPERTIES + ".jrsctl-tmp")).doesNotExist();
  }

  /** GHSA-vgrp group 67: the staged file keeps the original's mode; a new one is owner-only. */
  @Test
  @EnabledOnOs(OS.LINUX)
  void should_keep_the_original_mode_or_be_owner_only_when_staging() throws IOException {
    Files.writeString(file, ORIGINAL, StandardCharsets.ISO_8859_1);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r-----"));

    MasterProperties.stage(buildomatic, Map.of("dbHost", "db.example"), runDir);

    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        .isEqualTo("r--r-----");
    assertThat(Files.readString(file, StandardCharsets.ISO_8859_1)).contains("dbHost=db.example");

    MasterProperties.restore(buildomatic, runDir);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
    Files.delete(file);
    MasterProperties.stage(buildomatic, Map.of("dbType", "mysql"), tmp.resolve("runs/r-2"));

    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        .isEqualTo("rw-------");
  }

  @Test
  void should_create_and_then_delete_file_when_no_previous_file() throws IOException {
    MasterProperties.Staged staged =
        MasterProperties.stage(buildomatic, Map.of("dbType", "mysql"), runDir);

    assertThat(staged.backup()).isEmpty();
    assertThat(Files.exists(MasterProperties.backupFor(runDir))).isFalse();
    assertThat(BuildomaticLocator.parseMasterProperties(file)).containsEntry("dbType", "mysql");

    MasterProperties.restore(buildomatic, runDir);

    assertThat(Files.exists(file)).isFalse();
  }

  @Test
  void should_keep_pristine_backup_when_staged_twice() throws IOException {
    Files.writeString(file, ORIGINAL, StandardCharsets.ISO_8859_1);

    MasterProperties.stage(buildomatic, Map.of("first", "1"), runDir);
    MasterProperties.stage(buildomatic, Map.of("second", "2"), runDir);

    assertThat(Files.readString(MasterProperties.backupFor(runDir), StandardCharsets.ISO_8859_1))
        .isEqualTo(ORIGINAL);
    Map<String, String> parsed = BuildomaticLocator.parseMasterProperties(file);
    assertThat(parsed).containsEntry("second", "2").doesNotContainKey("first");

    MasterProperties.restore(buildomatic, runDir);

    assertThat(Files.readString(file, StandardCharsets.ISO_8859_1)).isEqualTo(ORIGINAL);
  }

  /**
   * GHSA-vg6x group 154: a fresh package staged by a run that lost its backup (resume in a new run
   * directory) must not have jrsctl's own file, passwords included, kept as the "original".
   */
  @Test
  void should_not_back_up_jrsctls_own_file_as_the_original_when_restaging() throws IOException {
    MasterProperties.stage(
        buildomatic,
        Map.of("dbType", "mysql"),
        Map.of("dbPassword", "s3cret".toCharArray()),
        runDir);
    Path otherRun = tmp.resolve("runs").resolve("r-2");

    MasterProperties.stage(
        buildomatic,
        Map.of("dbType", "mysql"),
        Map.of("dbPassword", "s3cret".toCharArray()),
        otherRun);
    MasterProperties.restore(buildomatic, otherRun);

    assertThat(file).doesNotExist();
    assertThat(MasterProperties.backupFor(otherRun)).doesNotExist();
  }

  /** The same with a vendor original: only the vendor's part is kept and put back. */
  @Test
  void should_back_up_only_the_vendor_part_when_restaging_a_staged_original() throws IOException {
    Files.writeString(file, ORIGINAL, StandardCharsets.ISO_8859_1);
    MasterProperties.stage(
        buildomatic, Map.of("dbHost", "h"), Map.of("dbPassword", "s3cret".toCharArray()), runDir);
    Path otherRun = tmp.resolve("runs").resolve("r-2");

    MasterProperties.stage(buildomatic, Map.of("dbHost", "h2"), otherRun);
    MasterProperties.restore(buildomatic, otherRun);

    assertThat(Files.readString(file, StandardCharsets.ISO_8859_1))
        .isEqualTo(ORIGINAL.replace("\n", System.lineSeparator()))
        .doesNotContain("s3cret");
  }

  /** GHSA-vg6x group 165: only jrsctl's own entry goes; the vendor's part is never touched. */
  @Test
  void should_remove_only_jrsctls_own_entries_when_removing_staged_keys() throws IOException {
    Files.writeString(file, "a.keypass=vendor-own\n", StandardCharsets.ISO_8859_1);
    MasterProperties.stage(
        buildomatic,
        Map.of("a.keyalias", "k"),
        Map.of("a.keypass", "s3cret".toCharArray()),
        runDir);

    assertThat(MasterProperties.removeStagedKeys(file, java.util.Set.of("a.keypass"))).isEqualTo(1);
    assertThat(MasterProperties.removeStagedKeys(file, java.util.Set.of("a.keypass"))).isZero();

    String content = Files.readString(file, StandardCharsets.ISO_8859_1);
    assertThat(content).contains("a.keypass=vendor-own").contains("a.keyalias=k");
    assertThat(content).doesNotContain("s3cret");
    assertThat(buildomatic.resolve(Buildomatic.MASTER_PROPERTIES + ".jrsctl-scrub")).doesNotExist();
  }

  @Test
  void should_leave_the_restored_original_alone_when_restored_twice() throws IOException {
    Files.writeString(file, ORIGINAL, StandardCharsets.ISO_8859_1);
    MasterProperties.stage(buildomatic, Map.of("dbHost", "h"), runDir);

    MasterProperties.restore(buildomatic, runDir);
    MasterProperties.restore(buildomatic, runDir);

    assertThat(Files.readString(file, StandardCharsets.ISO_8859_1)).isEqualTo(ORIGINAL);
    assertThat(MasterProperties.isStaged(file)).isFalse();
  }

  @Test
  void should_stay_absent_when_restored_twice_without_a_previous_file() throws IOException {
    MasterProperties.stage(buildomatic, Map.of("dbHost", "h"), runDir);
    assertThat(MasterProperties.isStaged(file)).isTrue();

    MasterProperties.restore(buildomatic, runDir);
    MasterProperties.restore(buildomatic, runDir);

    assertThat(Files.exists(file)).isFalse();
  }

  @Test
  void should_only_write_password_keys_when_caller_passes_them() throws IOException {
    MasterProperties.stage(buildomatic, Map.of("dbHost", "h"), runDir);
    String withoutPass = Files.readString(file, StandardCharsets.ISO_8859_1);
    MasterProperties.restore(buildomatic, runDir);
    MasterProperties.stage(buildomatic, Map.of("dbPassword", "explicit"), runDir);
    String withPass = Files.readString(file, StandardCharsets.ISO_8859_1);

    assertThat(withoutPass.toLowerCase(java.util.Locale.ROOT)).doesNotContain("pass");
    assertThat(withPass).contains("dbPassword=explicit");
    assertThat(MasterProperties.isPasswordKey("dbPassword")).isTrue();
    assertThat(MasterProperties.isPasswordKey("dbHost")).isFalse();
  }

  /**
   * Review finding 10: a secret is written from its char[] with the escaping Properties applies, so
   * the vendor scripts read back exactly what was resolved, and the result keeps no copy.
   */
  @Test
  void should_write_a_secret_from_its_chars_so_that_properties_read_it_back_exactly()
      throws IOException {
    String value = " p=ss:w#rd!\\x\té中 ";
    char[] secret = value.toCharArray();

    MasterProperties.Staged staged =
        MasterProperties.stage(
            buildomatic, Map.of("dbHost", "h"), Map.of("key pass", secret), runDir);

    Properties read = new Properties();
    try (InputStream in = Files.newInputStream(file)) {
      read.load(in);
    }
    assertThat(read.getProperty("key pass")).isEqualTo(value);
    assertThat(read.getProperty("dbHost")).isEqualTo("h");
    assertThat(staged.overrides()).containsOnlyKeys("dbHost");
    assertThat(secret).as("the caller's array is left as it was").isEqualTo(value.toCharArray());
  }

  @Test
  void should_refuse_a_key_that_is_both_an_override_and_a_secret() {
    assertThatThrownBy(
            () ->
                MasterProperties.stage(
                    buildomatic,
                    Map.of("dbPassword", "plain"),
                    Map.of("dbPassword", "secret".toCharArray()),
                    runDir))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("dbPassword");
  }
}
