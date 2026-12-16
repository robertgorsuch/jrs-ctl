package com.jaspersoft.jrsctl.ops.hotfix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HotfixBundleTest {

  @TempDir Path tmp;

  /**
   * The payload is unpacked under the jrsctl home before the disk-space preflight sizes anything,
   * so the unpacking itself has a ceiling (assessment item H7).
   */
  @Test
  void should_refuse_a_bundle_whose_payload_exceeds_the_ceiling() throws IOException {
    Path zip = tmp.resolve("big.zip");
    try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
      out.putNextEntry(new ZipEntry("manifest.json"));
      out.write("{}".getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
      out.putNextEntry(new ZipEntry("payload/big.jar"));
      out.write(new byte[64]);
      out.closeEntry();
    }

    assertThatThrownBy(() -> HotfixBundle.extract(zip, tmp.resolve("unpacked"), 32))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("payload/big.jar")
        .hasMessageContaining("bundle ceiling 32");
  }

  /**
   * GHSA-7g9m group 269: an oversized SIGNATURE is not read into memory; it counts as present but
   * invalid, which hotfix verify reports with exit 7.
   */
  @Test
  void should_treat_an_oversized_signature_as_present_but_invalid() throws IOException {
    Path dir = Files.createDirectories(tmp.resolve("bundle"));
    Files.writeString(dir.resolve(HotfixBundle.MANIFEST), "{}", StandardCharsets.UTF_8);
    Files.write(
        dir.resolve(HotfixBundle.SIGNATURE), new byte[(int) HotfixBundle.MAX_SIGNATURE_BYTES + 1]);

    HotfixBundle bundle = HotfixBundle.open(dir);

    assertThat(bundle.signature()).contains(HotfixBundle.OVERSIZED_SIGNATURE);
    BundleVerifier.Signature verdict =
        new BundleVerifier(
                new com.jaspersoft.jrsctl.core.keys.KeyRing(
                    new com.jaspersoft.jrsctl.core.JrsctlHome(tmp.resolve("home"))),
                com.jaspersoft.jrsctl.core.platform.Platforms.detect().files())
            .signature(bundle);
    assertThat(verdict.present()).isTrue();
    assertThat(verdict.valid()).isFalse();
  }
}
