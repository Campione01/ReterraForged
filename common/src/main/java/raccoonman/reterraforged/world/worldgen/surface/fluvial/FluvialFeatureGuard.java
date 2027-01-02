package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature;
import net.minecraft.world.level.levelgen.feature.BlockBlobFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.IcebergFeature;
import net.minecraft.world.level.levelgen.feature.LakeFeature;
import net.minecraft.world.level.levelgen.feature.SpringFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.UnderwaterMagmaFeature;
import net.minecraft.world.level.levelgen.feature.configurations.SpringConfiguration;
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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;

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
 * also stay out of the water of wide mouths and lagoons. From world rules 9, swamp decoration leaves both the water and the
 * floor of these and other wetted columns alone. The game's pools and its lava springs stay out of the ice of glaciers; in the
 * rock below it they are left alone. The game's
 * seagrass, tall seagrass and kelp do not see flowing water in a wetted column as water ({@link #hidesFlowingWater}), so they grow
 * in still (source) water only and never turn a planned flowing block into a source; nor still water with flowing or falling water
 * within one block, so no plant stands in a pocket beside a cascade. A rill's narrow source is also kept clear. Aquatic plants,
 * including lily pads, stay out of glacier lakes and their immediate margins. The overlay identifies the lake at the planting site.
 */
public final class FluvialFeatureGuard {
	public static final int ROCK_CLEARANCE = 2;
	/** The farthest the game's iceberg reaches from its origin along x or z (IcebergFeature: blocks from -11 to 10). */
	public static final int ICEBERG_REACH = 11;
	/** The box of the game's pool (LakeFeature): this many blocks along x and z from its origin on, and up from POOL_DEPTH below it. */
	private static final int POOL_SIDE = 16, POOL_HEIGHT = 8, POOL_DEPTH = 4;

	private FluvialFeatureGuard() {
	}

	/** A player can plant above a bare crater floor. Water protection applies in both kinds of level. */
	public static boolean refuses(WorldGenLevel level, GeneratorContext context, Feature<?> feature, FeatureConfiguration config, BlockPos origin) {
		return refuses(context, feature, config, origin, level instanceof WorldGenRegion);
	}

	/** Whether world generation must skip the game feature at origin. */
	public static boolean refuses(GeneratorContext context, Feature<?> feature, FeatureConfiguration config, BlockPos origin) {
		return refuses(context, feature, config, origin, true);
	}

	private static boolean refuses(GeneratorContext context, Feature<?> feature, FeatureConfiguration config, BlockPos origin, boolean generating) {
		if (feature instanceof TreeFeature) {
			boolean wide = config instanceof TreeConfiguration tree && (tree.trunkPlacer instanceof GiantTrunkPlacer || tree.trunkPlacer instanceof DarkOakTrunkPlacer);
			return refusesTrunk(context, origin, wide ? WIDE : SINGLE, generating);
		}
		if (feature instanceof AbstractHugeMushroomFeature) {
			return refusesTrunk(context, origin, SINGLE, generating);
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
			return cell.fluvialLandform == FluvialLandform.GLACIER || cell.fluvialSurface() && cell.fluvialMouthWater();
		}
		if (feature instanceof UnderwaterMagmaFeature) {
			int radius = config instanceof UnderwaterMagmaConfiguration magma ? magma.placementRadiusAroundFloor : 1;
			return refusesNear(context, origin.getX(), origin.getZ(), radius);
		}
		if (feature == HotSpring.FEATURE) {
			return refusesHotSpring(context, origin.getX(), origin.getZ());
		}
		if (feature instanceof LakeFeature) {
			return meetsIce(context, origin.getX(), origin.getY() - POOL_DEPTH, origin.getZ(), POOL_SIDE, POOL_HEIGHT);
		}
		if (feature instanceof SpringFeature) {
			return config instanceof SpringConfiguration spring && spring.state.getType().isSame(Fluids.LAVA)
				&& meetsIce(context, origin.getX(), origin.getY(), origin.getZ(), 1, 1);
		}
		return false;
	}

	/** Whether the box from (x, y, z) towards positive axes reaches into the ice of a column, its tunnels and cracks included. */
	private static boolean meetsIce(GeneratorContext context, int x, int y, int z, int side, int height) {
		FluvialOverlay overlay = context.preset.glaciersEnabled() ? context.fluvialOverlay() : null;
		if (overlay == null || !overlay.intersects(x, z, x + side - 1, z + side - 1)) {
			return false;
		}
		for (int dz = 0; dz < side; dz++) {
			for (int dx = 0; dx < side; dx++) {
				long ice = overlay.glacier(x + dx, z + dz);
				if (ice != 0 && y <= GlacierIce.roof(ice) && y + height - 1 > GlacierIce.rock(ice)) {
					return true;
				}
			}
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

	/** At the actual destination of a patch, after its provider chose the plant. */
	public static boolean refusesPlant(GeneratorContext context, BlockState state, BlockPos pos) {
		return VolcanoCaldera.bare(context, pos.getX(), pos.getY(), pos.getZ())
			&& (state.getBlock() instanceof BushBlock || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS)
				|| state.is(BlockTags.LEAVES) || state.is(Blocks.CACTUS) || state.is(Blocks.SUGAR_CANE) || state.is(Blocks.BAMBOO)
				|| state.is(Blocks.VINE) || state.is(Blocks.MOSS_CARPET));
	}

	/** The state already chosen by a simple block provider. Waterlogged construction blocks and land plants pass through. */
	public static boolean aquaticPlant(BlockState state) {
		return state.is(Blocks.LILY_PAD) || state.is(Blocks.SEAGRASS) || state.is(Blocks.TALL_SEAGRASS)
			|| state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT) || state.is(Blocks.SEA_PICKLE)
			|| (state.is(Blocks.SMALL_DRIPLEAF) || state.is(Blocks.BIG_DRIPLEAF) || state.is(Blocks.BIG_DRIPLEAF_STEM)
				|| state.is(Blocks.MANGROVE_ROOTS)) && state.getFluidState().isSourceOfType(Fluids.WATER);
	}

	/** Check the destination, including for a pad one block above the water. */
	public static boolean iceLake(GeneratorContext context, int x, int z) {
		FluvialOverlay overlay = context.preset.glaciersEnabled() ? context.fluvialOverlay() : null;
		return overlay != null && overlay.iceLake(x, z, context.generator.getHeightmap());
	}

	/** The caller has already checked the source and the surrounding flow. Debris and cane also use this water test. */
	static boolean rillSource(FluvialOverlay overlay, int x, int z) {
		if (!overlay.owns(x, z)) return false;
		Cell cell = new Cell();
		overlay.mark(cell, x, z);
		return FluvialLandform.isRill(cell.fluvialLandform);
	}

	/**
	 * The state the game's water plants (seagrass, tall seagrass, kelp) see at pos: air instead of water in a wetted column where that
	 * water flows or falls, or where flowing or falling water lies within one block of it (the 26 blocks around), so they are not
	 * placed there. Glacier lakes also hide still water. A still source in a rill uses its prepared wet mark.
	 */
	public static BlockState hidesFlowingWater(GeneratorContext context, BlockGetter level, BlockPos pos, BlockState state) {
		if (!state.is(Blocks.WATER)) {
			return state;
		}
		int x = pos.getX(), z = pos.getZ();
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(x, z, x, z)) {
			return state;
		}
		if (iceLake(context, x, z)) return Blocks.AIR.defaultBlockState();
		if (state.getFluidState().isSource() && !flowsNear(level, pos)) {
			return rillSource(overlay, x, z) ? Blocks.AIR.defaultBlockState() : state;
		}
		return wetted(context, new Cell(), x, z) ? Blocks.AIR.defaultBlockState() : state;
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

	private static boolean refusesTrunk(GeneratorContext context, BlockPos origin, long[] bases, boolean generating) {
		if (generating) {
			for (long base : bases) {
				if (VolcanoCaldera.bare(context, origin.getX() + ChunkPos.getX(base), origin.getY(), origin.getZ() + ChunkPos.getZ(base))) return true;
			}
		}
		return refusesTrunk(context, origin.getX(), origin.getZ(), bases);
	}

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
			if (wetted(context, cell, x + ChunkPos.getX(column), z + ChunkPos.getZ(column), true)
					|| RiverDeposit.spray(cell.fluvialClass)) {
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

	public static boolean wetted(GeneratorContext context, Cell cell, int x, int z, boolean includeMouth) {
		context.lookup.applyCell(cell.reset(), x, z, false, false);
		return cell.fluvialLandform == FluvialLandform.GLACIER || includeMouth && cell.fluvialMouthWater()
			|| WaterSurfaceResolver.surfaceY(cell, context.levels) != WaterSurfaceResolver.NO_WATER;
	}
}
