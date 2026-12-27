package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static net.minecraft.core.registries.BuiltInRegistries.BLOCK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion.Ground;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

class SlopeCoverTest {
	private static final ChunkPos POS = new ChunkPos(-23, 8);
	private Tile reading;
	private GeneratorContext world;

	@BeforeEach
	void prepare() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().forNewWorld();
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		preset.miscellaneous().erosionDecorator = true;
		preset.miscellaneous().plainStoneErosion = false;
		preset.miscellaneous().strataDecorator = true;
		preset.surface().erosion().rockSteepness = 0.65F;
		world = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null);
		world.cache = new TileCache(0, false, world.generator) {
			@Override public Tile provide(int x, int z) { return reading; }
		};
		world.lookup = new WorldLookup(world);
	}

	@AfterEach
	void restore() {
		if (world != null) world.close();
	}

	private static Holder<Biome> modHills(Holder<Biome> plains) {
		var registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		var key = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("other", "hills"));
		registry.register(key, plains.value(), RegistrationInfo.BUILT_IN);
		return registry.freeze().getHolderOrThrow(key);
	}

	@Test
	void aMildHillKeepsItsBedsUnderBrokenCoverAndSnowKeepsItsGround() throws Exception {
		try (var owner = hill(world, POS.x); var east = hill(world, POS.x + 1)) {
			this.reading = owner;
			var terrain = new StrataTerrainFixture(world);
			try (var inputs = new StrataInputs(world, terrain.randomState)) {
				var plains = terrain.biomes.getHolderOrThrow(Biomes.PLAINS);
				var snow = terrain.biomes.getHolderOrThrow(Biomes.SNOWY_SLOPES);
				var hills = modHills(plains);
				shares(world, plains, terrain.biomes.getHolderOrThrow(Biomes.SAVANNA), hills);
				var erosion = SurfaceErosion.of(world);
				var covered = surface(world, plains);
				var frozen = surface(world, snow);
				this.reading = east;
				var border = surface(world, plains);
				for (int i = 0; i < 256; i++) {
					BlockPos p = top(i);
					var cell = owner.lookup(p.getX(), p.getZ());
					var ground = erosion.ground(cell, Blocks.GRASS_BLOCK.defaultBlockState(), plains, p.above());
					for (int d = 0; d <= 4; d++) {
						BlockPos at = p.below(d);
						assertEquals(covered.getBlockState(at), border.getBlockState(at));
						assertEquals(base(world, at, d), frozen.getBlockState(at));
						if (ground == Ground.ROCK && d < 4) assertEquals(RockBeds.stoneAt(world, at), covered.getBlockState(at));
					}
					assertTrue(covered.getBlockState(p.below(4)).is(Blocks.DIRT));
				}
			}
		}
		if ("1".equals(System.getenv("RTF_SLOPE_PRICE"))) {
			String baseline = System.getenv("RTF_SLOPE_BASE");
			if (baseline != null) measure(baseline);
			measure(null);
		}
	}

	@Test
	void taggedTurfMatchesGrassDownToTheUnderlyingStone() throws Exception {
		try (var owner = hill(world, POS.x)) {
			// One uniform incline can stay inside a single patch. Vary the slope input from shoulder to cliff.
			owner.iterate((cell, x, z) -> {
				cell.gradient = 160 * (0.70F + 0.11F * z) / world.levels.worldHeight;
				if (x == 15) cell.sediment = 1;
			});
			this.reading = owner;
			var terrain = new StrataTerrainFixture(world);
			var hills = modHills(terrain.biomes.getHolderOrThrow(Biomes.PLAINS));
			try (var inputs = new StrataInputs(world, terrain.randomState)) {
				// A solid outside the vanilla soil list stands in for a mod's turf. StrataInputs restores the tags.
				var turf = Blocks.GREEN_TERRACOTTA;
				var tags = new IdentityHashMap<TagKey<Block>, List<Holder<Block>>>();
				BLOCK.getTags().forEach(pair -> tags.put(pair.getFirst(), pair.getSecond().stream().toList()));
				var soils = new ArrayList<>(tags.get(RTFBlockTags.ERODIBLE));
				soils.add(turf.builtInRegistryHolder());
				tags.put(RTFBlockTags.ERODIBLE, soils);
				BLOCK.bindTags(tags);
				var erosion = SurfaceErosion.of(world);
				var grass = surface(world, hills);
				var custom = surface(world, hills, turf.defaultBlockState());
				boolean gap = false, rim = false, outcrop = false;
				for (int i = 0; i < 256; i++) {
					BlockPos p = top(i);
					var cell = owner.lookup(p.getX(), p.getZ());
					var before = erosion.at(p.getX(), p.getZ(), cell);
					BlockState expected = grass.getBlockState(p);
					if (expected.is(Blocks.GRASS_BLOCK)) {
						gap = true;
						assertTrue(custom.getBlockState(p).is(turf));
						assertTrue(custom.getBlockState(p.below()).is(turf));
					} else {
						if (expected.is(Blocks.DIRT) || expected.is(Blocks.COARSE_DIRT)) rim = true;
						else if (before == Ground.ROCK) outcrop = true;
						assertEquals(expected, custom.getBlockState(p));
						assertEquals(grass.getBlockState(p.below()), custom.getBlockState(p.below()));
					}
					if (before == Ground.ROCK) {
						assertTrue(custom.getBlockState(p.below(2)).is(Blocks.BLACKSTONE));
					} else {
						checkRetained(custom, p, erosion, cell, before, hills, turf.defaultBlockState());
					}
				}
				assertTrue(gap, "turf");
				assertTrue(rim, "loose earth");
				assertTrue(outcrop, "outcrop");
			}
		}
	}

	private void checkRetained(FreezeTestChunk chunk, BlockPos p, SurfaceErosion erosion, Cell cell, Ground ground,
			Holder<Biome> biome, BlockState turf) {
		// Two blocks of scree can hide ordinary erosion down to four blocks deep.
		boolean scree = ground == Ground.SCREE;
		if (scree) {
			var slope = new Cell();
			slope.copyFrom(cell);
			slope.sediment = 0;
			ground = erosion.at(p.getX(), p.getZ(), slope);
		}
		for (int d = 0; d <= 4; d++) {
			BlockState expected;
			if (scree && d < 2) expected = erosion.screeAt(cell, turf, biome, p.above());
			else if (ground == Ground.DIRT && d < 4) expected = Blocks.COARSE_DIRT.defaultBlockState();
			else if (ground == Ground.ROCK && d < 3) expected = RockBeds.stoneAt(world, p.below(d));
			else if (d == 2) expected = Blocks.BLACKSTONE.defaultBlockState();
			else expected = d < 2 ? turf : base(world, p.below(d), d);
			assertEquals(expected, chunk.getBlockState(p.below(d)), p::toString);
		}
	}

	@Test
	void exposedBlocksMatchTheSeededSlopes() throws Exception {
		var size = Size.blocks(0, 0);
		var cells = new Cell[size.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		try (var tile = new Tile(POS.x, POS.z, 0, 0, size, Size.chunks(0, 0), new SimpleResource<>(cells, all -> {}),
				new SimpleResource<>(new Tile.Chunk[1], all -> {}))) {
			this.reading = tile;
			var terrain = new StrataTerrainFixture(world);
			var plains = terrain.biomes.getHolderOrThrow(Biomes.PLAINS);
			try (var inputs = new StrataInputs(world, terrain.randomState)) {
				// Seed 42 at 117fadede, x -368 through -289 and z 128 through 383.
				assertEquals("0d8d50a09e228169b6c3f3896d44e131dc98530793adb34d0ecb57b1dfc6ddbb",
					new SlopeWall(45).blocks(world, tile, POS, plains));
				assertEquals("94e57e33e399bfbc0d2453228de79e536631cd1bda95110733d67d65b6a4e95a",
					new SlopeWall(55).blocks(world, tile, POS, plains));
				assertEquals("d412035a3a8029b01be33aa5ff17c9a956256ef90323f32798550bed65e02904",
					new SlopeWall(65).blocks(world, tile, POS, plains));
			}
		}
	}

	private static BlockPos top(int i) {
		int x = POS.getBlockX(i & 15);
		return new BlockPos(x, height(x), POS.getBlockZ(i >> 4));
	}

	private static int height(int x) {
		return 128 + Math.round((x - POS.getMinBlockX()) * 1.428148F);
	}

	// The same 55 degree plane crosses the western border of the second tile.
	private static Tile hill(GeneratorContext world, int tileX) {
		var size = Size.blocks(0, 1);
		Cell[] cells = new Cell[size.arraySize()];
		Arrays.setAll(cells, i -> {
			var cell = new Cell();
			cell.terrain = TerrainType.MOUNTAINS_1;
			cell.continentEdge = 1;
			cell.temperature = 0.65F;
			cell.moisture = 0.55F;
			cell.height = world.levels.scale(height(16 * tileX + i % size.total() - size.border()));
			cell.gradient = 160 * 1.428148F / world.levels.worldHeight;
			return cell;
		});
		var chunks = Size.chunks(0, 1);
		return new Tile(tileX, POS.z, 0, 1, size, chunks, new SimpleResource<>(cells, all -> {}),
				new SimpleResource<>(new Tile.Chunk[chunks.arraySize()], all -> {})) {
			@Override public Chunk getChunkReader(int x, int z) {
				if (Math.abs(x - tileX) <= 1 && Math.abs(z - POS.z) <= 1) {
					return getChunkWriter(x - tileX + 1, z - POS.z + 1);
				}
				return super.getChunkReader(x, z);
			}
		};
	}

	private static BlockState base(GeneratorContext world, BlockPos at, int depth) {
		if (depth == 3) return RockBeds.stoneAt(world, at);
		return (depth == 0 ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState();
	}

	private static FreezeTestChunk surface(GeneratorContext world, Holder<Biome> biome) {
		return surface(world, biome, null);
	}

	private static FreezeTestChunk surface(GeneratorContext world, Holder<Biome> biome, BlockState turf) {
		var chunk = new FreezeTestChunk(POS, biome);
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		for (int i = 0; i < 256; i++) {
			BlockPos p = top(i);
			for (int d = 4; d >= 0; d--) {
				BlockState state = turf == null || d > 2 ? base(world, p.below(d), d)
					: d == 2 ? Blocks.BLACKSTONE.defaultBlockState() : turf;
				chunk.setBlockState(p.below(d), state, false);
			}
		}
		SurfaceErosion.apply(world, chunk, new BiomeManager((x, y, z) -> biome, 0), Blocks.STONE.defaultBlockState());
		return chunk;
	}

	private static void shares(GeneratorContext world, Holder<Biome> plains, Holder<Biome> savanna, Holder<Biome> hills) {
		var erosion = SurfaceErosion.of(world);
		var cell = new Cell();
		cell.terrain = TerrainType.MOUNTAINS_1;
		var above = new BlockPos.MutableBlockPos();
		var stone = Blocks.STONE.defaultBlockState();
		var grass = Blocks.GRASS_BLOCK.defaultBlockState();
		for (int angle : new int[] {45, 55, 65}) {
			double rise = Math.tan(Math.toRadians(angle));
			cell.gradient = (float) (160 * rise / world.levels.worldHeight);
			int bare = 0, eroded = 0, outcrops = 0, turf = 0;
			for (int x = 0; x < 16; x++) {
				int y = 128 + (int) Math.round(rise * x);
				cell.height = world.levels.scale(y);
				for (int z = -2048; z < 2048; z++) {
					above.set(POS.getBlockX(x), y + 1, z);
					var before = erosion.at(above.getX(), z, cell);
					var soil = erosion.ground(cell, grass, savanna, above);
					if (before != Ground.ROCK) assertEquals(before, soil, above::toString);
					if (soil == Ground.ROCK) eroded++;
					var rock = erosion.ground(cell, stone, plains, above);
					if (rock == Ground.KEEP || rock == Ground.ROCK) bare++;
					if (angle == 55) {
						var cover = erosion.ground(cell, grass, hills, above);
						if (cover == Ground.ROCK) outcrops++;
						if (cover == Ground.KEEP) turf++;
						assertEquals(Ground.KEEP, erosion.ground(cell, stone, hills, above));
					}
				}
			}
			double expected = angle == 45 ? 35.96 : angle == 55 ? 50.83 : 95.50;
			assertEquals(expected, 100.0 * bare / 65536, 0.005);
			assertEquals(angle == 45 ? 0 : bare, eroded);
			if (angle == 55) {
				assertEquals(bare, outcrops, "a mod biome's grass exposes the same outcrops");
				assertTrue(turf > 0, "the biome keeps turf between them");
			}
		}
		cell.biome = BiomeType.ALPINE;
		assertEquals(Ground.KEEP, erosion.ground(cell, stone, plains, above));
	}

	// Use the same fixture in a fresh process for each set of compiled classes.
	private static void measure(String baseline) throws Exception {
		String path = System.getProperty("java.class.path");
		// The test classes provide the offline registry bindings ahead of both production builds.
		if (baseline != null) {
			var tests = Path.of(SlopeCoverTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			path = tests + File.pathSeparator + baseline + File.pathSeparator + path;
		}
		var command = TestJvm.command("slope-price", 2048, "-cp", path, SlopeCoverTest.class.getName());
		var process = new ProcessBuilder(command).redirectErrorStream(true).start();
		var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		assertEquals(0, process.waitFor(), output);
		output.lines().filter(line -> line.contains("[slope]")).forEach(System.out::println);
	}

	public static void main(String[] args) throws Exception {
		var fixture = new SlopeCoverTest();
		fixture.prepare();
		try (var tile = hill(fixture.world, POS.x)) {
			fixture.reading = tile;
			var terrain = new StrataTerrainFixture(fixture.world);
			try (var inputs = new StrataInputs(fixture.world, terrain.randomState)) {
				price(terrain, new CacheBlockStages(fixture.world, terrain, inputs));
			}
		} finally {
			fixture.restore();
		}
	}

	// Price the complete surface step. Each call gets a fresh NOISE chunk of the same slope.
	private static void price(StrataTerrainFixture terrain, CacheBlockStages stages) {
		long[] times = new long[60];
		for (int group = -12; group < times.length; group++) {
			var chunk = terrain.prepare(POS);
			terrain.noise(chunk);
			long start = System.nanoTime();
			stages.surface(chunk);
			long elapsed = System.nanoTime() - start;
			if (group >= 0) times[group] = elapsed;
		}
		Arrays.sort(times);
		int mid = times.length / 2;
		double median = (times[mid - 1] + times[mid]) / 2000.0;
		System.out.printf(Locale.ROOT, "[slope] %s 55 degrees SURFACE %s %.2f us/chunk%n",
			POS, SurfaceErosion.class.getProtectionDomain().getCodeSource().getLocation(), median);
	}
}
