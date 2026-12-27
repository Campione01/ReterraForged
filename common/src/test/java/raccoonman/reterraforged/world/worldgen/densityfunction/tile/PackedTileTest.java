package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles.CELL_FIELDS;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles.assertSameBits;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles.assertSameValues;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WetBed;

/** A finished tile gives back every value that generation left, whatever the value is, and nothing else. */
class PackedTileTest {
	private static final int TILE_X = -3, TILE_Z = 5, FACTOR = 1, BORDER = 1;
	private static final Size BLOCKS = Size.blocks(FACTOR, BORDER), CHUNKS = Size.chunks(FACTOR, BORDER);
	private static final Terrain[] TERRAINS = { TerrainType.ISLAND_BEACH, TerrainType.DEEP_OCEAN, TerrainType.STEPPE, TerrainType.BADLANDS, TerrainType.BEACH, TerrainType.RIVER };
	private static Biome[] biomes;
	private static GeneratorContext context;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
		var registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes = new Biome[] { registry.getOrThrow(Biomes.TAIGA).value(), registry.getOrThrow(Biomes.DESERT).value() };
		var preset = TestContexts.preset();
		// Three of the sampler's fields depend on it, and it reads more of the cell.
		preset.fakeWaterBiomes().enableFakeWaterBiomes = true;
		context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true);
	}

	@Test
	void everyValueComesBackByEveryWayToReadIt() throws Exception {
		Random random = new Random(0x71E5);
		Cell[] cells = new Cell[BLOCKS.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		var closed = new AtomicInteger();
		Tile open = new Tile(TILE_X, TILE_Z, FACTOR, BORDER, BLOCKS, CHUNKS, new SimpleResource<>(cells, all -> {
			closed.incrementAndGet();
			for (Cell cell : all) cell.reset();
		}), new SimpleResource<>(new Tile.Chunk[CHUNKS.arraySize()], chunks -> { }));
		for (int chunk = 0; chunk < CHUNKS.arraySize(); chunk++) {
			fill(open.getChunkWriter(chunk % CHUNKS.total(), chunk / CHUNKS.total()), random);
		}
		Cell[] expected = new Cell[BLOCKS.size() * BLOCKS.size()];
		open.iterate((cell, x, z) -> (expected[z * BLOCKS.size() + x] = new Cell()).copyFrom(cell));

		Tile packed = PackedTile.of(open);
		assertEquals(1, closed.get(), "the cells go back");
		assertSame(packed, PackedTile.of(packed));
		assertEquals(TILE_X, packed.getX());
		assertEquals(TILE_Z, packed.getZ());
		Cell[] visited = new Cell[expected.length];
		packed.iterate((cell, x, z) -> visited[z * BLOCKS.size() + x] = cell);
		Cell[] backing = packed.getBacking();
		assertEquals(BLOCKS.arraySize(), backing.length);
		Cell into = new Cell(), copy = new Cell();
		for (int z = 0; z < BLOCKS.size(); z++) {
			for (int x = 0; x < BLOCKS.size(); x++) {
				Cell cell = expected[z * BLOCKS.size() + x];
				int blockX = packed.getBlockX() + x, blockZ = packed.getBlockZ() + z;
				var chunk = packed.getChunkReader(blockX >> 4, blockZ >> 4);
				String where = "at " + x + "," + z;
				assertSameValues(cell, visited[z * BLOCKS.size() + x], where);
				assertSameValues(cell, backing[BLOCKS.indexOf(BLOCKS.border() + x, BLOCKS.border() + z)], where);
				assertSameValues(cell, packed.lookup(blockX, blockZ), where);
				assertSameValues(cell, packed.getCellRaw(BLOCKS.border() + x, BLOCKS.border() + z), where);
				assertSameValues(cell, chunk.getCell(blockX, blockZ), where);
				packed.read(blockX, blockZ, into);
				assertSameValues(cell, into, where);
				chunk.read(blockX, blockZ, into.reset());
				assertSameValues(cell, into, where);
				assertSameBits(cell.height, chunk.getHeight(blockX, blockZ), where);
				assertSameBits(cell.biomeRegionEdge, chunk.getBiomeRegionEdge(blockX, blockZ), where);
				if (cell.terrain == null) continue;
				for (var field : CellSampler.Field.values()) {
					copy.copyFrom(cell);
					// Whatever sample() leaves out keeps the values of another column.
					randomize(into, random, 32);
					var heightmap = context.generator.getHeightmap();
					assertSameBits(field.read(copy, heightmap), field.read(chunk.sample(field, blockX, blockZ, into), heightmap), where + " " + field);
					if (field == CellSampler.Field.LAND) assertEquals(cell.fluvialClass, into.fluvialClass, where);
				}
			}
		}
		assertThrows(IndexOutOfBoundsException.class, () -> packed.getCellRaw(BLOCKS.border() - 1, BLOCKS.border()), "the border is gone");
	}

	@Test
	void wetBedCoverSharesOnlyTheDryPlantBits() {
		var cells = new Cell[256];
		Arrays.setAll(cells, i -> new Cell());
		var open = new Tile(0, 0, 0, 0, Size.blocks(0, 0), Size.chunks(0, 0),
			new SimpleResource<>(cells, all -> {}), new SimpleResource<>(new Tile.Chunk[1], all -> {}));
		int[] kinds = {0, RiverDeposit.SWAMP, RiverDeposit.KARST, RiverDeposit.DESERT, RiverDeposit.DESERT | RiverDeposit.DRY};
		int wet = RiverGrowth.BELT | RiverGrowth.GORGE | RiverGrowth.ROCKS;
		int[] expected = new int[128];
		int i = 0;
		for (int kind : kinds) {
			for (int place = ColumnClass.PLACE_BED; place <= ColumnClass.PLACE_STEP; place++) {
				for (int grain = 0; grain <= ColumnClass.GRAIN_MUD; grain++, i++) {
					int bed = kind | place << 3 | grain;
					expected[i] = bed;
					Cell c = cells[i];
					c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
					WetBed.apply(c, (long) bed << 32 | (long) wet << 16 | RiverDeposit.LOW, true);
					assertEquals(bed, WetBed.cover(c));
					assertEquals(wet, WetBed.growth(c));
					assertEquals(RiverDeposit.LOW, c.fluvialReach);
					WetBed.apply(cells[128 + i], (long) bed << 32, true);
				}
			}
		}
		try (Tile packed = PackedTile.of(open)) {
			for (int j = 0; j < i; j++) {
				Cell c = packed.lookup(j & 15, j >> 4), bare = packed.lookup(j & 15, (j >> 4) + 8);
				assertEquals(expected[j], WetBed.cover(c));
				assertEquals(WetBed.cover(c), WetBed.cover(bare));
				assertEquals(wet, WetBed.growth(c));
				assertEquals(0, WetBed.growth(bare));
				assertEquals(Cell.RIVER_SURFACE | Cell.RIVER_PLANTS, c.fluvialFlags & 31);
				WetBed.apply(c, 255L << 16, false);
				assertEquals(0, WetBed.cover(c));
				assertEquals((byte) 255, WetBed.growth(c));
			}
		}
	}

	@Test
	void aDryBankHasTheSameBandOnTheTileAndInADirectQuestion() {
		var form = RiverBandTest.table(RiverBandTest.straight(16));
		try (var reader = new FluvialReader(form)) {
			var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016)), 256);
			var cells = new Cell[256];
			Arrays.setAll(cells, i -> new Cell());
			var open = new Tile(8, 13, 0, 0, Size.blocks(0, 0), Size.chunks(0, 0),
				new SimpleResource<>(cells, all -> {}), new SimpleResource<>(new Tile.Chunk[1], all -> {}));
			Cell column = open.lookup(140, 210);
			column.height = 90f / 256;
			overlay.composeWithShores(column, 140, 210, overlay.newScratch());
			var direct = new Cell();
			direct.height = 90f / 256;
			overlay.compose(direct, 140, 210);
			assertEquals(ColumnClass.BAND_FLOODED, ColumnClass.band(direct.fluvialClass));
			try (var packed = PackedTile.of(open)) {
				var chunk = packed.getChunkReader(8, 13);
				assertEquals(direct.fluvialClass, chunk.getCell(140, 210).fluvialClass);
				assertEquals(direct.fluvialClass, chunk.sample(CellSampler.Field.LAND, 140, 210, new Cell()).fluvialClass);
			}
		}
	}

	@Test
	void readersOfThePublishedTileCannotChangeIt() {
		Tile tile = context.cache.provideAtChunk(TileCacheFixtures.CHUNK_X, TileCacheFixtures.CHUNK_Z);
		assertInstanceOf(PackedTile.class, tile);
		int x = tile.getBlockX() + 17, z = tile.getBlockZ() + 40;
		Cell first = tile.lookup(x, z), kept = new Cell();
		kept.copyFrom(first);
		first.reset().height = -7.0F;
		var size = tile.getBlockSize();
		tile.getBacking()[size.indexOf(size.border() + 17, size.border() + 40)].height = -7.0F;
		assertNotSame(first, tile.lookup(x, z));
		assertSameValues(kept, tile.lookup(x, z), "after a reader wrote into its cell");
	}

	/**
	 * Each value of a chunk is the same everywhere, moves a little or can be anything, so that all widths up to 32 bits appear. In every other
	 * chunk both continent edges are equal, as they are away from bays, where a finished tile keeps them once.
	 */
	private static void fill(Tile.Chunk chunk, Random random) throws Exception {
		Cell shared = new Cell();
		randomize(shared, random, 32);
		int[] widths = random.ints(CELL_FIELDS.size(), 0, 4).map(kind -> new int[] { 0, 0, 1 + random.nextInt(24), 32 }[kind]).toArray();
		for (int column = 0; column < 256; column++) {
			Cell cell = chunk.getCell(column & 15, column >> 4);
			cell.copyFrom(shared);
			for (int i = 0; i < widths.length; i++) {
				if (widths[i] != 0) randomize(cell, CELL_FIELDS.get(i), random, widths[i]);
			}
			if ((chunk.getChunkX() & 1) == 0) cell.continentEdge = cell.continentEdgeBeforeBay = random.nextFloat();
		}
	}

	private static void randomize(Cell cell, Random random, int width) throws Exception {
		for (Field field : CELL_FIELDS) randomize(cell, field, random, width);
	}

	/** Changes the low bits of a number, or picks any of the other values, null included. */
	private static void randomize(Cell cell, Field field, Random random, int width) throws Exception {
		int change = random.nextInt() >>> 32 - width;
		Class<?> type = field.getType();
		if (type == float.class) field.setFloat(cell, Float.intBitsToFloat(Float.floatToRawIntBits(field.getFloat(cell)) ^ change));
		else if (type == int.class) field.setInt(cell, field.getInt(cell) ^ change);
		else if (type == byte.class) field.setByte(cell, (byte) change);
		else if (type == short.class) field.setShort(cell, (short) change);
		else if (type == boolean.class) field.setBoolean(cell, random.nextBoolean());
		else if (random.nextInt(4) == 0) field.set(cell, null);
		else if (type == Terrain.class) field.set(cell, TERRAINS[random.nextInt(TERRAINS.length)]);
		else if (type == Biome.class) field.set(cell, biomes[random.nextInt(biomes.length)]);
		else if (type.isEnum()) field.set(cell, type.getEnumConstants()[random.nextInt(type.getEnumConstants().length)]);
		else if (type == RillPlan.Column.class) field.set(cell, new RillPlan.Column(random.nextInt(), random.nextInt(), 60, 61));
		else if (type == BlockFacts.Column.class) field.set(cell, new BlockFacts.Column(random.nextInt(), random.nextInt(), 70, Round6Contracts.NO_Y,
			Round6Contracts.WetKind.DRY, Round6Contracts.Material.TALUS, 2, 1, false, Round6Contracts.NO_KEY, null, List.of(), List.of(), false, true));
		else throw new AssertionError("The cell has a new kind of field, " + field + ": a finished tile has to keep it");
	}
}
