package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants;

/**
 * A finished tile in a few arrays: every value of every cell bit for bit, but no border, which only the filters read. Whoever gets a cell
 * from it gets a new one of his own.
 *
 * <p>Each row of chunks is one array. A value is kept as the distance to the lowest value of its chunk, in as many bits as the largest
 * distance there needs, so a value that a whole chunk shares takes none. The bits of one column lie next to each other.
 */
final class PackedTile extends Tile {
	// The values of a column. Cell fields and values are matched in Packer.take and load, and in sample for the few that a sampler reads.
	private static final int HEIGHT = 0, SEABED_HEIGHT = 1, COASTAL_ISLAND_RELIEF = 2, HEIGHT_EROSION = 3, SEDIMENT = 4, GRADIENT = 5,
		REGION_MOISTURE = 6, REGION_TEMPERATURE = 7, CONTINENT_ID = 8, CONTINENT_EDGE = 9, CONTINENT_EDGE_BEFORE_BAY = 10, CONTINENT_DISTANCE = 11,
		TERRAIN_REGION_ID = 12, TERRAIN_REGION_EDGE = 13, TERRAIN_REGION_CENTER_X = 14, TERRAIN_REGION_CENTER_Z = 15, BIOME_REGION_ID = 16,
		BIOME_REGION_EDGE = 17, MACRO_BIOME_ID = 18, RIVER_MASK = 19, CONTINENT_X = 20, CONTINENT_Z = 21, CONTINENT_CELL_X = 22,
		CONTINENT_CELL_Z = 23, TERRAIN = 24, BIOME = 25, EROSION = 26, WEIRDNESS = 27, TEMPERATURE = 28, MOISTURE = 29, FAKE_WATER_BIOME = 30,
		BEACH_NOISE = 31, FLUVIAL_WATER_LEVEL = 32, FLUVIAL_BANK_BASE_HEIGHT = 33, FLUVIAL_BANK_BASE_GRADIENT = 34, FLUVIAL_FLAGS = 35,
		FLUVIAL_RILL = 36, FLUVIAL_BLOCK = 37, FLUVIAL_LAKE_LAND_BIOME = 38, FLUVIAL_CLASS = 39, VALUES = 40;
	// The parts of FLUVIAL_FLAGS, which also holds the erosion mask.
	private static final int EROSION_MASK = 1, GORGE_WALL = 2, RIVER_CLIMATE = 4, LANDFORM_SHIFT = 3, TERRACE_SHIFT = 11, WETLAND = 1 << 19;
	private static final int SURFACE_SHIFT = 20;
	// The column width uses at most 32 * VALUES bits. The sign bit is free for the chunk's decoration decision.
	private static final long CLASSIFIED = Long.MIN_VALUE;
	// In front of a row there is a long for each chunk with the bit where its columns begin and, in the high half, the bits of one column,
	// and one for each value of the chunk with the lowest value and, in the high half, its first bit in the column and its width.
	private static final int HEAD_BYTES = Long.BYTES * (1 + VALUES), WIDTH_BITS = 6, WIDTH_MASK = (1 << WIDTH_BITS) - 1;
	private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
	private static final VarHandle INTS = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
	private static final int COLUMNS = 16 * 16;
	private static final BiomeType[] BIOMES = BiomeType.values();
	private static final FakeWaterBiomeTarget[] FAKE_WATER_BIOMES = FakeWaterBiomeTarget.values();
	// The biome code includes zero for null. Store growth above it so both cell bytes round-trip in full.
	private static final int GROWTH_SHIFT = Integer.SIZE - Integer.numberOfLeadingZeros(FAKE_WATER_BIOMES.length);
	private static final Object[] NO_FACTS = { null };

	private final int border;
	private final byte[][] rows;
	private final Terrain[] terrains;
	/** The rills, block facts and lake biomes, null first. */
	private final Object[] facts;
	/** The last answer of {@link #getBacking}, for as long as somebody uses it. */
	private volatile WeakReference<Cell[]> backing;

