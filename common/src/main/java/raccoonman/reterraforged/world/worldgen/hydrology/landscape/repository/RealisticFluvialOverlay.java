package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/**
 * The REALISTIC overlay over v2's read layer: one or several islands, each a {@link FluvialReader} with the box of blocks it may
 * own. The first island in order that owns a block decides it.
 * <p>
 * Coordinates: a fractional point (x, z) is block (floor(x), floor(z)) (SPEC-V2 section 14). A block is owned when the lattice node
 * nearest to it is OWNED (SPEC-V2 section 6). Heights: the read layer works in blocks, cells in normalised units; one normalised
 * unit is {@code unitsPerNormalized} blocks, the context's {@code Levels.worldHeight} (never the preset's world height).
 * <p>
 * {@link #mark} samples the read layer with the cell's height before climate and filters: it sets the landform, the river or lake
 * terrain (through {@link FluvialMarks}, with the real channel width) and protects every cell the sample sets absolutely.
 * Certified shores are applied later: {@link #compose} uses their stored base on both paths and the caller's terrain
 * elsewhere, then writes height, landform and water level. A rill's exact bed and
	 * water are separate from the interpolated terrain height so the groove stays within its prepared block columns.
 */
public final class RealisticFluvialOverlay implements FluvialOverlay {
	/**
	 * The read layer of one island, the inclusive box of blocks outside which it owns nothing, and the RTF continents
	 * ({@link #continentKey} of Cell.continentX/Z, the river map keys) of its land nodes: their legacy rivers stay off in the sea of
	 * the island's lattice beyond the owned ring. An island read from files also has the tile cache its reader reads through
	 * ({@link #release} empties it, ownership asks its index first); an island in memory has none. The optional rills add wetted
	 * columns on dry land owned by this island.
	 */
	public record Island(FluvialReader reader, int minX, int minZ, int maxX, int maxZ, long[] riverContinents,
			@Nullable RasterTileCache tiles, RillPlan rills) {
		public Island(FluvialReader reader, int minX, int minZ, int maxX, int maxZ) {
			this(reader, minX, minZ, maxX, maxZ, new long[0]);
		}

		public Island(FluvialReader reader, int minX, int minZ, int maxX, int maxZ, long[] riverContinents) {
			this(reader, minX, minZ, maxX, maxZ, riverContinents, null);
		}

		public Island(FluvialReader reader, int minX, int minZ, int maxX, int maxZ, long[] riverContinents, @Nullable RasterTileCache tiles) {
			this(reader, minX, minZ, maxX, maxZ, riverContinents, tiles, RillPlan.EMPTY);
		}

		public Island withRills(RillPlan plan) {
			return plan.isEmpty() ? this : new Island(this.reader, this.minX, this.minZ, this.maxX, this.maxZ,
				this.riverContinents, this.tiles, plan);
		}

		boolean contains(int x, int z) {
			return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
		}
	}

	// Indexed by BlockSample landform. WETLAND uses its dry mark here.
	private static final byte[] LANDFORMS = {
		FluvialLandform.NONE, FluvialLandform.WALL, FluvialLandform.FLOODPLAIN, FluvialLandform.FILLED_BASIN,
		FluvialLandform.BANK, FluvialLandform.CHANNEL, FluvialLandform.LAKE, FluvialLandform.SEA,
		FluvialLandform.FLOODPLAIN, // DEPOSIT
		FluvialLandform.CHANNEL, FluvialLandform.LAKE, FluvialLandform.FLOODPLAIN, // OPEN_BRANCH, OXBOW, WETLAND
		FluvialLandform.FLOODPLAIN, FluvialLandform.FLOODPLAIN, // PALEOCHANNEL, TERRACE
		FluvialLandform.DELTA, FluvialLandform.CHANNEL // DELTA, DELTA_ARM
	};

	private final List<Island> islands;
	private final IslandOwners owners;
	private final double unitsPerNormalized;
	// Set by the world's random state before any cell is generated (FluvialOverlay.bindLandTemperature).
	private volatile LandTemperature landTemperature;

	public RealisticFluvialOverlay(List<Island> islands, int unitsPerNormalized) {
		this.islands = List.copyOf(islands);
		this.owners = new IslandOwners(this.islands);
		this.unitsPerNormalized = unitsPerNormalized;
	}

	/** The islands in the order they decide ownership. */
	public List<Island> islands() {
		return this.islands;
	}

