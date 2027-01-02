package raccoonman.reterraforged.world.worldgen.feature;

import java.util.function.IntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.trunkplacers.DarkOakTrunkPlacer;
import net.minecraft.world.level.levelgen.feature.trunkplacers.GiantTrunkPlacer;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain.Surface;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverCover;

/** The flank supplies one broad deposit. Only its exposed skin varies at block scale. */
public final class ConeCover {
	private static final long[] ONE = {0};
	private static final long[] FOUR = {0, ChunkPos.asLong(1, 0), ChunkPos.asLong(0, 1), ChunkPos.asLong(1, 1)};

	private ConeCover() {}

	@Nullable
	static ConeTerrain deposit(GeneratorContext context, Cell cell, int x, int z) {
		if (cell.terrain instanceof ConeTerrain cone) return cone;
		if (cell.terrain != TerrainType.VOLCANO_PIPE || !context.levels.craterFloor) return null;
		var field = context.generator.getHeightmap().volcanoes();
		return field == null ? null : field.wallCover(x, z, cell.height);
	}

	static boolean dry(Cell cell) {
		return cell.fluvialLandform == FluvialLandform.NONE && cell.fluvialRill == null
			&& (cell.fluvialBlock == null || !cell.fluvialBlock.overridesPlacement())
			&& cell.fluvialClass == 0 && !cell.fluvialWetland && !cell.fluvialGorgeWall && !SurfaceErosion.riverBank(cell)
			&& RiverCover.bank(cell) == RiverCover.Bank.OTHER;
	}

	private static boolean natural(BlockState state) {
		return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
			|| state.is(Blocks.PODZOL) || state.is(Blocks.GRAVEL) || state.is(Blocks.STONE) || state.is(Blocks.TUFF)
			|| state.is(Blocks.ANDESITE) || state.is(Blocks.DIORITE) || state.is(Blocks.GRANITE) || state.is(Blocks.SAND);
	}

	@Nullable
	static BlockState surface(ConeTerrain cone, Cell cell, int units, int seed, boolean erode, BlockPos above, BlockState top,
			@Nullable Holder<Biome> biome, @Nullable BlockState air, @Nullable IntFunction<BlockState> below,
			@Nullable SurfaceErosion.Writer writer) {
		int y = above.getY() - 1;
		if (!atSurface(cell, units, y) || !natural(top)) return top;
		if (writer != null) {
			air = writer.chunk.getBlockState(above);
			biome = writer.biomeAtTop.get();
		}
		if (biome == null || air == null) return null;
		if (!air.isAir() || SurfaceErosion.snowy(top, biome, above)) return top;
		if (SurfaceErosion.exposedRock(top) && !biome.is(key -> "minecraft".equals(key.location().getNamespace()))) return top;
		BlockState cap = material(cone, cell, units, seed, erode, above, top, SurfaceErosion.spares(biome));
		if (cap.is(Blocks.GRAVEL)) {
			BlockState support = below == null ? null : below.apply(1);
			if (support == null) return null;
			if (!natural(support)) cap = Blocks.TUFF.defaultBlockState();
		}
		if (writer != null && (cap != top || cone.surface() == Surface.OLD_FLOW)) {
			if (cap != top) writer.chunk.setBlockState(writer.pos.setY(y), cap, false);
			boolean flow = cone.fresh() || cone.surface() == Surface.OLD_FLOW;
			BlockState bed = flow ? Blocks.BASALT.defaultBlockState() : Blocks.TUFF.defaultBlockState();
			for (int d = 1; d <= (flow ? 3 : 2) && y - d >= writer.chunk.getMinBuildHeight(); d++) {
				BlockState present = writer.apply(d);
				if (!natural(present)) break;
				BlockState layer = d == 1 && soil(cap) ? Blocks.DIRT.defaultBlockState() : bed;
				if (layer != present) writer.chunk.setBlockState(writer.pos, layer, false);
			}
		}
		return cap;
	}

