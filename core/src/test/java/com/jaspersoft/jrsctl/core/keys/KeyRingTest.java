package com.jaspersoft.jrsctl.core.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.crypto.Ed25519;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KeyRingTest {

  @TempDir Path tmp;

  @Test
  void should_verify_with_an_added_customer_key_when_signature_matches() {
    KeyRing ring = new KeyRing(new JrsctlHome(tmp));
    KeyPair pair = Ed25519.generate();
    ring.add("acme-internal", pair.getPublic());
    byte[] data = "manifest".getBytes(StandardCharsets.UTF_8);
    byte[] sig = Ed25519.sign(pair.getPrivate(), data);

    assertThat(ring.verify(data, sig)).map(KeyRing.TrustedKey::name).contains("acme-internal");
    assertThat(ring.verify("other".getBytes(StandardCharsets.UTF_8), sig)).isEmpty();
  }

  @Test
  void should_round_trip_keys_through_base64_encodings() {
    KeyPair pair = Ed25519.generate();
    var pub = Ed25519.decodePublic(Ed25519.encodePublic(pair.getPublic()));
    var priv = Ed25519.decodePrivate(Ed25519.encodePrivate(pair.getPrivate()));
    byte[] data = {1, 2, 3};
    assertThat(Ed25519.verify(pub, data, Ed25519.sign(priv, data))).isTrue();
    assertThat(Ed25519.fingerprint(pub)).hasSize(16);
  }

  @Test
  void should_trust_the_bundled_hotfix_key_and_not_the_release_key_in_a_fresh_home() {
    KeyPair hotfix = Ed25519.generate();
    KeyPair release = Ed25519.generate();
    KeyRing ring = new KeyRing(new JrsctlHome(tmp), Optional.of(hotfix.getPublic()));
    byte[] data = "manifest".getBytes(StandardCharsets.UTF_8);

    assertThat(ring.list()).extracting(KeyRing.TrustedKey::name).containsExactly(KeyRing.HOTFIX);
    assertThat(ring.list().get(0).bundled()).isTrue();
    assertThat(ring.verify(data, Ed25519.sign(hotfix.getPrivate(), data))).isPresent();
    assertThat(ring.verify(data, Ed25519.sign(release.getPrivate(), data)))
        .as("a signature by any other key, such as the release key, is not trusted")
        .isEmpty();
    assertThat(ring.find(KeyRing.PUBLISHER)).isEmpty();
  }

  /** The release key's public half is bundled for reference; its fingerprint is in SECURITY.md. */
  @Test
  void should_ship_the_release_key_with_its_published_fingerprint() throws Exception {
    try (var in = KeyRing.class.getResourceAsStream("/keys/jaspersoft-publisher.pub")) {
      String text = new String(in.readAllBytes(), StandardCharsets.US_ASCII).strip();
      assertThat(Ed25519.fingerprint(Ed25519.decodePublic(text))).isEqualTo("245731f29b662027");
    }
  }

  /** The shipped hotfix key: the offline hotfix signer's public half, not the release key. */
  @Test
  void should_trust_the_shipped_hotfix_key_in_a_fresh_home() {
    var keys = new KeyRing(new JrsctlHome(tmp)).list();

    assertThat(keys).extracting(KeyRing.TrustedKey::name).containsExactly(KeyRing.HOTFIX);
    assertThat(keys.get(0).fingerprint())
        .isEqualTo("3aa2cbc21df2fb2d")
        .isNotEqualTo("245731f29b662027");
  }

  @Test
  void should_refuse_to_add_or_remove_a_bundled_key_name() {
    KeyRing ring = new KeyRing(new JrsctlHome(tmp));
    KeyPair pair = Ed25519.generate();
    for (String name : new String[] {KeyRing.PUBLISHER, KeyRing.HOTFIX}) {
      assertThatThrownBy(() -> ring.add(name, pair.getPublic()))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> ring.remove(name)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void should_ignore_a_customer_file_that_carries_a_bundled_name() throws Exception {
    KeyRing ring = new KeyRing(new JrsctlHome(tmp), Optional.empty());
    Path dir = new JrsctlHome(tmp).trustedKeys();
    java.nio.file.Files.createDirectories(dir);
    java.nio.file.Files.writeString(
        dir.resolve(KeyRing.HOTFIX + ".pub"),
        Ed25519.encodePublic(Ed25519.generate().getPublic()) + "\n");

    assertThat(ring.list()).as("a planted file cannot pose as the bundled key").isEmpty();
  }

  @Test
  void should_stop_trusting_the_hotfix_key_when_it_is_revoked_and_trust_it_again_on_restore() {
    KeyPair hotfix = Ed25519.generate();
    KeyRing ring = new KeyRing(new JrsctlHome(tmp), Optional.of(hotfix.getPublic()));

    assertThat(ring.revokeHotfix()).isTrue();
    assertThat(ring.revokeHotfix()).as("already revoked").isFalse();
    assertThat(ring.hotfixRevoked()).isTrue();
    assertThat(ring.list()).isEmpty();
    assertThat(ring.find(KeyRing.HOTFIX)).isEmpty();
    assertThat(new KeyRing(new JrsctlHome(tmp), Optional.of(hotfix.getPublic())).list())
        .as("the revocation outlives the object")
        .isEmpty();

    assertThat(ring.restoreHotfix()).isTrue();
    assertThat(ring.restoreHotfix()).as("not revoked").isFalse();
    assertThat(ring.list()).hasSize(1);
  }

  @Test
  void should_refuse_to_remove_a_name_that_is_not_a_key_name() {
    KeyRing ring = new KeyRing(new JrsctlHome(tmp));

    assertThatThrownBy(() -> ring.remove("../../foo"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("key name");
  }

  @Test
  void should_list_and_remove_customer_keys_when_present() {
    KeyRing ring = new KeyRing(new JrsctlHome(tmp));
    ring.add("k1", Ed25519.generate().getPublic());
    ring.add("k2", Ed25519.generate().getPublic());
    assertThat(ring.list()).extracting(KeyRing.TrustedKey::name).contains("k1", "k2");
    assertThat(ring.remove("k1")).isTrue();
    assertThat(ring.find("k1")).isEmpty();
    assertThatThrownBy(() -> ring.add("bad name!", Ed25519.generate().getPublic()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /**
   * GHSA-7g9m group 137: a PEM file copied into keys/trusted by hand is skipped, and the other
   * trusted keys still list and verify.
   */
  @Test
  void should_skip_a_malformed_key_file_and_keep_the_others_when_listing() throws Exception {
    KeyRing ring = new KeyRing(new JrsctlHome(tmp), Optional.empty());
    KeyPair pair = Ed25519.generate();
    ring.add("good", pair.getPublic());
    java.nio.file.Files.writeString(
        new JrsctlHome(tmp).trustedKeys().resolve("bad.pub"),
        "-----BEGIN PUBLIC KEY-----\nnot base64 at all!\n-----END PUBLIC KEY-----\n",
        StandardCharsets.US_ASCII);
    byte[] data = "manifest".getBytes(StandardCharsets.UTF_8);

    assertThat(ring.list()).extracting(KeyRing.TrustedKey::name).containsExactly("good");
    assertThat(ring.verify(data, Ed25519.sign(pair.getPrivate(), data)))
        .map(KeyRing.TrustedKey::name)
        .contains("good");
  }
}
