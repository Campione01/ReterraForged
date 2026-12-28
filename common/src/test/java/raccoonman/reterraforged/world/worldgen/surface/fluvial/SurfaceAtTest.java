package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion.Ground;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

/** Ask for each top while the rules' blocks are still there, then let the normal chunk pass write it. */
class SurfaceAtTest {
	static {
		TestContexts.bootstrapMinecraft();
	}

	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	private final Cell[] cells = new Cell[256];
	private int columns, changed, turf, earth, coarse, beds, scree, snowHigh, snowLow, sides, aprons, gaps;

	@Test
	void uncachedScreeKeepsTheSameClearanceFromWater() {
		var preset = TestContexts.preset().forNewWorld();
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		preset.surface().erosion().screeSteepness = .3F;
		var river = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return x == 0; }
			@Override public void mark(Cell cell, float x, float z) { cell.fluvialLandform = FluvialLandform.CHANNEL; }
			@Override public boolean compose(Cell cell, float x, float z) {
				cell.height = 70 / 256F;
				cell.fluvialWaterLevel = 72 / 256F;
				return true;
			}
		};
		var noise = TestContexts.noise(preset);
		var cached = GeneratorContext.makeCached(preset, noise, 42, 3, 2, false, river);
		var direct = GeneratorContext.makeUncached(preset, noise, 42, 3, 1, 2, river);
		try {
			var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
			var water = new Cell();
			assertTrue(cached.lookup.applyCell(water, 0, 5, true, false));
			assertFalse(direct.lookup.applyCell(water.reset(), 0, 5, true, false));
			var slope = new Cell();
			slope.height = cached.levels.scale(80);
			slope.terrain = TerrainType.FLATS;
			slope.sediment = 1;
			slope.gradient = .35F;
			var near = SurfaceErosion.of(cached);
			var far = SurfaceErosion.of(direct);
			for (int x : new int[] {2, 3}) {
				var above = new BlockPos(x, 81, 5);
				var expected = near.surfaceAt(slope, above, STONE, plains, Blocks.AIR.defaultBlockState(), STONE, null);
				assertSame(x == 2 ? STONE : near.screeAt(slope, STONE, plains, above), expected);
				assertSame(expected, far.surfaceAt(slope, above, STONE, plains, Blocks.AIR.defaultBlockState(), STONE, null));
			}
		} finally {
			direct.close();
			cached.close();
		}
	}

	@Test
	void defaultMountains() throws Exception {
		compare(Presets.makeRTFDefault().forNewWorld(), new ChunkPos(-144, -196), "default", false);
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_PRESET", matches = ".+")
	void steepX() throws Exception {
		var json = JsonParser.parseString(Files.readString(Path.of(System.getenv("RTF_HEIGHT_PRESET"))));
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().forNewWorld();
		compare(preset, new ChunkPos(440, 168), "X", true);
	}

	private void compare(Preset preset, ChunkPos origin, String name, boolean testApron) throws Exception {
		Arrays.setAll(cells, i -> new Cell());
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE,
			TestContexts.BATCH_COUNT, false, null);
		try {
			var erosion = SurfaceErosion.of(world);
			assertNotNull(erosion);
			var terrain = new StrataTerrainFixture(world);
			try (var inputs = new StrataInputs(world, terrain.randomState)) {
				var stages = new CacheBlockStages(world, terrain, inputs);
				for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
					var pos = new ChunkPos(origin.x + dx, origin.z + dz);
					var chunk = terrain.prepare(pos);
					terrain.noise(chunk);
					preset.miscellaneous().erosionDecorator = false;
					try {
						stages.surface(chunk);
					} finally {
						preset.miscellaneous().erosionDecorator = true;
					}
					var tile = world.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
					for (int i = 0; i < 256; i++) tile.read(i & 15, i >> 4, cells[i]);
					check(world, erosion, terrain.biomeManager(chunk), chunk, false);
				}
				System.out.printf("[top] %s generated %d changed %d%n", name, columns, changed);
				// Give both presets the same continuous bank and snow line, including thin ground over air.
				valley(world, erosion, terrain, origin);
				if (testApron) apronCover(world, erosion);
				oldRock(world, terrain);
			}
		} finally {
			world.close();
		}
		System.out.printf("[top] %s total %d changed %d turf %d earth %d coarse %d beds %d scree %d snowy/cold %d snowy/mild %d sides %d aprons %d gaps %d%n",
			name, columns, changed, turf, earth, coarse, beds, scree, snowHigh, snowLow, sides, aprons, gaps);
		assertTrue(changed >= 10_000 && turf > 0 && earth > 0 && coarse > 0 && beds > 0 && scree > 0);
		assertTrue(snowHigh > 0 && snowLow > 0 && sides > 0 && aprons > 0 && gaps > 0);
	}

	private void check(GeneratorContext world, SurfaceErosion erosion, BiomeManager manager, ProtoChunk chunk, boolean valley) {
		var pos = chunk.getPos();
		var ground = new BlockPos[256];
		var original = new BlockState[256];
		var expected = new BlockState[256];
		for (int i = 0; i < 256; i++) {
			int x = pos.getBlockX(i & 15), z = pos.getBlockZ(i >> 4);
			var p = new BlockPos(x, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z), z);
			if (chunk.getBlockState(p).is(Blocks.SNOW)) p = p.below();
			ground[i] = p;
			original[i] = chunk.getBlockState(p);
			if (chunk.getBlockState(p.above()).is(Blocks.SNOW)) {
				if (manager.getBiome(p).value().coldEnoughToSnow(p.above())) snowHigh++;
				else snowLow++;
			}
		}
		var stream = IntStream.range(0, 256);
		if (valley) stream = stream.parallel();
		stream.forEach(i -> {
			var p = ground[i];
			var above = p.above();
			IntFunction<BlockState> below = n -> chunk.getBlockState(p.below(n));
			expected[i] = erosion.surfaceAt(cells[i], above, original[i], manager.getBiome(p), chunk.getBlockState(above), STONE, below);
		});
		SurfaceErosion.apply(world, chunk, manager, STONE);
		for (int i = 0; i < 256; i++) {
			var p = ground[i];
			var actual = chunk.getBlockState(p);
			assertSame(actual, expected[i], p::toString);
			columns++;
			if (actual == original[i]) continue;
			changed++;
			Cell cell = cells[i];
			if ((cell.fluvialClass & ColumnClass.SIDE) != 0) sides++;
			if (ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_SCREE) {
				aprons++;
				if (chunk.getBlockState(p.below()).isAir() && actual == STONE) gaps++;
			}
			if (erosion.ground(cell, original[i], manager.getBiome(p), p.above()) == Ground.SCREE) scree++;
			else if (actual.is(Blocks.GRASS_BLOCK)) turf++;
			else if (actual.is(Blocks.DIRT)) earth++;
			else if (actual.is(Blocks.COARSE_DIRT)) coarse++;
			else if (actual == RockBeds.stoneAt(world, p)) beds++;
		}
	}

	private void valley(GeneratorContext world, SurfaceErosion erosion, StrataTerrainFixture terrain, ChunkPos origin) {
		var plains = terrain.biomes.getHolderOrThrow(Biomes.PLAINS);
		var taiga = terrain.biomes.getHolderOrThrow(Biomes.TAIGA);
		var saved = world.cache;
		try (var tile = new Tile(0, 0, 0, 0, Size.blocks(0, 0), Size.chunks(0, 0),
				new SimpleResource<>(cells, all -> {}), new SimpleResource<>(new Tile.Chunk[1], all -> {}))) {
			world.cache = new TileCache(0, false, world.generator) {
				@Override public Tile provide(int x, int z) { return tile; }
			};
			for (int dz = 0; dz < 8; dz++) for (int dx = 0; dx < 16; dx++) {
				var pos = new ChunkPos(origin.x + dx, origin.z + dz);
				var chunk = new FreezeTestChunk(pos, plains);
				chunk.setPersistedStatus(ChunkStatus.NOISE);
				Holder<Biome> biome = dz == 0 ? taiga : plains;
				for (int i = 0; i < 256; i++) {
					int x = pos.getBlockX(i & 15), z = pos.getBlockZ(i >> 4);
					int distance = Math.abs(x - origin.getMinBlockX() - 128);
					int y = 80 + Math.min(24, distance) / 2 + Math.min(56, Math.max(0, distance - 24))
						+ Math.round(2.4F * Math.max(0, distance - 80));
					var p = new BlockPos(x, y, z);
					var cell = cells[i].reset();
					cell.terrain = TerrainType.MOUNTAINS_1;
					cell.height = world.levels.scale(y);
					cell.gradient = 160 * (distance < 24 ? .5F : distance < 80 ? 1F : 2.4F) / world.levels.worldHeight;
					if (distance < 24) {
						cell.fluvialFlags = Cell.RIVER_SURFACE;
						if (world.levels.riverFaceCover) {
							cell.fluvialLandform = distance <= 6 ? FluvialLandform.BANK : FluvialLandform.FLOODPLAIN;
							cell.fluvialBankBaseHeight = distance <= 6 ? cell.height : Float.NaN;
							cell.fluvialReach = (short) (distance < 3 ? RiverDeposit.LOW : 0);
							int band = distance == 0 ? ColumnClass.BAND_WET_EDGE : distance <= 6 ? ColumnClass.BAND_FLOODED : ColumnClass.BAND_BANK;
							cell.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_SCREE, band, 0);
							if (distance >= 12) cell.fluvialClass |= ColumnClass.SIDE;
						} else {
							cell.fluvialLandform = FluvialLandform.WALL;
							cell.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_SCREE, 0, 0);
						}
					} else if (distance < 40) {
						cell.fluvialClass = ColumnClass.SIDE;
					}
					chunk.setBlockState(p, distance >= 24 && distance < 80 ? STONE : Blocks.GRASS_BLOCK.defaultBlockState(), false);
					for (int n = 1; n <= 5; n++) {
						if (n == 1 && distance < 24 && (z & 3) == 1) continue;
						chunk.setBlockState(p.below(n), n < 3 ? Blocks.DIRT.defaultBlockState() : STONE, false);
					}
					if ((z & 15) == 0) chunk.setBlockState(p.above(), Blocks.SNOW.defaultBlockState(), false);
				}
				check(world, erosion, new BiomeManager((x, y, z) -> biome, 42), chunk, true);
			}
		} finally {
			if (world.cache != saved) world.cache.close();
			world.cache = saved;
		}
	}

	private static void apronCover(GeneratorContext world, SurfaceErosion erosion) {
		assertTrue(world.levels.riverFaceCover);
		var column = new Cell();
		column.terrain = TerrainType.FLATS;
		column.height = world.levels.scale(71);
		column.fluvialLandform = FluvialLandform.FLOODPLAIN;
		column.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_SCREE, ColumnClass.BAND_BANK, 0);
		assertSame(Ground.KEEP, erosion.at(7102, -1392, column));
		var old = TestContexts.withRules(world.preset, WorldRules.EXTRA_AIR);
		var prior = GeneratorContext.makeUncached(old, world.noiseLookup, 42, 3, 1, 2, null);
		try {
			assertSame(Ground.SCREE, SurfaceErosion.of(prior).at(7102, -1392, column));
		} finally {
			prior.close();
		}
		column.fluvialLandform = FluvialLandform.NONE;
		assertSame(Ground.KEEP, erosion.at(25425, 28639, column));
		column.fluvialClass |= ColumnClass.SIDE | ColumnClass.HARD_SIDE;
		assertSame(Ground.SCREE, erosion.at(2245, 5408, column));
		column.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_SCREE, ColumnClass.BAND_WET_EDGE, 0);
		assertSame(Ground.SCREE, erosion.at(0, 0, column));
		WetBed.keepSoil(column);
		assertSame(RiverCover.Bank.SOIL, RiverCover.bank(column));
		assertSame(Ground.KEEP, erosion.at(0, 0, column));
		column.fluvialFlags |= Cell.BLUFF;
		assertSame(RiverCover.Bank.FACE, RiverCover.bank(column));
		assertSame(Ground.KEEP, erosion.at(0, 0, column));
		column.fluvialFlags = 0;
		column.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_SCREE, ColumnClass.BAND_FLOODED, 0);
		column.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_GRAVEL_SAND);
		assertSame(Ground.SCREE, erosion.at(0, 0, column));
		column.fluvialReach = RiverDeposit.shore(RiverDeposit.SWAMP, ColumnClass.GRAIN_LEAVE);
		assertSame(Ground.SCREE, erosion.at(0, 0, column));
		column.fluvialLandform = FluvialLandform.BANK;
		column.fluvialReach = RiverDeposit.LOW;
		assertSame(Ground.KEEP, erosion.at(0, 0, column));
		column.fluvialBankBaseHeight = column.height;
		int inner = 0, outer = 0;
		for (int z = -64; z < 64; z++) {
			column.fluvialReach = RiverDeposit.LOW;
			if (erosion.at(3, z, column) == Ground.SCREE) inner++;
			column.fluvialReach = 0;
			if (erosion.at(5, z, column) == Ground.SCREE) outer++;
		}
		assertTrue(outer > 0 && outer < inner && inner < 128);
	}

	private static void oldRock(GeneratorContext world, StrataTerrainFixture terrain) {
		var old = TestContexts.withRules(world.preset, WorldRules.SURFACE_SETTINGS);
		var legacy = GeneratorContext.makeUncached(old, world.noiseLookup, 42, 3, 1, 2, null);
		try {
			var erosion = SurfaceErosion.of(legacy);
			var cell = new Cell();
			cell.height = legacy.levels.scale(140);
			cell.gradient = 2;
			var biome = terrain.biomes.getHolderOrThrow(Biomes.PLAINS);
			var grass = Blocks.GRASS_BLOCK.defaultBlockState();
			var air = Blocks.AIR.defaultBlockState();
			var above = new BlockPos(1, 141, 1);
			assertTrue(STONE.is(RTFBlockTags.ROCK));
			assertNull(erosion.surfaceAt(cell, above, grass, biome, air, STONE, null));
			assertSame(STONE, erosion.surfaceAt(cell, above, grass, biome, air, STONE, d -> d == 31 ? STONE : air));
			assertSame(Blocks.GRAVEL.defaultBlockState(), erosion.surfaceAt(cell, above, grass, biome, air, STONE, d -> air));
			assertSame(grass, erosion.surfaceAt(cell, above, grass, biome, Blocks.WATER.defaultBlockState(), null, null));
		} finally {
			legacy.close();
		}
	}
}
