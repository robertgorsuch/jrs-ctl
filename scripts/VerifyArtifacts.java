import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

/**
 * Single-file program (run as {@code java VerifyArtifacts.java <dir> <publisher.pub>}) that checks,
 * before a release is published, that every artifact {@link SignArtifacts} signs has a {@code
 * <file>.sig} and that each one verifies against the committed publisher key (GHSA-mp7v group 246:
 * a signing secret re-created from the wrong key would otherwise publish signatures that verify
 * against nothing customers trust). The public key file holds one Base64 X.509 SubjectPublicKeyInfo
 * line; blank lines and lines starting with {@code #} are skipped. Ed25519 through the JDK's
 * built-in provider. Exit 0 when every signature verifies, 1 otherwise, naming each failure.
 */
public final class VerifyArtifacts {

  private static final List<String> SUFFIXES = List.of(".zip", ".tar.gz", ".sha256", "-sbom.json");

  private VerifyArtifacts() {}

  public static void main(String[] args) throws IOException, GeneralSecurityException {
    if (args.length != 2) {
      System.err.println("usage: java VerifyArtifacts.java <artifact-dir> <publisher.pub>");
      System.exit(1);
    }
    Path dir = Path.of(args[0]);
    PublicKey key;
    try {
      String line =
          Files.readAllLines(Path.of(args[1]), StandardCharsets.US_ASCII).stream()
              .map(String::strip)
              .filter(l -> !l.isEmpty() && !l.startsWith("#"))
              .findFirst()
              .orElseThrow(() -> new IllegalArgumentException("no key line"));
      key =
          KeyFactory.getInstance("Ed25519")
              .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(line)));
    } catch (IllegalArgumentException | GeneralSecurityException e) {
      System.err.println(args[1] + " is not a Base64 X.509 Ed25519 public key: " + e.getMessage());
      System.exit(1);
      return;
    }
    List<Path> artifacts;
    try (Stream<Path> list = Files.list(dir)) {
      artifacts =
          list.filter(Files::isRegularFile)
              .filter(p -> SUFFIXES.stream().anyMatch(s -> p.getFileName().toString().endsWith(s)))
              .sorted()
              .toList();
    }
    if (artifacts.isEmpty()) {
      System.err.println("no artifacts to verify in " + dir);
      System.exit(1);
    }
    int failures = 0;
    for (Path artifact : artifacts) {
      Path sigFile = artifact.resolveSibling(artifact.getFileName() + ".sig");
      if (!Files.isRegularFile(sigFile)) {
        System.err.println("FAIL " + artifact.getFileName() + ": no " + sigFile.getFileName());
        failures++;
        continue;
      }
      byte[] signature;
      try {
        signature =
            Base64.getDecoder().decode(Files.readString(sigFile, StandardCharsets.US_ASCII).strip());
      } catch (IllegalArgumentException e) {
        System.err.println("FAIL " + sigFile.getFileName() + ": not Base64");
        failures++;
        continue;
      }
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(key);
      byte[] buf = new byte[65536];
      try (InputStream in = Files.newInputStream(artifact)) {
        for (int n = in.read(buf); n > 0; n = in.read(buf)) {
          verifier.update(buf, 0, n);
        }
      }
      boolean ok;
      try {
        ok = verifier.verify(signature);
      } catch (GeneralSecurityException e) {
        ok = false;
      }
      if (ok) {
        System.out.println("verified " + artifact.getFileName());
      } else {
        System.err.println(
            "FAIL " + artifact.getFileName() + ": the signature does not verify against " + args[1]);
        failures++;
      }
    }
    if (failures > 0) {
      System.err.println(failures + " artifact(s) failed verification; nothing may be published");
      System.exit(1);
    }
  }
}
