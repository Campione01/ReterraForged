package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.BitSet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.MutableFunctionContext;

/** Follow an aquifer shell through the columns of this chunk before the surface rules dress it. */
final class ChannelRoof {
	private static final int SIDE = WaterPlan.CHUNK_SIZE;

	interface Ground {
		int floor(int x, int z);
		boolean marked(int x, int z);
	}

	private final BitSet seen = new BitSet(WaterPlan.COLUMNS);
	private final BitSet channels = new BitSet(WaterPlan.COLUMNS);
	private final BitSet cuts = new BitSet();
	private final int[] queue = new int[WaterPlan.COLUMNS];
	private final MutableFunctionContext sample = new MutableFunctionContext();
	private DensityFunction beard;
	private int size;

	static int highest(ChunkAccess chunk, int x, int z) {
		return chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
	}

	// Each edge has one bit per face. A channel immediately outside the chunk
	// can touch the first dry column here even if the channel turns away.
	static long edge(int x, int z) {
		if (x >= 0 && x < SIDE) {
			if (z == -1) return 1L << x;
			if (z == SIDE) return 1L << (SIDE + x);
		} else if (z >= 0 && z < SIDE) {
			if (x == -1) return 1L << (2 * SIDE + z);
			if (x == SIDE) return 1L << (3 * SIDE + z);
		}
		return 0;
	}

	// The planner samples one whole chunk plus its ring in every direction.
	// A walk next door can start anywhere in that chunk or on its four faces.
	static long facing(int x, int z) {
		long faces = 0;
		if (seed(x, z + SIDE)) faces |= 1L;
		if (seed(x, z - SIDE)) faces |= 1L << SIDE;
		if (seed(x + SIDE, z)) faces |= 1L << (2 * SIDE);
		if (seed(x - SIDE, z)) faces |= 1L << (3 * SIDE);
		return faces * ((1L << SIDE) - 1);
	}

	private static boolean seed(int x, int z) {
		return (x >= 0 && x < SIDE && z >= -1 && z <= SIDE) || (z >= 0 && z < SIDE && (x == -1 || x == SIDE));
	}

	private static int inside(int face) {
		int offset = face % SIDE;
		return switch (face / SIDE) {
			case 0 -> offset;
			case 1 -> WaterPlan.column(offset, SIDE - 1);
			case 2 -> WaterPlan.column(0, offset);
			default -> WaterPlan.column(SIDE - 1, offset);
		};
	}

	private void visit(int i) {
		if (!seen.get(i)) {
			seen.set(i);
			queue[size++] = i;
		}
	}

	private void beside(int i) {
		if (i % SIDE != 0) visit(i - 1);
		if (i % SIDE != SIDE - 1) visit(i + 1);
		if (i >= SIDE) visit(i - SIDE);
		if (i + SIDE < WaterPlan.COLUMNS) visit(i + SIDE);
	}

	static boolean banks(ChannelRoof roof, ChunkAccess chunk, WaterPlan plan, Ground ground, long edge, int sea,
			BlockPos.MutableBlockPos pos, BlockState stone) {
		int k = 0;
		while (edge != 0 || roof != null && k < roof.size) {
			int i;
			if (edge != 0) {
				i = inside(Long.numberOfTrailingZeros(edge));
				edge &= edge - 1;
				if (plan.hasWater(i) || roof != null && roof.seen.get(i)) continue;
			} else {
				i = roof.queue[k++];
				if (roof.channels.get(i)) continue;
			}
			int x = plan.minBlockX() + i % SIDE, z = plan.minBlockZ() + i / SIDE;
			int high = highest(chunk, x, z);
			int keep = plan.hasSeal(i) ? Math.max(sea, plan.sealTop(i)) : sea;
			if (plan.hasWater(i)) keep = Math.max(keep, plan.waterTop(i));
			if (high <= keep) continue;
			int floor = Math.max(keep, ground.floor(x, z));
			if (high <= floor || !ground.marked(x, z)) continue;
			if (roof == null) roof = new ChannelRoof();
			roof.scan(chunk, pos, i, x, z, high, floor, stone);
		}
		return roof != null && roof.open(chunk, plan, ground, pos, stone);
	}

	void channel(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int i, int x, int z, int high, int floor, BlockState stone) {
		this.channels.set(i);
		this.scan(chunk, pos, i, x, z, high, floor, stone);
	}

	private void scan(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int i, int x, int z, int high, int floor, BlockState stone) {
		this.seen.set(i);
		if (this.beard == null) {
			// Surface generation already has the NoiseChunk that raised the footing.
			// Do not build a second one or infer a footing from the block material.
			var noise = chunk.getOrCreateNoiseChunk(missing -> null);
			if (noise == null && (!chunk.getAllReferences().isEmpty() || !chunk.getAllStarts().isEmpty())) return;
			var marker = DensityFunctions.BeardifierMarker.INSTANCE;
			this.beard = noise == null ? marker : noise.wrap(marker);
		}
		boolean hit = false;
		boolean supportsBlock = false;
		for (int y = high; y > floor; y--) {
			BlockState state = chunk.getBlockState(pos.set(x, y, z));
			if (state == stone && (supportsBlock || this.beard != DensityFunctions.BeardifierMarker.INSTANCE
					&& this.beard.compute(this.sample.at(x, y, z)) > 0.0)) break;
			if (state == stone || state.is(Blocks.WATER)) {
				this.cuts.set((y - chunk.getMinBuildHeight()) * WaterPlan.COLUMNS + i);
				hit = true;
			}
			supportsBlock = state != stone && !state.isAir() && !state.is(Blocks.WATER);
		}
		if (hit) this.beside(i);
	}

