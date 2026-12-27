package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.tags.StrataRocks;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

/** The rock of a world, from the preset's rules and settings to the blocks of its chunks. */
class RockBedsTest {
	private static final int SEED = 42;
	private static final List<ChunkPos> AREA = List.of(new ChunkPos(-144, -196), new ChunkPos(-143, -196), new ChunkPos(131, 324), new ChunkPos(204, 220));
	/** The game's own rule puts deepslate below this height. */
	private static final int DEEPSLATE_Y = 8;
	private static Preset settings;
	private static GeneratorContext context;
	private static StrataTerrainFixture terrain;

	@BeforeAll
	static void prepare() throws Exception {
		TestContexts.bootstrapMinecraft();
		settings = TestContexts.preset();
		context = GeneratorContext.makeCached(settings, TestContexts.noise(settings), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true);
		terrain = new StrataTerrainFixture(context);
	}

	@AfterEach
	void settingsOfTheDefaultPreset() {
		var usual = TestContexts.preset().miscellaneous();
		settings.miscellaneous().strataDecorator = usual.strataDecorator;
		settings.miscellaneous().oreCompatibleStoneOnly = usual.oreCompatibleStoneOnly;
		settings.miscellaneous().strataRegionSize = usual.strataRegionSize;
		settings.miscellaneous().erosionDecorator = usual.erosionDecorator;
	}

	/** The hashes are those of 555492ea, before there were beds. */
	@Test
	void olderWorldsKeepTheirLayersToTheBlock() {
		assertEquals(List.of(-1160392989, -817263120), List.of(hashOfTheArea(WorldRules.ORIGINAL), hashOfTheArea(WorldRules.SURFACE_SETTINGS)));
	}

	/** The hashes come from the program that drew the pictures the owner chose from, which has a pile of its own. */
	@Test
	void theBedsAreTheOnesOfTheApprovedPictures() {
		assertEquals(1656037298, hashOfTheDrawnPlaces(beds()), "rocks that ores generate in");
		settings.miscellaneous().oreCompatibleStoneOnly = false;
		assertEquals(1200860988, hashOfTheDrawnPlaces(beds()), "all rocks");
	}

	@Test
	void theRockOfAChunkLiesInTheBedsAndTheSoilStaysAsItWas() {
		settings.miscellaneous().erosionDecorator = false;
		int rock = 0, soil = 0;
		var kinds = new HashSet<Block>();
		var pos = new BlockPos.MutableBlockPos();
		for (var at : AREA) {
			var older = surface(WorldRules.SURFACE_SETTINGS, at);
			var chunk = surface(WorldRules.ROCK_BEDS, at);
			try (var tags = new StrataInputs(context, terrain.randomState)) {
				for (int y = DEEPSLATE_Y; y < chunk.getMaxBuildHeight(); y++) {
					for (int i = 0; i < 256; i++) {
						BlockState before = older.getBlockState(pos.set(at.getBlockX(i & 15), y, at.getBlockZ(i >> 4))), state = chunk.getBlockState(pos);
						if (before.is(RTFBlockTags.ROCK)) {
							assertEquals(RockBeds.stoneAt(context, pos), state, pos.toString());
							kinds.add(state.getBlock());
							rock++;
						} else {
							assertEquals(before, state, pos.toString());
							if (!state.isAir() && state.getFluidState().isEmpty()) soil++;
						}
					}
				}
			}
		}
		assertTrue(rock > 10_000 && soil > 1_000 && kinds.size() > 2, rock + " of rock, " + soil + " of soil, " + kinds);
	}

	@Test
	void aChunkIsTheSameInWhateverOrderTheChunksAreMade() {
		int[] forwards = AREA.stream().mapToInt(at -> hash(surface(WorldRules.ROCK_BEDS, at))).toArray();
		int[] backwards = AREA.reversed().stream().mapToInt(at -> hash(surface(WorldRules.ROCK_BEDS, at))).toArray();
		assertArrayEquals(forwards, IntStream.range(0, AREA.size()).map(i -> backwards[AREA.size() - 1 - i]).toArray());
	}

	@Test
	void everyThreadGetsTheSameStoneInAnyOrder() {
		var places = new Random(1).ints(20_000, -30_000_000, 30_000_000).mapToObj(i -> new BlockPos(i, i % 2032, i * 31 % 30_000_000)).collect(Collectors.toList());
		var world = world();
		var alone = places.stream().collect(Collectors.toMap(pos -> pos, pos -> RockBeds.stoneAt(world, pos), (a, b) -> a));
		Collections.shuffle(places, new Random(2));
		// The context makes its beds with the first question, here from many threads at once.
		var other = world();
		places.parallelStream().forEach(pos -> assertEquals(alone.get(pos), RockBeds.stoneAt(other, pos), pos.toString()));
	}

	@Test
	void theOreRowDecidesWhichRocksThereAre() {
		assertEquals(Set.copyOf(StrataRocks.of(settings)), kindsOf(beds()));
		settings.miscellaneous().oreCompatibleStoneOnly = false;
		var all = new HashSet<>(StrataRocks.of(TestContexts.withRules(settings, WorldRules.ROCK_BEDS)));
		assertTrue(all.remove(Blocks.DEEPSLATE), "the game lays it by itself, deep down");
		assertEquals(all, kindsOf(beds()));
	}

