package com.jaspersoft.jrsctl.core.keys;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.crypto.Ed25519;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Trusted public keys for bundle verification (spec §11.1): the bundled Jaspersoft hotfix key plus
 * customer keys under {@code $JRSCTL_HOME/keys/trusted/<name>.pub}. Invariants: the hotfix key
 * cannot be removed or replaced, only revoked per installation; the release key ({@link
 * #PUBLISHER}) signs release archives and is never trusted for bundles (ADR-0073); a key file is
 * one base64 line; verification reports which key matched so the plan can show it.
 */
public final class KeyRing {

  /** The release key: signs release archives, checksums and the SBOM; never trusted for bundles. */
  public static final String PUBLISHER = "jaspersoft-publisher";

  /** The bundled hotfix key: the only built-in signer of hotfix bundles (ADR-0073). */
  public static final String HOTFIX = "jaspersoft-hotfix";

  private static final String HOTFIX_REVOKED = HOTFIX + ".revoked";
  private static final String HOTFIX_RESOURCE = "/keys/jaspersoft-hotfix.pub";

  /** A trusted key with its origin. */
  public record TrustedKey(String name, PublicKey key, boolean bundled) {
    public String fingerprint() {
      return Ed25519.fingerprint(key);
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(KeyRing.class);

  private final Path dir;
  private final Optional<PublicKey> bundledHotfix;

  public KeyRing(JrsctlHome home) {
    this(home, bundledHotfixKey());
  }

  /** Test seam: the bundled hotfix key is given instead of read from the jar. */
  KeyRing(JrsctlHome home, Optional<PublicKey> bundledHotfix) {
    this.dir = home.trustedKeys();
    this.bundledHotfix = bundledHotfix;
  }

  public List<TrustedKey> list() {
    List<TrustedKey> keys = new ArrayList<>();
    if (!hotfixRevoked()) {
      bundledHotfix.map(k -> new TrustedKey(HOTFIX, k, true)).ifPresent(keys::add);
    }
    if (Files.isDirectory(dir)) {
      try (Stream<Path> files = Files.list(dir)) {
        files
            .filter(p -> p.getFileName().toString().endsWith(".pub"))
            .sorted()
            .forEach(
                p -> {
                  String name = p.getFileName().toString().replaceFirst("\\.pub$", "");
                  if (!isReserved(name)) {
                    // GHSA-7g9m group 137: one unreadable or malformed file (a PEM copied in by
                    // hand) is skipped and named, not fatal to every signature check; a key that
                    // cannot be read is not trusted, which is the safe side
                    try {
                      keys.add(new TrustedKey(name, read(p), false));
                    } catch (IllegalArgumentException | UncheckedIOException e) {
                      LOG.warn(
                          "ignoring trusted key file {}: {} (expected one base64 line, X.509"
                              + " SubjectPublicKeyInfo; add keys with 'jrsctl keys add')",
                          p,
                          e.getMessage());
                    }
                  }
                });
      } catch (IOException e) {
        throw new UncheckedIOException("cannot list " + dir, e);
      }
    }
    return List.copyOf(keys);
  }

  public Optional<TrustedKey> find(String name) {
    return list().stream().filter(k -> k.name().equals(name)).findFirst();
  }

  public TrustedKey add(String name, PublicKey key) {
    requireValidName(name);
    if (isReserved(name)) {
      throw new IllegalArgumentException(
          "the key name " + name + " is reserved for a bundled key and cannot be replaced");
    }
    try {
      Files.createDirectories(dir);
      Files.writeString(dir.resolve(name + ".pub"), Ed25519.encodePublic(key) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write key " + name, e);
    }
    return new TrustedKey(name, key, false);
  }

  public boolean remove(String name) {
    // The same name rule add() applies: a relative path would otherwise reach any *.pub under
    // the home (assessment item S5).
    requireValidName(name);
    if (isReserved(name)) {
      throw new IllegalArgumentException(
          "the key "
              + name
              + " is bundled and cannot be removed; revoke the hotfix key with"
              + " `keys remove "
              + HOTFIX
              + " --revoke`");
    }
    try {
      return Files.deleteIfExists(dir.resolve(name + ".pub"));
    } catch (IOException e) {
      throw new UncheckedIOException("cannot remove key " + name, e);
    }
  }

  /** True when this installation has stopped trusting the bundled hotfix key (issue #414). */
  public boolean hotfixRevoked() {
    return Files.exists(dir.resolve(HOTFIX_REVOKED));
  }

  /**
   * Stops trusting the bundled hotfix key on this installation, by a marker file beside the
   * customer keys; {@link #list()} and {@link #verify} then ignore it. Returns false when it was
   * already revoked.
   */
  public boolean revokeHotfix() {
    if (hotfixRevoked()) {
      return false;
    }
    try {
      Files.createDirectories(dir);
      Files.writeString(dir.resolve(HOTFIX_REVOKED), "revoked\n");
      return true;
    } catch (IOException e) {
      throw new UncheckedIOException("cannot revoke the hotfix key", e);
    }
  }

  /** Trusts the bundled hotfix key again; returns false when it was not revoked. */
  public boolean restoreHotfix() {
    try {
      return Files.deleteIfExists(dir.resolve(HOTFIX_REVOKED));
    } catch (IOException e) {
      throw new UncheckedIOException("cannot restore the hotfix key", e);
    }
  }

  /** Returns the first trusted key that verifies {@code signature} over {@code data}. */
  public Optional<TrustedKey> verify(byte[] data, byte[] signature) {
    return list().stream().filter(k -> Ed25519.verify(k.key(), data, signature)).findFirst();
  }

  private static boolean isReserved(String name) {
    return name.equals(PUBLISHER) || name.equals(HOTFIX);
  }

  /**
   * The bundled hotfix key, or empty while the resource is still the placeholder comment: then no
   * Jaspersoft bundle verifies, which fails safe. The release job refuses a tag in that state.
   */
  private static Optional<PublicKey> bundledHotfixKey() {
    try (InputStream in = KeyRing.class.getResourceAsStream(HOTFIX_RESOURCE)) {
      if (in == null) {
        return Optional.empty();
      }
      String text =
          new String(in.readAllBytes(), StandardCharsets.US_ASCII)
              .lines()
              .map(String::strip)
              .filter(l -> !l.isEmpty() && !l.startsWith("#"))
              .findFirst()
              .orElse("");
      return text.isEmpty() ? Optional.empty() : Optional.of(Ed25519.decodePublic(text));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static PublicKey read(Path file) {
    try {
      return Ed25519.decodePublic(Files.readString(file, StandardCharsets.US_ASCII));
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read key " + file, e);
    }
  }

  private static void requireValidName(String name) {
    if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
      throw new IllegalArgumentException(
          "key name must be 1-64 chars of letters, digits, '.', '_' or '-': " + name);
    }
  }
}
