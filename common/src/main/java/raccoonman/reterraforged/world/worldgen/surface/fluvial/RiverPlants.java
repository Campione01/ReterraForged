package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.material.Fluids;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;

/** One pass after a chunk's own features. No change to any feature's random sequence or to snow. */
public final class RiverPlants {
	private RiverPlants() {}

	/** A prepared gully has no river row. Include it when the existing chunk header is made. */
	public static boolean classified(Cell c) {
		return c.fluvialPlants() && (c.fluvialClass != 0 || RiverDeposit.shore(c.fluvialReach) || CreekCover.special(c));
	}

	public static void decorate(WorldGenLevel level, ChunkAccess chunk) {
		if (level instanceof WorldGenRegion
				&& (Object) level.getLevel().getChunkSource().randomState() instanceof RTFRandomState state) {
			decorate(state.generatorContext(), level, chunk);
		}
	}

	@Nullable
	static Patch decorate(@Nullable GeneratorContext context, WorldGenLevel level, ChunkAccess chunk) {
		if (context == null || context.fluvialOverlay() == null) return null;
		var pos = chunk.getPos();
		var tile = context.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
		return place(tile, context, level, chunk);
	}

	@Nullable
	static Patch place(Tile.Chunk tile, GeneratorContext context, WorldGenLevel level, ChunkAccess chunk) {
		if (!tile.hasRiverClass()) return null;
		long seed = context.worldSeed();
		var p = new Patch(tile.getBlockX(), tile.getBlockZ(), (int) (seed ^ seed >>> 32), context, level, chunk);
		p.tile = tile;
		RiverDebris.place(p);
		RiverTrees.place(p);
		RiverVegetation.place(p);
		return p;
	}

	static boolean bare(Cell c) {
		if (ColumnClass.rapidStone(c.fluvialClass)) return true;
		if ((c.fluvialReach & RiverDeposit.WOODED) != 0 || FluvialLandform.holdsWater(c.fluvialLandform)
				|| c.fluvialLandform == FluvialLandform.SEA) return false;
		int place = ColumnClass.place(c.fluvialClass);
		if (place == ColumnClass.PLACE_BAR || place == ColumnClass.PLACE_SPIT) return true;
		int cause = RiverDeposit.cause(c.fluvialReach);
		return ((c.fluvialReach & RiverDeposit.LOW) != 0 || ColumnClass.band(c.fluvialClass) == ColumnClass.BAND_WET_EDGE)
			&& (cause == RiverTable.CAUSE_SPIT || cause == RiverTable.CAUSE_BAR);
	}

	/** All coordinates are absolute. Only this chunk is writable. Each terrain column is decoded at most once. */
	static class Patch {
		final int x0, z0, seed;
		final WorldGenLevel level;
		final ChunkAccess chunk;
		final GeneratorContext context;
		private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		private final Cell[] cells = new Cell[256];
		private Tile.Chunk tile;
		int boulders, logs, trees, reeds, plants, roots, shrubs;

		Patch(int x0, int z0, int seed, GeneratorContext context, WorldGenLevel level, ChunkAccess chunk) {
			this.x0 = x0;
			this.z0 = z0;
			this.seed = seed;
			this.context = context;
			this.level = level;
			this.chunk = chunk;
		}

		boolean in(int x, int z) {
			return ((x - this.x0 | z - this.z0) & ~15) == 0;
		}

		Cell cell(int x, int z) {
			int at = (z - this.z0) * 16 + x - this.x0;
			Cell result = this.cells[at];
			if (result == null) this.cells[at] = result = this.tile.getCell(x, z);
			return result;
		}

		int floor(int x, int z) {
			return WaterSurfaceResolver.floorY(cell(x, z), this.context.levels);
		}

		int water(int x, int z) {
			return WaterSurfaceResolver.surfaceY(cell(x, z), this.context.levels);
		}