	/** The cell mark for a read-layer landform, assuming dry ground for a wetland. */
	public static byte landform(byte sampled) {
		return LANDFORMS[sampled];
	}

	/** The cell mark of a sampled column, including whether a wetland holds water. */
	public static byte landform(BlockSample sample) {
		return sample.landform == BlockSample.WETLAND && Double.isFinite(sample.water) ? FluvialLandform.LAKE : landform(sample.landform);
	}

	/** Inclusive bounds of the owned raster nodes and the exact unattached hillslope spans. */
	public static int[] ownedBox(StoredForm stored) {
		StoredForm.Header h = stored.header;
		int minI = Integer.MAX_VALUE, minJ = Integer.MAX_VALUE, maxI = -1, maxJ = -1;
		for (StoredForm.Tile tile : stored.tiles) {
			if (tile == null) {
				continue;
			}
			for (int b = StoredForm.APRON_LO; b < StoredForm.APRON_LO + StoredForm.TILE; b++) {
				for (int a = StoredForm.APRON_LO; a < StoredForm.APRON_LO + StoredForm.TILE; a++) {
					if ((tile.flags[b * StoredForm.EDGE + a] & StoredForm.OWNED) != 0) {
						int i = tile.tx * StoredForm.TILE + a - StoredForm.APRON_LO;
						int j = tile.tz * StoredForm.TILE + b - StoredForm.APRON_LO;
						minI = Math.min(minI, i);
						maxI = Math.max(maxI, i);
						minJ = Math.min(minJ, j);
						maxJ = Math.max(maxJ, j);
					}
				}
			}
		}
		var fringe = stored.adaptiveFacts().blockFacts().unattachedBounds();
		if (maxI < 0) return fringe == null ? null : new int[] {fringe.x0(), fringe.z0(), fringe.x1() - 1, fringe.z1() - 1};
		// Node i owns the blocks within half a spacing of it; one block more on each side covers the rounding.
		int[] box = { (int) Math.floor(h.originX + (minI - 0.5) * h.spacing) - 1, (int) Math.floor(h.originZ + (minJ - 0.5) * h.spacing) - 1,
			(int) Math.ceil(h.originX + (maxI + 0.5) * h.spacing) + 1, (int) Math.ceil(h.originZ + (maxJ + 0.5) * h.spacing) + 1 };
		if (fringe != null) {
			box[0] = Math.min(box[0], fringe.x0());
			box[1] = Math.min(box[1], fringe.z0());
			box[2] = Math.max(box[2], fringe.x1() - 1);
			box[3] = Math.max(box[3], fringe.z1() - 1);
		}
		return box;
	}

	/** The key of an RTF continent: its river map's centre (Cell.continentX, Cell.continentZ). */
	public static long continentKey(int continentX, int continentZ) {
		return ((long) continentX << 32) | (continentZ & 0xFFFFFFFFL);
	}

