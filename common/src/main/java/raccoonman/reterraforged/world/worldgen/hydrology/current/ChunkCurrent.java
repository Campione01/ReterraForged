package raccoonman.reterraforged.world.worldgen.hydrology.current;

import java.util.function.IntUnaryOperator;

/** Immutable, versioned presentation data. It never participates in terrain or hydrology identity. */
public final class ChunkCurrent {
    public static final int COLUMNS = 256;
    public static final int BYTES = 1 + 3 * COLUMNS;
    public static final int NO_SURFACE = Integer.MIN_VALUE;
    private static final byte VERSION = 1;
    public static final ChunkCurrent EMPTY = new ChunkCurrent(null);
    private static final double[] X = new double[32], Z = new double[32];
    static {
        for (int i = 0; i < 32; i++) {
            double angle = i * (Math.PI / 16);
            X[i] = Math.cos(angle);
            Z[i] = Math.sin(angle);
        }
    }

    private final byte[] data;

    private ChunkCurrent(byte[] data) {
        this.data = data;
    }

    public boolean isEmpty() { return this.data == null; }

    /** Same downstream-heading convention as the fixed FTF snapshot: +X = zero, toward +Z = positive. */
    public static byte pack(double x, double z, double strength) {
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(strength) || strength <= 0 || Math.hypot(x, z) < 1.0e-6) {
            return 0;
        }
        int direction = (int) Math.round(Math.atan2(z, x) * (16 / Math.PI)) & 31;
        int magnitude = Math.max(1, (int) Math.round(Math.min(1, strength) * 7));
        return (byte) ((magnitude << 5) | direction);
    }

    public static int index(int x, int z) { return (x & 15) | ((z & 15) << 4); }
    public static double x(byte flow) { return X[flow & 31]; }
    public static double z(byte flow) { return Z[flow & 31]; }
    public static double strength(byte flow) { return magnitude(flow) / 7.0; }
    private static int magnitude(byte flow) { return (flow & 0xff) >>> 5; }
    private static int offset(int index) { return 1 + index * 3; }

    public byte flow(int index) { return this.data == null ? 0 : this.data[offset(index)]; }
    public int surface(int index) {
        if (this.flow(index) == 0) return NO_SURFACE;
        int i = offset(index);
        return (short) ((this.data[i + 1] & 0xff) << 8 | (this.data[i + 2] & 0xff));
    }

    public byte[] encode() { return this.data == null ? new byte[0] : this.data.clone(); }

    /** Reject unknown versions and malformed lengths without reconstructing or invalidating worldgen. */
    public static ChunkCurrent decode(byte[] data) {
        if (data.length != BYTES || data[0] != VERSION) return EMPTY;
        boolean any = false;
        for (int i = 1; i < data.length; i += 3) {
            if (magnitude(data[i]) != 0) any = true;
            else if (data[i] != 0 || data[i + 1] != 0 || data[i + 2] != 0) return EMPTY;
        }
        return any ? new ChunkCurrent(data.clone()) : EMPTY;
    }

    public static ChunkCurrent settle(byte[] directions, IntUnaryOperator waterTop) {
        byte[] data = null;
        for (int column = 0; column < COLUMNS; column++) {
            byte direction = directions[column];
            if (magnitude(direction) == 0) continue;
            int y = waterTop.applyAsInt(column);
            if (y < Short.MIN_VALUE || y > Short.MAX_VALUE) continue;
            if (data == null) {
                data = new byte[BYTES];
                data[0] = VERSION;
            }
            int i = offset(column);
            data[i] = direction;
            data[i + 1] = (byte) (y >>> 8);
            data[i + 2] = (byte) y;
        }
        return data == null ? EMPTY : new ChunkCurrent(data);
    }
}