	private static boolean soil(BlockState top) {
		return top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.DIRT) || top.is(Blocks.COARSE_DIRT) || top.is(Blocks.PODZOL);
	}

	static BlockState material(ConeTerrain cone, Cell cell, int units, int seed, boolean erode, BlockPos above,
			BlockState top, boolean arid) {
		int x = above.getX(), z = above.getZ();
		boolean old = cone.surface() == Surface.OLD_FLOW;
		boolean high = cone.aboveTrees(cell.temperature);
		float rise = cell.gradient * units / 160;
		if (cone.fresh() || cone.surface() == Surface.MARGIN) return FlowSlabs.cap(cone, x, z, rise);
		if (!high && !arid && erode && rise >= .70F) {
			return switch (SlopeCover.choose(cell, above, soil(top), seed, units)) {
				case OUTCROP -> (old ? Blocks.BASALT : Blocks.TUFF).defaultBlockState();
				case TURF -> Blocks.GRASS_BLOCK.defaultBlockState();
				case COARSE -> Blocks.COARSE_DIRT.defaultBlockState();
				case EARTH -> Blocks.DIRT.defaultBlockState();
				default -> top;
			};
		}
		if (!old && !high && (cone.foot() || arid || !erode)) return top;
		double patch = .78 * ValleyCover.exposure(cone.seed(), x, z, 74, 0)
			+ .22 * ValleyCover.exposure(seed, x, z, 23, above.getY() / 12.0);
		if (!high) patch += ((NoiseUtil.hash2D(seed, x, z) & 255) - 128) * .00054;
		if (cone.surface() == Surface.ROCK && (rise > .6F || high) && patch < .66) return Blocks.TUFF.defaultBlockState();
		if (cone.surface() == Surface.SCREE && rise > .25F && patch < .48) return Blocks.GRAVEL.defaultBlockState();
		if (cone.surface() == Surface.FAN && !high && patch < .33) return Blocks.COARSE_DIRT.defaultBlockState();
		if (old && patch < (high ? .66 : .29)) return Blocks.BASALT.defaultBlockState();
		if (!high) {
			if (arid || !erode) return top;
			if (rise > .34F && patch < .24) return Blocks.GRAVEL.defaultBlockState();
			return patch > .76 && soil(top) ? Blocks.COARSE_DIRT.defaultBlockState() : top;
		}
		if (rise > 1.0F) return (patch < .35 ? Blocks.BASALT : Blocks.TUFF).defaultBlockState();
		if (patch < .24) return Blocks.COARSE_DIRT.defaultBlockState();
		return (patch < .48 ? Blocks.GRAVEL : Blocks.TUFF).defaultBlockState();
	}

	public static boolean bare(Cell cell) {
		return cell.terrain instanceof ConeTerrain cone && bare(cone, cell);
	}

	private static boolean bare(ConeTerrain cone, Cell cell) {
		return dry(cell)
			&& (cone.fresh() || cone.surface() == Surface.MARGIN || cone.excludesTrees(cell.temperature));
	}

	// The block supporting a trunk must be within the same rounding tolerance as the cover pass.
	private static boolean atSurface(Cell cell, int units, int y) {
		return Math.abs(y - (int) (cell.height * units)) <= 1;
	}

	public static boolean refusesTree(WorldGenLevel level, GeneratorContext context, BlockPos origin, FeatureConfiguration config) {
		boolean wide = config instanceof TreeConfiguration tree
			&& (tree.trunkPlacer instanceof GiantTrunkPlacer || tree.trunkPlacer instanceof DarkOakTrunkPlacer);
		return refusesTrunk(level, context, origin, wide ? FOUR : ONE);
	}

	public static boolean refusesTrunk(WorldGenLevel level, GeneratorContext context, BlockPos origin, long[] bases) {
		if (!(level instanceof WorldGenRegion) || origin.getY() <= context.levels.waterY) return false;
		var field = context.generator.getHeightmap().volcanoes();
		if (field == null) return false;
		for (long base : bases) {
			int x = origin.getX() + ChunkPos.getX(base), z = origin.getZ() + ChunkPos.getZ(base);
			if (VolcanoCaldera.bare(context, x, origin.getY(), z)) return true;
			if (!field.intersects(x, z, x, z)) continue;
			try (var borrowed = Cell.getResource()) {
				Cell cell = borrowed.get();
				// A resumed features pass needs the same filtered height that supported the crust.
				context.lookup.applyCell(cell.reset(), x, z, true, true);
				var cone = deposit(context, cell, x, z);
				if (cone != null && bare(cone, cell) && atSurface(cell, context.levels.worldHeight, origin.getY() - 1)) return true;
			}
		}
		return false;
	}
}
