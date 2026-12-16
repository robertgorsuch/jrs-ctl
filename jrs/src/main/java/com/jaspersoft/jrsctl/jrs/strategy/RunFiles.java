package com.jaspersoft.jrsctl.jrs.strategy;

import com.jaspersoft.jrsctl.core.engine.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * Small run-scoped files under {@code $JRSCTL_HOME/runs/<runId>} that make steps idempotent across
 * a crash: the export/import task handle, the "we stopped the service" marker, the keystore backup
 * manifest. Invariant: writes go through a temp file and an atomic move so a reader never sees a
 * half-written value; a missing file reads as empty, never as an error.
 */
final class RunFiles {

  static final String EXPORT_HANDLE = "export-handle.txt";
  static final String IMPORT_HANDLE = "import-handle.txt";
  static final String IMPORT_STARTED = "import-started.txt";
  static final String JS_IMPORT_STARTED = "js-import-started.txt";
  static final String IMPORT_SETTLED = "import-settled.txt";

  private RunFiles() {}

  static Path in(Context ctx, String name) {
    return ctx.home().runDir(ctx.runId()).resolve(name);
  }

  static Optional<String> read(Path file) throws IOException {
    if (!Files.isRegularFile(file)) {
      return Optional.empty();
    }
    String text = Files.readString(file, StandardCharsets.UTF_8).strip();
    return text.isEmpty() ? Optional.empty() : Optional.of(text);
  }

  static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
    Files.writeString(tmp, text, StandardCharsets.UTF_8);
    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
  }

  static void delete(Path file) throws IOException {
    Files.deleteIfExists(file);
  }

  /** Renames {@code source} onto {@code target}, replacing it; atomic where the volume allows. */
  static void replace(Path source, Path target) throws IOException {
    Files.deleteIfExists(target);
    try {
      Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /**
   * Called before this run writes {@code target}: moves a file that is already there into the run
   * directory (once) and records that the run is about to write, so {@link #undoWrite} can put the
   * earlier file back, and deletes only what this run created (GA review group 20).
   */
  static void keepPrevious(Context ctx, String tag, Path target) throws IOException {
    Path previous = in(ctx, "previous-" + tag);
    Files.createDirectories(previous.getParent());
    // a repeated execute finds this run's own earlier output; only a file the run did not write
    // is "previous"
    if (Files.isRegularFile(target)
        && !Files.exists(previous)
        && !Files.isRegularFile(in(ctx, "wrote-" + tag))) {
      Files.move(target, previous, StandardCopyOption.REPLACE_EXISTING);
    }
    write(in(ctx, "wrote-" + tag), "wrote");
  }

  /**
   * The compensation of a write after {@link #keepPrevious}: puts back the file the run found, or
   * deletes {@code target} when the run created it; leaves a file this run never touched alone.
   */
  static void undoWrite(Context ctx, String tag, Path target) throws IOException {
    Path previous = in(ctx, "previous-" + tag);
    Path wrote = in(ctx, "wrote-" + tag);
    if (Files.isRegularFile(previous)) {
      replace(previous, target);
    } else if (Files.isRegularFile(wrote)) {
      Files.deleteIfExists(target);
    }
    Files.deleteIfExists(wrote);
  }

  /** {@code <file>.part}: where a download or export is written before the final rename. */
  static Path partOf(Path file) {
    return file.resolveSibling(file.getFileName() + ".part");
  }
}