	/** Takes over a tile that is complete: its cells go back to where they came from, and nobody may read it any more. A packed one is returned as it is. */
	static Tile of(Tile finished) {
		if (finished instanceof PackedTile) return finished;
		Tile packed = new PackedTile(finished);
		finished.close();
		return packed;
	}

	private PackedTile(Tile finished) {
		super(finished);
		this.border = this.getBlockSize().border();
		int side = this.getChunksSize().size();
		var packer = new Packer(side);
		this.rows = new byte[side][];
		for (int chunkZ = 0; chunkZ < side; chunkZ++) {
			packer.beginRow();
			for (int chunkX = 0; chunkX < side; chunkX++) {
				for (int column = 0; column < COLUMNS; column++) {
					packer.take(column, finished.cell(this.border + (chunkX << 4) + (column & 15), this.border + (chunkZ << 4) + (column >> 4)));
				}
				packer.putChunk(chunkX);
				// Readers share the handles without a lock, so none is made after the tile is published.
				var chunk = this.getChunkReader(chunkX, chunkZ);
				chunk.copySites(finished.getChunkReader(chunkX, chunkZ));
			}
			this.rows[chunkZ] = packer.endRow();
		}
		this.terrains = packer.terrains.toArray(Terrain[]::new);
		this.facts = packer.facts.size() == 1 ? NO_FACTS : packer.facts.toArray();
	}

	@Override
	boolean classified(int relX, int relZ) {
		return (long) LONGS.get(this.rows[this.own(relZ) >> 4], head(this.own(relX))) < 0;
	}

	@Override
	Cell cell(int relX, int relZ) {
		var cell = new Cell();
		this.load(relX, relZ, cell);
		return cell;
	}

	@Override
	void load(int relX, int relZ, Cell into) {
		int x = this.own(relX), z = this.own(relZ);
		byte[] row = this.rows[z >> 4];
		int head = head(x);
		int column = column(row, head, x, z);
		if (into instanceof Cell.WaterSample && this.loadWater(row, head, column, into)) return;
		into.height = decimal(row, head, column, HEIGHT);
		into.seabedHeight = decimal(row, head, column, SEABED_HEIGHT);
		into.coastalIslandRelief = decimal(row, head, column, COASTAL_ISLAND_RELIEF);
		into.heightErosion = decimal(row, head, column, HEIGHT_EROSION);
		into.sediment = decimal(row, head, column, SEDIMENT);
		into.gradient = decimal(row, head, column, GRADIENT);
		into.regionMoisture = decimal(row, head, column, REGION_MOISTURE);
		into.regionTemperature = decimal(row, head, column, REGION_TEMPERATURE);
		into.continentId = decimal(row, head, column, CONTINENT_ID);
		into.continentEdge = decimal(row, head, column, CONTINENT_EDGE);
		into.continentEdgeBeforeBay = decimal(row, head, column, CONTINENT_EDGE_BEFORE_BAY);
		into.continentDistance = decimal(row, head, column, CONTINENT_DISTANCE);
		into.terrainRegionId = decimal(row, head, column, TERRAIN_REGION_ID);
		into.terrainRegionEdge = decimal(row, head, column, TERRAIN_REGION_EDGE);
		into.terrainRegionCenterX = decimal(row, head, column, TERRAIN_REGION_CENTER_X);
		into.terrainRegionCenterZ = decimal(row, head, column, TERRAIN_REGION_CENTER_Z);
		into.biomeRegionId = decimal(row, head, column, BIOME_REGION_ID);
		into.biomeRegionEdge = decimal(row, head, column, BIOME_REGION_EDGE);
		into.macroBiomeId = decimal(row, head, column, MACRO_BIOME_ID);
		into.riverMask = decimal(row, head, column, RIVER_MASK);
		into.continentX = value(row, head, column, CONTINENT_X);
		into.continentZ = value(row, head, column, CONTINENT_Z);
		into.continentCellX = value(row, head, column, CONTINENT_CELL_X);
		into.continentCellZ = value(row, head, column, CONTINENT_CELL_Z);
		into.terrain = this.terrains[value(row, head, column, TERRAIN)];
		into.biome = named(BIOMES, value(row, head, column, BIOME));
		into.erosion = decimal(row, head, column, EROSION);
		into.weirdness = decimal(row, head, column, WEIRDNESS);
		into.temperature = decimal(row, head, column, TEMPERATURE);
		into.moisture = decimal(row, head, column, MOISTURE);
		int water = value(row, head, column, FAKE_WATER_BIOME);
		into.fakeWaterBiome = named(FAKE_WATER_BIOMES, water & ((1 << GROWTH_SHIFT) - 1));
		into.fluvialGrowth = (byte) (water >>> GROWTH_SHIFT);
		into.beachNoise = decimal(row, head, column, BEACH_NOISE);
		into.fluvialBankBaseHeight = decimal(row, head, column, FLUVIAL_BANK_BASE_HEIGHT);
		into.fluvialBankBaseGradient = decimal(row, head, column, FLUVIAL_BANK_BASE_GRADIENT);
		this.loadFluvial(row, head, column, into);
	}

