package com.jaspersoft.jrsctl.ops.upgrade;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.secrets.SecretRef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Where one upgrade run keeps its rollback-point-B artefacts under {@code snapshots/<runId>/}: the
 * full export, the webapp and buildomatic archives, and the {@code SnapshotStore} entries for the
 * keystore and the configuration files. Invariant: every path is derived from the run id alone, so
 * a rollback plan built later from the same id finds the same files.
 */
record SnapshotSet(Path dir, Platform.OsFamily os) {

  static final String FULL_EXPORT = "full-export.zip";
  static final String KEYSTORE_STEP = "backup-keystore";
  static final String CONFIG_STEP = "backup-config";
  static final String ARCHIVES_DIR = "backup-webapp";
  static final String WEBAPP_ARCHIVE = "webapp";
  static final String BUILDOMATIC_ARCHIVE = "buildomatic";
  static final String MANIFEST = "upgrade.json";
  static final String SHA_SUFFIX = ".sha256";
  static final String SKIPPED_SUFFIX = ".skipped";
  static final String EXTERNAL_RECORD = "full-export.external";
  static final String VENDOR_STARTED = "vendor-upgrade.started";

  SnapshotSet {
    Objects.requireNonNull(dir, "dir");
    Objects.requireNonNull(os, "os");
  }

  static SnapshotSet of(JrsctlHome home, String runId, Platform.OsFamily os) {
    return new SnapshotSet(home.snapshots().resolve(runId).toAbsolutePath().normalize(), os);
  }

  static Path placeholder(JrsctlHome home) {
    return home.snapshots().resolve("{runId}");
  }

  Path fullExport() {
    return dir.resolve(FULL_EXPORT);
  }

  /** Where {@code adopt-full-export} records an export taken elsewhere: its path, then its hash. */
  Path externalRecord() {
    return dir.resolve(EXTERNAL_RECORD);
  }

  /**
   * Written the moment the vendor script is launched and never removed, not even by the
   * compensation that restores point B: which script, and when. A database rollback (ADR-0029)
   * rebuilds nothing unless this says {@code js-upgrade-newdb} ran.
   */
  Path vendorStarted() {
    return dir.resolve(VENDOR_STARTED);
  }

  /** The vendor script named by {@link #vendorStarted()}, when it was written. */
  Optional<String> vendorScriptStarted() throws IOException {
    if (!Files.isRegularFile(vendorStarted())) {
      return Optional.empty();
    }
    for (String line : Files.readAllLines(vendorStarted(), StandardCharsets.UTF_8)) {
      if (!line.isBlank()) {
        String stripped = line.strip();
        int space = stripped.indexOf(' ');
        return Optional.of(space < 0 ? stripped : stripped.substring(0, space));
      }
    }
    return Optional.empty();
  }

  /** Prefixes the line of {@link #vendorStarted()} that names the version the run started from. */
  static final String FROM_PREFIX = "from ";

  /**
   * The version the run started from, as {@link #vendorStarted()} records it (issue #348); empty
   * for a marker without that line, such as one written before 2.9.
   */
  Optional<String> vendorStartedFrom() throws IOException {
    if (!Files.isRegularFile(vendorStarted())) {
      return Optional.empty();
    }
    for (String line : Files.readAllLines(vendorStarted(), StandardCharsets.UTF_8)) {
      String stripped = line.strip();
      if (stripped.startsWith(FROM_PREFIX) && stripped.length() > FROM_PREFIX.length()) {
        return Optional.of(stripped.substring(FROM_PREFIX.length()).strip());
      }
    }
    return Optional.empty();
  }

  /** Prefixes the record line naming the key the adopted export was encrypted with. */
  static final String KEY_ALIAS_LINE = "keyAlias=";

  /** Prefixes the record line naming where that key's password lives (a reference, not a value). */
  static final String KEY_PASSWORD_REF_LINE = "keyPasswordRef=";

  /**
   * An export adopted from outside the home (ADR-0028), as recorded: its path and SHA-256, then the
   * key alias and key-password reference it was adopted with, which {@code rollback
   * --restore-database} needs to import it again (GA review #79). A record written before those
   * lines existed reads as having neither.
   */
  record ExternalExport(
      Path path, String sha256, Optional<String> keyAlias, Optional<SecretRef> keyPassword) {
    ExternalExport {
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(sha256, "sha256");
      Objects.requireNonNull(keyAlias, "keyAlias");
      Objects.requireNonNull(keyPassword, "keyPassword");
    }

    /** The record's text: never a secret, only the reference to one. */
    String render() {
      StringBuilder out = new StringBuilder();
      out.append(path).append('\n').append(sha256).append('\n');
      keyAlias.ifPresent(a -> out.append(KEY_ALIAS_LINE).append(a).append('\n'));
      keyPassword.ifPresent(r -> out.append(KEY_PASSWORD_REF_LINE).append(r.render()).append('\n'));
      return out.toString();
    }
  }

  Optional<ExternalExport> externalExport() throws IOException {
    if (!Files.isRegularFile(externalRecord())) {
      return Optional.empty();
    }
    List<String> lines = Files.readAllLines(externalRecord(), StandardCharsets.UTF_8);
    if (lines.size() < 2 || lines.get(0).isBlank() || lines.get(1).isBlank()) {
      return Optional.empty();
    }
    Optional<String> alias = Optional.empty();
    Optional<SecretRef> password = Optional.empty();
    for (String line : lines.subList(2, lines.size())) {
      String l = line.strip();
      if (l.startsWith(KEY_ALIAS_LINE)) {
        alias = Optional.of(l.substring(KEY_ALIAS_LINE.length()));
      } else if (l.startsWith(KEY_PASSWORD_REF_LINE)) {
        try {
          password = Optional.of(SecretRef.parse(l.substring(KEY_PASSWORD_REF_LINE.length())));
        } catch (IllegalArgumentException e) {
          throw new IOException(externalRecord() + ": " + e.getMessage(), e);
        }
      }
    }
    return Optional.of(
        new ExternalExport(Path.of(lines.get(0).strip()), lines.get(1).strip(), alias, password));
  }

  /** The export js-upgrade-newdb consumes: the adopted one when recorded, else this run's own. */
  Path resolveFullExport() {
    try {
      return externalExport().map(ExternalExport::path).orElse(fullExport());
    } catch (IOException e) {
      return fullExport();
    }
  }

  Path archivesDir() {
    return dir.resolve(ARCHIVES_DIR);
  }

  Path webappArchive() {
    return archivesDir().resolve(WEBAPP_ARCHIVE + Archives.extension(os));
  }

  Path buildomaticArchive() {
    return archivesDir().resolve(BUILDOMATIC_ARCHIVE + Archives.extension(os));
  }

  Path manifest() {
    return dir.resolve(MANIFEST);
  }

  static Path shaFileFor(Path archive) {
    return archive.resolveSibling(archive.getFileName() + SHA_SUFFIX);
  }

  /**
   * The record of the files an archive left out (ADR-0044): one absolute path per line, present
   * only when {@code --skip-locked-files} left something out.
   */
  static Path skippedFileFor(Path archive) {
    return archive.resolveSibling(archive.getFileName() + SKIPPED_SUFFIX);
  }
}
