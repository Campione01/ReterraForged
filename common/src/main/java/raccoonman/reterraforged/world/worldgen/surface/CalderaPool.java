package raccoonman.reterraforged.world.worldgen.surface;

import java.util.BitSet;
import java.util.function.IntBinaryOperator;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField.Vent;

// Follows surface/VolcanoCalderaBuilder.java at fc15ee3b86, MIT, FreeTerraForged Contributors.
/** One spill proof for the entire vent, irrespective of which chunk first needs it. */
final class CalderaPool {
	final int level;
	final int floor;
	final int spill;
	final int seed;
	final int mouthX;
	final int mouthZ;
	final LavaCrust crust;
	final int front;
	final MagmaConduit conduit;
	@Nullable final CraterFloor cover;
	private final int minX;
	private final int minZ;
	private final int width;
	private final int height;
	private final byte[] depths;

	private CalderaPool(Flood flood, int lava, int lowest, int count, int west, int north, int east, int south,
			BitSet inside) {
		this.level = lava;
		this.floor = lowest;
		this.spill = flood.spill;
		this.mouthX = flood.x0 + flood.pit % flood.side;
		this.mouthZ = flood.z0 + flood.pit / flood.side;
		this.seed = flood.vent.seed();
		this.crust = new LavaCrust(this.seed, count);
		int[] cooling = new int[LavaCrust.BINS];
		this.minX = flood.x0 + west;
		this.minZ = flood.z0 + north;
		this.width = east - west + 1;
		this.height = south - north + 1;
		this.depths = new byte[this.width * this.height];
		for (int i = inside.nextSetBit(0); i >= 0; i = inside.nextSetBit(i + 1)) {
			int delta = lava - flood.bed[i];
			// Positive depths hold lava. Negative entries record dry rock up to three blocks above it.
			int j = i % flood.side - west + (i / flood.side - north) * this.width;
			this.depths[j] = (byte) (delta > 0 ? Math.min(32, delta) : Math.max(-4, delta - 1));
			if (delta > 0) {
				int dx = i % flood.side - flood.pit % flood.side;
				int dz = i / flood.side - flood.pit / flood.side;
				cooling[this.crust.cooling(dx, dz)]++;
			}
		}
		this.front = this.crust.front(cooling, count);
		this.conduit = new MagmaConduit(this, flood.vent, flood.minY + 5, flood.bed[flood.pit], flood::ground);
		this.cover = flood.cover ? new CraterFloor(this, flood.vent, flood.side, flood.bed, flood.next, inside) : null;
	}

	int depth(int x, int z) {
		int i = x - this.minX;
		int j = z - this.minZ;
		return i < 0 || j < 0 || i >= this.width || j >= this.height ? 0 : this.depths[i + j * this.width];
	}

	// A dry shore keeps its original lining when the splash does not reach the bed.
	int splashTop(int dx, int dz, int depth, double glass) {
		int bed = this.level - depth - 1;
		if (depth <= -4) return bed - 1;
		double splash = LavaCrust.field(this.seed + 4, dx / 15.0, dz / 15.0) + .46 * glass;
		return splash > -.1 ? Math.min(this.spill - 1, bed + (splash > .54 ? 2 : 1)) : bed - 1;
	}

	boolean intersects(BoundingBox box) {
		if (box.maxY() >= this.floor - 3 && box.minY() <= this.spill) {
			int east = Math.min(this.minX + this.width - 1, box.maxX());
			int south = Math.min(this.minZ + this.height - 1, box.maxZ());
			for (int z = Math.max(this.minZ, box.minZ()); z <= south; z++) {
				for (int x = Math.max(this.minX, box.minX()); x <= east; x++) {
					int depth = depth(x, z);
					if (depth == 0) continue;
					if (box.minY() <= this.level) return true;
					int dx = x - this.mouthX, dz = z - this.mouthZ;
					if (depth > 0) {
						if (box.minY() <= this.level + this.crust.rise(this, dx, dz)) return true;
					} else if (box.minY() <= this.level - depth - 1 || box.minY() <= splashTop(dx, dz, depth,
							LavaCrust.field(this.seed + 3, dx / 6.0, dz / 6.0))) return true;
				}
			}
		}
		return this.conduit.intersects(box, this.mouthX, this.mouthZ);
	}

	@Nullable
	static CalderaPool prove(Vent vent, int minY, int maxY, int sea, IntBinaryOperator terrain) {
		return prove(vent, minY, maxY, sea, terrain, false);
	}

	@Nullable
	static CalderaPool prove(Vent vent, int minY, int maxY, int sea, IntBinaryOperator terrain, boolean cover) {
		return new Flood(vent, minY, maxY, terrain, cover).find(sea);
	}