	private boolean loadWater(byte[] row, int head, int column, Cell into) {
		Terrain terrain = this.terrains[value(row, head, column, TERRAIN)];
		// WorldLookup continues with uncached generation on a null terrain. Leave it the full cell in that case.
		if (terrain == null) return false;
		into.terrain = terrain;
		into.height = decimal(row, head, column, HEIGHT);
		this.loadFluvial(row, head, column, into);
		return true;
	}

	private void loadFluvial(byte[] row, int head, int column, Cell into) {
		into.fluvialWaterLevel = decimal(row, head, column, FLUVIAL_WATER_LEVEL);
		int flags = value(row, head, column, FLUVIAL_FLAGS);
		into.erosionMask = (flags & EROSION_MASK) != 0;
		into.fluvialGorgeWall = (flags & GORGE_WALL) != 0;
		into.fluvialRiverClimate = (flags & RIVER_CLIMATE) != 0;
		into.fluvialWetland = (flags & WETLAND) != 0;
		into.fluvialFlags = (byte) (flags >>> SURFACE_SHIFT);
		into.fluvialLandform = (byte) (flags >> LANDFORM_SHIFT);
		into.fluvialTerraceLevel = (byte) (flags >> TERRACE_SHIFT);
		into.fluvialRill = (RillPlan.Column) this.facts[value(row, head, column, FLUVIAL_RILL)];
		into.fluvialBlock = (BlockFacts.Column) this.facts[value(row, head, column, FLUVIAL_BLOCK)];
		into.fluvialLakeLandBiome = (Biome) this.facts[value(row, head, column, FLUVIAL_LAKE_LAND_BIOME)];
		int section = value(row, head, column, FLUVIAL_CLASS);
		into.fluvialClass = (short) section;
		into.fluvialReach = (short) (section >>> 16);
	}

