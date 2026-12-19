package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.ColumnDecorator;
import raccoonman.reterraforged.world.worldgen.feature.DecorateSnowFeature;
import raccoonman.reterraforged.world.worldgen.feature.ErodeFeature;
import raccoonman.reterraforged.world.worldgen.feature.SwampSurfaceFeature;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/**
 * Offline RTF surface decorators only. The two place methods that require a mixed-in RandomState
 * are entered at their production column helpers, with the same tile, biome and height gates.
 * No loader, feature sorter, structures, vegetation, vanilla freeze pass or neighbouring writes.
 */
@SuppressWarnings("deprecation")
final class StrataDecorators {
	@FunctionalInterface
	interface Changed {
		/** World coordinates, once per changed block per feature, in feature order. */
		void accept(int x, int y, int z, String feature, BlockState after);
	}

	private static final Method DRESSED = method(ErodeFeature.class, "hasDressedSurface", Cell.class, int.class, ChunkAccess.class);
	private static final Method VARIANCE = method(ErodeFeature.class, "makeDesertErosionVariance", Levels.class);
	private static final Method DESERT = method(ErodeFeature.class, "erodeDesert", GeneratorContext.class, Noise.class,
		Levels.class, ChunkAccess.class, Cell.class, MutableBlockPos.class, int.class);
	private static final Method COLUMN = method(ErodeFeature.class, "erodeColumn", ErodeFeature.Config.class, Noise.class,
		ChunkGenerator.class, ChunkAccess.class, Cell.class, MutableBlockPos.class, int.class);
	private static final Method SNOW_TEST = method(DecorateSnowFeature.class, "snowErosion", ErodeFeature.Config.class,
		float.class, float.class, float.class, float.class);
	private static final Method SNOW_ERODE = method(DecorateSnowFeature.class, "erodeSnow", ChunkAccess.class, MutableBlockPos.class);
	private static final Method SNOW_SMOOTH = method(DecorateSnowFeature.class, "smoothSnow", ChunkAccess.class,
		MutableBlockPos.class, Cell.class, Levels.class, float.class);

