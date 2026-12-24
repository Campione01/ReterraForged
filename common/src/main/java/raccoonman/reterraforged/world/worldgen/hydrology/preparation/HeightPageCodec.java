package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.zip.CRC32C;

/** Attempt-private records. Only the mask establishes which raw float words can be consumed. */
final class HeightPageCodec {
	static final int SPARSE_BYTES = 544;
	static final int DENSE_BYTES = 4352;
	private static final int SPARSE_LIMIT = 96;
	private static final int COLUMNS = 32 * 32;
	private static final int WORDS = COLUMNS / Long.SIZE;
	private static final int HEADER = 32;
	private static final int VALUES = HEADER + WORDS * Long.BYTES;

	private final ByteBuffer buffer;
	private final IntBuffer ints;
	private final CRC32C checksum = new CRC32C();

	/** A direct codec only decodes. A channel fills its {@link #input} without a transfer buffer. */
	HeightPageCodec(boolean direct) {
		this.buffer = (direct ? ByteBuffer.allocateDirect(DENSE_BYTES) : ByteBuffer.allocate(DENSE_BYTES)).order(ByteOrder.nativeOrder());
		this.ints = this.buffer.asIntBuffer();
	}

	static int count(long[] valid) {
		int count = 0;
		for (int i = 0; i < WORDS; i++) count += Long.bitCount(valid[i]);
		return count;
	}

	static int bytes(int count) {
		return count <= SPARSE_LIMIT ? SPARSE_BYTES : DENSE_BYTES;
	}

	ByteBuffer encode(long key, long generation, long position, int count, int[] bits, long[] valid) {
		this.buffer.clear().limit(bytes(count));
		this.buffer.putLong(key).putLong(generation).putLong(position).putInt(count).putInt(0);
		for (int word = 0; word < WORDS; word++) this.buffer.putLong(valid[word]);
		if (count <= SPARSE_LIMIT) {
			for (int word = 0; word < WORDS; word++) {
				for (long mask = valid[word]; mask != 0; mask &= mask - 1) {
					this.buffer.putInt(bits[word * Long.SIZE + Long.numberOfTrailingZeros(mask)]);
				}
			}
		} else {
			this.ints.put(VALUES / Integer.BYTES, bits, 0, COLUMNS);
			this.buffer.position(VALUES + COLUMNS * Integer.BYTES);
		}
		Arrays.fill(this.buffer.array(), this.buffer.position(), this.buffer.limit(), (byte) 0);
		this.buffer.putInt(HEADER - Integer.BYTES, this.checksum());
		return this.buffer.rewind();
	}

	ByteBuffer input(int bytes) {
		return this.buffer.clear().limit(bytes);
	}

	/** Validate the entire record before changing either destination array. */
	boolean decode(long key, long generation, long position, int[] bits, long[] valid) {
		this.buffer.flip();
		if (this.buffer.limit() < VALUES || this.buffer.getLong() != key || this.buffer.getLong() != generation
				|| this.buffer.getLong() != position) return false;
		int count = this.buffer.getInt();
		if (count < 1 || count > COLUMNS || bytes(count) != this.buffer.limit()
				|| this.buffer.getInt() != this.checksum()) return false;
		int actual = 0;
		for (int word = 0; word < WORDS; word++) actual += Long.bitCount(this.buffer.getLong());
		if (actual != count) return false;

		this.buffer.position(HEADER);
		for (int word = 0; word < WORDS; word++) valid[word] = this.buffer.getLong();
		if (count <= SPARSE_LIMIT) {
			for (int word = 0; word < WORDS; word++) {
				for (long mask = valid[word]; mask != 0; mask &= mask - 1) {
					bits[word * Long.SIZE + Long.numberOfTrailingZeros(mask)] = this.buffer.getInt();
				}
			}
		} else {
			this.ints.get(VALUES / Integer.BYTES, bits, 0, COLUMNS);
		}
		return true;
	}

	private int checksum() {
		this.checksum.reset();
		int at = this.buffer.position();
		this.checksum.update(this.buffer.position(HEADER));
		this.buffer.position(at);
		return (int) this.checksum.getValue();
	}
}