	private static final class Flood {
		private final Vent vent;
		private final boolean cover;
		private final int minY, side, x0, z0;
		private final short[] bed;
		private final int[] next;
		private final int[] heads;
		private int pit = -1;
		private int spill;
		private int depth;
		private int distance;

		Flood(Vent vent, int minY, int maxY, IntBinaryOperator terrain, boolean cover) {
			this.cover = cover;
			this.vent = vent;
			this.minY = minY;
			// The exterior is a free outlet. Even the most distorted rim lies inside this preserved disk.
			int radius = (int) Math.ceil(vent.rim() * 1.6);
			this.side = 2 * radius + 3;
			this.x0 = vent.x() - radius - 1;
			this.z0 = vent.z() - radius - 1;
			this.bed = new short[this.side * this.side];
			this.next = new int[this.bed.length];
			this.heads = new int[maxY - minY];
			for (int dz = -radius; dz <= radius; dz++) {
				for (int dx = -radius; dx <= radius; dx++) {
					int d2 = dx * dx + dz * dz;
					if (d2 > radius * radius) continue;
					int x = vent.x() + dx;
					int z = vent.z() + dz;
					int i = index(x, z);
					this.bed[i] = (short) Math.clamp(terrain.applyAsInt(x, z), minY, maxY - 1);
					this.next[i] = -1;
					if (d2 + 2 * Math.max(Math.abs(dx), Math.abs(dz)) + 1 > radius * radius) offer(i, minY);
				}
			}
		}

		private int index(int x, int z) {
			return (z - this.z0) * this.side + x - this.x0;
		}

		int ground(int x, int z) {
			if (x < this.x0 || z < this.z0 || x >= this.x0 + this.side || z >= this.z0 + this.side) return this.minY;
			return this.bed[index(x, z)];
		}

		// Water levels are integers. One link per column replaces both the heap and the spill grid.
		// The first neighbour popped gives the minimum escape level through already reached rock.
		private void offer(int i, int saddle) {
			if (this.next[i] != -1) return;
			int bucket = Math.max(saddle, this.bed[i]) - this.minY;
			this.next[i] = this.heads[bucket];
			this.heads[bucket] = i;
		}

		@Nullable
		CalderaPool find(int sea) {
			double interior = 0.75 * this.vent.rim();
			for (int bucket = 0; bucket < this.heads.length; bucket++) {
				int saddle = bucket + this.minY;
				while (this.heads[bucket] != 0) {
					int i = this.heads[bucket];
					this.heads[bucket] = this.next[i];
					int dx = i % this.side - this.side / 2;
					int dz = i / this.side - this.side / 2;
					int d2 = dx * dx + dz * dz;
					int drop = saddle - this.bed[i];
					if (d2 <= interior * interior && (drop > this.depth || drop == this.depth
							&& (saddle > this.spill || saddle == this.spill && d2 < this.distance))) {
						this.pit = i;
						this.spill = saddle;
						this.depth = drop;
						this.distance = d2;
					}
					offer(i - 1, saddle);
					offer(i + 1, saddle);
					offer(i - this.side, saddle);
					offer(i + this.side, saddle);
				}
			}
			if (this.depth < 5 || this.spill < sea + 6 || this.bed[this.pit] < this.minY + 16) return null;
			int freeboard = this.depth >= 10 ? 5 : this.depth >= 7 ? 4 : 3;
			int lava = Math.min(this.spill - freeboard, this.bed[this.pit] + Math.min(32, Math.round(0.56F * this.depth)));
			return floodPool(lava);
		}

		@Nullable
		private CalderaPool floodPool(int lava) {
			// A path below lava + 3 to the exterior would contradict the saddle. Include its first
			// enclosing rock as well, so a cave in the density field cannot puncture the proof.
			BitSet inside = new BitSet(this.bed.length);
			int[] queue = this.next;
			int tail = 1;
			queue[0] = this.pit;
			inside.set(this.pit);
			int[] moves = {1, -1, this.side, -this.side};
			int wet = 0, lowest = lava, west = this.side, north = this.side, east = 0, south = 0;
			for (int head = 0; head < tail; head++) {
				int i = queue[head];
				int x = i % this.side;
				int z = i / this.side;
				west = Math.min(west, x);
				east = Math.max(east, x);
				north = Math.min(north, z);
				south = Math.max(south, z);
				if (this.bed[i] >= lava + 3) continue;
				if (this.bed[i] < lava) {
					wet++;
					lowest = Math.min(lowest, Math.max(this.bed[i], lava - 32));
				}
				for (int move : moves) {
					int j = i + move;
					if (!inside.get(j)) {
						inside.set(j);
						queue[tail++] = j;
					}
				}
			}
			if (wet < 16 || lowest < this.minY + 8) return null;
			return new CalderaPool(this, lava, lowest, wet, west, north, east, south, inside);
		}
	}
}