	@Override
	Cell sample(CellSampler.Field field, int relX, int relZ, Cell scratch) {
		int x = this.own(relX), z = this.own(relZ);
		byte[] row = this.rows[z >> 4];
		int head = head(x);
		int column = column(row, head, x, z);
		switch (field) {
			case HEIGHT -> scratch.height = decimal(row, head, column, HEIGHT);
			case BIOME_REGION -> scratch.biomeRegionId = decimal(row, head, column, BIOME_REGION_ID);
			case GRADIENT -> scratch.gradient = decimal(row, head, column, GRADIENT);
			case HEIGHT_EROSION -> scratch.heightErosion = decimal(row, head, column, HEIGHT_EROSION);
			case SEDIMENT -> scratch.sediment = decimal(row, head, column, SEDIMENT);
			case TEMPERATURE -> {
				scratch.terrain = this.terrains[value(row, head, column, TERRAIN)];
				scratch.temperature = decimal(row, head, column, TEMPERATURE);
			}
			case MOISTURE -> {
				scratch.terrain = this.terrains[value(row, head, column, TERRAIN)];
				scratch.moisture = decimal(row, head, column, MOISTURE);
			}
			case TERRITORY -> scratch.macroBiomeId = decimal(row, head, column, MACRO_BIOME_ID);
			case LAND -> {
				scratch.fluvialClass = (short) value(row, head, column, FLUVIAL_CLASS);
				scratch.height = decimal(row, head, column, HEIGHT);
				scratch.fluvialWaterLevel = decimal(row, head, column, FLUVIAL_WATER_LEVEL);
			}
			case FORMATION -> {
				scratch.terrain = this.terrains[value(row, head, column, TERRAIN)];
				scratch.terrainRegionId = decimal(row, head, column, TERRAIN_REGION_ID);
				scratch.terrainRegionCenterX = decimal(row, head, column, TERRAIN_REGION_CENTER_X);
				scratch.terrainRegionCenterZ = decimal(row, head, column, TERRAIN_REGION_CENTER_Z);
				int flags = value(row, head, column, FLUVIAL_FLAGS);
				scratch.fluvialWetland = (flags & WETLAND) != 0;
				scratch.fluvialLandform = (byte) (flags >> LANDFORM_SHIFT);
				if (scratch.terrain instanceof ConeTerrain) scratch.temperature = decimal(row, head, column, TEMPERATURE);
			}
			case WARMTH -> scratch.regionTemperature = decimal(row, head, column, REGION_TEMPERATURE);
			// These three work out the fake water biome from height and terrain first.
			case EROSION -> {
				scratch.height = decimal(row, head, column, HEIGHT);
				scratch.terrain = this.terrains[value(row, head, column, TERRAIN)];
				scratch.erosion = decimal(row, head, column, EROSION);
			}
			case WEIRDNESS -> {
				scratch.height = decimal(row, head, column, HEIGHT);
				scratch.terrain = this.terrains[value(row, head, column, TERRAIN)];
				scratch.weirdness = decimal(row, head, column, WEIRDNESS);
			}
			case CONTINENT -> {
				scratch.fluvialLandform = (byte) (value(row, head, column, FLUVIAL_FLAGS) >> LANDFORM_SHIFT);
				scratch.height = decimal(row, head, column, HEIGHT);
				scratch.terrain = this.terrains[value(row, head, column, TERRAIN)];
				scratch.continentEdge = decimal(row, head, column, CONTINENT_EDGE);
				scratch.beachNoise = decimal(row, head, column, BEACH_NOISE);
			}
			default -> this.load(relX, relZ, scratch);
		}
		return scratch;
	}

	@Override
	float height(int relX, int relZ) {
		return this.decimal(relX, relZ, HEIGHT);
	}

	@Override
	float biomeRegionEdge(int relX, int relZ) {
		return this.decimal(relX, relZ, BIOME_REGION_EDGE);
	}

	@Override
	public Cell getCellRaw(int x, int z) {
		int index = this.getBlockSize().indexOf(x, z);
		return index < 0 || index >= this.getBlockSize().arraySize() ? Cell.empty() : this.cell(x, z);
	}

	/**
	 * New cells in the order of an open tile. The border is not kept and holds one default cell. Writing into them does not change the tile.
	 * This makes thousands of objects: only for callers that need the array.
	 */
	@Override
	public Cell[] getBacking() {
		var last = this.backing;
		Cell[] cells = last != null ? last.get() : null;
		if (cells != null) return cells;
		var size = this.getBlockSize();
		cells = new Cell[size.arraySize()];
		Arrays.fill(cells, new Cell());
		for (int z = size.lowerBorder(); z < size.upperBorder(); z++) {
			for (int x = size.lowerBorder(); x < size.upperBorder(); x++) {
				cells[size.indexOf(x, z)] = this.cell(x, z);
			}
		}
		this.backing = new WeakReference<>(cells);
		return cells;
	}

	/** Nothing to take. */
	@Override
	public void open() {
	}

	/** Nothing to give back: readers may hold a finished tile for as long as they like. */
	@Override
	public void close() {
	}

	/** From the padded position to the one in the tile itself. */
	private int own(int rel) {
		int own = rel - this.border;
		if (own < 0 || own >= this.rows.length << 4) throw new IndexOutOfBoundsException("A finished tile does not keep its border: " + rel);
		return own;
	}

