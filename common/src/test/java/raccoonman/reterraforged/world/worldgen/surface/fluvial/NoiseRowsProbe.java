package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.ToDoubleFunction;
import java.util.function.UnaryOperator;

import com.mojang.serialization.Lifecycle;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.AirProof;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseRows;
import raccoonman.reterraforged.world.worldgen.densityfunction.RTFDensityFunctions;
import raccoonman.reterraforged.world.worldgen.densityfunction.StructureBeard;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

/** The program of {@link NoiseRowsTest}: every chunk is filled twice, and the second time the world does not know where its air is. */
public final class NoiseRowsProbe {
	/** How many worlds the program makes. */
	static final int WORLDS = 2;
	private static final int SEED = 42;

	private final Registry<Biome> biomes;
	private final NoiseGeneratorSettings settings;
	private final NoiseBasedChunkGenerator generator;
	final RandomState randomState;
	private final GeneratorContext context;
	private final Aquifer.FluidPicker fluids;
	final int minY, rowBlocks, allRows;
	private int fills;

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		registerFunctions();
		var normal = new NoiseRowsProbe(TestContexts.preset());
		var tracker = new WorldGenTracker();
		tracker.bind(normal.context);
		// Fail at the game's first read of the missing chunk. The same worker must be free for the fills below.
		assertThrows(NullPointerException.class, () -> normal.generator.buildSurface(null, null, normal.randomState, null));
		normal.run();
		String report = tracker.finish();
		assertTrue(report.lines().anyMatch(line -> line.startsWith("Failed stages") && line.endsWith(" 1")), report);
		assertTrue(report.lines().anyMatch(line -> line.startsWith("Unfinished stages") && line.endsWith(" 0")), report);
		assertTrue(report.lines().anyMatch(line -> line.startsWith("Successful noise fills") && line.endsWith(" " + normal.fills)), report);
		var tall = TestContexts.preset();
		var world = tall.world().properties;
		world.worldDepth = 80;
		world.worldHeight = 1024;
		world.lavaLevel = -70;
		new NoiseRowsProbe(tall).run();
	}

	/** The road of another mod is far above the ground, and the beard holds no structure from which an end could be read. */
	static void withChangedBeardifier() throws Exception {
		TestContexts.bootstrapMinecraft();
		registerFunctions();
		var probe = new NoiseRowsProbe(TestContexts.preset());
		try {
			int topY = probe.minY + probe.allRows * probe.rowBlocks;
			assertEquals(topY, StructureBeard.endOf(beard(List.of(), List.of()), topY));
			probe.compare("a road of another mod", new ChunkPos(0, 0), beard(List.of(), List.of()));
		} finally {
			((RTFRandomState) (Object) probe.randomState).closeGeneratorContext();
		}
	}

	/** As a mod loader does, before the registries are frozen. */
	static void registerFunctions() throws ReflectiveOperationException {
		var types = (MappedRegistry<?>) BuiltInRegistries.DENSITY_FUNCTION_TYPE;
		field(MappedRegistry.class, "frozen").setBoolean(types, false);
		RTFDensityFunctions.bootstrap();
		LithostitchedFunctions.register();
		types.freeze();
	}

	NoiseRowsProbe(Preset preset) throws ReflectiveOperationException {
		this(preset, SEED, VanillaRegistries.createLookup(), null);
	}

	NoiseRowsProbe(Preset preset, int seed, HolderLookup.Provider vanilla, FluvialWorldBinding.Result binding) throws ReflectiveOperationException {
		var noises = (HolderLookup.RegistryLookup<Noise>) TestContexts.noise(preset);
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		vanilla.lookupOrThrow(Registries.BIOME).listElements().forEach(biome -> registry.register(biome.key(), biome.value(), RegistrationInfo.BUILT_IN));
		this.biomes = registry.freeze();
		var source = binding == null ? new FixedBiomeSource(this.biomes.getHolderOrThrow(Biomes.PLAINS))
			: MultiNoiseBiomeSource.createFromPreset(Holder.direct(new MultiNoiseBiomeSourceParameterList(
				MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, this.biomes.asLookup())));
		this.settings = StrataTerrainFixture.presetSettings(preset, noises, vanilla);
		this.generator = new NoiseBasedChunkGenerator(source, Holder.direct(this.settings));
		this.randomState = RandomState.create(this.settings, vanilla.lookupOrThrow(Registries.NOISE), seed);

		var presets = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
		presets.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
		var noiseRegistry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		noises.listElements().forEach(noise -> noiseRegistry.register(noise.key(), noise.value(), RegistrationInfo.BUILT_IN));
		var registries = new RegistryAccess.ImmutableRegistryAccess(List.of(presets.freeze(), noiseRegistry.freeze(), this.biomes,
			new MappedRegistry<>(Registries.DENSITY_FUNCTION, Lifecycle.stable()).freeze())).freeze();
		var initialize = Arrays.stream(RandomState.class.getDeclaredMethods()).filter(method -> method.getName().equals("initializeContext")).findFirst().orElseThrow();
		initialize.setAccessible(true);
		BiFunction<Preset, HolderGetter<Noise>, FluvialWorldBinding.Result> open = (world, noise) -> binding == null ? FluvialWorldBinding.Result.NONE : binding;
		var dimensions = binding == null ? vanilla : new RegistrySetBuilder().add(Registries.DIMENSION_TYPE,
			ctx -> PresetDimensionTypes.bootstrap(preset, ctx)).build(RegistryAccess.EMPTY);
		initialize.invoke(this.randomState, Level.OVERWORLD, dimensions.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD),
			registries, source, source, open);
		this.context = ((RTFRandomState) (Object) this.randomState).generatorContext();

		var fluidPicker = NoiseBasedChunkGenerator.class.getDeclaredMethod("createFluidPicker", NoiseGeneratorSettings.class);
		fluidPicker.setAccessible(true);
		this.fluids = (Aquifer.FluidPicker) fluidPicker.invoke(null, this.settings);
		var shape = this.settings.noiseSettings();
		this.minY = shape.minY();
		this.rowBlocks = shape.getCellHeight();
		this.allRows = shape.height() / this.rowBlocks;
	}

	private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private void run() throws Exception {
		long start = System.nanoTime();
		AirProof proof = AirProof.of(this.settings.noiseRouter());
		System.err.printf("[rows] world of %d blocks, router read in %.1f ms%n", this.allRows * this.rowBlocks, (System.nanoTime() - start) / 1.0E6);
		assertNotNull(proof);
		try {
			float water = this.context.levels.water;
			Map<String, ChunkPos> places = new LinkedHashMap<>();
			places.put("mountain", this.lowest(height -> -height));
			places.put("sea", this.lowest(height -> height));
			places.put("coast", this.lowest(height -> Math.abs(height - water)));
			places.put("hill", this.lowest(height -> Math.abs(height - this.context.levels.water(40))));
			for (var place : places.entrySet()) this.compare(place.getKey(), place.getValue(), DensityFunctions.BeardifierMarker.INSTANCE);
			var hill = places.get("hill");
			this.compare("something of a structure in the sky", hill, new Cube(hill.getBlockX(9), this.minY + (this.allRows - 3) * this.rowBlocks + 2, hill.getBlockZ(4)));
			this.structures(hill);
			this.samplers();
			this.unknown(proof, hill);
			this.changedThroughLithostitched(proof, hill);
			this.missingHook("reterraforged$asked", hill);
			this.missingHook("reterraforged$cornersFilled", hill);
		} finally {
			((RTFRandomState) (Object) this.randomState).closeGeneratorContext();
		}
	}

	ChunkPos lowest(ToDoubleFunction<Float> rank) {
		Cell cell = new Cell();
		ChunkPos best = null;
		double least = Double.POSITIVE_INFINITY;
		for (int z = -40; z < 40; z++) {
			for (int x = -40; x < 40; x++) {
				var at = new ChunkPos(x * 8, z * 8);
				this.context.lookup.applyCell(cell.reset(), at.getMinBlockX(), at.getMinBlockZ(), false, false);
				double value = rank.applyAsDouble(cell.height);
				if (value < least) {
					least = value;
					best = at;
				}
			}
		}
		return best;
	}

	/** With all rows and without the air; the rows end close above the highest block. */
	private void compare(String place, ChunkPos pos, DensityFunctions.BeardifierOrMarker beard) throws ReflectiveOperationException {
		this.compare(place, pos, beard, true);
	}

	/** @param close whether everything that adds to the density makes blocks, so that the rows have to end close above the highest one */
	private void compare(String place, ChunkPos pos, DensityFunctions.BeardifierOrMarker beard, boolean close) throws ReflectiveOperationException {
		var part = this.fill(pos, beard);
		Field proof = field(RandomState.class, "airProof");
		Object known = proof.get(this.randomState);
		proof.set(this.randomState, null);
		var full = this.fill(pos, beard);
		proof.set(this.randomState, known);

		int highest = this.minY;
		for (int i = 0; i < full.getSectionsCount(); i++) {
			var expected = full.getSection(i);
			var actual = part.getSection(i);
			assertEquals(expected.hasOnlyAir(), actual.hasOnlyAir(), place + ", section " + i);
			for (int block = 0; block < 4096; block++) {
				int x = block & 15, y = block >> 8, z = block >> 4 & 15;
				var state = expected.getBlockState(x, y, z);
				assertEquals(state, actual.getBlockState(x, y, z), place + ", section " + i + " at " + x + "," + y + "," + z);
				if (!state.isAir()) highest = Math.max(highest, this.minY + i * 16 + y);
			}
		}
		for (var type : List.of(Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG)) {
			assertArrayEquals(full.getOrCreateHeightmapUnprimed(type).getRawData(), part.getOrCreateHeightmapUnprimed(type).getRawData(), place);
		}
		assertArrayEquals(full.getPostProcessing(), part.getPostProcessing(), place + ", water that has to flow");

		this.assertFullHeight(place, part);
		this.assertFullHeight(place + " with all rows", full);

		assertEquals(this.allRows, highestCorner(full), place);
		int firstLeftOut = this.minY + highestCorner(part) * this.rowBlocks;
		System.err.printf("[rows] %s %s: highest block %d, left out from %d on%n", place, pos, highest, firstLeftOut);
		assertTrue(highest < firstLeftOut, place);
		int needed = Math.max(highest + 1, this.settings.seaLevel() + 5);
		assertTrue(!close || firstLeftOut < needed + 2 * this.rowBlocks, place + " could begin at " + needed);
	}

	/** The game shares functions that are equal. The samplers of one field are, in one world; those of two worlds read two lands and never are. */
	private void samplers() {
		var here = samplers(this.randomState);
		var there = samplers(RandomState.create(this.settings, VanillaRegistries.createLookup().lookupOrThrow(Registries.NOISE), SEED));
		assertTrue(here.containsKey(CellSampler.Field.HEIGHT));
		assertEquals(here.keySet(), there.keySet());
		here.forEach((field, sampler) -> assertNotEquals(sampler, there.get(field), "two worlds, " + field));
	}

	private static Map<CellSampler.Field, CellSampler> samplers(RandomState state) {
		Map<CellSampler.Field, CellSampler> found = new EnumMap<>(CellSampler.Field.class);
		int[] count = new int[1];
		state.router().mapAll(function -> {
			if (function instanceof CellSampler sampler) {
				count[0]++;
				assertEquals(found.computeIfAbsent(sampler.field(), first -> sampler), sampler);
			}
			return function;
		});
		assertTrue(count[0] > found.size(), "a field that is read in several places");
		return found;
	}

	/** The game's own beards add nothing from the end on that they name, and the chunk has the same blocks as with all rows. */
	private void structures(ChunkPos pos) throws ReflectiveOperationException {
		int topY = this.minY + this.allRows * this.rowBlocks, ground = this.settings.seaLevel() + 40, sky = topY - 60;
		for (int y : new int[] {ground, sky}) {
			for (var adjustment : TerrainAdjustment.values()) {
				var box = new BoundingBox(pos.getBlockX(3), y, pos.getBlockZ(4), pos.getBlockX(9), y + 5, pos.getBlockZ(12));
				for (int delta : new int[] {0, 9}) {
					var beard = beard(List.of(new Beardifier.Rigid(box, adjustment, delta)), List.of());
					this.assertEnd(adjustment + " " + delta, beard, pos, adjustment != TerrainAdjustment.NONE, topY);
					if (delta == 0) this.compare("a piece at " + y + ", " + adjustment, pos, beard, false);
				}
			}
			var junction = new JigsawJunction(pos.getBlockX(8), y, pos.getBlockZ(8), 0, StructureTemplatePool.Projection.RIGID);
			var beard = beard(List.of(), List.of(junction));
			this.assertEnd("a junction", beard, pos, true, topY);
			this.compare("a junction at " + y, pos, beard, false);
		}
		assertEquals(Integer.MIN_VALUE, StructureBeard.endOf(beard(List.of(), List.of()), topY), "no structure");
		this.compare("a beard without a structure", pos, beard(List.of(), List.of()));
		assertEquals(topY, StructureBeard.endOf(new Cube(0, 0, 0), topY), "the beard of another mod");
	}

	static Beardifier beard(List<Beardifier.Rigid> pieces, List<JigsawJunction> junctions) {
		return new Beardifier(new ObjectArrayList<>(pieces).iterator(), new ObjectArrayList<>(junctions).iterator());
	}

	private void assertEnd(String name, Beardifier beard, ChunkPos pos, boolean reaches, int topY) {
		int end = StructureBeard.endOf(beard, topY);
		int highest = Integer.MIN_VALUE;
		for (int y = this.minY; y < topY; y++) {
			for (int z = pos.getMinBlockZ() - 16; z < pos.getMinBlockZ() + 32; z++) {
				for (int x = pos.getMinBlockX() - 16; x < pos.getMinBlockX() + 32; x++) {
					if (beard.compute(new DensityFunction.SinglePointContext(x, y, z)) != 0.0) highest = y;
				}
			}
		}
		assertTrue(highest < end && end < topY, name + " reaches " + highest + ", its end is " + end);
		assertEquals(reaches, highest != Integer.MIN_VALUE, name);
	}

	/** Caves ask the aquifer up to the top of the world after the fill, and surface rules and other mods count the rows. */
	void assertFullHeight(String place, ProtoChunk chunk) throws ReflectiveOperationException {
		var noise = noiseChunk(chunk);
		assertEquals(this.allRows, field(NoiseChunk.class, "cellCountY").getInt(noise), place + ", rows after the fill");
		int topBlock = this.minY + this.allRows * this.rowBlocks - 1;
		for (int column = 0; column < 16; column += 5) {
			var at = new DensityFunction.SinglePointContext(chunk.getPos().getBlockX(column), topBlock, chunk.getPos().getBlockZ(15 - column));
			assertEquals(Blocks.AIR.defaultBlockState(), noise.aquifer().computeSubstance(at, 0.0), place + ", a cave at the top of the world");
		}
	}

	private static NoiseChunk noiseChunk(ProtoChunk chunk) {
		return chunk.getOrCreateNoiseChunk(missing -> { throw new IllegalStateException("not filled"); });
	}

	ProtoChunk fill(ChunkPos pos, DensityFunctions.BeardifierOrMarker beard) {
		return fill(pos, beard, false);
	}

	ProtoChunk fill(ChunkPos pos, DensityFunctions.BeardifierOrMarker beard, boolean withBiomes) {
		var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(this.minY, this.allRows * this.rowBlocks), this.biomes, null);
		chunk.getOrCreateNoiseChunk(empty -> NoiseChunk.forChunk(empty, this.randomState, beard, this.settings, this.fluids, Blender.empty()));
		if (withBiomes) this.generator.createBiomes(this.randomState, Blender.empty(), null, chunk).join();
		this.generator.fillFromNoise(Blender.empty(), this.randomState, null, chunk).join();
		if (this.context.generationTracker != null) {
			assertTrue(((WorldGenTracker.Chunk) chunk).reterraforged$noiseStart() != 0);
		}
		this.fills++;
		return chunk;
	}

	/** The highest corners of noise cells that were computed. */
	static int highestCorner(ProtoChunk chunk) throws ReflectiveOperationException {
		var noise = noiseChunk(chunk);
		int highest = 0;
		for (Object interpolator : (List<?>) field(NoiseChunk.class, "interpolators").get(noise)) {
			for (double[] column : (double[][]) field(NoiseChunk.NoiseInterpolator.class, "slice0").get(interpolator)) {
				for (int corner = column.length - 1; corner > highest; corner--) {
					if (column[corner] != 0.0) highest = corner;
				}
			}
		}
		return highest;
	}

	private int rows(AirProof proof, ChunkPos pos, Aquifer.FluidPicker fluids) {
		var tile = this.context.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
		var ground = new CellSampler(() -> this.context.lookup, CellSampler.Field.HEIGHT).new CacheChunk(tile, null, pos.x, pos.z);
		return NoiseRows.toFill(proof, ground, DensityFunctions.BeardifierMarker.INSTANCE, fluids, pos.getMinBlockX(), pos.getMinBlockZ(),
			this.minY, this.allRows, this.rowBlocks);
	}

	private void unknown(AirProof proof, ChunkPos pos) {
		var lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
		var high = new Aquifer.FluidStatus(200, Blocks.WATER.defaultBlockState());
		int firstLeftOut = this.minY + this.rows(proof, pos, new NoiseRows.PresetFluids(lava, high, -54)) * this.rowBlocks;
		assertTrue(firstLeftOut >= 205 && firstLeftOut < 205 + this.rowBlocks, "above water up to 200: " + firstLeftOut);
		for (int chunk = 0; chunk < 2; chunk++) {
			assertEquals(this.allRows, this.rows(proof, pos, (x, y, z) -> y < -54 ? lava : high), "the fluids of another mod");
		}

		assertNull(AirProof.of(this.withFinalDensity(density -> DensityFunctions.max(density, new WithoutData()))), "a function without data");
		assertNull(AirProof.of(this.withFinalDensity(DensityFunctions::cacheOnce)), "a cache that answers by the order of the blocks");
		var islands = AirProof.of(this.withFinalDensity(density -> DensityFunctions.max(density,
			DensityFunctions.yClampedGradient(this.minY, this.minY + this.allRows * this.rowBlocks, -1.0, 1.0))));
		assertNotNull(islands);
		assertEquals(this.allRows, this.rows(islands, pos, this.fluids), "ground in the sky");
	}

	/** Another mod puts its own function around one of the router. What is computed counts, not what stands there as data. */
	private void changedThroughLithostitched(AirProof proof, ChunkPos pos) {
		var still = DensityFunctions.zero();
		var regions = DensityFunctions.flatCache(DensityFunctions.cache2d(new LithostitchedFunctions.Shift(new LithostitchedFunctions.Cellular(), still, still, still)));
		var dryRegions = AirProof.of(this.router(water -> new LithostitchedFunctions.Merged(water,
			DensityFunctions.rangeChoice(regions, 0.001, 64.0, DensityFunctions.constant(-1.0), water)), UnaryOperator.identity()));
		assertNotNull(dryRegions, "no ground water in some regions");
		assertEquals(this.rows(proof, pos, this.fluids), this.rows(dryRegions, pos, this.fluids), "no ground water in some regions");

		var sky = DensityFunctions.yClampedGradient(this.minY, this.minY + this.allRows * this.rowBlocks, -1.0, 1.0);
		var islands = AirProof.of(this.withFinalDensity(density -> new LithostitchedFunctions.Merged(density, DensityFunctions.max(density, sky))));
		assertNotNull(islands, "ground in the sky by another mod");
		assertEquals(this.allRows, this.rows(islands, pos, this.fluids), "ground in the sky by another mod");
		assertNull(AirProof.of(this.withFinalDensity(density -> DensityFunctions.min(density, new LithostitchedFunctions.Shift(regions, still, still, still)))),
			"a cache that is asked at another block");
	}

	/** Two chunks of a new world go from the noise step into the surface step as if the hook that sets this mark were not there. */
	private void missingHook(String mark, ChunkPos pos) throws ReflectiveOperationException {
		field(RandomState.class, "airProof").set(this.randomState, AirProof.of(this.settings.noiseRouter()));
		for (int x = 0; x < 2; x++) {
			var chunk = this.fill(new ChunkPos(pos.x + x, pos.z), DensityFunctions.BeardifierMarker.INSTANCE);
			chunk.setPersistedStatus(ChunkStatus.NOISE);
			field(NoiseChunk.class, mark).setBoolean(noiseChunk(chunk), false);
			this.randomState.surfaceSystem().buildSurface(this.randomState, new BiomeManager((qx, qy, qz) -> this.biomes.getHolderOrThrow(Biomes.PLAINS), SEED),
				this.biomes, this.settings.useLegacyRandomSource(), new WorldGenerationContext(this.generator, chunk), chunk, noiseChunk(chunk),
				SurfaceRules.state(Blocks.STONE.defaultBlockState()));
		}
	}

	private NoiseRouter withFinalDensity(UnaryOperator<DensityFunction> change) {
		return this.router(UnaryOperator.identity(), change);
	}

	private NoiseRouter router(UnaryOperator<DensityFunction> floodedness, UnaryOperator<DensityFunction> density) {
		var router = this.settings.noiseRouter();
		return new NoiseRouter(router.barrierNoise(), floodedness.apply(router.fluidLevelFloodednessNoise()), router.fluidLevelSpreadNoise(), router.lavaNoise(),
			router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(),
			router.initialDensityWithoutJaggedness(), density.apply(router.finalDensity()), router.veinToggle(), router.veinRidged(), router.veinGap());
	}

	/** Two blocks wide, long and high. */
	private record Cube(int x, int y, int z) implements DensityFunctions.BeardifierOrMarker {
		@Override
		public double compute(FunctionContext at) {
			return at.blockX() >> 1 == this.x >> 1 && at.blockY() >> 1 == this.y >> 1 && at.blockZ() >> 1 == this.z >> 1 ? maxValue() : 0.0;
		}

		@Override
		public double minValue() {
			return 0.0;
		}

		/** More than the air above the ground takes away. */
		@Override
		public double maxValue() {
			return 1.0E6;
		}
	}

	private static final class WithoutData implements DensityFunction.SimpleFunction {
		@Override
		public double compute(FunctionContext at) {
			return -1.0;
		}

		@Override
		public double minValue() {
			return -1.0;
		}

		@Override
		public double maxValue() {
			return -1.0;
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			throw new UnsupportedOperationException("no data");
		}
	}
}