	// Wait for the whole walk. Water in the next column may itself be going away.
	private boolean open(ChunkAccess chunk, WaterPlan plan, Ground ground, BlockPos.MutableBlockPos pos, BlockState stone) {
		boolean changed = false;
		for (int bit = this.cuts.length() - 1; bit >= 0; bit = this.cuts.previousSetBit(bit - 1)) {
			int i = bit % WaterPlan.COLUMNS, y = chunk.getMinBuildHeight() + bit / WaterPlan.COLUMNS;
			int x = plan.minBlockX() + i % SIDE, z = plan.minBlockZ() + i / SIDE;
			boolean channel = this.channels.get(i);
			boolean seal = retained(chunk, plan, ground, pos, x - 1, y, z, channel) || retained(chunk, plan, ground, pos, x + 1, y, z, channel)
					|| retained(chunk, plan, ground, pos, x, y, z - 1, channel) || retained(chunk, plan, ground, pos, x, y, z + 1, channel);
			BlockState wanted = seal ? stone : Blocks.AIR.defaultBlockState();
			// Keep the foot of the shell attached to the bank under a single wet layer.
			if (seal && bit >= WaterPlan.COLUMNS && chunk.getBlockState(pos.set(x, y - 1, z)) == stone) {
				this.cuts.clear(bit - WaterPlan.COLUMNS);
			}
			if (chunk.getBlockState(pos.set(x, y, z)) != wanted) {
				chunk.setBlockState(pos, wanted, false);
				changed = true;
			}
		}
		return changed;
	}

	private boolean retained(ChunkAccess chunk, WaterPlan plan, Ground ground, BlockPos.MutableBlockPos pos, int x, int y, int z, boolean channel) {
		int dx = x - plan.minBlockX(), dz = z - plan.minBlockZ();
		if (dx < 0 || dx >= SIDE || dz < 0 || dz >= SIDE) {
			// A dry cut stops against higher ground. Only a channel itself must
			// stay open even there, so its direct neighbour seals on its own side.
			return !ground.marked(x, z) || !channel && y <= ground.floor(x, z);
		}
		int i = WaterPlan.column(dx, dz);
		if (plan.hasWater(i) && y > plan.bed(i) && y <= plan.waterTop(i)) return false;
		return !this.cuts.get((y - chunk.getMinBuildHeight()) * WaterPlan.COLUMNS + i)
				&& chunk.getBlockState(pos.set(x, y, z)).is(Blocks.WATER);
	}

	// Across a marked boundary the water side owns the face. Only close actual
	// water left after its own walk. Neither side has to read the other's blocks.
	static boolean closeBorder(ChunkAccess chunk, WaterPlan plan, Ground ground, long faces, long edges, int sea,
			BlockPos.MutableBlockPos pos, BlockState stone) {
		boolean changed = false;
		int top = chunk.getHighestFilledSectionIndex();
		int bottom = Math.max(0, chunk.getSectionIndex(sea + 1));
		while (top >= bottom && !chunk.getSection(top).maybeHas(state -> state.is(Blocks.WATER))) top--;
		if (top < bottom) return false;
		int ceiling = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(top) + 1) - 1;
		if (ceiling <= sea) return false;
		while (faces != 0) {
			int face = Long.numberOfTrailingZeros(faces);
			faces &= faces - 1;
			int i = inside(face), side = face / SIDE;
			int x = plan.minBlockX() + i % SIDE, z = plan.minBlockZ() + i / SIDE;
			int low = sea;
			boolean known = false;
			for (int y = Math.min(ceiling, highest(chunk, x, z)); y > low; y--) {
				if (plan.hasWater(i) && y > plan.bed(i) && y <= plan.waterTop(i)) continue;
				if (!chunk.getBlockState(pos.set(x, y, z)).is(Blocks.WATER)) continue;
				if (!known) {
					int nx = x + (side == 2 ? -1 : side == 3 ? 1 : 0);
					int nz = z + (side == 0 ? -1 : side == 1 ? 1 : 0);
					if (!ground.marked(x, z) || !ground.marked(nx, nz)) break;
					int opposite = ground.floor(nx, nz);
					if (opposite != Integer.MAX_VALUE) low = Math.max(low, opposite);
					if ((edges & (1L << face)) == 0) low = Math.max(low, ground.floor(x, z));
					if (y <= low) break;
					known = true;
				}
				chunk.setBlockState(pos, stone, false);
				changed = true;
			}
		}
		return changed;
	}
}
