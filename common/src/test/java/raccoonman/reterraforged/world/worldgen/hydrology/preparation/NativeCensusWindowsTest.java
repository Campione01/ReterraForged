package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.SharedCache;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** External DOMAIN fixtures. Only the specified windows are sampled, with the original world pin numbers. */
class NativeCensusWindowsTest {
	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_F9_DOMAIN42", matches = ".+")
	void scheduledProofMatchesSerialBandsOnOwnerWindows() throws Exception {
		assertEquals(CensusMode.PROOF, CensusMode.ACTIVE);
		TestContexts.bootstrapMinecraft();
		String json = Files.readString(Path.of(System.getenv("RTF_OWNER_PRESET")));
		assertEquals("2a5fe3a820d61702724ca81d0b15b7b67155315bc6f38fe63971ed3fd4c75556", ArtifactFingerprint.hashUtf8(json).value());

		// S4Q coast, inland, ocean, foreign land, islets, then the two enclosed single-column pools.
		compare(json, new World(42, -2496, -5376, 3297, 12),
			"5da70d4583c35ec3803227d06adc7fe93fe831af2f7e130f5b3258df4cece158", "b0d5a73bb14b772354ffebba5e17bedb",
			square(18944, 17920, 2048), square(16384, -2048, 2048), square(-2048, -4096, 2048),
			square(6144, 4096, 2048), square(6144, -2048, 2048), square(20864, -4608, 128), square(20480, -3840, 128));
		// S1 P2-29 mixed coast and S3P inland valley.
		compare(json, new World(29, -10176, -18624, 2785, 16),
			"e505ecfafbf3f3af933234796bb3bd60ea60da174587232f3071d8a1b7110802", "0eb60a1e4230603279bb1940ddc2fd94",
			new Bounds(12864, -6848, 14400, -5312), new Bounds(14848, 4096, 17920, 7168));
	}

	private static Bounds square(int x, int z, int size) { return new Bounds(x, z, x + size, z + size); }

	private record World(int seed, int originX, int originZ, int width, int step) {
		int pin(int x, int z) { return 1 + (z - originZ) / step * width + (x - originX) / step; }

		PreparationLattice clip(Bounds box) {
			int x = box.x0() + Math.floorMod(originX - box.x0(), step);
			int z = box.z0() + Math.floorMod(originZ - box.z0(), step);
			return new PreparationLattice(x, z, step, Math.ceilDiv(box.x1() - x, step), Math.ceilDiv(box.z1() - z, step), true);
		}
	}

