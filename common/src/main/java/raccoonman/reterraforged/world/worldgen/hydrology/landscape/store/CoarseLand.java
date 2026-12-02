package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * The coarse land of one landmass: the nodes of the world-aligned grid of {@code spacing} blocks that the resolver found to be its
 * land. Node (gx, gz) stands for the blocks gx * spacing .. gx * spacing + spacing - 1 (floor division, as
 * HydrologyDomainDescriptor.containsCoarseLand has it). Ordinary masks use a tight bitmap; large fine-grid boxes keep sorted
 * coordinates instead, without allocating their empty interior. The original bundle encoding remains bitmap-only.
 */
public final class CoarseLand {
	/** 1024 x 4096 nodes or any other box of that many bits; far beyond what the resolver's extent limit allows. */
	static final int MAXIMUM_NODES = 1 << 22;
	static final int MAXIMUM_SPARSE_NODES = 16_000_000;
	private static final int DENSE = 0, SPARSE = 1;

	private final int spacing, minX, minZ, width, height, count;
	private final byte[] bits;
	private final long[] sparse;

	private CoarseLand(int spacing, int minX, int minZ, int width, int height, byte[] bits) {
		if (spacing < 1 || width < 1 || height < 1 || (long) width * height > MAXIMUM_NODES || bits.length != ((long) width * height + 7) / 8
			|| (long) minX + width - 1 > Integer.MAX_VALUE || (long) minZ + height - 1 > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Coarse land box is invalid");
		}
		this.spacing = spacing;
		this.minX = minX;
		this.minZ = minZ;
		this.width = width;
		this.height = height;
		this.bits = bits;
		this.sparse = null;
		int count = 0;
		boolean west = false, east = false, north = false, south = false;
		for (int z = 0; z < height; z++) {
			for (int x = 0; x < width; x++) {
				if (this.bit(x, z)) {
					count++;
					west |= x == 0;
					east |= x == width - 1;
					north |= z == 0;
					south |= z == height - 1;
				}
			}
		}
		for (long index = (long) width * height; index < bits.length * 8L; index++) {
			if ((bits[(int) (index >>> 3)] & (1 << (index & 7))) != 0) {
				throw new IllegalArgumentException("Coarse land bitmap has bits beyond its box");
			}
		}
		if (!(west && east && north && south)) {
			throw new IllegalArgumentException("Coarse land box is not the tight box of its nodes");
		}
		this.count = count;
	}

	private CoarseLand(int spacing, int minX, int minZ, int width, int height, long[] sparse) {
		if (spacing < 1 || width < 1 || height < 1 || sparse.length < 1 || sparse.length > MAXIMUM_SPARSE_NODES) {
			throw new IllegalArgumentException("Sparse land mask is invalid");
		}
		this.spacing = spacing;
		this.minX = minX;
		this.minZ = minZ;
		this.width = width;
		this.height = height;
		this.count = sparse.length;
		this.bits = null;
		this.sparse = sparse;
	}

