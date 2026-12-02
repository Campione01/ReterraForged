package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.util.List;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Real islands of the default preset (seed 0), solved in memory, found by a scan of the preset on a 64-block grid: the small one at
 * box -3968,22720 (1664 x 1280 blocks) on a lattice at spacing 12 with a margin of 288 blocks and parameters scaled to its size,
 * and a larger one at -22144,-25536 (8128 x 6784) at spacing 24 with a margin of 480 and the default parameters. Node kinds and
 * ownership come from {@link InputRules}, drivers from {@link Drivers}, exactly as the pipeline will build them; base heights are
 * Heightmap.applyTerrain in blocks (height x Levels.worldHeight). Each is built once per test JVM.
 */
public final class RealIslandFixture {
	public static final int SEED = 0;
	public static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static final String[][] SMALL_ISLAND = {
		{ "erosion", "areaChannel", "15000" }, { "erosion", "areaFloodplain", "15000" }, { "erosion", "channelWidthCoefficient", "0.03" },
		{ "erosion", "lakeMinDepth", "1" }, { "erosion", "lakeMinArea", "432" }, { "erosion", "channelHeadArea", "8000" },
		{ "network", "areaChannel", "15000" }, { "network", "widthCoefficient", "0.03" },
	};
	// Soft: a test JVM that runs every suite may collect a fixture no test uses any more; the next get() builds it again, alike.
	private static java.lang.ref.SoftReference<RealIslandFixture> small = new java.lang.ref.SoftReference<>(null), large = new java.lang.ref.SoftReference<>(null);

	public final Preset preset;
	public final HolderGetter<Noise> noise;
	public final Levels levels;
	public final Heightmap heightmap;
	public final int islandX, islandZ, islandW, islandH, spacing;
	public final int originX, originZ, width, height;
	public final float[] base;
	public final byte[] land, kinds, owned;
	public final HydrologyResult result;
	public final FluvialReader reader;
	public final int[] box;
	public final long[] riverContinents;
	public final RealisticFluvialOverlay overlay;

	public static synchronized RealIslandFixture get() {
		RealIslandFixture fixture = small.get();
		if (fixture == null) {
			fixture = new RealIslandFixture(-3968, 22720, 1664, 1280, 12, 288, SMALL_ISLAND);
			small = new java.lang.ref.SoftReference<>(fixture);
		}
		return fixture;
	}

	public static synchronized RealIslandFixture large() {
		RealIslandFixture fixture = large.get();
		if (fixture == null) {
			fixture = new RealIslandFixture(-22144, -25536, 8128, 6784, 24, 480, new String[0][]);
			large = new java.lang.ref.SoftReference<>(fixture);
		}
		return fixture;
	}