	private static void compare(String json, World world, String domainKey, String ownerId, Bounds... boxes) throws Exception {
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		var fingerprint = IslandDomainFingerprint.from(preset);
		var key = new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, ArtifactFingerprint.parse(domainKey));
		GeodesicOwnership primary;
		try (var input = Files.newInputStream(Path.of(System.getenv("RTF_F9_DOMAIN" + world.seed)))) {
			primary = ArtifactStreams.readVerified(input, key, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW,
				new GeodesicOwnershipCodec(key, world.seed, fingerprint), header -> {});
		}
		var owner = primary.owners().stream().filter(o -> o.id().value().equals(ownerId)).findFirst().orElseThrow();
		var serial = new SharedCache(world.seed, fingerprint);
		var scheduled = new SharedCache(world.seed, fingerprint);
		serial.remember(primary);
		scheduled.remember(primary);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), world.seed, 3, 0, 2, null);
		try {
			var map = context.generator.getHeightmap();
			for (Bounds box : boxes) {
				var reference = sample(map, owner, serial, world, box, false);
				var actual = sample(map, owner, scheduled, world, box, true);
				check(box, reference, actual);
			}
		} finally {
			context.close();
		}
	}

	private record Grid(World world, PreparationLattice lattice, float[] heights, float[] elevation, byte[] raw, byte[] kinds) {
		int index(int x, int z) {
			return (z - lattice.originZ()) / world.step * lattice.width() + (x - lattice.originX()) / world.step;
		}

		boolean onGrid(int x, int z) {
			return (x - lattice.originX()) % world.step == 0 && (z - lattice.originZ()) % world.step == 0;
		}

		boolean fixed(int x, int z) {
			if (!onGrid(x, z)) return false;
			byte kind = kinds[index(x, z)];
			return kind == HydrologyInput.FOREIGN_LAND || kind == HydrologyInput.UNOWNED_LAND;
		}

		int seaPin(int x, int z) {
			return onGrid(x, z) && kinds[index(x, z)] == HydrologyInput.OCEAN ? world.pin(x, z) : 0;
		}
	}

	// Canonical growing sampling would enlarge a clipped window to the full island.
	private static Grid grid(Heightmap map, LandmassOwnership geometry, World world, Bounds box) throws FluvialPreparationRefusedException {
		var lattice = world.clip(box);
		int n = lattice.nodes(), land = 0;
		float[] heights = new float[n], elevation = new float[n];
		byte[] raw = new byte[n], included = new byte[n];
		long[] rivers = new long[n];
		Cell cell = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		for (int i = 0; i < n; i++) {
			int x = lattice.blockX(i % lattice.width()), z = lattice.blockZ(i / lattice.width());
			map.applyLatticeTerrain(cell.reset(), x, z);
			heights[i] = cell.height;
			elevation[i] = cell.height * map.levels().worldHeight;
			raw[i] = cell.height <= map.levels().water ? NativeAdaptiveTerrain.RAW_SEA
				: cell.continentEdge > map.controlPoints().shallowOcean ? NativeAdaptiveTerrain.RAW_LAND : NativeAdaptiveTerrain.RAW_FOREIGN;
			if (raw[i] == NativeAdaptiveTerrain.RAW_LAND && geometry.land(x, z)) {
				included[i] = 1;
				land++;
				rivers[i] = HydrologyDomainDescriptor.pack(cell.continentX, cell.continentZ);
			}
		}
		var nodes = NodeKindBuilder.classify(lattice, elevation, included, rivers, map.levels().water * map.levels().worldHeight,
			() -> false, ignored -> false, land, geometry);
		return new Grid(world, lattice, heights, elevation, raw, nodes.nodeKind());
	}

	private record Result(Grid grid, NativeAdaptiveCoverage coverage, byte[] columns, int[] heights, long exact) {
		NativeAdaptiveSea sea(Bounds box) {
			return new NativeAdaptiveSea(box, coverage, grid::seaPin, SolveControl.NONE, grid.world.step);
		}

		int exit(NativeAdaptiveSea sea, int x, int z, int column) {
			if (column == Kind.SEA.ordinal() && coverage.touchesOwned(x, z)) return sea.pinAt(x, z);
			if (column == Kind.FOREIGN.ordinal() && grid.fixed(x, z) && coverage.touchesOwned(x, z)) return -grid.world.pin(x, z);
			return Integer.MIN_VALUE;
		}
	}

	private static Result sample(Heightmap map, HydrologyDomainDescriptor owner, SharedCache cache, World world,
			Bounds box, boolean scheduled) throws FluvialPreparationRefusedException {
		var geometry = new LandmassOwnership(owner, TerrainSurfaceSampler.heightmap(map), () -> false, null, cache);
		geometry.prepare();
		var grid = grid(map, geometry, world, box);
		// Keep the scheduled window's actual raw pages through the comparison. No
		// page is seeded here, so a valid bit must correspond to an exact census read.
		int across = 1 + Math.floorDiv(box.x1() - 1, 32) - Math.floorDiv(box.x0(), 32);
		int down = 1 + Math.floorDiv(box.z1() - 1, 32) - Math.floorDiv(box.z0(), 32);
		var capacity = new RawHeightPages.Capacity(across * down, 128, 0, 0, 0);
		try (var terrain = new NativeAdaptiveTerrain(map, owner, geometry.adaptiveScope(), SolveControl.NONE, 16, null, null);
				var pool = scheduled ? NativeCensusPagesTest.Pool.open(world.seed, map.levels().worldHeight, capacity, false) : null;
				var lease = scheduled ? pool.lease(1) : null) {
			var pages = scheduled ? pool.bind(lease, SurfaceView.Layer.RAW) : null;
			var census = terrain.census(box, grid.lattice, grid.elevation, pages);
			byte[] columns = new byte[Math.toIntExact(box.area())];
			int[] heights = new int[columns.length];
			Arrays.fill(heights, Float.floatToRawIntBits(Float.NaN));
			var band = new NativeAdaptiveCoverage.EncodedBand() {
				long exact;

				@Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) { census.encodeRow(z, row); }

				@Override public void accept(int z, int left, int right, Kind kind) {
					int index = (z - box.z0()) * (box.x1() - box.x0()) + left - box.x0();
					for (int x = left; x < right; x++, index++) {
						same("run kind", x, z, census.kindAt(x, z).ordinal(), kind.ordinal());
						columns[index] = (byte) (kind.ordinal() | (census.unattachedAt(x, z) ? 4 : 0));
						// Read the exact mask before a fixed outlet can force a lazy height.
						if (!scheduled) heights[index] = Float.floatToRawIntBits(census.sampledHeight(x, z));
						float sampled = Float.intBitsToFloat(heights[index]);
						if (!Float.isNaN(sampled)) {
							exact++;
							if (grid.onGrid(x, z)) {
								same("grid sample", x, z, Float.floatToRawIntBits(grid.heights[grid.index(x, z)]), heights[index]);
							}
						}
						if (kind == Kind.FOREIGN && grid.fixed(x, z)) {
							same("fixed pin", x, z, Float.floatToRawIntBits(grid.elevation[grid.index(x, z)]),
								Float.floatToRawIntBits((float) census.baseAt(x, z)));
						}
					}
					if (kind == Kind.OWNED || kind == Kind.GUARD) census.ownedRun(left, right);
				}

				@Override public void finish() { census.rememberBand(); }
			};
			var coverage = new NativeAdaptiveCoverage(box, SolveControl.NONE, NativeAdaptiveTerrain.bandRows(box),
				terrain.parallel(), census.metrics, (lo, hi) -> {
					if (scheduled) {
						census.sampleBand(lo, hi, true);
						capture(pages, box, lo, hi, heights);
					} else census.sampleBandSerial(lo, hi, true);
					return band;
				});
			assertEquals(census.metrics.exactColumns, band.exact, box::toString);
			int[] visited = {0};
			coverage.visitRuns(box, (z, left, right, kind, unattached) -> {
				same("row-major start", left, z, visited[0], (z - box.z0()) * (box.x1() - box.x0()) + left - box.x0());
				for (int x = left; x < right; x++) {
					same("F6", x, z, columns[visited[0]++], kind.ordinal() | (unattached ? 4 : 0));
				}
			});
			assertEquals(columns.length, visited[0]);
			return new Result(grid, coverage, columns, heights, band.exact);
		}
	}

	private static void capture(RawHeightPages.Access pages, Bounds box, int lo, int hi, int[] bits) {
		for (int top = Math.floorDiv(lo, 32) * 32; top < hi; top += 32) {
			for (int left = Math.floorDiv(box.x0(), 32) * 32; left < box.x1(); left += 32) {
				try (var held = pages.pin(RawHeightKey.address(left, top))) {
					var view = held.view(left, top);
					var key = view.key();
					for (int z = Math.max(lo, top); z < Math.min(hi, top + 32); z++) {
						for (int x = Math.max(box.x0(), left); x < Math.min(box.x1(), left + 32); x++) {
							if (view.valid(key, x, z)) bits[(z - box.z0()) * (box.x1() - box.x0()) + x - box.x0()] = (int) view.bitsAt(key, x, z);
						}
					}
				}
			}
		}
	}

	private static void same(String field, int x, int z, int expected, int actual) {
		if (expected != actual) assertEquals(expected, actual, field + " at " + x + "," + z);
	}

	private static void check(Bounds box, Result a, Result b) {
		var lattice = a.grid.lattice;
		assertEquals(lattice, b.grid.lattice);
		for (int i = 0; i < lattice.nodes(); i++) {
			int x = lattice.blockX(i % lattice.width()), z = lattice.blockZ(i / lattice.width());
			same("grid raw", x, z, a.grid.raw[i], b.grid.raw[i]);
			same("grid kind", x, z, a.grid.kinds[i], b.grid.kinds[i]);
			same("grid height", x, z, Float.floatToRawIntBits(a.grid.heights[i]), Float.floatToRawIntBits(b.grid.heights[i]));
			same("grid elevation", x, z, Float.floatToRawIntBits(a.grid.elevation[i]), Float.floatToRawIntBits(b.grid.elevation[i]));
		}

		var referenceSea = a.sea(box);
		var scheduledSea = b.sea(box);
		int wet = 0, noPin = 0, i = 0;
		for (int z = box.z0(); z < box.z1(); z++) {
			for (int x = box.x0(); x < box.x1(); x++, i++) {
				same("kind and unattached", x, z, a.columns[i], b.columns[i]);
				same("exact height bits", x, z, a.heights[i], b.heights[i]);
				same("unattached run", x, z, a.columns[i] & 4, b.coverage.unattachedAt(x, z) ? 4 : 0);
				int expected = a.exit(referenceSea, x, z, a.columns[i]);
				same("exit", x, z, expected, b.exit(scheduledSea, x, z, b.columns[i]));
				if (expected > 0) wet++;
				if (expected == 0) noPin++;
			}
			assertArrayEquals(a.coverage.encodedRow(box.x0(), box.x1(), z), b.coverage.encodedRow(box.x0(), box.x1(), z), "runs at z=" + z);
		}
		assertEquals(a.exact, b.exact);
		String fingerprint = b.coverage.fingerprint();
		assertEquals(a.coverage.fingerprint(), fingerprint, box::toString);
		if (box.contains(20023, 18936)) {
			assertEquals("40ac35541c895393a7f17aa82625536267a2bc41cb380369c4aeb174f161d75a", fingerprint);
			assertEquals(15674, wet);
			assertEquals(259, noPin);
			isolated(b.coverage, 20023, 18936, Kind.FOREIGN, Kind.SEA);
			checkCoast(box, b.columns);
		}
		if (box.contains(20950, -4498)) {
			isolated(b.coverage, 20950, -4498, Kind.SEA, Kind.OWNED);
			assertEquals(0, scheduledSea.pinAt(20950, -4498));
		}
		if (box.contains(20588, -3803)) {
			isolated(b.coverage, 20588, -3803, Kind.SEA, Kind.OWNED);
			assertEquals(0, scheduledSea.pinAt(20588, -3803));
		}
		System.out.println("Native proof seed=" + b.grid.world.seed + " " + box + " exact=" + b.exact
			+ " grid=" + lattice.nodes() + " wet=" + wet + " noPin=" + noPin + " runs=" + fingerprint);
	}

	private static void isolated(NativeAdaptiveCoverage coverage, int x, int z, Kind center, Kind around) {
		for (int j = z - 1; j <= z + 1; j++) {
			for (int i = x - 1; i <= x + 1; i++) {
				assertEquals(i == x && j == z ? center : around, coverage.kindAt(i, j), i + "," + j);
			}
		}
	}

	private static void checkCoast(Bounds box, byte[] columns) {
		int width = box.x1() - box.x0(), sea = Kind.SEA.ordinal(), islands = 0, channels = 0;
		for (int z = 1; z < box.z1() - box.z0() - 1; z++) {
			for (int x = 1; x < width - 1; x++) {
				int i = z * width + x;
				boolean west = columns[i - 1] == sea, east = columns[i + 1] == sea;
				boolean north = columns[i - width] == sea, south = columns[i + width] == sea;
				if (columns[i] == sea) {
					if (west == east && north == south && west != north) channels++;
				} else if (west && east && north && south && columns[i - width - 1] == sea && columns[i - width + 1] == sea
						&& columns[i + width - 1] == sea && columns[i + width + 1] == sea) islands++;
			}
		}
		assertEquals(19, islands);
		assertEquals(82, channels);
	}
}