	private float decimal(int relX, int relZ, int value) {
		int x = this.own(relX), z = this.own(relZ);
		byte[] row = this.rows[z >> 4];
		int head = head(x);
		return decimal(row, head, column(row, head, x, z), value);
	}

	private static int head(int x) {
		return (x >> 4) * HEAD_BYTES;
	}

	/** The first bit of a column. */
	private static int column(byte[] row, int head, int x, int z) {
		long columns = (long) LONGS.get(row, head);
		return (int) columns + ((z & 15) << 4 | x & 15) * (int) ((columns & ~CLASSIFIED) >>> 32);
	}

	private static int value(byte[] row, int head, int column, int value) {
		long lowest = (long) LONGS.get(row, head + Long.BYTES * (1 + value));
		int place = (int) (lowest >>> 32);
		int bit = column + (place >>> WIDTH_BITS);
		long bits = (long) LONGS.get(row, bit >>> 3);
		return (int) lowest + (int) (bits >>> (bit & 7) & (1L << (place & WIDTH_MASK)) - 1L);
	}

	private static float decimal(byte[] row, int head, int column, int value) {
		return Float.intBitsToFloat(value(row, head, column, value));
	}

	private static <E> E named(E[] all, int code) {
		return code == 0 ? null : all[code - 1];
	}

	private static int code(Enum<?> name) {
		return name == null ? 0 : name.ordinal() + 1;
	}

	static int rowScratchBytes(int chunks) {
		// Both dictionaries span the whole tile. Terrain starts at zero, facts reserve zero for null.
		long columns = (long) chunks * chunks * COLUMNS;
		int terrain = Long.SIZE - Long.numberOfLeadingZeros(columns - 1);
		int fact = Long.SIZE - Long.numberOfLeadingZeros(3 * columns);
		int biome = Integer.SIZE - Integer.numberOfLeadingZeros(BIOMES.length);
		int fakeWater = GROWTH_SHIFT + Byte.SIZE;
		int flags = SURFACE_SHIFT + Byte.SIZE;
		int columnBits = (VALUES - 7) * Integer.SIZE + terrain + 3 * fact + biome + fakeWater + flags;
		// Each 256-column chunk ends on a word boundary. Keep both trailing words written by endRow.
		return chunks * (HEAD_BYTES + columnBits * (COLUMNS / Byte.SIZE)) + 2 * Long.BYTES;
	}

	/** Builds one row of chunks after the other. */
	private static final class Packer {
		final List<Terrain> terrains = new ArrayList<>();
		final List<Object> facts = new ArrayList<>(Arrays.asList(NO_FACTS));
		/** The chunk at hand, the columns of one value together. */
		private final int[] values = new int[VALUES * COLUMNS];
		private boolean classified;
		/** The values that need bits: where they begin in {@link #values}, the lowest one and the width. */
		private final int[] stored = new int[VALUES], lowest = new int[VALUES], width = new int[VALUES];
		private final byte[] row;
		private final int chunks;
		private int at;
		private long bits;
		private int bitCount;
		private int terrain = -1;
		private int lakeLandBiome;

		Packer(int chunks) {
			this.chunks = chunks;
			this.row = new byte[rowScratchBytes(chunks)];
		}