	/** From grid coordinates packed as ((long) gx << 32) | (gz & 0xFFFFFFFFL), in any order; duplicates count once. */
	public static CoarseLand of(int spacing, long[] packedNodes) {
		if (spacing < 1 || packedNodes == null || packedNodes.length == 0) {
			throw new IllegalArgumentException("A landmass has at least one coarse land node");
		}
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long packed : packedNodes) {
			int x = (int) (packed >> 32), z = (int) packed;
			minX = Math.min(minX, x);
			maxX = Math.max(maxX, x);
			minZ = Math.min(minZ, z);
			maxZ = Math.max(maxZ, z);
		}
		long width = (long) maxX - minX + 1, height = (long) maxZ - minZ + 1;
		if (width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Land mask dimensions are not representable");
		}
		if (width * height > MAXIMUM_NODES) {
			long[] sorted = packedNodes.clone();
			Arrays.sort(sorted);
			int count = 1;
			for (int i = 1; i < sorted.length; i++) {
				if (sorted[i] != sorted[count - 1]) sorted[count++] = sorted[i];
			}
			return new CoarseLand(spacing, minX, minZ, (int) width, (int) height,
				count == sorted.length ? sorted : Arrays.copyOf(sorted, count));
		}
		byte[] bits = new byte[(int) ((width * height + 7) / 8)];
		for (long packed : packedNodes) {
			long index = ((int) packed - (long) minZ) * width + ((int) (packed >> 32) - (long) minX);
			bits[(int) (index >>> 3)] |= (byte) (1 << (index & 7));
		}
		return new CoarseLand(spacing, minX, minZ, (int) width, (int) height, bits);
	}

	public int spacing() {
		return this.spacing;
	}

	/** The tight box in grid coordinates. */
	public int minX() {
		return this.minX;
	}

	public int minZ() {
		return this.minZ;
	}

	public int width() {
		return this.width;
	}

	public int height() {
		return this.height;
	}

	public int count() {
		return this.count;
	}

	public boolean contains(int gridX, int gridZ) {
		if (this.sparse != null) {
			return Arrays.binarySearch(this.sparse, ((long) gridX << 32) | Integer.toUnsignedLong(gridZ)) >= 0;
		}
		long x = (long) gridX - this.minX, z = (long) gridZ - this.minZ;
		return x >= 0 && z >= 0 && x < this.width && z < this.height && this.bit((int) x, (int) z);
	}

	public boolean containsBlock(int blockX, int blockZ) {
		return this.contains(Math.floorDiv(blockX, this.spacing), Math.floorDiv(blockZ, this.spacing));
	}

	/** The nodes, packed as {@link #of} takes them, ascending. */
	public long[] packed() {
		if (this.sparse != null) return this.sparse.clone();
		long[] nodes = new long[this.count];
		int next = 0;
		for (int z = 0; z < this.height; z++) {
			for (int x = 0; x < this.width; x++) {
				if (this.bit(x, z)) {
					nodes[next++] = ((long) (this.minX + x) << 32) | Integer.toUnsignedLong(this.minZ + z);
				}
			}
		}
		Arrays.sort(nodes);
		return nodes;
	}

	private boolean bit(int x, int z) {
		long index = (long) z * this.width + x;
		return (this.bits[(int) (index >>> 3)] & (1 << (index & 7))) != 0;
	}

	void write(DataOutputStream output) throws IOException {
		if (this.sparse != null) throw new IOException("The v1 bundle format cannot hold this sparse land mask");
		output.writeInt(this.spacing);
		output.writeInt(this.minX);
		output.writeInt(this.minZ);
		output.writeInt(this.width);
		output.writeInt(this.height);
		output.write(this.bits);
	}

	static CoarseLand read(DataInputStream input) throws IOException {
		int spacing = input.readInt(), minX = input.readInt(), minZ = input.readInt(), width = input.readInt(), height = input.readInt();
		if (width < 1 || height < 1 || (long) width * height > MAXIMUM_NODES) {
			throw new IllegalArgumentException("Coarse land box is invalid");
		}
		int length = (int) (((long) width * height + 7) / 8);
		if (length > input.available()) throw new IOException("Coarse land bitmap is truncated");
		byte[] bits = new byte[length];
		input.readFully(bits);
		return new CoarseLand(spacing, minX, minZ, width, height, bits);
	}

	void writeStore(DataOutputStream output) throws IOException {
		output.writeByte(this.sparse == null ? DENSE : SPARSE);
		if (this.sparse == null) {
			this.write(output);
		} else {
			output.writeInt(this.spacing);
			output.writeInt(this.sparse.length);
			for (long node : this.sparse) output.writeLong(node);
		}
	}

	static CoarseLand readStore(DataInputStream input) throws IOException {
		int encoding = input.readUnsignedByte();
		if (encoding == DENSE) return read(input);
		if (encoding != SPARSE) throw new IOException("Unknown store land-mask encoding");
		int spacing = input.readInt(), count = input.readInt();
		if (spacing < 1 || count < 1 || count > MAXIMUM_SPARSE_NODES || (long) count * Long.BYTES > input.available()) {
			throw new IOException("Sparse land-mask length is invalid");
		}
		long[] nodes = new long[count];
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < count; i++) {
			long node = input.readLong();
			if (i > 0 && node <= nodes[i - 1]) throw new IOException("Sparse land nodes are not strictly ascending");
			nodes[i] = node;
			int x = (int) (node >> 32), z = (int) node;
			minX = Math.min(minX, x);
			maxX = Math.max(maxX, x);
			minZ = Math.min(minZ, z);
			maxZ = Math.max(maxZ, z);
		}
		long width = (long) maxX - minX + 1, height = (long) maxZ - minZ + 1;
		if (width > Integer.MAX_VALUE || height > Integer.MAX_VALUE || width * height <= MAXIMUM_NODES) {
			throw new IOException("Sparse land-mask box is not canonical");
		}
		return new CoarseLand(spacing, minX, minZ, (int) width, (int) height, nodes);
	}

	boolean sameNodes(long[] sortedNodes) {
		if (sortedNodes.length != this.count) return false;
		if (this.sparse != null) return Arrays.equals(this.sparse, sortedNodes);
		for (int i = 0; i < sortedNodes.length; i++) {
			long node = sortedNodes[i];
			if (i > 0 && node <= sortedNodes[i - 1] || !this.contains((int) (node >> 32), (int) node)) return false;
		}
		return true;
	}

	@Override
	public boolean equals(Object other) {
		return other == this || other instanceof CoarseLand land && this.spacing == land.spacing && this.minX == land.minX && this.minZ == land.minZ
			&& this.width == land.width && this.height == land.height && Arrays.equals(this.bits, land.bits) && Arrays.equals(this.sparse, land.sparse);
	}

	@Override
	public int hashCode() {
		return 31 * (31 * (31 * this.spacing + this.minX) + this.minZ) + (this.sparse == null ? Arrays.hashCode(this.bits) : Arrays.hashCode(this.sparse));
	}

	@Override
	public String toString() {
		return "CoarseLand[" + this.count + " nodes of " + this.spacing + " blocks in " + this.width + " x " + this.height + " at " + this.minX + "," + this.minZ + "]";
	}
}