		boolean head(int x, int z) { return (WetBed.growth(cell(x, z)) & RiverGrowth.HEAD) != 0; }
		boolean group(int x, int z) { return (cell(x, z).fluvialGrowth & RiverGrowth.BELT) != 0; }
		boolean rockGroup(int x, int z) { return (cell(x, z).fluvialGrowth & RiverGrowth.ROCKS) != 0; }
		boolean gorge(int x, int z) { return (cell(x, z).fluvialGrowth & RiverGrowth.GORGE) != 0; }

		Holder<Biome> biome(int x, int z) {
			return this.level.getBiome(this.pos.set(x, Math.max(floor(x, z), water(x, z)) + 1, z));
		}

		boolean cold(int x, int z) {
			return unsuitable(x, z, false);
		}

		boolean unsuitable(int x, int z, boolean nativeOnly) {
			var type = cell(x, z).biome;
			if (type == BiomeType.TUNDRA || type == BiomeType.ALPINE) return true;
			int y = Math.max(floor(x, z), water(x, z));
			if (state(x, y, z).is(BlockTags.SNOW) || state(x, y + 1, z).is(BlockTags.SNOW)) return true;
			var local = biome(x, z);
			return nativeOnly && RiverCover.foreign(local) || local.value().coldEnoughToSnow(this.pos.set(x, y + 1, z));
		}

		BlockState state(int x, int y, int z) {
			return this.level.getBlockState(this.pos.set(x, y, z));
		}

		boolean earth(BlockState state) {
			return state.is(BlockTags.DIRT) || state.is(Blocks.MUD) || state.is(Blocks.PACKED_MUD);
		}

		boolean stillSurface(int x, int y, int z) {
			var fluid = state(x, y, z).getFluidState();
			// Check the source itself even when the neighbouring chunk has already planted it.
			return fluid.isSourceOfType(Fluids.WATER) && state(x, y + 1, z).getFluidState().isEmpty()
				&& quiet(x, y, z, fluid.createLegacyBlock());
		}

		boolean quiet(int x, int y, int z) {
			return quiet(x, y, z, state(x, y, z));
		}

		private boolean quiet(int x, int y, int z, BlockState here) {
			if (FluvialFeatureGuard.flowsNear(this.level, this.pos.set(x, y, z))) return false;
			if (here.is(Blocks.WATER)) {
				if (!here.getFluidState().isSource()) return false;
				// A neighbour can supply cane or support debris even when aquatic planting is excluded there.
				var overlay = this.context.fluvialOverlay();
				return overlay == null || !overlay.intersects(x, z, x, z) || !FluvialFeatureGuard.rillSource(overlay, x, z);
			}
			return here.getFluidState().isEmpty();
		}

		boolean clear(int x, int y, int z) {
			return in(x, z) && cell(x, z).fluvialPlants() && !this.chunk.isOutsideBuildHeight(y) && state(x, y, z).isAir()
				&& !cold(x, z) && quiet(x, y, z);
		}

		boolean put(int x, int y, int z, BlockState block) {
			if (!block.getFluidState().isEmpty() || !clear(x, y, z)) return false;
			if (block.is(Blocks.LILY_PAD) && FluvialFeatureGuard.iceLake(this.context, x, z)) return false;
			this.chunk.setBlockState(this.pos.set(x, y, z), block, false);
			return true;
		}

		/** Waterlogging consumes one existing, still source at the same height. Never create a higher source. */
		boolean immerse(int x, int y, int z, BlockState block) {
			if (!in(x, z) || !cell(x, z).fluvialPlants() || y > water(x, z) || !state(x, y, z).is(Blocks.WATER)
					|| !block.getFluidState().isSourceOfType(Fluids.WATER) || cold(x, z) || !quiet(x, y, z)
					|| FluvialFeatureGuard.iceLake(this.context, x, z)) return false;
			this.chunk.setBlockState(this.pos.set(x, y, z), block, false);
			return true;
		}
	}
}