	static int block(float coordinate) {
		return (int) Math.floor(coordinate);
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		int x0 = block(minX), z0 = block(minZ), x1 = block(maxX), z1 = block(maxZ);
		for (Island island : this.islands) {
			int ax = Math.max(x0, island.minX), az = Math.max(z0, island.minZ);
			int bx = Math.min(x1, island.maxX), bz = Math.min(z1, island.maxZ);
			if (ax <= bx && az <= bz && island.reader.touches(ax, az, bx, bz)) {
				return true;
			}
			if (island.riverContinents.length > 0) {
				StoredForm.Header h = island.reader.header();
				// The lattice's blocks: floor(u) >= 0 and the nearest node inside, see inLattice.
				double lowX = h.originX, lowZ = h.originZ;
				double highX = h.originX + (h.width - 0.5) * h.spacing, highZ = h.originZ + (h.height - 0.5) * h.spacing;
				if (x1 >= lowX && x0 < highX && z1 >= lowZ && z0 < highZ) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	public boolean suppressesLegacyRivers(Cell cell, float x, float z) {
		int bx = block(x), bz = block(z);
		for (Island island : this.islands) {
			if (island.riverContinents.length == 0) {
				continue;
			}
			StoredForm.Header h = island.reader.header();
			if (!inLattice(h, bx, bz) || cell.height * this.unitsPerNormalized >= h.seaLevel) {
				continue;
			}
			long key = continentKey(cell.continentX, cell.continentZ);
			for (long continent : island.riverContinents) {
				if (continent == key) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	public boolean owns(float x, float z) {
		return this.islandAt(block(x), block(z)) != null;
	}

	/** An exact hillslope decides before overlapping raster approximations. */
	Island islandAt(int x, int z) {
		int index = this.owners.indexAt(x, z);
		return index < 0 ? null : this.islands.get(index);
	}

	/** The same point selection for composed terrain and previews, retaining the published order for raster ownership. */
	public static final class IslandOwners {
		private final List<Island> islands;
		private final int[] withUnattached;

		public IslandOwners(List<Island> islands) {
			this.islands = List.copyOf(islands);
			this.withUnattached = java.util.stream.IntStream.range(0, this.islands.size())
				.filter(i -> this.islands.get(i).reader().adaptiveFacts().blockFacts().unattachedBounds() != null).toArray();
		}

		public int unattachedIndexAt(int x, int z) {
			for (int i : this.withUnattached) {
				if (this.islands.get(i).reader().unattachedAt(x, z)) return i;
			}
			return -1;
		}

		public int indexAt(int x, int z) {
			int exact = this.unattachedIndexAt(x, z);
			if (exact >= 0) return exact;
			for (int i = 0; i < this.islands.size(); i++) {
				var island = this.islands.get(i);
				if (island.contains(x, z) && owned(island, x, z)) return i;
			}
			return -1;
		}
	}

	// FluvialReader.owned, answered from a file-backed island's tile index where it can be: the block's tile absent, or the node
	// nearest to the block inside an absent or ALL_OWNED tile. Only blocks whose nearest node lies in a coastal tile decode one.
	// The arithmetic is the reader's own, so both give the same node.
	static boolean owned(Island island, int x, int z) {
		RasterTileCache tiles = island.tiles;
		if (tiles != null) {
			StoredForm.Header h = island.reader.header();
			double inverse = 1.0 / h.spacing;
			double u = (x - h.originX) * inverse;
			double v = (z - h.originZ) * inverse;
			int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
			if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height || !tiles.present(iu / StoredForm.TILE, iv / StoredForm.TILE)) {
				return false;
			}
			int ni = (int) Math.floor(u + 0.5), nj = (int) Math.floor(v + 0.5);
			if (ni < h.width && nj < h.height) {
				int ntx = ni / StoredForm.TILE, ntz = nj / StoredForm.TILE;
				if (!tiles.present(ntx, ntz)) {
					return false;
				}
				if (tiles.allOwned(ntx, ntz)) {
					return true;
				}
			}
		}
		return island.reader.owned(x, z);
	}

	// Block (x, z) lies in the lattice as the read layer samples it: its lattice cell starts inside and its nearest node exists.
	static boolean inLattice(StoredForm.Header h, int x, int z) {
		double inverse = 1.0 / h.spacing;
		double u = (x - h.originX) * inverse;
		double v = (z - h.originZ) * inverse;
		if (Math.floor(u) < 0.0 || Math.floor(v) < 0.0) {
			return false;
		}
		return Math.floor(u + 0.5) < h.width && Math.floor(v + 0.5) < h.height;
	}

	@Override
	public Object newScratch() {
		return new BlockSample();
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		this.mark(cell, x, z, this.newScratch());
	}

	@Override
	public void mark(Cell cell, float x, float z, Object scratch) {
		int bx = block(x), bz = block(z);
		cell.fluvialRill = null;
		cell.fluvialBlock = null;
		Island island = this.islandAt(bx, bz);
		if (island == null) {
			return;
		}
		BlockSample sample = (BlockSample) scratch;
		double base = cell.height * this.unitsPerNormalized;
		island.reader.sampleBeforeShore(bx, bz, base, sample);
		byte mark = landform(sample);
		RillPlan.Column rill = rillAt(island, bx, bz, sample, mark);
		boolean absolute = sample.absolute;
		switch (mark) {
			case FluvialLandform.CHANNEL -> {
				if (sample.landform == BlockSample.DELTA_ARM) FluvialMarks.deltaArm(cell, (float) sample.channelWidth);
				else FluvialMarks.channel(cell, (float) sample.channelWidth);
			}
			case FluvialLandform.DELTA -> FluvialMarks.delta(cell);
			case FluvialLandform.LAKE -> {
				float level = this.waterLevel(sample);
				byte kind = sample.landform;
				int lake = lakeIndex(sample, kind);
				// Shallow wetlands take the land climate. Lakes and oxbows use matching water-body identities.
				boolean interior = lake != NO_LAKE && lakeInterior((px, pz) -> {
					island.reader.sampleBeforeShore(px, pz, base, sample);
					return lakeIndex(sample, kind);
				}, bx, bz, lake);
				FluvialMarks.lake(cell, interior, level);
			}
			default -> FluvialMarks.dry(cell, mark);
		}
		if (absolute) {
			cell.erosionMask = true;
		}
		if (rill != null) {
			this.markRill(cell, rill);
		}
	}

	@Override
	public void lock(Cell cell, float x, float z, Object scratch) {
		int bx = block(x), bz = block(z);
		Island island = this.islandAt(bx, bz);
		if (island == null) return;
		BlockSample sample = (BlockSample) scratch;
		island.reader.sampleBeforeShore(bx, bz, cell.height * this.unitsPerNormalized, sample);
		byte mark = landform(sample);
		// Marks change the terrain of channels, lakes and deltas only, and those are locked: a delta's columns are absolute.
		if (sample.absolute || mark == FluvialLandform.CHANNEL || mark == FluvialLandform.LAKE) cell.erosionMask = true;
	}

	// One conversion for mark (the lake climate rule reads it) and compose (the surface stage reads it), so the two agree.
	private float waterLevel(BlockSample sample) {
		return (float) (sample.water / this.unitsPerNormalized);
	}

	private static @Nullable RillPlan.Column rillAt(Island island, int x, int z, BlockSample sample, byte landform) {
		// Footprint queries use a heightless cell. The reader can mark its sample as SEA, so use the dry-land certification
		// of the prepared plan here. A core channel or lake has priority regardless of the supplied height.
		return island.rills.isRiverColumnPlan() && sample.owned && !FluvialLandform.holdsWater(landform)
			? island.rills.at(x, z) : null;
	}

	private void markRill(Cell cell, RillPlan.Column rill) {
		FluvialMarks.rill(cell, rill, (float) (rill.waterY() / this.unitsPerNormalized));
	}

	static final int NO_LAKE = Integer.MIN_VALUE;
	/** A base far above any sea level, water level and floor (keepsSurface). */
	static final double ABOVE_EVERYTHING = 1.0e6;
	/**
	 * Distance to water within which keepsSurface keeps any column: the widest bank floor the read layer raises outside a channel's
	 * own bank zone, a lake's shore (lakeShoreReach), which also covers the ring floors beside other streams.
	 */
	static final double KEEP_DISTANCE = new ReadParameters().lakeShoreReach;
	private static final double SHORE_RELIEF_BAND = 2.0;
	private static final double MAX_SHORE_RELIEF = 0.95;

	// Ordinary lakes and oxbow streams have separate index spaces.
	private static int lakeIndex(BlockSample sample, byte kind) {
		if (sample.landform != kind) {
			return NO_LAKE;
		}
		return switch (kind) {
			case BlockSample.LAKE -> sample.lake;
			case BlockSample.OXBOW -> sample.relict;
			default -> NO_LAKE;
		};
	}

	/** The lake at a block, or {@link #NO_LAKE}. */
	@FunctionalInterface
	interface LakeAt {
		int lake(int x, int z);
	}

	// Whether the same lake reaches FluvialMarks.LAKE_RIVER_CLIMATE_MARGIN blocks from (bx, bz) in each of the four directions. The
	// overlay reads the neighbours at the cell's own base height, which both cell paths give mark alike.
	static boolean lakeInterior(LakeAt lakes, int bx, int bz, int lake) {
		int margin = FluvialMarks.LAKE_RIVER_CLIMATE_MARGIN;
		return lakes.lake(bx + margin, bz) == lake && lakes.lake(bx - margin, bz) == lake && lakes.lake(bx, bz + margin) == lake
			&& lakes.lake(bx, bz - margin) == lake;
	}

	@Override
	public LandTemperature landTemperature() {
		return this.landTemperature;
	}

	@Override
	public void bindLandTemperature(LandTemperature land) {
		this.landTemperature = land;
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		return this.compose(cell, x, z, this.newScratch());
	}

	@Override
	public boolean compose(Cell cell, float x, float z, Object scratch) {
		return this.compose(cell, x, z, scratch, false);
	}

	@Override
	public boolean composeWithShores(Cell cell, float x, float z, Object scratch) {
		return this.compose(cell, x, z, scratch, true);
	}

	private boolean compose(Cell cell, float x, float z, Object scratch, boolean shores) {
		cell.fluvialBankBaseHeight = Float.NaN;
		int bx = block(x), bz = block(z);
		cell.fluvialBlock = null;
		Island island = this.islandAt(bx, bz);
		if (island == null) {
			cell.fluvialRill = null;
			return false;
		}
		BlockSample sample = (BlockSample) scratch;
		double base = island.reader.sampleForPlacement(bx, bz, cell.height * this.unitsPerNormalized, sample);
		float height = (float) (sample.height / this.unitsPerNormalized);
		var exact = sample.exactColumn;
		boolean override = exact != null && exact.overridesPlacement();
		if (override) {
			height = WaterSurfaceResolver.encodedFloor(height, exact.solidTopY(), (int) this.unitsPerNormalized);
			if (!Float.isFinite(height)) {
				island.reader.sampleWithoutBlockOverrides(bx, bz, base, sample);
				height = (float) (sample.height / this.unitsPerNormalized);
				exact = null;
				override = false;
			}
		}
		double seaLevel = island.reader.header().seaLevel;
		double sampledHeight = sample.height;
		byte landform = landform(sample);
		cell.fluvialWaterLevel = FluvialLandform.holdsWater(landform) ? this.waterLevel(sample) : 0.0F;
		RillPlan.Column rill = rillAt(island, bx, bz, sample, landform);
		cell.fluvialRill = null;
		boolean dry = sample.owned && Double.isNaN(sample.water);
		cell.fluvialTerraceLevel = dry ? sample.terraceLevel : 0;
		cell.fluvialGorgeWall = dry && sample.entrenched >= 0 && sample.sideCut > 0.0;
		boolean streamBank = landform == FluvialLandform.BANK && sample.stream >= 0;
		// Beyond the bank zone a valley cut has no stream index. Keep its original slope for rock exposure.
		boolean cutSide = sample.sideCut > 0.0 && (landform == FluvialLandform.WALL || landform == FluvialLandform.NONE);
		if (rill == null && dry && (streamBank || cutSide) && sample.lake < 0
				&& sample.relict < 0 && sample.entrenched < 0 && sample.terraceLevel == 0 && !sample.cliffBand) {
			cell.fluvialBankBaseHeight = cell.height;
			cell.fluvialBankBaseGradient = cell.gradient;
		}
		// Prepared rills and exact columns keep their block decisions through shoreline composition.
		double shoreHeight = rill == null && !override
			? shoreHeight(island.reader, bx, bz, sample, cell.beachNoise * this.unitsPerNormalized) : sampledHeight;
		if (shoreHeight != sampledHeight) {
			landform = shoreHeight < seaLevel ? FluvialLandform.SEA : FluvialLandform.NONE;
		}
		// The walls of a gorge reach down to its water and are no shore.
		if (shores && dry && (landform == FluvialLandform.NONE || landform == FluvialLandform.WALL) && sample.entrenched < 0
				&& sample.distanceToWater < KEEP_DISTANCE) {
			landform = FluvialLandform.SHORE;
		}
		if (!override) height = (float) (shoreHeight / this.unitsPerNormalized);
		boolean changed = Float.floatToRawIntBits(height) != Float.floatToRawIntBits(cell.height);
		cell.height = height;
		cell.fluvialLandform = landform;
		if (rill != null) {
			this.markRill(cell, rill);
		} else {
			cell.fluvialBlock = exact;
		}
		return changed;
	}

	/**
	 * Apply relief after consuming the terrain sample. This may reuse the sample for the distance-only read on the sea side.
	 */
	static double shoreHeight(FluvialReader reader, int x, int z, BlockSample sample, double beachNoise) {
		double height = sample.height;
		double relief = shoreRelief(sample, reader.header().seaLevel, beachNoise);
		if (relief == 0.0) {
			return height;
		}
		if (sample.landform == BlockSample.SEA) {
			// SEA overwrites distanceToWater with zero. A high base bypasses sea classification, leaving the reader's
			// geometric channel and lake distances (and zero on a wetted inland column). Use only the distance.
			reader.sample(x, z, ABOVE_EVERYTHING, sample);
		}
		return height + relief * shoreWaterWeight(sample.distanceToWater);
	}

	static double shoreRelief(BlockSample sample, double seaLevel, double beachNoise) {
		double fromSea = Math.abs(sample.height - seaLevel);
		if (!sample.owned || (sample.landform != BlockSample.NONE && sample.landform != BlockSample.SEA)
			|| sample.absolute || Double.isFinite(sample.floor) || fromSea >= SHORE_RELIEF_BAND || !(beachNoise > 0.0)) {
			return 0.0;
		}
		// The beach noise covers 0 to 5 blocks. Centre it before using it to move the shoreline either way.
		double relief = NoiseUtil.clamp(beachNoise - 2.5, -MAX_SHORE_RELIEF, MAX_SHORE_RELIEF);
		double shallow = shoreFade(1.0 - fromSea / SHORE_RELIEF_BAND);
		double ordinary = shoreFade(1.0 - 4.0 * Math.abs(sample.correction));
		return relief * shallow * ordinary;
	}

	static double shoreWaterWeight(double distance) {
		return shoreFade((distance - KEEP_DISTANCE) / KEEP_DISTANCE);
	}

	private static float shoreFade(double weight) {
		return NoiseUtil.interpHermite((float) NoiseUtil.clamp(weight, 0.0, 1.0));
	}

	@Override
	@Nullable
	public IntPredicate hardFaceLayers(int x, int z, boolean gorge) {
		Island island = this.islandAt(x, z);
		if (island == null) {
			return null;
		}
		FluvialReader reader = island.reader;
		ReadParameters read = reader.header().read;
		if (!gorge && read.cliffBands == 0.0) {
			return null;
		}
		double rock = reader.sideHardness(x, z);
		double hardShare = gorge ? Math.max(0.5, rock) : rock;
		return hardShare > 0.0 ? CliffMaterial.layers(read, x, z, hardShare) : null;
	}

	@Override
	public boolean biomeRiverBeds(int x, int z) {
		Island island = this.islandAt(x, z);
		return island != null && island.reader.header().read.biomeRiverBeds;
	}

	// The frozen reader uses the same phase and layer hash when integrating the slope.
	private static final class CliffMaterial {
		private static final MethodHandle PHASE;
		private static final MethodHandle HARD;

		static {
			try {
				Class<?> bands = Class.forName(FluvialReader.class.getPackageName() + ".CliffBands");
				var lookup = MethodHandles.privateLookupIn(bands, MethodHandles.lookup());
				PHASE = lookup.findStatic(bands, "phase", MethodType.methodType(double.class, ReadParameters.class, int.class, int.class));
				HARD = lookup.findStatic(bands, "hard", MethodType.methodType(boolean.class, double.class, double.class, double.class, double.class));
			} catch (ReflectiveOperationException e) {
				throw new ExceptionInInitializerError(e);
			}
		}

		static IntPredicate layers(ReadParameters read, int x, int z, double hardShare) {
			try {
				double phase = (double) PHASE.invokeExact(read, x, z);
				double thickness = read.layerThickness;
				return y -> hardAt(y, phase, thickness, hardShare);
			} catch (Throwable e) {
				throw new IllegalStateException("Cannot read the fluvial layer phase", e);
			}
		}

		private static boolean hardAt(int y, double phase, double thickness, double hardShare) {
			try {
				return (boolean) HARD.invokeExact((double) y, phase, thickness, hardShare);
			} catch (Throwable e) {
				throw new IllegalStateException("Cannot read the fluvial material layer", e);
			}
		}
	}

	/**
	 * Sample above water and floor heights for a position-only decision. Use the same cell landform as mark and compose to
	 * keep banks and floodplains, including dry deposits, dry relicts and terrace treads, and keep columns within
	 * {@link #KEEP_DISTANCE} of water.
	 */
	@Override
	public boolean keepsSurface(int x, int z, Object scratch) {
		Island island = this.islandAt(x, z);
		if (island == null) {
			return false;
		}
		BlockSample sample = (BlockSample) scratch;
		island.reader.sampleForClassification(x, z, ABOVE_EVERYTHING, sample);
		byte surfaceMark = landform(sample);
		return surfaceMark == FluvialLandform.BANK || surfaceMark == FluvialLandform.FLOODPLAIN || sample.distanceToWater < KEEP_DISTANCE;
	}

	/** Empties the tile caches of file-backed islands (in-memory ones have none); the overlay stays valid and answers alike. */
	@Override
	public void release() {
		for (Island island : this.islands) {
			if (island.tiles != null) {
				island.tiles.release();
			}
		}
	}
}
