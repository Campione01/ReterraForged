package raccoonman.reterraforged.world.worldgen.surface;

import java.util.BitSet;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField.Vent;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The two hollows can meet well above the lava. Follow the connected bed to the saddle, then let the cover break up. */
final class CraterFloor {
	private static final int BELT = 12;
	private static final byte BLACK = 1, BASALT = 2, TUFF = 3, GRAVEL = 4, EARTH = 5, TUFT = 6;
	private final int west, north, width;
	private final byte[] cover;

	// The lining and the conduit have finished with the flood buffers. Reuse them for both distance fields.
	CraterFloor(CalderaPool pool, Vent vent, int side, short[] bed, int[] queue, BitSet seen) {
		int end = 0;
		for (int i = seen.nextSetBit(0); i >= 0; i = seen.nextSetBit(i + 1)) {
			if (bed[i] < pool.level) {
				queue[end++] = i;
				bed[i] = 0;
			} else seen.clear(i);
		}
		int[] moves = {1, -1, side, -side};
		for (int head = 0; head < end; head++) {
			int i = queue[head];
			for (int move : moves) {
				int j = i + move;
				if (seen.get(j) || bed[j] >= pool.spill) continue;
				seen.set(j);
				bed[j] = (short) (bed[i] + 1);
				queue[end++] = j;
			}
		}
		int floorEnd = end;
		int left = side, right = 0, top = side, bottom = 0;
		for (int head = 0; head < end; head++) {
			int i = queue[head], x = i % side, z = i / side;
			left = Math.min(left, x);
			right = Math.max(right, x);
			top = Math.min(top, z);
			bottom = Math.max(bottom, z);
			int step = head < floorEnd ? 1 : bed[i] + 1;
			if (step > 2 * BELT) continue;
			for (int move : moves) {
				int j = i + move;
				if (seen.get(j) || bed[j] < pool.spill) continue;
				int dx = j % side - side / 2, dz = j / side - side / 2, radius = side / 2 - 1;
				if (dx * dx + dz * dz > radius * radius) continue;
				seen.set(j);
				bed[j] = (short) step;
				queue[end++] = j;
			}
		}
		this.west = vent.x() - side / 2 + left;
		this.north = vent.z() - side / 2 + top;
		this.width = right - left + 1;
		this.cover = new byte[this.width * (bottom - top + 1)];
		for (int k = 0; k < end; k++) {
			int i = queue[k], x = i % side - left, z = i / side - top;
			int dx = this.west + x - pool.mouthX, dz = this.north + z - pool.mouthZ;
			// Negative patches are the fringe. Only the connected floor takes precedence over the flank.
			boolean belt = k >= floorEnd;
			byte patch = material(pool.seed, dx, dz, vent.rim(), bed[i], belt);
			this.cover[z * this.width + x] = belt ? (byte) -patch : patch;
		}
	}

	private static byte material(int seed, int x, int z, float rim, int distance, boolean belt) {
		// Turn the three grids by 21, 54 and -10 degrees. Bend the broad patches along the smaller fractures.
		double u = .587785 * x - .809017 * z, v = .809017 * x + .587785 * z;
		double joint = LavaCrust.field(seed + 3, u / 6, v / 6);
		double bend = LavaCrust.field(seed + 12, u / 9, v / 9);
		double broad = LavaCrust.field(seed + 4, (.933580 * x - .358368 * z + 3 * joint) / 15,
			(.358368 * x + .933580 * z + 4 * bend) / 15);
		double grit = LavaCrust.field(seed + 11, (.984808 * x + .173648 * z) / 2.6, (.984808 * z - .173648 * x) / 2.6);
		double patch = .52 * broad + .34 * joint + .14 * grit;
		if (belt) {
			double width = BELT * Math.clamp(1 + broad + .42 * joint, .08, 2);
			if (distance > width) return 0;
			double fade = distance / width;
			int scatter = NoiseUtil.hash2D(seed, x, z) & 255;
			if (fade + .24 * grit + scatter / 640.0 > .74) {
				return fade > .5 && scatter < 18 ? TUFT : EARTH;
			}
		} else patch += .73 * Math.max(0, 1 - distance / (.38 * rim));
		return patch > .84 ? BLACK : patch > .21 ? BASALT : patch < -.31 ? GRAVEL : TUFF;
	}

	private byte at(int x, int z) {
		int i = x - this.west, j = z - this.north;
		return i < 0 || i >= this.width || j < 0 || j >= this.cover.length / this.width ? 0 : this.cover[j * this.width + i];
	}

	boolean bare(int x, int z) {
		return this.at(x, z) != 0;
	}

	boolean floor(int x, int z) {
		return this.at(x, z) > 0;
	}

	void place(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int z) {
		byte patch = this.at(x, z);
		if (patch == 0) return;
		int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
		var top = chunk.getBlockState(pos.set(x, y, z));
		boolean soil = top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.DIRT) || top.is(Blocks.PODZOL);
		if (patch < 0) {
			if (!soil) return;
			patch = (byte) -patch;
		} else if (!soil && !top.is(Blocks.COARSE_DIRT) && !top.is(Blocks.SAND) && !top.is(Blocks.GRAVEL)) return;
		var rock = switch (patch) {
			case BLACK -> Blocks.BLACKSTONE;
			case BASALT -> Blocks.BASALT;
			case GRAVEL -> chunk.getBlockState(pos.setY(y - 1)).isSolidRender(chunk, pos) ? Blocks.GRAVEL : Blocks.TUFF;
			case EARTH, TUFT -> Blocks.COARSE_DIRT;
			default -> Blocks.TUFF;
		};
		chunk.setBlockState(pos.setY(y), rock.defaultBlockState(), false);
		if (patch == TUFT && chunk.getBlockState(pos.setY(y + 1)).isAir()) {
			chunk.setBlockState(pos, Blocks.SHORT_GRASS.defaultBlockState(), false);
		}
	}
}
