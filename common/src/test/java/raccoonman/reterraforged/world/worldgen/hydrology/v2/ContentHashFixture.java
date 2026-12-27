package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.BufferOverflowException;
import java.util.Set;

/** Keep every optional 5d read value in a header larger than the former 256-byte buffer. */
public final class ContentHashFixture {
    private static final String EXPECTED = "675b2028d8b6e549efdbfe23e6c30404c24be54a411b6709d133ac59c249ccf4";

    public static void main(String[] args) {
        ReadParameters read = ReadParameters.stored()
            .set("bendAsymmetry", "1").set("lakeStrip", "2")
            .set("riserWidth", "5.5").set("cliffBands", "1")
            .set("layerThickness", "5").set("cliffSlope", "4.5").set("talusSlope", "0.8");
        Set<String> required = Set.of("riserWidth", "cliffBands", "layerThickness", "cliffSlope", "talusSlope");
        var values = read.asMap();
        if (values.size() != 30 || !values.keySet().containsAll(required)) {
            fail("read map " + values.keySet());
            return;
        }
        var header = new StoredForm.Header(112, -36, 8, 2, 3, 63, read);
        float[] floats = new float[0];
        int[] ints = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, floats, floats, floats, floats, floats, ints, ints,
            new byte[0], floats, ints, 112, -36, 1, 1, new int[2], ints);
        var form = new StoredForm(header, new StoredForm.Tile[]{null}, vectors);
        try {
            String observed = ContentHash.of(form);
            if (!EXPECTED.equals(observed)) {
                fail("expected " + EXPECTED + ", found " + observed);
                return;
            }
            System.out.println("PASS fully enabled 5d read header 408 bytes, SHA256 " + observed);
            System.out.println("1 passed, 0 failed");
        } catch (BufferOverflowException e) {
            fail(e.getClass().getName());
        }
    }

    private static void fail(String detail) {
        System.out.println("FAIL fully enabled 5d read header [" + detail + "]");
        System.out.println("0 passed, 1 failed");
        System.exit(1);
    }
}