	private RealIslandFixture(int islandX, int islandZ, int islandW, int islandH, int spacing, int margin, String[][] parameters) {
		this.islandX = islandX;
		this.islandZ = islandZ;
		this.islandW = islandW;
		this.islandH = islandH;
		this.spacing = spacing;
		TestContexts.bootstrapMinecraft();
		this.preset = TestContexts.preset();
		this.preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		this.noise = TestContexts.noise(this.preset);
		GeneratorContext probe = GeneratorContext.makeUncached(this.preset, this.noise, SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		this.levels = probe.levels;
		this.heightmap = probe.generator.getHeightmap();
		this.originX = islandX - margin;
		this.originZ = islandZ - margin;
		this.width = (islandW + 2 * margin) / spacing + 2;
		this.height = (islandH + 2 * margin) / spacing + 2;
		int n = this.width * this.height;
		this.base = new float[n];
		float[] erodibility = new float[n];
		float[] rain = new float[n];
		Cell cell = new Cell();
		int anchor = -1;
		for (int j = 0; j < this.height; j++) {
			for (int i = 0; i < this.width; i++) {
				int x = this.originX + i * spacing, z = this.originZ + j * spacing;
				int node = j * this.width + i;
				this.heightmap.applyTerrain(cell.reset(), x, z);
				this.base[node] = cell.height * this.levels.worldHeight;
				this.heightmap.apply(cell.reset(), x, z, true);
				erodibility[node] = Drivers.erodibility(cell.terrain.getId());
				rain[node] = Drivers.rain(cell.moisture, Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH);
				boolean inIsland = x >= islandX && x < islandX + islandW && z >= islandZ && z < islandZ + islandH;
				if (inIsland && (anchor < 0 || this.base[node] > this.base[anchor])) {
					anchor = node;
				}
			}
		}
		double sea = FluvialRepository.Identity.seaLevelBlocks(this.levels);
		// The pipeline's land test: a 4-neighbour flood from the anchor over ground above sea level.
		this.land = new byte[n];
		int[] queue = new int[n];
		int head = 0, tail = 0;
		this.land[anchor] = 1;
		queue[tail++] = anchor;
		while (head < tail) {
			int c = queue[head++];
			int i = c % this.width, j = c / this.width;
			int[][] steps = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
			for (int[] s : steps) {
				int a = i + s[0], b = j + s[1];
				if (a < 0 || b < 0 || a >= this.width || b >= this.height) {
					continue;
				}
				int m = b * this.width + a;
				if (this.land[m] == 0 && this.base[m] > sea) {
					this.land[m] = 1;
					queue[tail++] = m;
				}
			}
		}
		this.kinds = InputRules.nodeKinds(this.base, this.land, sea);
		this.owned = InputRules.ownership(this.kinds, this.width, this.height, InputRules.OWN_RING);
		ErosionParameters.Builder erosion = ErosionParameters.builder();
		erosion.set("seaLevel", Double.toString(sea));
		erosion.set("threads", "4");
		// The island is small (about 0.8 million square blocks of land): channels, floors, lakes and widths are scaled down so it
		// gets wide and narrow channels and lakes at all. Everything else is the default.
		ChannelNetwork.Parameters network = new ChannelNetwork.Parameters();
		for (String[] p : parameters) {
			if (p[0].equals("network")) {
				network.set(p[1], p[2]);
			} else {
				erosion.set(p[1], p[2]);
			}
		}
		HydrologyInput input = new HydrologyInput(this.originX, this.originZ, spacing, this.width, this.height, sea, this.base, this.kinds, this.owned,
			erodibility, rain, erosion.build(), network, new ReadParameters(), null);
		this.result = HydrologySolver.solve(input);
		if (this.result.empty) {
			throw new IllegalStateException("the fixture island solved empty: " + this.result.emptyReason);
		}
		this.reader = this.result.reader();
		this.box = RealisticFluvialOverlay.ownedBox(this.result.stored);
		java.util.Set<Long> continents = new java.util.TreeSet<>();
		for (int node = 0; node < n; node++) {
			if (this.land[node] != 0) {
				this.heightmap.applyTerrain(cell.reset(), this.originX + node % this.width * spacing, this.originZ + node / this.width * spacing);
				continents.add(RealisticFluvialOverlay.continentKey(cell.continentX, cell.continentZ));
			}
		}
		this.riverContinents = continents.stream().mapToLong(Long::longValue).toArray();
		this.overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(this.reader, this.box[0], this.box[1], this.box[2], this.box[3],
			this.riverContinents)), this.levels.worldHeight);
	}

	public int landNodes() {
		int count = 0;
		for (byte b : this.land) {
			count += b;
		}
		return count;
	}

	public int ownedNodes() {
		int count = 0;
		for (byte b : this.owned) {
			count += b;
		}
		return count;
	}

	/** A cached context generating with the fixture's overlay (explicit overload, so the registry plays no part). */
	public GeneratorContext context() {
		return GeneratorContext.makeCached(this.preset, this.noise, SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, this.overlay);
	}
}
