package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Partial lists share only a chord. Votes can share the raw answer of a complete list. */
final class RingProjections {
    private static final int KEYS = 3, VALUES = 5, CHUNK = 16;
    private static final int FACES = 64, STRIDE = 5;
    static final int MISS = -2, DRY = -1;
    // PointDetail uses a 16-column ring. Tile composition sizes keys and values
    // from the padded row, e.g. 208 columns and 34,000 bytes for a 192-wide tile.
    static final long POINT_BYTES = bytes(CHUNK);

    long bytes() { return bytes(width); }

    private static long bytes(int columns) {
        return 80 + AdaptiveLeaves.arrayBytes(3L * columns * KEYS * Integer.BYTES)
            + AdaptiveLeaves.arrayBytes(CHUNK * Integer.BYTES)
            + AdaptiveLeaves.arrayBytes(3L * columns * VALUES * Double.BYTES)
            + AdaptiveLeaves.arrayBytes(FACES * STRIDE * Integer.BYTES);
    }

    private final int width;
    private final int[] keys;
    private final double[] values;
    private final int[] faces = new int[FACES * STRIDE];
    private final int[] cuts = new int[CHUNK];
    private Object reader;

    RingProjections(BlockSample out) {
        width = Math.max(CHUNK, SideSteps.rowSize(out) * ChannelWindow.SQUARE);
        keys = new int[3 * width * KEYS];
        values = new double[3 * width * VALUES];
    }

    private void select(FluvialReader r) {
        if (reader != r.identity) {
            if (reader != null) {
                Arrays.fill(keys, 0);
                Arrays.fill(faces, 0);
                Arrays.fill(cuts, 0);
            }
            reader = r.identity;
        }
    }

    static RingProjections at(FluvialReader r, BlockSample out) {
        if (out == null) return null;
        if (out.ringProjections == null) out.ringProjections = new RingProjections(out);
        out.ringProjections.select(r);
        return out.ringProjections;
    }

    int face(int x, int z, long source) {
        int i = ((x + 17 * z) & (FACES - 1)) * STRIDE;
        if (faces[i] != x || faces[i + 1] != z || faces[i + 2] != (int) (source >>> 32)
                || faces[i + 3] != (int) source) return MISS;
        return faces[i + 4] + MISS;
    }

    void remember(int x, int z, long source, int stream) {
        int i = ((x + 17 * z) & (FACES - 1)) * STRIDE;
        faces[i] = x;
        faces[i + 1] = z;
        faces[i + 2] = (int) (source >>> 32);
        faces[i + 3] = (int) source;
        faces[i + 4] = stream - MISS;
    }

    int slot(FluvialReader r, int x, int z) {
        select(r);
        int column = width == CHUNK ? x & (CHUNK - 1) : Math.floorMod(x, width);
        return Math.floorMod(z, 3) * width + column;
    }

    boolean cutNear(FluvialReader r, int q) {
        int slot = q & (CHUNK - 1);
        if (Math.abs(cuts[slot]) != q + 1) cuts[slot] = ChannelWindow.cutNear(r, q) ? q + 1 : ~q;
        return cuts[slot] > 0;
    }

    boolean replay(int slot, int q, int x, int z, RiverChoice choice) {
        return replay(slot, q, x, z, choice, null);
    }

    boolean replay(int slot, int q, int x, int z, RiverChoice choice, RiverChoice.RecessBanks banks) {
        int k = slot * KEYS;
        if (keys[k] != q + 1 || keys[k + 1] != x || keys[k + 2] != z) return false;
        int i = slot * VALUES;
        if (banks != null) banks.add(q, values[i], values[i + 3], values[i + 1], values[i + 4]);
        choice.consider(q, values[i], values[i + 1], values[i + 2], values[i + 3], values[i + 4]);
        return true;
    }

    void save(int slot, int q, int x, int z, double t, double widthAtPoint, double nd, double offset, double reach) {
        int k = slot * KEYS;
        keys[k] = q + 1;
        keys[k + 1] = x;
        keys[k + 2] = z;
        int i = slot * VALUES;
        values[i] = t;
        values[i + 1] = widthAtPoint;
        values[i + 2] = nd;
        values[i + 3] = offset;
        values[i + 4] = reach;
    }
}