		void take(int column, Cell cell) {
			int[] to = this.values;
			to[HEIGHT * COLUMNS + column] = Float.floatToRawIntBits(cell.height);
			to[SEABED_HEIGHT * COLUMNS + column] = Float.floatToRawIntBits(cell.seabedHeight);
			to[COASTAL_ISLAND_RELIEF * COLUMNS + column] = Float.floatToRawIntBits(cell.coastalIslandRelief);
			to[HEIGHT_EROSION * COLUMNS + column] = Float.floatToRawIntBits(cell.heightErosion);
			to[SEDIMENT * COLUMNS + column] = Float.floatToRawIntBits(cell.sediment);
			to[GRADIENT * COLUMNS + column] = Float.floatToRawIntBits(cell.gradient);
			to[REGION_MOISTURE * COLUMNS + column] = Float.floatToRawIntBits(cell.regionMoisture);
			to[REGION_TEMPERATURE * COLUMNS + column] = Float.floatToRawIntBits(cell.regionTemperature);
			to[CONTINENT_ID * COLUMNS + column] = Float.floatToRawIntBits(cell.continentId);
			to[CONTINENT_EDGE * COLUMNS + column] = Float.floatToRawIntBits(cell.continentEdge);
			to[CONTINENT_EDGE_BEFORE_BAY * COLUMNS + column] = Float.floatToRawIntBits(cell.continentEdgeBeforeBay);
			to[CONTINENT_DISTANCE * COLUMNS + column] = Float.floatToRawIntBits(cell.continentDistance);
			to[TERRAIN_REGION_ID * COLUMNS + column] = Float.floatToRawIntBits(cell.terrainRegionId);
			to[TERRAIN_REGION_EDGE * COLUMNS + column] = Float.floatToRawIntBits(cell.terrainRegionEdge);
			to[TERRAIN_REGION_CENTER_X * COLUMNS + column] = Float.floatToRawIntBits(cell.terrainRegionCenterX);
			to[TERRAIN_REGION_CENTER_Z * COLUMNS + column] = Float.floatToRawIntBits(cell.terrainRegionCenterZ);
			to[BIOME_REGION_ID * COLUMNS + column] = Float.floatToRawIntBits(cell.biomeRegionId);
			to[BIOME_REGION_EDGE * COLUMNS + column] = Float.floatToRawIntBits(cell.biomeRegionEdge);
			to[MACRO_BIOME_ID * COLUMNS + column] = Float.floatToRawIntBits(cell.macroBiomeId);
			to[RIVER_MASK * COLUMNS + column] = Float.floatToRawIntBits(cell.riverMask);
			to[CONTINENT_X * COLUMNS + column] = cell.continentX;
			to[CONTINENT_Z * COLUMNS + column] = cell.continentZ;
			to[CONTINENT_CELL_X * COLUMNS + column] = cell.continentCellX;
			to[CONTINENT_CELL_Z * COLUMNS + column] = cell.continentCellZ;
			to[TERRAIN * COLUMNS + column] = this.terrain(cell.terrain);
			to[BIOME * COLUMNS + column] = code(cell.biome);
			to[EROSION * COLUMNS + column] = Float.floatToRawIntBits(cell.erosion);
			to[WEIRDNESS * COLUMNS + column] = Float.floatToRawIntBits(cell.weirdness);
			to[TEMPERATURE * COLUMNS + column] = Float.floatToRawIntBits(cell.temperature);
			to[MOISTURE * COLUMNS + column] = Float.floatToRawIntBits(cell.moisture);
			to[FAKE_WATER_BIOME * COLUMNS + column] = code(cell.fakeWaterBiome) | (cell.fluvialGrowth & 255) << GROWTH_SHIFT;
			to[BEACH_NOISE * COLUMNS + column] = Float.floatToRawIntBits(cell.beachNoise);
			to[FLUVIAL_WATER_LEVEL * COLUMNS + column] = Float.floatToRawIntBits(cell.fluvialWaterLevel);
			to[FLUVIAL_BANK_BASE_HEIGHT * COLUMNS + column] = Float.floatToRawIntBits(cell.fluvialBankBaseHeight);
			to[FLUVIAL_BANK_BASE_GRADIENT * COLUMNS + column] = Float.floatToRawIntBits(cell.fluvialBankBaseGradient);
			to[FLUVIAL_FLAGS * COLUMNS + column] = (cell.erosionMask ? EROSION_MASK : 0) | (cell.fluvialGorgeWall ? GORGE_WALL : 0)
				| (cell.fluvialRiverClimate ? RIVER_CLIMATE : 0) | (cell.fluvialLandform & 0xFF) << LANDFORM_SHIFT
				| (cell.fluvialTerraceLevel & 0xFF) << TERRACE_SHIFT | (cell.fluvialWetland ? WETLAND : 0)
				| (cell.fluvialFlags & 255) << SURFACE_SHIFT;
			this.classified |= cell.fluvialPlants() && RiverPlants.classified(cell);
			to[FLUVIAL_RILL * COLUMNS + column] = cell.fluvialRill == null ? 0 : this.fact(cell.fluvialRill);
			to[FLUVIAL_BLOCK * COLUMNS + column] = cell.fluvialBlock == null ? 0 : this.fact(cell.fluvialBlock);
			to[FLUVIAL_LAKE_LAND_BIOME * COLUMNS + column] = cell.fluvialLakeLandBiome == null ? 0 : this.lakeLandBiome(cell.fluvialLakeLandBiome);
			to[FLUVIAL_CLASS * COLUMNS + column] = (cell.fluvialClass & 0xFFFF) | cell.fluvialReach << 16;
		}

