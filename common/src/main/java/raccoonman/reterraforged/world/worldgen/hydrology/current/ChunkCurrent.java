package raccoonman.reterraforged.world.worldgen.hydrology.current;

import java.util.function.IntUnaryOperator;

/**
 * The current of the rivers on the water of one chunk: where it goes, how strong it is and in which block its surface lies. It only
 * serves boats and what is shown on the water, no terrain is made from it. Immutable, any thread, either side.
 */
public final class ChunkCurrent {
	public static final int COLUMNS = 256;
	/** Length of {@link #encode()}: the version, then for each column its flow and its surface in two bytes. */
	public static final int BYTES = 1 + 3 * COLUMNS;
	/** The surface of a column without a current. */
	public static final int NO_SURFACE = Integer.MIN_VALUE;
	private static final byte VERSION = 1;
	private static final int DIRECTIONS = 32, STRENGTHS = 7;
	public static final ChunkCurrent EMPTY = new ChunkCurrent(null);
	private static final double[] X = new double[DIRECTIONS], Z = new double[DIRECTIONS];

	static {
		for (int i = 0; i < DIRECTIONS; i++) {
			double angle = i * (2 * Math.PI / DIRECTIONS);
			X[i] = Math.cos(angle);
			Z[i] = Math.sin(angle);
		}
	}

	private final byte[] data;

	private ChunkCurrent(byte[] data) {
		this.data = data;
	}

	/**
	 * A flow in one byte: the direction in 32 steps from +X toward +Z, the strength in seven.
	 *
	 * @param x        the way downstream, of any length, with {@code z}
	 * @param strength 0 to 1, more counts as 1
	 * @return 0 for still water: no strength, no direction, or a number that is not finite
	 */
	public static byte pack(double x, double z, double strength) {
		if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(strength) || strength <= 0 || Math.hypot(x, z) < 1.0e-6) {
			return 0;
		}
		int direction = (int) Math.round(Math.atan2(z, x) * (DIRECTIONS / (2 * Math.PI))) & DIRECTIONS - 1;
		int magnitude = Math.max(1, (int) Math.round(Math.min(1, strength) * STRENGTHS));
		return (byte) (magnitude << 5 | direction);
	}

	/** The column of a block in its chunk, by world or local coordinates. */
	public static int column(int x, int z) {
		return x & 15 | (z & 15) << 4;
	}

	/** The part of a flow's direction along X, a unit vector with {@link #z}. */
	public static double x(byte flow) {
		return X[flow & DIRECTIONS - 1];
	}

	public static double z(byte flow) {
		return Z[flow & DIRECTIONS - 1];
	}

	/** 0 to 1. */
	public static double strength(byte flow) {
		return magnitude(flow) / (double) STRENGTHS;
	}

	private static int magnitude(byte flow) {
		return (flow & 0xff) >>> 5;
	}

	private static int offset(int column) {
		return 1 + column * 3;
	}

	/**
	 * @param flows    a packed flow per column, 0 where the water stands
	 * @param waterTop the Y of the water's top block in a column, {@link #NO_SURFACE} where a current has no open water
	 * @return {@link #EMPTY} when nothing flows
	 */
	public static ChunkCurrent of(byte[] flows, IntUnaryOperator waterTop) {
		byte[] data = null;
		for (int column = 0; column < COLUMNS; column++) {
			byte flow = flows[column];
			if (magnitude(flow) == 0) {
				continue;
			}
			int y = waterTop.applyAsInt(column);
			if (y < Short.MIN_VALUE || y > Short.MAX_VALUE) {
				continue;
			}
			if (data == null) {
				data = new byte[BYTES];
				data[0] = VERSION;
			}
			int i = offset(column);
			data[i] = flow;
			data[i + 1] = (byte) (y >>> 8);
			data[i + 2] = (byte) y;
		}
		return data == null ? EMPTY : new ChunkCurrent(data);
	}

	public boolean isEmpty() {
		return this.data == null;
	}

	/** The packed flow of a column, 0 where the water stands or none is. */
	public byte flow(int column) {
		return this.data == null ? 0 : this.data[offset(column)];
	}

	/** The Y of the water's top block when the chunk was made, {@link #NO_SURFACE} without a flow. */
	public int surface(int column) {
		if (this.flow(column) == 0) {
			return NO_SURFACE;
		}
		int i = offset(column);
		return (short) ((this.data[i + 1] & 0xff) << 8 | this.data[i + 2] & 0xff);
	}

	/** A copy of {@link #BYTES} bytes, none when empty. */
	public byte[] encode() {
		return this.data == null ? new byte[0] : this.data.clone();
	}

	/** What {@link #encode()} gave. Another version, another length or a broken column gives {@link #EMPTY}: the river then stands. */
	public static ChunkCurrent decode(byte[] data) {
		if (data.length != BYTES || data[0] != VERSION) {
			return EMPTY;
		}
		boolean any = false;
		for (int i = 1; i < data.length; i += 3) {
			if (magnitude(data[i]) != 0) {
				any = true;
			} else if (data[i] != 0 || data[i + 1] != 0 || data[i + 2] != 0) {
				return EMPTY;
			}
		}
		return any ? new ChunkCurrent(data.clone()) : EMPTY;
	}
}
