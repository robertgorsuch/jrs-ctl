package com.jaspersoft.jrsctl.jrs.vendor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Stages property overrides into {@code default_master.properties} of the buildomatic directory
 * being invoked and restores the original afterwards (spec §7.4, open question Q5 in §19).
 * Invariants: the pre-existing file is copied to {@code <runDir>/default_master.properties.bak}
 * before the first modification and that copy is never overwritten, so re-executing {@link #stage}
 * after a crash still rebuilds from the pristine original; overrides are appended after the
 * original content in {@link Properties} syntax (last key wins) so vendor comments and every
 * existing key, including passwords, survive untouched; jrsctl itself never adds a key whose name
 * contains {@code pass}, only keys the caller passed explicitly; {@link #restore} puts the backup
 * back or deletes the staged file when there was none, and is idempotent; all copies stream.
 */
public final class MasterProperties {

  public static final String BACKUP_NAME = Buildomatic.MASTER_PROPERTIES + ".bak";
  public static final String OVERRIDE_HEADER = "jrsctl overrides (restored after the run)";

  private MasterProperties() {}

  /** What {@link #stage} did; {@code backup} is present only when an original file existed. */
  public record Staged(Path file, Optional<Path> backup, Map<String, String> overrides) {
    public Staged {
      Objects.requireNonNull(file, "file");
      Objects.requireNonNull(backup, "backup");
      overrides = Map.copyOf(overrides);
    }
  }

  /** Path of the backup {@link #stage} takes for {@code runDir}. */
  public static Path backupFor(Path runDir) {
    return runDir.resolve(BACKUP_NAME);
  }

  /**
   * Writes {@code overrides} into {@code buildomaticDir/default_master.properties}, preserving the
   * original content. Keys containing {@code pass} are written only because the caller asked for
   * them; nothing here adds one.
   */
  public static Staged stage(Path buildomaticDir, Map<String, String> overrides, Path runDir)
      throws IOException {
    return stage(buildomaticDir, overrides, Map.of(), runDir);
  }

  /**
   * {@link #stage(Path, Map, Path)} plus {@code secrets}, written after the other overrides
   * straight from their {@code char[]} with the escaping {@link Properties#store} applies, so no
   * {@code String} copy of a secret is made (CLAUDE.md; review finding 10). The arrays are read,
   * never kept or cleared: the caller owns them. {@link Staged#overrides()} names the plain
   * overrides only.
   */
  public static Staged stage(
      Path buildomaticDir, Map<String, String> overrides, Map<String, char[]> secrets, Path runDir)
      throws IOException {
    Objects.requireNonNull(buildomaticDir, "buildomaticDir");
    Objects.requireNonNull(overrides, "overrides");
    Objects.requireNonNull(secrets, "secrets");
    Objects.requireNonNull(runDir, "runDir");
    for (Map.Entry<String, String> e : overrides.entrySet()) {
      if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
        throw new IllegalArgumentException("override keys and values must be non-blank");
      }
    }
    for (Map.Entry<String, char[]> e : secrets.entrySet()) {
      if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
        throw new IllegalArgumentException("secret keys and values must be non-blank");
      }
      if (overrides.containsKey(e.getKey())) {
        throw new IllegalArgumentException(e.getKey() + " is both an override and a secret");
      }
    }
    Path file = buildomaticDir.resolve(Buildomatic.MASTER_PROPERTIES);
    Path backup = backupFor(runDir);
    Files.createDirectories(runDir);
    // GHSA-vg6x group 154: a file that already carries jrsctl's header is jrsctl's own (a resumed
    // run whose backup went with the run directory, or a package an interrupted run staged), not
    // the vendor's original: only what precedes jrsctl's header is the vendor's, and a file with
    // nothing there (a fresh package) gets no backup, so the rollback deletes it
    if (!Files.exists(backup) && Files.isRegularFile(file)) {
      if (isStaged(file)) {
        backupVendorPart(file, backup);
      } else {
        Files.copy(file, backup, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    Optional<Path> original = Files.isRegularFile(backup) ? Optional.of(backup) : Optional.empty();
    Path tmp = buildomaticDir.resolve(Buildomatic.MASTER_PROPERTIES + ".jrsctl-tmp");
    // GHSA-vgrp group 67: the file about to hold passwords is created with the access rules of the
    // one it replaces (copied with its attributes, then overwritten in place), or owner-only when
    // there is none, and it is removed if anything below fails
    Files.deleteIfExists(tmp);
    try {
      createLike(Files.isRegularFile(file) ? Optional.of(file) : original, tmp);
      Optional<Runnable> relock = unlockForOwner(tmp);
      writeStaged(tmp, original, overrides, secrets);
      relock.ifPresent(Runnable::run);
      try {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException | RuntimeException e) {
      try {
        Files.deleteIfExists(tmp);
      } catch (IOException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw e;
    }
    return new Staged(file, original, overrides);
  }

  /**
   * An empty {@code tmp} carrying {@code like}'s mode, owner and ACL as far as this account may set
   * them; without {@code like}, readable and writable by its owner only where the file system has
   * POSIX modes (on Windows it takes the folder's inherited rules, as the vendor's own file does).
   */
  private static void createLike(Optional<Path> like, Path tmp) throws IOException {
    if (like.isPresent()) {
      Files.copy(like.get(), tmp, StandardCopyOption.COPY_ATTRIBUTES);
      return;
    }
    if (tmp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.createFile(
          tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    } else {
      Files.createFile(tmp);
    }
  }

  /**
   * A copied read-only file (mode without owner write, or the DOS read-only attribute) cannot be
   * overwritten in place; owner write is granted for the write and the returned action takes it
   * away again, so the published file keeps exactly the original's rules.
   */
  private static Optional<Runnable> unlockForOwner(Path tmp) throws IOException {
    if (Files.isWritable(tmp)) {
      return Optional.empty();
    }
    PosixFileAttributeView posix = Files.getFileAttributeView(tmp, PosixFileAttributeView.class);
    if (posix != null) {
      Set<PosixFilePermission> before = posix.readAttributes().permissions();
      Set<PosixFilePermission> writable = EnumSet.noneOf(PosixFilePermission.class);
      writable.addAll(before);
      writable.add(PosixFilePermission.OWNER_WRITE);
      posix.setPermissions(writable);
      return Optional.of(() -> setQuietly(() -> posix.setPermissions(before)));
    }
    DosFileAttributeView dos = Files.getFileAttributeView(tmp, DosFileAttributeView.class);
    if (dos != null && dos.readAttributes().isReadOnly()) {
      dos.setReadOnly(false);
      return Optional.of(() -> setQuietly(() -> dos.setReadOnly(true)));
    }
    return Optional.empty();
  }

  private interface IoAction {
    void run() throws IOException;
  }

  private static void setQuietly(IoAction action) {
    try {
      action.run();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static void writeStaged(
      Path tmp, Optional<Path> original, Map<String, String> overrides, Map<String, char[]> secrets)
      throws IOException {
    try (OutputStream out =
        Files.newOutputStream(
            tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      if (original.isPresent()) {
        try (InputStream in = Files.newInputStream(original.get())) {
          in.transferTo(out);
        }
        out.write(System.lineSeparator().getBytes(StandardCharsets.ISO_8859_1));
      }
      Properties p = new Properties();
      p.putAll(overrides);
      p.store(new NonClosing(out), OVERRIDE_HEADER);
      byte[] newline = System.lineSeparator().getBytes(StandardCharsets.ISO_8859_1);
      for (Map.Entry<String, char[]> e : secrets.entrySet()) {
        writeEscaped(out, e.getKey().toCharArray(), true);
        out.write('=');
        writeEscaped(out, e.getValue(), false);
        out.write(newline);
      }
    }
  }

  /**
   * Puts the original back (or removes the staged file when there was none) and drops the backup.
   * Idempotent: once the backup is consumed, only a file that still carries the {@link
   * #OVERRIDE_HEADER} is touched, so a second call after a complete first one changes nothing
   * instead of deleting the restored original.
   */
  public static void restore(Path buildomaticDir, Path runDir) throws IOException {
    Objects.requireNonNull(buildomaticDir, "buildomaticDir");
    Objects.requireNonNull(runDir, "runDir");
    Path file = buildomaticDir.resolve(Buildomatic.MASTER_PROPERTIES);
    Path backup = backupFor(runDir);
    if (Files.isRegularFile(backup)) {
      Files.copy(
          backup, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
      Files.delete(backup);
    } else if (isStaged(file)) {
      Files.deleteIfExists(file);
    }
  }

  /**
   * Writes the part of a staged file that came from the vendor's original (every line before the
   * override header, less the blank lines {@link #stage} added) to {@code backup} in the run
   * directory; writes nothing when that part is blank.
   */
  private static void backupVendorPart(Path file, Path backup) throws IOException {
    String header = "#" + OVERRIDE_HEADER;
    byte[] newline = System.lineSeparator().getBytes(StandardCharsets.ISO_8859_1);
    Path partial = backup.resolveSibling(backup.getFileName() + ".part");
    boolean any = false;
    try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
      try (OutputStream out = Files.newOutputStream(partial)) {
        int blanks = 0;
        for (String line = in.readLine(); line != null; line = in.readLine()) {
          if (line.startsWith(header)) {
            break;
          }
          if (line.isEmpty()) {
            blanks++;
            continue;
          }
          for (; blanks > 0; blanks--) {
            out.write(newline);
          }
          out.write(line.getBytes(StandardCharsets.ISO_8859_1));
          out.write(newline);
          any = true;
        }
      }
    }
    if (any) {
      Files.move(partial, backup, StandardCopyOption.REPLACE_EXISTING);
    } else {
      Files.delete(partial);
    }
  }

  /**
   * Removes from a staged file the entries jrsctl wrote below its override header for {@code keys}
   * (GHSA-vg6x group 165: a password needed only for one vendor run). The vendor's part above the
   * header is never touched. The file keeps its attributes: it is copied with them, rewritten and
   * renamed over itself. Returns how many lines went; a file that is missing, not staged or already
   * free of the keys is left as it is, so a second call changes nothing.
   */
  public static int removeStagedKeys(Path file, Set<String> keys) throws IOException {
    if (!isStaged(file)) {
      return 0;
    }
    String header = "#" + OVERRIDE_HEADER;
    byte[] newline = System.lineSeparator().getBytes(StandardCharsets.ISO_8859_1);
    Path tmp = file.resolveSibling(file.getFileName() + ".jrsctl-scrub");
    int removed = 0;
    try {
      Files.deleteIfExists(tmp);
      Files.copy(file, tmp, StandardCopyOption.COPY_ATTRIBUTES);
      try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1);
          OutputStream out =
              Files.newOutputStream(
                  tmp,
                  java.nio.file.StandardOpenOption.WRITE,
                  java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
        boolean ours = false;
        for (String line = in.readLine(); line != null; line = in.readLine()) {
          ours |= line.startsWith(header);
          if (ours && keys.contains(keyOf(line))) {
            removed++;
            continue;
          }
          out.write(line.getBytes(StandardCharsets.ISO_8859_1));
          out.write(newline);
        }
      }
      if (removed > 0) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
    return removed;
  }

  /** The key of a {@code key=value} or {@code key: value} line as jrsctl writes it; blank else. */
  private static String keyOf(String line) {
    String t = line.stripLeading();
    if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) {
      return "";
    }
    int end = 0;
    while (end < t.length() && "=: \t".indexOf(t.charAt(end)) < 0) {
      end++;
    }
    return t.substring(0, end);
  }

  /** True when {@code file} exists and carries the override header {@link #stage} writes. */
  public static boolean isStaged(Path file) throws IOException {
    if (!Files.isRegularFile(file)) {
      return false;
    }
    try (Stream<String> lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
      return lines.anyMatch(line -> line.startsWith("#" + OVERRIDE_HEADER));
    }
  }

  /** True when {@code key} names something that must never be logged or invented by jrsctl. */
  public static boolean isPasswordKey(String key) {
    return key.toLowerCase(Locale.ROOT).contains("pass");
  }

  /**
   * One key or value the way {@link Properties#store} escapes it: ISO 8859-1 output, a backslash-u
   * escape with four hex digits for anything outside printable ASCII, a backslash before the
   * characters the format gives a meaning to, and a leading space escaped in a value (every space
   * in a key).
   */
  private static void writeEscaped(OutputStream out, char[] chars, boolean key) throws IOException {
    for (int i = 0; i < chars.length; i++) {
      char c = chars[i];
      switch (c) {
        case '\\' -> writeAscii(out, "\\\\");
        case '\t' -> writeAscii(out, "\\t");
        case '\n' -> writeAscii(out, "\\n");
        case '\r' -> writeAscii(out, "\\r");
        case '\f' -> writeAscii(out, "\\f");
        case '=', ':', '#', '!' -> {
          out.write('\\');
          out.write(c);
        }
        case ' ' -> {
          if (i == 0 || key) {
            out.write('\\');
          }
          out.write(' ');
        }
        default -> {
          if (c < 0x20 || c > 0x7e) {
            writeAscii(out, "\\u");
            for (int shift = 12; shift >= 0; shift -= 4) {
              out.write(Character.toUpperCase(Character.forDigit((c >> shift) & 0xF, 16)));
            }
          } else {
            out.write(c);
          }
        }
      }
    }
  }

  private static void writeAscii(OutputStream out, String text) throws IOException {
    out.write(text.getBytes(StandardCharsets.ISO_8859_1));
  }

  private static final class NonClosing extends java.io.FilterOutputStream {
    NonClosing(OutputStream out) {
      super(out);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      out.write(b, off, len);
    }

    @Override
    public void close() throws IOException {
      out.flush();
    }
  }
}
