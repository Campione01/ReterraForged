package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature;
import net.minecraft.world.level.levelgen.feature.BlockBlobFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.IcebergFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.UnderwaterMagmaFeature;
import net.minecraft.world.level.levelgen.feature.configurations.UnderwaterMagmaConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.trunkplacers.DarkOakTrunkPlacer;
import net.minecraft.world.level.levelgen.feature.trunkplacers.GiantTrunkPlacer;
import raccoonman.reterraforged.compat.tsuki.HotSpring;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * Keeps trunks and boulders out of REALISTIC water. A feature that plants a trunk (the game's trees and huge mushrooms, RTF's tree
 * templates) is refused when a column of its trunk is a wetted column; its canopy may reach over water. A boulder (the game's
 * forest rock, BlockBlobFeature) is refused when its origin column is wetted or a wetted column lies within {@link #ROCK_CLEARANCE}
 * blocks of it, in channels and lakes alike. The game's underwater magma is refused when a wetted column lies within its placement
 * radius of the origin: our ice is in place before features run, so the OCEAN_FLOOR_WG heightmap stands on the ice and the water
 * under it passes the feature's "two blocks below the floor" test, which in the game only underground water does. The game's
 * iceberg is refused when a wetted column lies within {@link #ICEBERG_REACH} blocks of its origin: it builds its ice there from
 * the sea's level down, over a river mouth too, and would fill the channel's bed. The {@link HotSpring} of another mod is refused
 * when one of the columns it takes is wetted. Trunks, icebergs, hot springs and the game's ice spikes
 * also stay out of the water of wide mouths and lagoons. The game's
 * seagrass, tall seagrass and kelp do not see flowing water in a wetted column as water ({@link #hidesFlowingWater}), so they grow
 * in still (source) water only and never turn a planned flowing block into a source; nor still water with flowing or falling water
 * within one block, so no plant stands in a pocket beside a cascade. A rill's narrow source is also kept clear. Everything else is left alone (disks, lily
 * pads, ores). Only wetted columns are asked, and only the overlay's own cells are wetted, so nothing outside the overlay's land is
 * touched. Callers reach this class only past a null check of the context's fluvial overlay.
 */
public final class FluvialFeatureGuard {
	public static final int ROCK_CLEARANCE = 2;
	/** The farthest the game's iceberg reaches from its origin along x or z (IcebergFeature: blocks from -11 to 10). */
	public static final int ICEBERG_REACH = 11;

	private FluvialFeatureGuard() {
	}

	/** Whether the game feature at origin must not be placed; false for every feature the guard does not cover. */
	public static boolean refuses(GeneratorContext context, Feature<?> feature, FeatureConfiguration config, BlockPos origin) {
		if (feature instanceof TreeFeature) {
			boolean wide = config instanceof TreeConfiguration tree && (tree.trunkPlacer instanceof GiantTrunkPlacer || tree.trunkPlacer instanceof DarkOakTrunkPlacer);
			return refusesTrunk(context, origin.getX(), origin.getZ(), wide ? WIDE : SINGLE);
		}
		if (feature instanceof AbstractHugeMushroomFeature) {
			return refusesTrunk(context, origin.getX(), origin.getZ(), SINGLE);
		}
		if (feature instanceof BlockBlobFeature) {
			return refusesRock(context, origin.getX(), origin.getZ());
		}
		if (feature instanceof IcebergFeature) {
			return refusesNear(context, origin.getX(), origin.getZ(), ICEBERG_REACH, true);
		}
		if (feature == Feature.ICE_SPIKE) {
			FluvialOverlay overlay = context.fluvialOverlay();
			int x = origin.getX(), z = origin.getZ();
			if (overlay == null || !overlay.intersects(x, z, x, z)) {
				return false;
			}
			Cell cell = new Cell();
			context.lookup.applyCell(cell, x, z, false, false);
			return cell.fluvialSurface() && cell.fluvialMouthWater();
		}
		if (feature instanceof UnderwaterMagmaFeature) {
			int radius = config instanceof UnderwaterMagmaConfiguration magma ? magma.placementRadiusAroundFloor : 1;
			return refusesNear(context, origin.getX(), origin.getZ(), radius);
		}
		if (feature == HotSpring.FEATURE) {
			return refusesHotSpring(context, origin.getX(), origin.getZ());
		}
		return false;
	}

	/** Whether one of the columns that a hot spring placed at (x, z) takes is wetted. */
	static boolean refusesHotSpring(GeneratorContext context, int x, int z) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(x, z, x + HotSpring.SIDE - 1, z + HotSpring.SIDE - 1)) {
			return false;
		}
		Cell cell = new Cell();
		for (int dz = 0; dz < HotSpring.SIDE; dz++) {
			for (int dx = 0; dx < HotSpring.SIDE; dx++) {
				if (HotSpring.takes(dx, dz) && wetted(context, cell, x + dx, z + dz, true)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * The state the game's water plants (seagrass, tall seagrass, kelp) see at pos: air instead of water in a wetted column where that
	 * water flows or falls, or where flowing or falling water lies within one block of it (the 26 blocks around), so they are not
	 * placed there. A still source in a rill uses its prepared wet mark. Other still sources need no terrain-height lookup.
	 */
	public static BlockState hidesFlowingWater(GeneratorContext context, BlockGetter level, BlockPos pos, BlockState state) {
		if (!state.is(Blocks.WATER)) {
			return state;
		}
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(pos.getX(), pos.getZ(), pos.getX(), pos.getZ())) {
			return state;
		}
		Cell cell = new Cell();
		if (state.getFluidState().isSource() && !flowsNear(level, pos)) {
			int x = pos.getX(), z = pos.getZ();
			if (overlay.owns(x, z)) overlay.mark(cell, x, z);
			return FluvialLandform.isRill(cell.fluvialLandform) ? Blocks.AIR.defaultBlockState() : state;
		}
		return wetted(context, cell, pos.getX(), pos.getZ()) ? Blocks.AIR.defaultBlockState() : state;
	}

	/**
	 * Whether the surface stage's frozen-ocean iceberg pillar (SurfaceSystem.frozenOceanExtension) must skip column (x, z): one the
	 * read layer gives to fluvial water, which includes a mouth's band over the sea. The pillar turns water below the sea's
	 * level into packed ice and snow, and it runs after the water is placed; the open sea keeps its icebergs. The cell is read from
	 * its tile, whatever the cache holds (the landforms of water are the position's).
	 */
	public static boolean keepsPillarOut(GeneratorContext context, int x, int z) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(x, z, x, z)) {
			return false;
		}
		Cell cell = new Cell();
		context.lookup.applyCell(cell, x, z, true, false);
		return cell.fluvialMouthWater() || FluvialLandform.holdsWater(cell.fluvialLandform);
	}

	/** Whether one of the 26 blocks around pos holds flowing or falling water. */
	static boolean flowsNear(BlockGetter level, BlockPos pos) {
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int dy = -1; dy <= 1; dy++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					if (dx == 0 && dy == 0 && dz == 0) {
						continue;
					}
					FluidState fluid = level.getFluidState(at.setWithOffset(pos, dx, dy, dz));
					if (fluid.getType().isSame(Fluids.WATER) && !fluid.isSource()) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static final long[] SINGLE = { ChunkPos.asLong(0, 0) };
	// The game's two-by-two trunks grow from the origin towards +x and +z.
	private static final long[] WIDE = { ChunkPos.asLong(0, 0), ChunkPos.asLong(1, 0), ChunkPos.asLong(0, 1), ChunkPos.asLong(1, 1) };

	/** Whether a trunk at (x, z) with these base columns (offsets packed as ChunkPos.asLong) stands in a wetted column. */
	public static boolean refusesTrunk(GeneratorContext context, int x, int z, long[] baseColumns) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || baseColumns.length == 0) {
			return false;
		}
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long column : baseColumns) {
			minX = Math.min(minX, x + ChunkPos.getX(column));
			maxX = Math.max(maxX, x + ChunkPos.getX(column));
			minZ = Math.min(minZ, z + ChunkPos.getZ(column));
			maxZ = Math.max(maxZ, z + ChunkPos.getZ(column));
		}
		if (!overlay.intersects(minX, minZ, maxX, maxZ)) {
			return false;
		}
		Cell cell = new Cell();
		for (long column : baseColumns) {
			if (wetted(context, cell, x + ChunkPos.getX(column), z + ChunkPos.getZ(column), true)) {
				return true;
			}
		}
		return false;
	}

	/** Whether a boulder at (x, z) would lie in or within ROCK_CLEARANCE blocks of a wetted column. */
	public static boolean refusesRock(GeneratorContext context, int x, int z) {
		return refusesNear(context, x, z, ROCK_CLEARANCE);
	}

	/** Whether a wetted column lies within radius blocks (Chebyshev) of (x, z). */
	public static boolean refusesNear(GeneratorContext context, int x, int z, int radius) {
		return refusesNear(context, x, z, radius, false);
	}

	private static boolean refusesNear(GeneratorContext context, int x, int z, int radius, boolean includeMouth) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(x - radius, z - radius, x + radius, z + radius)) {
			return false;
		}
		Cell cell = new Cell();
		for (int dz = -radius; dz <= radius; dz++) {
			for (int dx = -radius; dx <= radius; dx++) {
				if (wetted(context, cell, x + dx, z + dz, includeMouth)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Whether the placement puts the overlay's water in column (x, z): the same lookup as FluvialWaterPlacement's. */
	public static boolean wetted(GeneratorContext context, Cell cell, int x, int z) {
		return wetted(context, cell, x, z, false);
	}

	private static boolean wetted(GeneratorContext context, Cell cell, int x, int z, boolean includeMouth) {
		context.lookup.applyCell(cell.reset(), x, z, false, false);
		return includeMouth && cell.fluvialMouthWater() || WaterSurfaceResolver.surfaceY(cell, context.levels) != WaterSurfaceResolver.NO_WATER;
	}
}
