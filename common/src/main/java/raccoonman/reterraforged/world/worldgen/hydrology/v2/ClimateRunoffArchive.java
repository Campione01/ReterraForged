package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;

/** Reads pinned CLM1 inputs from the archived overlay-free native producer. */
public final class ClimateRunoffArchive {
    private static final int MAGIC = 0x434c4d31;
    private static final int HEADER_BYTES = 7 * Integer.BYTES;
    private static final int CONTROL_BYTES = 3 * Float.BYTES + 2 * Byte.BYTES;
    private static final String PRODUCER_VERSION = "rtf-w6snap/sample-climate-clm1";

    private ClimateRunoffArchive() {}

    public static ClimateRunoffControls read(Path path, long worldSeed, String presetSha256, String archiveSha256,
            SolveControl control) throws IOException {
        byte[] expectedDigest = ClimateRunoffControls.sha256Bytes(archiveSha256);
        MessageDigest digest = ClimateRunoffControls.sha256();
        try (var input = new DataInputStream(new DigestInputStream(new BufferedInputStream(Files.newInputStream(path)), digest))) {
            if (input.readInt() != MAGIC || input.readInt() != worldSeed) {
                throw new IOException("Unexpected climate runoff archive format or world seed: " + path);
            }
            int x = input.readInt();
            int z = input.readInt();
            int width = input.readInt();
            int height = input.readInt();
            int step = input.readInt();
            var bounds = new ClimateRunoffControls.ControlBounds(x, z, width, height);
            if (step != ClimateRunoffControls.STEP || Files.size(path) != HEADER_BYTES + (long) width * height * CONTROL_BYTES) {
                throw new IOException("Unexpected climate runoff archive step or size: " + path);
            }
            ClimateRunoffControls result = ClimateRunoffControls.buildFromApron(worldSeed, presetSha256, PRODUCER_VERSION,
                bounds, (worldX, worldZ, out) -> readControl(input, out), control);
            if (input.read() != -1 || !MessageDigest.isEqual(digest.digest(), expectedDigest)) {
                throw new IOException("Climate runoff archive SHA-256 mismatch: " + path);
            }
            return result;
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    private static void readControl(DataInputStream input, ClimateRunoffControls.Sample out) {
        try {
            float temperature = input.readFloat();
            float moisture = input.readFloat();
            float heightAboveSea = input.readFloat();
            var biome = ClimateRunoffControls.Biome.fromPinnedId(input.readUnsignedByte());
            input.readUnsignedByte(); // Terrain ID belongs to the legacy material controls.
            out.set(temperature, moisture, heightAboveSea, biome);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
