package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DryFillFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;

class HydrologyPublicationTest {
	private static final long SEED = 42L;
	private static final int ORIGIN = -1024;
	private static final int SPACING = 8;
	private static final int SIZE = 145;
	private static final double SEA_LEVEL = 62.0;
	private static final int UNITS = 192;
	private static final String READY_DOMAIN = "1".repeat(32);
	private static final String CANDIDATE_DOMAIN = "2".repeat(32);
	private static final ArtifactFingerprint INPUT = ArtifactFingerprint.hashUtf8("publication input");
	private static final ArtifactFingerprint SETTINGS = ArtifactFingerprint.hashUtf8("publication settings");
	private static final ArtifactFingerprint SAMPLED = ArtifactFingerprint.hashUtf8("publication sampled fields");
	private static final BooleanSupplier RUN = () -> false;

	@Test
	void drySpillHasOneGradeFromSolveThroughReopen(@TempDir Path root) throws IOException {
		var solved = DryFillFixture.on(solve());
		var stage = store(root);
		try (var scheduler = HydrologyScheduler.production(1)) {
			var files = write(stage, solved, scheduler, READY_DOMAIN);
			StoredFormWriter.verify(stage, files, solved, (x, z) -> 332, RUN, READY_DOMAIN, UNITS, SAMPLED);
			var opened = StoredFormFiles.read(stage, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
			try (var raster = stage.openRaster(files.raster());
				 var original = solved.reader(); var decoded = new FluvialReader(opened)) {
				StoredFormWriter.compareSamples(original, decoded, (x, z) -> 332, READY_DOMAIN, RUN);
				var h = raster.header();
				assertEquals(StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, h.prodAlgorithmVersion());
				var old = StoredFormFiles.readHeader(new RasterContainer.Header(h.storedFormVersion(),
					StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, h.domainId(),
					h.originX(), h.originZ(), h.spacing(), h.width(), h.height(), h.seaLevel(), h.readParameters(),
					h.unitsPerNormalized(), h.tile(), h.apronLow(), h.apronHigh(), h.tilesX(), h.tilesZ(),
					h.storedFormHash(), h.inputContentHash(), h.profile()));
				var out = new BlockSample();
				int middle = ORIGIN + 28 * SPACING;
				decoded.sample(middle, middle, 332, out);
				assertEquals(332 + 2.0 * 18 * 18 / (20 * 19), out.height, 1.0e-9);
				try (var previous = new FluvialReader(old, opened.source(), opened.vectors)) {
					previous.sample(middle, middle, 332, out);
					assertEquals(350.0, out.height, 1.0e-9);
				}
			}
		}
	}

	@Test
	void verifiedIdentityAttachmentsArePublishedAndPinnedOnlyWhenDeclared(@TempDir Path root) throws Exception {
		var live = store(root);
		var solved = solve();
		var identity = new ArtifactKey(ArtifactKind.DOMAIN, 6, ArtifactFingerprint.hashUtf8("prepared ownership identity"));
		byte[] bytes = {1, 2, 3};
		var codec = new ArtifactSerializer<byte[]>() {
			@Override public byte[] serialize(byte[] payload) { return payload; }
			@Override public byte[] deserialize(byte[] payload) { return payload; }
		};
		try (var scheduler = HydrologyScheduler.production(1)) {
			var original = snapshot(live.directory());
			var undeclared = stage(live, solved, scheduler, READY_DOMAIN);
			undeclared.store().write(identity, bytes, codec, CompressionCodec.NONE);
			assertThrows(IOException.class, () -> live.publishVerified(undeclared.store(), undeclared.artifacts(), undeclared.manifestKey()));
			assertTrue(Files.notExists(undeclared.store().directory().getParent()));
			assertSnapshot(live.directory(), original);

			var declared = stage(live, solved, scheduler, READY_DOMAIN, RillPlan.EMPTY);
			declared.store().write(identity, bytes, codec, CompressionCodec.NONE);
			ArtifactKey rills = RillPlanArtifact.key(READY_DOMAIN, declared.files().storedFormHash(), RillPlan.EMPTY);
			live.publishVerified(declared.store(), List.of(declared.files().raster(), declared.files().vectors(), rills), declared.manifestKey(), List.of(identity));
			assertArrayEquals(bytes, live.readRequired(identity, codec));
			assertEquals(rills, live.readRequired(declared.manifestKey(), manifestSerializer(declared.manifestKey())).island(0).rills());
			assertEquals(RillPlan.EMPTY, RillPlanArtifact.read(live, rills, READY_DOMAIN, declared.files().storedFormHash()));
			assertFalse(live.remove(identity));
			assertFalse(live.remove(rills));
			assertReady(live, declared, solved);
		}
	}

	@Test
	void secondArtifactConflictRollsBackFirstMoveAndPreservesReadyPublication(@TempDir Path root) throws Exception {
		HydrologyArtifactStore live = store(root);
		HydrologyResult solved = solve();
		try (var scheduler = HydrologyScheduler.production(4)) {
			var ready = stage(live, solved, scheduler, READY_DOMAIN);
			live.publishVerified(ready.store(), ready.artifacts(), ready.manifestKey());
			assertTrue(Files.notExists(ready.store().directory().getParent()));

			var readyTimes = new TreeMap<Path, FileTime>();
			for (ArtifactKey key : List.of(ready.files().raster(), ready.files().vectors(), ready.manifestKey())) {
				Path path = live.directory().resolve(key.fileName());
				Files.setLastModifiedTime(path, FileTime.fromMillis(946684800000L));
				readyTimes.put(path, Files.getLastModifiedTime(path));
			}
			var original = snapshot(root);
			var identical = stage(live, solved, scheduler, READY_DOMAIN);
			assertEquals(ready.manifestKey(), identical.manifestKey());
			live.publishVerified(identical.store(), identical.artifacts(), identical.manifestKey());
			assertSnapshot(root, original);
			for (var entry : readyTimes.entrySet()) {
				assertEquals(entry.getValue(), Files.getLastModifiedTime(entry.getKey()), "identical target must not be replaced");
			}

			var candidate = stage(live, solved, scheduler, CANDIDATE_DOMAIN);
			var serializer = new VectorsArtifactSerializer();
			var conflictKey = candidate.files().vectors();
			// Same valid vectors and same key, but different envelope bytes at the second destination.
			live.write(conflictKey, candidate.store().readRequired(conflictKey, serializer), serializer, CompressionCodec.NONE);
			assertTrue(Files.mismatch(candidate.store().directory().resolve(conflictKey.fileName()),
				live.directory().resolve(conflictKey.fileName())) >= 0L);
			Path newRaster = live.directory().resolve(candidate.files().raster().fileName());
			Path newManifest = live.directory().resolve(candidate.manifestKey().fileName());
			assertTrue(Files.notExists(newRaster));
			assertTrue(Files.notExists(newManifest));
			// The snapshot excludes only this run's staging; it includes all existing live bytes.
			var beforeFailure = snapshot(live.directory());
			var failure = assertThrows(IOException.class, () -> live.publishVerified(candidate.store(), candidate.artifacts(), candidate.manifestKey()));
			assertTrue(failure.getMessage().contains(conflictKey.fileName()), failure::toString);
			assertTrue(Files.notExists(newRaster), "the already moved raster must be rolled back");
			assertTrue(Files.notExists(newManifest), "an uncommitted manifest must never survive");
			assertTrue(Files.notExists(candidate.store().directory().getParent()));
			try (var entries = Files.list(root)) {
				assertEquals(List.of(live.directory()), entries.toList());
			}
			assertSnapshot(live.directory(), beforeFailure);
			assertReady(live, ready, solved);
			assertFalse(live.remove(ready.files().raster()), "READY raster remains pinned");
			assertFalse(live.remove(ready.files().vectors()), "READY vectors remain pinned");
			assertFalse(live.remove(ready.manifestKey()), "READY manifest remains pinned");
		}
	}

	@Test
	void verificationChecksHeaderAndSamplesChannelsAndBothSidesOfTileBorders(@TempDir Path root) throws Exception {
		var live = store(root);
		var staging = live.createStaging();
		var solved = solve();
		try (var scheduler = HydrologyScheduler.production(4)) {
			var form = solved.stored;
			long peak = StoredFormFiles.actualVerificationBytes(form, ArtifactLimits.PREVIEW);
			long envelope = StoredFormFiles.aprioriEnvelopeBytes(ArtifactLimits.PREVIEW);
			long readers = 2 * FluvialReader.actualReaderBytes(form.vectors, form.header.read, true);
			assertTrue(peak >= envelope + RasterContainer.actualIndexBytes(form));
			assertTrue(peak >= envelope + RasterContainer.actualRetainedIndexBytes(form)
				+ StoredFormFiles.actualVectorReadbackBytes(form) + readers);
			var grants = new ArrayList<Long>();
			var missing = StoredFormFiles.keys(SEED, INPUT, SETTINGS, READY_DOMAIN, form.header, ArtifactFingerprint.parse(solved.contentHash));
			assertThrows(CancellationException.class, () -> StoredFormWriter.verify(staging, missing, solved,
				HydrologyPublicationTest::height, RUN, READY_DOMAIN, UNITS, SAMPLED, ComputationProfile.STANDARD, bytes -> {
					grants.add(bytes);
					if (bytes > 0) throw new CancellationException();
				}), "the grant must precede opening the missing raster");
			assertEquals(List.of(peak, 0L), grants);
			grants.clear();
			var files = write(staging, solved, scheduler, READY_DOMAIN);
			var original = solved.reader();
			var sample = new BlockSample();
			int[] coverage = new int[6];
			StoredFormWriter.verify(staging, files, solved, (x, z) -> {
				assertEquals(peak, grants.getLast().longValue());
				double base = height(x, z);
				original.sample((int) x, (int) z, base, sample);
				coverage[0]++;
				if (sample.landform == BlockSample.CHANNEL) coverage[1]++;
				if (sample.owned && x == -1) coverage[2]++;
				if (sample.owned && x == 0) coverage[3]++;
				if (sample.owned && z == -1) coverage[4]++;
				if (sample.owned && z == 0) coverage[5]++;
				return base;
			}, RUN, READY_DOMAIN, UNITS, SAMPLED, ComputationProfile.STANDARD, grants::add);
			assertEquals(List.of(peak, 0L), grants);
			assertEquals(4096, coverage[0]);
			for (int i = 1; i < coverage.length; i++) assertTrue(coverage[i] > 0, Arrays.toString(coverage));
			assertThrows(RequiredArtifactException.class, () -> StoredFormWriter.verify(staging, files, solved,
				HydrologyPublicationTest::height, RUN, CANDIDATE_DOMAIN, UNITS, SAMPLED));
			assertThrows(RequiredArtifactException.class, () -> StoredFormWriter.verify(staging, files, solved,
				HydrologyPublicationTest::height, RUN, READY_DOMAIN, 256, SAMPLED));
			assertThrows(RequiredArtifactException.class, () -> StoredFormWriter.verify(staging, files, solved,
				HydrologyPublicationTest::height, RUN, READY_DOMAIN, UNITS, INPUT));
			int[] sampled = {0};
			grants.clear();
			assertThrows(CancellationException.class, () -> StoredFormWriter.verify(staging, files, solved, (x, z) -> {
				sampled[0]++;
				return height(x, z);
			}, () -> sampled[0] == 13, READY_DOMAIN, UNITS, SAMPLED, ComputationProfile.STANDARD, grants::add));
			assertEquals(List.of(peak, 0L), grants);
			assertEquals(13, sampled[0], "verification checks cancellation between samples");
		} finally {
			staging.discardStaging();
		}
	}

	@Test
	void verificationPassesWithAnotherSubmergedBase(@TempDir Path root) throws Exception {
		// FluvialPreparationService verifies with the base before the shore profile, which differs from the world's only under the sea.
		var live = store(root);
		var staging = live.createStaging();
		var solved = solve();
		try (var scheduler = HydrologyScheduler.production(1)) {
			var files = write(staging, solved, scheduler, READY_DOMAIN);
			var original = solved.reader();
			var world = new BlockSample();
			var deeper = new BlockSample();
			int[] moved = {0};
			StoredFormWriter.verify(staging, files, solved, (x, z) -> {
				double base = height(x, z);
				if (base >= SEA_LEVEL) return base;
				double other = base - 2.0 - 6.0 * Math.abs(Math.sin(x * 0.013 + z * 0.021));
				original.sample((int) x, (int) z, base, world);
				original.sample((int) x, (int) z, other, deeper);
				if (world.owned && world.height != deeper.height) moved[0]++;
				return other;
			}, RUN, READY_DOMAIN, UNITS, SAMPLED);
			assertTrue(moved[0] > 100, "owned submerged samples whose reading follows the base: " + moved[0]);
		} finally {
			staging.discardStaging();
		}
	}

	@Test
	void verificationRejectsAReencodedRasterWithDifferentCoreContent(@TempDir Path root) throws Exception {
		var live = store(root);
		var staging = live.createStaging();
		var solved = solve();
		try (var scheduler = HydrologyScheduler.production(1)) {
			var files = write(staging, solved, scheduler, READY_DOMAIN);
			RasterContainer.Header header;
			try (var raster = staging.openRaster(files.raster())) {
				header = raster.header();
			}
			var tiles = solved.stored.source();
			staging.writeRaster(files.raster(), header, (x, z) -> {
				var tile = tiles.tile(x, z);
				if (tile == null) return null;
				short[] changed = tile.dz.clone();
				changed[0] ^= 1;
				return new RasterContainer.Tile(changed, tile.flags, tile.zFinal, tile.lake);
			});
			try (var raster = staging.openRaster(files.raster())) {
				assertEquals(header, raster.header(), "outer envelope and header still verify");
			}
			var failure = assertThrows(RequiredArtifactException.class, () -> StoredFormWriter.verify(staging, files, solved,
				HydrologyPublicationTest::height, RUN, READY_DOMAIN, UNITS, SAMPLED));
			assertTrue(failure.getMessage().contains("content hash"), failure::toString);
		} finally {
			staging.discardStaging();
		}
	}

	@Test
	void cutSamplingKeepsOnlyBasinsThatReachTheSeaAndRoundTrips(@TempDir Path root) throws Exception {
		var lattice = new PreparationLattice(0, 0, 16, 193, 193, false);
		float[] base = new float[lattice.nodes()];
		byte[] candidates = new byte[lattice.nodes()];
		long[] maps = new long[lattice.nodes()];
		float[] drivers = new float[lattice.nodes()];
		Arrays.fill(drivers, 1);
		for (int row = 0; row < lattice.height(); row++) {
			for (int col = 0; col < lattice.width(); col++) {
				int i = row * lattice.width() + col;
				base[i] = cutHeight(lattice.blockX(col), lattice.blockZ(row));
				if (base[i] > SEA_LEVEL) candidates[i] = NodeKindBuilder.CANDIDATE;
			}
		}
		var classified = NodeKindBuilder.build(lattice, base, candidates, maps, new long[0], 256, 0, 1536,
			(float) SEA_LEVEL, RUN, key -> false);
		var sampled = new LatticeSampler.Sampled(base, classified.nodeKind(), classified.owned(), drivers, drivers,
			classified.riverContinents(), classified.landNodes(), (float) SEA_LEVEL, UNITS);
		var settings = FluvialErosionSettings.makeDefault();
		settings.runoffProfile = FluvialRunoffProfile.LEGACY;
		var solved = HydrologySolver.solve(SolveBackends.input(lattice, sampled, settings, 7, 1, null, null)).withCurrentStoredFormVersion();
		assertFalse(solved.empty, solved.emptyReason);
		assertTrue(solved.excludedNodes > 0);
		assertTrue(solved.excludedNodes < classified.landNodes());
		assertFalse(solved.reader().owned(0, 1536));
		assertTrue(solved.reader().owned(768, 1536));
		var store = store(root);
		try (var scheduler = HydrologyScheduler.production(1)) {
			var files = write(store, solved, scheduler, READY_DOMAIN);
			StoredFormWriter.verify(store, files, solved, (x, z) -> cutHeight((int) x, (int) z), RUN, READY_DOMAIN, UNITS, SAMPLED);
		}
	}

	private static float cutHeight(int x, int z) {
		return (float) (SEA_LEVEL + Math.max(-4, (2100.0 - x - Math.abs(z - 1536) * 0.8) / 16.0));
	}

	private static Staged stage(HydrologyArtifactStore live, HydrologyResult solved, HydrologyScheduler scheduler, String domain) throws IOException {
		return stage(live, solved, scheduler, domain, null);
	}

	private static Staged stage(HydrologyArtifactStore live, HydrologyResult solved, HydrologyScheduler scheduler, String domain,
		@Nullable RillPlan rills) throws IOException {
		var staging = live.createStaging();
		var written = write(staging, solved, scheduler, domain);
		StoredFormWriter.verify(staging, written, solved, HydrologyPublicationTest::height, RUN, domain, UNITS, SAMPLED);
		int max = ORIGIN + (SIZE - 1) * SPACING;
		ArtifactKey rillKey = rills == null ? null : RillPlanArtifact.write(staging, domain, written.storedFormHash(), rills);
		var entry = new IslandEntryV3(0, domain, written.raster().fingerprint(), written.vectors().fingerprint(), written.storedFormHash(),
			ORIGIN, ORIGIN, SIZE, SIZE, SPACING, ORIGIN, ORIGIN, max, max, true, new long[] {0L}, rillKey);
		var manifest = WorldFluvialManifest.V3.create(SEED, INPUT, SETTINGS, new IslandEntryV3[] {entry});
		var serializer = manifestSerializer(manifest.key());
		staging.write(manifest.key(), manifest, serializer, CompressionCodec.DEFLATE);
		assertEquals(entry, staging.readRequired(manifest.key(), serializer).island(0));
		return new Staged(staging, written, manifest.key());
	}

	private static void assertReady(HydrologyArtifactStore live, Staged ready, HydrologyResult solved) throws IOException {
		var manifest = live.readRequired(ready.manifestKey(), manifestSerializer(ready.manifestKey()));
		assertEquals(READY_DOMAIN, manifest.island(0).domainId());
		assertEquals(ready.artifacts(), List.of(manifest.island(0).rasterKey(), manifest.island(0).vectorsKey()));
		StoredFormWriter.verify(live, ready.files(), solved, HydrologyPublicationTest::height, RUN, READY_DOMAIN, UNITS, SAMPLED);
	}

	private static StoredFormFiles.Written write(HydrologyArtifactStore stage, HydrologyResult solved, HydrologyScheduler scheduler,
		String domain) throws IOException {
		return StoredFormWriter.write(stage, SEED, INPUT, SETTINGS, domain, UNITS, SAMPLED, solved, scheduler, RUN);
	}

	private static WorldFluvialManifestSerializer.V3 manifestSerializer(ArtifactKey key) {
		return new WorldFluvialManifestSerializer.V3(key, SEED, INPUT, SETTINGS);
	}

	private static HydrologyArtifactStore store(Path root) throws IOException {
		return new HydrologyArtifactStore(root, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static TreeMap<Path, byte[]> snapshot(Path root) throws IOException {
		var bytes = new TreeMap<Path, byte[]>();
		try (var paths = Files.walk(root)) {
			for (Path path : paths.toList()) bytes.put(root.relativize(path), Files.isDirectory(path) ? null : Files.readAllBytes(path));
		}
		return bytes;
	}

	private static void assertSnapshot(Path root, TreeMap<Path, byte[]> expected) throws IOException {
		var actual = snapshot(root);
		assertEquals(expected.keySet(), actual.keySet());
		for (var entry : expected.entrySet()) assertArrayEquals(entry.getValue(), actual.get(entry.getKey()), entry.getKey().toString());
	}

	private static HydrologyResult solve() {
		float[] base = new float[SIZE * SIZE];
		float[] driver = new float[base.length];
		byte[] land = new byte[base.length];
		Arrays.fill(driver, 1.0f);
		for (int i = 0; i < base.length; i++) {
			base[i] = (float) height(ORIGIN + (i % SIZE) * SPACING, ORIGIN + (i / SIZE) * SPACING);
			land[i] = (byte) (base[i] > SEA_LEVEL ? 1 : 0);
		}
		var kinds = InputRules.nodeKinds(base, land, SEA_LEVEL);
		var owned = InputRules.ownership(kinds, SIZE, SIZE, InputRules.OWN_RING);
		var erosion = ErosionParameters.builder().set("seaLevel", "62").set("steps", "2").build();
		var network = new ChannelNetwork.Parameters().set("areaChannel", "1024");
		var solved = HydrologySolver.solve(new HydrologyInput(ORIGIN, ORIGIN, SPACING, SIZE, SIZE, SEA_LEVEL, base,
			kinds, owned, driver, driver, erosion, network, new ReadParameters(), null)).withCurrentStoredFormVersion();
		assertFalse(solved.empty);
		return solved;
	}

	private static double height(double x, double z) {
		return Math.max(58, SEA_LEVEL + (210 - Math.hypot(x + 140, z + 140)) * 0.25);
	}

	private record Staged(HydrologyArtifactStore store, StoredFormFiles.Written files, ArtifactKey manifestKey) {
		List<ArtifactKey> artifacts() {
			return List.of(files.raster(), files.vectors());
		}
	}
}
