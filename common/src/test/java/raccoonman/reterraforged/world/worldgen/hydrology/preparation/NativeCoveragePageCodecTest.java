package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CoveragePageCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.SharedCache;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** One scheduled F9 census per external coast window, followed by an in-memory page round trip. */
class NativeCoveragePageCodecTest {
	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_OWNER_PRESET", matches = ".+")
	@EnabledIfEnvironmentVariable(named = "RTF_F9_DOMAIN42", matches = ".+")
	@EnabledIfEnvironmentVariable(named = "RTF_F9_DOMAIN29", matches = ".+")
	void decodedPagesMatchEveryNativeCoastColumn() throws Exception {
		assertEquals(CensusMode.PROOF, CensusMode.ACTIVE);
		TestContexts.bootstrapMinecraft();
		String json = Files.readString(Path.of(System.getenv("RTF_OWNER_PRESET")));
		assertEquals("2a5fe3a820d61702724ca81d0b15b7b67155315bc6f38fe63971ed3fd4c75556", ArtifactFingerprint.hashUtf8(json).value());

		measure(json, 42, new Bounds(18944, 17920, 20992, 19968), -2496, -5376, 12,
			"5da70d4583c35ec3803227d06adc7fe93fe831af2f7e130f5b3258df4cece158", "b0d5a73bb14b772354ffebba5e17bedb");
		measure(json, 29, new Bounds(12864, -6848, 14400, -5312), -10176, -18624, 16,
			"e505ecfafbf3f3af933234796bb3bd60ea60da174587232f3071d8a1b7110802", "0eb60a1e4230603279bb1940ddc2fd94");
	}

	private static void measure(String json, int seed, Bounds box, int originX, int originZ, int step,
			String domainKey, String ownerId) throws Exception {
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		var fingerprint = IslandDomainFingerprint.from(preset);
		var key = new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, ArtifactFingerprint.parse(domainKey));
		GeodesicOwnership primary;
		try (var input = Files.newInputStream(Path.of(System.getenv("RTF_F9_DOMAIN" + seed)))) {
			primary = ArtifactStreams.readVerified(input, key, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW,
				new GeodesicOwnershipCodec(key, seed, fingerprint), header -> {});
		}
		var owner = primary.owners().stream().filter(o -> o.id().value().equals(ownerId)).findFirst().orElseThrow();
		var cache = new SharedCache(seed, fingerprint);
		cache.remember(primary);