	private static Method method(Class<?> owner, String name, Class<?>... parameters) {
		try {
			Method method = owner.getDeclaredMethod(name, parameters);
			method.setAccessible(true);
			return method;
		} catch (NoSuchMethodException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private final ProtoChunk chunk;
	private final BiomeManager biomes;
	private final ChunkGenerator generator;
	private final Changed changed;
	private final Tile.Chunk cells;
	private final Levels levels;
	private final Noise rand;
	private final ErodeFeature.Config config;
	private final MutableBlockPos pos = new MutableBlockPos();
	private final BlockState[] before = new BlockState[32];

	private StrataDecorators(GeneratorContext context, ProtoChunk chunk, BiomeManager biomes, ChunkGenerator generator, Changed changed) {
		this.chunk = chunk;
		this.biomes = biomes;
		this.generator = generator;
		this.changed = changed;
		var cp = chunk.getPos();
		this.cells = context.cache.provideAtChunk(cp.x, cp.z).getChunkReader(cp.x, cp.z);
		var heightmap = context.generator.getHeightmap();
		this.levels = heightmap.levels();
		this.rand = Noises.white(heightmap.climate().randomSeed(), 1);
		// PresetConfiguredFeatures.bootstrap would register features through the loader.
		var erosion = context.preset.surface().erosion();
		this.config = new ErodeFeature.Config(erosion.rockVariance, erosion.rockMin, erosion.dirtVariance, erosion.dirtMin,
			erosion.rockSteepness, erosion.dirtSteepness, erosion.screeSteepness, 6F / 255F, 3F / 255F, 256, 3F / 255F, 0.55F);
	}

	static void apply(GeneratorContext context, ProtoChunk chunk, BiomeManager biomes, ChunkGenerator generator, Changed changed) {
		// Match ChunkStatusTasks.generateFeatures. Feature writes update the final maps and leave
		// WORLD_SURFACE_WG / OCEAN_FLOOR_WG intact. The status here only selects ProtoChunk write semantics.
		chunk.setPersistedStatus(ChunkStatus.CARVERS);
		Heightmap.primeHeightmaps(chunk, ChunkStatus.FINAL_HEIGHTMAPS);
		var pass = new StrataDecorators(context, chunk, biomes, generator, changed);
		var misc = context.preset.miscellaneous();
		// PresetBiomeModifierData prepends erosion then swamp at RAW_GENERATION, and appends snow at TOP_LAYER_MODIFICATION.
		pass.swamp();
		try {
			if (misc.erosionDecorator) pass.erode(ErodeFeature.fluvialContext(context, chunk.getPos()));
			if (misc.naturalSnowDecorator || misc.smoothLayerDecorator) pass.snow(misc.naturalSnowDecorator, misc.smoothLayerDecorator);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("RTF surface decoration at " + chunk.getPos() + " near " + pass.pos, e);
		}
	}

	private void swamp() {
		// SwampSurfaceFeature can only write waterY and the WG ocean floor, and checks the
		// chunk's local quart biome itself. A swamp in a neighbour alone cannot change this chunk.
		var cp = chunk.getPos();
		int waterY = generator.getSeaLevel() - 1;
		var old = new LinkedHashMap<BlockPos, BlockState>();
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
				if (!chunk.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z)).is(Biomes.SWAMP)) continue;
				int floor = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
				old.computeIfAbsent(cp.getBlockAt(x, waterY, z), chunk::getBlockState);
				if (floor <= waterY) old.computeIfAbsent(cp.getBlockAt(x, floor, z), chunk::getBlockState);
			}
		}
		if (old.isEmpty()) return;

		var origin = cp.getBlockAt(0, chunk.getMinBuildHeight(), 0);
		WorldGenLevel level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
			new Class<?>[] { WorldGenLevel.class }, (proxy, method, args) -> {
				if (method.getName().equals("getChunk") && args.length == 1 && origin.equals(args[0])) return chunk;
				throw new AssertionError(method);
			});
		var swamp = new SwampSurfaceFeature.Config(Blocks.CLAY.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(), Blocks.DIRT.defaultBlockState());
		// This feature uses its own material noise, ignores the RNG and returns false even after writing.
		new SwampSurfaceFeature(SwampSurfaceFeature.Config.CODEC).place(
			new FeaturePlaceContext<>(Optional.empty(), level, generator, RandomSource.create(0L), origin, swamp));
		old.forEach((p, previous) -> report(p, previous, "swamp_surface"));
	}

	private void erode(GeneratorContext fluvial) throws ReflectiveOperationException {
		Noise variance = (Noise) VARIANCE.invoke(null, levels);
		var cp = chunk.getPos();
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				Cell cell = cells.getCell(x, z);
				int scaledY = levels.scale(cell.height);
				if (fluvial != null && (boolean) DRESSED.invoke(null, cell, scaledY, chunk)) continue;
				int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
				pos.set(cp.getBlockX(x), y, cp.getBlockZ(z));
				var biome = biomes.getBiome(pos);
				if (biome.is(Biomes.DESERT)) {
					save(y, 4);
					DESERT.invoke(null, fluvial, variance, levels, chunk, cell, pos, y);
					report(y, 4, "erode_desert");
				} else if (y <= scaledY && y >= generator.getSeaLevel() - 1 && !biome.is(Biomes.WOODED_BADLANDS) && !biome.is(Biomes.BADLANDS)) {
					// erodeRock can fill all 32 blocks if no rock lies at depth 3..31.
					save(y, 32);
					COLUMN.invoke(null, config, rand, generator, chunk, cell, pos, y);
					report(y, 32, "erode");
					// The production foliage survival loop must have nothing to remove at this stage.
					if (!chunk.getBlockState(pos.setY(y + 1)).isAir()) throw new AssertionError("Unexpected foliage at " + pos);
				}
			}
		}
	}

	private void snow(boolean erode, boolean smooth) throws ReflectiveOperationException {
		var cp = chunk.getPos();
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				Cell cell = cells.getCell(x, z);
				int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
				if (levels.scale(cell.height) != y || y < generator.getSeaLevel()) continue;
				int wx = cp.getBlockX(x), wz = cp.getBlockZ(z);
				pos.set(wx, y, wz);
				// Both snow helpers can also change the base block immediately below their target.
				save(y + 2, 4);
				pos.setY(y);
				if (erode && biomes.getBiome(pos).value().getTemperature(pos) <= 0.25) {
					float variance = -ColumnDecorator.sampleNoise(wx, wz, 16, 0);
					float volcano = cell.terrain == TerrainType.VOLCANO ? 0.15F : 0F;
					float height = cell.height + variance + rand.compute(wx, wz, 4) * config.heightModifier() + volcano;
					float slope = cell.gradient + variance + rand.compute(wx, wz, 5) * config.slopeModifier() + volcano;
					if ((boolean) SNOW_TEST.invoke(null, config, (float) wx, (float) wz, slope, height)) {
						for (int dy = 2; dy > 0; dy--) {
							BlockState state = chunk.getBlockState(pos.setY(y + dy));
							if (!Heightmap.Types.MOTION_BLOCKING.isOpaque().test(state) || state.is(Blocks.SNOW)) {
								SNOW_ERODE.invoke(null, chunk, pos);
							}
						}
					}
				}
				if (smooth) {
					if (chunk.getBlockState(pos.setY(y + 1)).isAir()) pos.setY(y);
					if (chunk.getBlockState(pos).is(Blocks.SNOW)) SNOW_SMOOTH.invoke(null, chunk, pos, cell, levels, 0F);
				}
				report(y + 2, 4, "decorate_snow");
			}
		}
	}

	private void save(int top, int count) {
		for (int d = 0; d < count; d++) before[d] = chunk.getBlockState(pos.setY(top - d));
		pos.setY(top);
	}

	private void report(int top, int count, String name) {
		for (int d = 0; d < count; d++) report(pos.setY(top - d), before[d], name);
	}

	private void report(BlockPos p, BlockState previous, String name) {
		BlockState after = chunk.getBlockState(p);
		if (after != previous) changed.accept(p.getX(), p.getY(), p.getZ(), name, after);
	}
}