	@Test
	void theBedsReachFromTheLowestToTheHighestWorld() {
		var world = world();
		for (int i = 0; i < 1000; i++) {
			int x = i * 7919 - 4_000_000, z = 3_000_000 - i * 104729 % 6_000_000;
			assertNotNull(RockBeds.stoneAt(world, new BlockPos(x, DimensionType.MIN_Y, z)));
			assertNotNull(RockBeds.stoneAt(world, new BlockPos(x, -64, z)));
			assertNotNull(RockBeds.stoneAt(world, new BlockPos(x, DimensionType.MAX_Y, z)));
		}
	}

	@Test
	void theRegionSizeStretchesTheTiltAndTheFolds() {
		double small = steepness(200), usual = steepness(600), wide = steepness(1000);
		assertTrue(small > usual && usual > wide, small + ", " + usual + ", " + wide);
		assertTrue(steepness(1) < 1, "a size of nothing counts as the least one: " + steepness(1));
	}

	@Test
	void withoutLayersOrInAnOlderWorldThereAreNoBeds() {
		assertNull(RockBeds.stoneAt(null, BlockPos.ZERO));
		context.preset = TestContexts.withRules(settings, WorldRules.SURFACE_SETTINGS);
		assertNull(RockBeds.stoneAt(context, BlockPos.ZERO));
		context.preset = TestContexts.withRules(settings, WorldRules.ROCK_BEDS);
		assertNotNull(RockBeds.stoneAt(context, BlockPos.ZERO));
		settings.miscellaneous().strataDecorator = false;
		assertNull(RockBeds.stoneAt(context, BlockPos.ZERO));
		assertFalse(RockBeds.isOn(context.preset));
		assertEquals(Set.of(Blocks.STONE), rocksOf(surface(WorldRules.ROCK_BEDS, AREA.getFirst())));
	}

	private static RockBeds beds() {
		return new RockBeds(SEED, TestContexts.withRules(settings, WorldRules.ROCK_BEDS));
	}

	private static GeneratorContext world() {
		var preset = TestContexts.withRules(settings, WorldRules.ROCK_BEDS);
		return GeneratorContext.makeCached(preset, context.noiseLookup, SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true);
	}

	private static int hashOfTheDrawnPlaces(RockBeds beds) {
		int hash = 1;
		for (int i = 0; i < 4096; i++) {
			int x = i * 7919 % 60000 - 30000, z = i * 104729 % 60000 - 30000;
			for (int y = 8; y < 1000; y += 7) {
				hash = 31 * hash + BuiltInRegistries.BLOCK.getKey(beds.at(beds.shift(x, z) + y).getBlock()).getPath().hashCode();
			}
		}
		return hash;
	}

	private static Set<Block> kindsOf(RockBeds beds) {
		return IntStream.range(0, 3000).mapToObj(i -> beds.at(i).getBlock()).collect(Collectors.toSet());
	}

	/** Blocks that a bed rises or falls on one block, on average. */
	private static double steepness(int regionSize) {
		settings.miscellaneous().strataRegionSize = regionSize;
		var beds = beds();
		return IntStream.range(0, 2000).mapToDouble(i -> Math.abs(beds.shift(i * 97 + 20, i * 61) - beds.shift(i * 97 - 20, i * 61)) / 40.0).average().orElseThrow();
	}

	private static Set<Block> rocksOf(ProtoChunk chunk) {
		var rocks = new HashSet<Block>();
		var pos = new BlockPos.MutableBlockPos();
		for (int y = DEEPSLATE_Y; y < chunk.getMaxBuildHeight(); y++) {
			for (int i = 0; i < 256; i++) rocks.add(chunk.getBlockState(pos.set(chunk.getPos().getBlockX(i & 15), y, chunk.getPos().getBlockZ(i >> 4))).getBlock());
		}
		rocks.retainAll(Set.of(Blocks.STONE, Blocks.GRANITE, Blocks.ANDESITE, Blocks.DIORITE, Blocks.TUFF, Blocks.CALCITE));
		return rocks;
	}

	private static int hashOfTheArea(int rules) {
		int hash = 1;
		for (var at : AREA) hash = 31 * hash + hash(surface(rules, at));
		return hash;
	}

	/** The chunk after its surface stage in a world of these rules, on the same land for all of them. */
	private static ProtoChunk surface(int rules, ChunkPos at) {
		context.preset = TestContexts.withRules(settings, rules);
		try (var inputs = new StrataInputs(context, terrain.randomState)) {
			var chunk = terrain.prepare(at);
			terrain.noise(chunk);
			new CacheBlockStages(context, terrain, inputs).surface(chunk);
			return chunk;
		}
	}

	private static int hash(ProtoChunk chunk) {
		int hash = 1;
		var pos = new BlockPos.MutableBlockPos();
		for (int y = chunk.getMinBuildHeight(); y < chunk.getMaxBuildHeight(); y++) {
			for (int i = 0; i < 256; i++) {
				BlockState state = chunk.getBlockState(pos.set(chunk.getPos().getBlockX(i & 15), y, chunk.getPos().getBlockZ(i >> 4)));
				hash = 31 * hash + state.toString().hashCode();
			}
		}
		return hash;
	}
}