		// Preserve the original lattice phase without growing a clipped window to the whole island.
		int x = box.x0() + Math.floorMod(originX - box.x0(), step);
		int z = box.z0() + Math.floorMod(originZ - box.z0(), step);
		var grid = new PreparationLattice(x, z, step, Math.ceilDiv(box.x1() - x, step), Math.ceilDiv(box.z1() - z, step), true);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 0, 2, null);
		try {
			var source = sample(context.generator.getHeightmap(), owner, cache, grid, box);
			roundTrip(seed, box, source);
		} finally {
			context.close();
		}
	}

	private static NativeAdaptiveCoverage sample(Heightmap map, HydrologyDomainDescriptor owner, SharedCache cache,
			PreparationLattice grid, Bounds box) {
		var geometry = new LandmassOwnership(owner, TerrainSurfaceSampler.heightmap(map), () -> false, null, cache);
		geometry.prepare();
		// F9 uses lattice elevations to schedule its tiles. The census itself supplies the exact kinds.
		float[] elevation = new float[grid.nodes()];
		Cell cell = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		for (int i = 0; i < elevation.length; i++) {
			map.applyLatticeTerrain(cell.reset(), grid.blockX(i % grid.width()), grid.blockZ(i / grid.width()));
			elevation[i] = cell.height * map.levels().worldHeight;
		}

		int edge = RawHeightKey.EDGE;
		int across = 1 + Math.floorDiv(box.x1() - 1, edge) - Math.floorDiv(box.x0(), edge);
		int down = 1 + Math.floorDiv(box.z1() - 1, edge) - Math.floorDiv(box.z0(), edge);
		var capacity = new RawHeightPages.Capacity(across * down, 128, 0, 0, 0);
		try (var terrain = new NativeAdaptiveTerrain(map, owner, geometry.adaptiveScope(), SolveControl.NONE, 16, null, null);
				var pool = NativeCensusPagesTest.Pool.open(Math.toIntExact(owner.seed()), map.levels().worldHeight, capacity, false);
				var lease = pool.lease(1)) {
			var census = terrain.census(box, grid, elevation, pool.bind(lease, SurfaceView.Layer.RAW));
			var band = new NativeAdaptiveCoverage.EncodedBand() {
				@Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) { census.encodeRow(z, row); }
				@Override public void accept(int z, int left, int right, Kind kind) {
					if (kind == Kind.OWNED || kind == Kind.GUARD) census.ownedRun(left, right);
				}
				@Override public void finish() { census.rememberBand(); }
			};
			return new NativeAdaptiveCoverage(box, SolveControl.NONE, NativeAdaptiveTerrain.bandRows(box),
				terrain.parallel(), census.metrics, (lo, hi) -> {
					census.sampleBand(lo, hi, true);
					return band;
				});
		}
	}

	private static void roundTrip(int seed, Bounds box, NativeAdaptiveCoverage source) throws IOException {
		var encoded = CoveragePageCodec.build(source, box);
		var buffer = new ByteArrayOutputStream();
		try (var out = new DataOutputStream(buffer)) {
			encoded.write(out);
		}
		byte[] payload = buffer.toByteArray();
		assertEquals(payload.length, encoded.encodedBytes());
		CoveragePageCodec decoded;
		try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
			decoded = CoveragePageCodec.read(in, payload.length);
			assertEquals(-1, in.read());
		}
		assertEquals(payload.length, decoded.encodedBytes());
		assertEquals(encoded.pageCount(), decoded.pageCount());
		assertEquals(encoded.mixedPages(), decoded.mixedPages());
		assertEquals(encoded.mixedColumns(), decoded.mixedColumns());
		var counts = source.coverage(box);
		assertEquals(box.area(), counts.area());
		assertEquals(counts, decoded.coverage(box));
		long unattached = 0;
		for (int z = box.z0(); z < box.z1(); z++) {
			for (int x = box.x0(); x < box.x1(); x++) {
				Kind expected = source.kindAt(x, z), actual = decoded.kindAt(x, z);
				if (expected != actual) assertEquals(expected, actual, "kind at " + x + "," + z);
				boolean flag = source.unattachedAt(x, z), restored = decoded.unattachedAt(x, z);
				if (flag != restored) assertEquals(flag, restored, "unattached at " + x + "," + z);
				if (flag) unattached++;
			}
		}
		assertEquals(unattached, decoded.unattachedColumns());
		var owners = source.withUnattachedRuns(BlockFacts.EMPTY);
		var key = ArtifactFingerprint.parse(source.fingerprint()).bytes();
		assertArrayEquals(ContentHash.coverage(key, box, owners, (b, sink) -> source.visitRuns(b, sink::accept)),
			ContentHash.coverage(key, box, owners, decoded));
		System.out.println("Native coverage seed=" + seed + " x0=" + box.x0() + " z0=" + box.z0()
			+ " x1=" + box.x1() + " z1=" + box.z1() + " columns=" + box.area()
			+ " owned=" + counts.owned() + " sea=" + counts.sea() + " foreign=" + counts.foreign() + " guard=" + counts.guard()
			+ " pages=" + decoded.pageCount() + " mixedPages=" + decoded.mixedPages() + " mixedColumns=" + decoded.mixedColumns()
			+ " mixedPageRatio=" + (double) decoded.mixedPages() / decoded.pageCount()
			+ " mixedColumnRatio=" + (double) decoded.mixedColumns() / box.area()
			+ " bytes=" + payload.length + " retained=" + decoded.bytes() + " unattached=" + unattached
			+ " equal=true fingerprint=" + source.fingerprint());
	}
}
