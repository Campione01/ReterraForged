package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Streams canonical preparation fields into small, stage-specific identities. */
public final class PreparationFingerprints {
    private PreparationFingerprints() {}

    @FunctionalInterface
    public interface Fields { void write(DataOutputStream output) throws IOException; }

    public static String digest(String stage, Fields fields) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var output = new DataOutputStream(new BufferedOutputStream(
                    new DigestOutputStream(OutputStream.nullOutputStream(), digest)))) {
                output.writeUTF(stage);
                fields.write(output);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
