package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Last floor written by planation, with its height, source node, and one-based step. */
public final class FloorRecord {
    public final float[] floorZ;
    public final int[] floorSource;
    public final int steps;
    private final byte[] step8;
    private final int[] step32;

    FloorRecord(int size, int steps) {
        this(size, steps, steps);
    }

    FloorRecord(int size, int steps, int lastStep) {
        this.steps = steps;
        floorZ = new float[size];
        floorSource = new int[size];
        step8 = lastStep <= 255 ? new byte[size] : null;
        step32 = step8 == null ? new int[size] : null;
    }

    public int step(int node) {
        return step8 == null ? step32[node] : Byte.toUnsignedInt(step8[node]);
    }

    void put(int node, float z, int source, int step) {
        floorZ[node] = z;
        floorSource[node] = source;
        if (step8 != null) step8[node] = (byte) step;
        else step32[node] = step;
    }

    void rescale(int node, boolean additive, double baseRise, double sea, double ratio) {
        if (step(node) == 0) return;
        double old = floorZ[node];
        floorZ[node] = additive ? (float) (old + baseRise) : (float) (sea + ratio * (old - sea));
    }
}