		/** Null is a terrain like any other. */
		private int terrain(Terrain terrain) {
			if (this.terrain >= 0 && Objects.equals(this.terrains.get(this.terrain), terrain)) return this.terrain;
			for (int i = 0; i < this.terrains.size(); i++) {
				if (Objects.equals(this.terrains.get(i), terrain)) return this.terrain = i;
			}
			this.terrains.add(terrain);
			return this.terrain = this.terrains.size() - 1;
		}

		private int fact(Object fact) {
			this.facts.add(fact);
			return this.facts.size() - 1;
		}

		private int lakeLandBiome(Biome biome) {
			if (this.facts.get(this.lakeLandBiome) != biome) this.lakeLandBiome = this.fact(biome);
			return this.lakeLandBiome;
		}

		void beginRow() {
			this.at = this.chunks * HEAD_BYTES;
		}

		void putChunk(int chunkX) {
			int head = chunkX * HEAD_BYTES;
			int columnBits = 0, count = 0, edgePlace = 0;
			for (int value = 0; value < VALUES; value++) {
				int from = value * COLUMNS;
				int low = this.values[from], high = low;
				for (int i = from + 1; i < from + COLUMNS; i++) {
					low = Math.min(low, this.values[i]);
					high = Math.max(high, this.values[i]);
				}
				int width = Integer.SIZE - Integer.numberOfLeadingZeros(high - low);
				int place = columnBits << WIDTH_BITS | width;
				if (value == CONTINENT_EDGE) edgePlace = place;
				if (value == CONTINENT_EDGE_BEFORE_BAY && Arrays.equals(this.values, from, from + COLUMNS,
						this.values, CONTINENT_EDGE * COLUMNS, (CONTINENT_EDGE + 1) * COLUMNS)) {
					// Away from bays both are the same: read the bits of the other one.
					place = edgePlace;
				} else if (width != 0) {
					columnBits += width;
					this.lowest[count] = low;
					this.width[count] = width;
					this.stored[count++] = from;
				}
				LONGS.set(this.row, head + Long.BYTES * (1 + value), low & 0xFFFFFFFFL | (long) place << 32);
			}
			LONGS.set(this.row, head, (this.at * (long) Byte.SIZE + this.bitCount) | (long) columnBits << 32
				| (this.classified ? CLASSIFIED : 0));
			this.classified = false;
			this.putColumns(count);
		}

		private void putColumns(int count) {
			int[] values = this.values, stored = this.stored, lowest = this.lowest, widths = this.width;
			byte[] row = this.row;
			long bits = this.bits;
			int bitCount = this.bitCount, at = this.at;
			for (int column = 0; column < COLUMNS; column++) {
				for (int i = 0; i < count; i++) {
					bits |= (values[stored[i] + column] - lowest[i] & 0xFFFFFFFFL) << bitCount;
					bitCount += widths[i];
					if (bitCount >= Integer.SIZE) {
						INTS.set(row, at, (int) bits);
						at += Integer.BYTES;
						bits >>>= Integer.SIZE;
						bitCount -= Integer.SIZE;
					}
				}
			}
			this.bits = bits;
			this.bitCount = bitCount;
			this.at = at;
		}

		byte[] endRow() {
			LONGS.set(this.row, this.at, this.bits);
			LONGS.set(this.row, this.at + Long.BYTES, 0L);
			int end = this.at + 2 * Long.BYTES;
			this.bits = 0L;
			this.bitCount = 0;
			return Arrays.copyOf(this.row, end);
		}
	}
}
