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
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.DecorateSnowFeature;
import raccoonman.reterraforged.world.worldgen.feature.DecorateSnowTestAccess;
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
	private final BlockState[] before = new BlockState[4];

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
		this.config = ErodeFeature.Config.of(context.preset.surface().erosion());
	}

	static void apply(GeneratorContext context, ProtoChunk chunk, BiomeManager biomes, ChunkGenerator generator, Changed changed) {
		// Match ChunkStatusTasks.generateFeatures. Feature writes update the final maps and leave
		// WORLD_SURFACE_WG / OCEAN_FLOOR_WG intact. The status here only selects ProtoChunk write semantics.
		chunk.setPersistedStatus(ChunkStatus.CARVERS);
		Heightmap.primeHeightmaps(chunk, ChunkStatus.FINAL_HEIGHTMAPS);
		var pass = new StrataDecorators(context, chunk, biomes, generator, changed);
		var misc = context.preset.miscellaneous();
		// The swamp belongs to RAW_GENERATION, the snow to TOP_LAYER_MODIFICATION.
		pass.swamp();
		try {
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
				if (erode && biomes.getBiome(pos).value().getTemperature(pos) <= 0.25
						&& DecorateSnowTestAccess.slides(config, rand, cell, wx, wz)) {
					for (int dy = 2; dy > 0; dy--) {
						BlockState state = chunk.getBlockState(pos.setY(y + dy));
						if (!Heightmap.Types.MOTION_BLOCKING.isOpaque().test(state) || state.is(Blocks.SNOW)) {
							DecorateSnowTestAccess.erodeSnow(chunk, pos);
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
