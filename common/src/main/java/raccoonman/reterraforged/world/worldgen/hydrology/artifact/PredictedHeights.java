package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.nio.ByteBuffer;

/**
 * The heights of a tile as differences from the plane through the three neighbours that come before a node in the rows, modulo 2^16, the sign in
 * the lowest bit, all high bytes before all low ones. Land is smooth, so nearly all high bytes are zero and Deflate finds more. Takes the room
 * of the plain heights.
 * <p>
 * How far a node lies above its neighbour in the row before differs from the same number of the node beside it by just that difference, so both
 * ways keep one running number a row. Before the first row lies zero.
 */
final class PredictedHeights {
	private PredictedHeights() {}

	/**
	 * @param output a heap buffer
	 * @param heights square, in rows of {@code edge}
	 */
	static void write(ByteBuffer output, short[] heights, int edge) {
		byte[] bytes = output.array();
		int high = output.arrayOffset() + output.position(), low = high + heights.length;
		for (int z = 0, i = 0; z < edge; z++) {
			for (int end = i + edge, before = 0; i < end; i++) {
				int rise = heights[i] - (z == 0 ? 0 : heights[i - edge]);
				int step = (short) (rise - before), signed = step << 1 ^ step >> 31;
				before = rise;
				bytes[high + i] = (byte) (signed >>> 8);
				bytes[low + i] = (byte) signed;
			}
		}
		output.position(output.position() + 2 * heights.length);
	}

	/** @param input a heap buffer */
	static short[] read(ByteBuffer input, int edge) {
		short[] heights = new short[edge * edge];
		byte[] bytes = input.array();
		int high = input.arrayOffset() + input.position(), low = high + heights.length;
		for (int z = 0, i = 0; z < edge; z++) {
			for (int end = i + edge, rise = 0; i < end; i++) {
				int signed = (bytes[high + i] & 0xFF) << 8 | bytes[low + i] & 0xFF;
				rise += signed >>> 1 ^ -(signed & 1);
				heights[i] = (short) (rise + (z == 0 ? 0 : heights[i - edge]));
			}
		}
		input.position(input.position() + 2 * heights.length);
		return heights;
	}
}
