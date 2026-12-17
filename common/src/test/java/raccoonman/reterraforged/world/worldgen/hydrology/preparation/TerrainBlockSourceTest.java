package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class TerrainBlockSourceTest {
	@Test
	void frameIsExactRowMajorWithinTheNearestNodeOwnershipMask(@TempDir Path scratch) {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try {
			var original = context.generator.getHeightmap();
			var columns = new AtomicInteger();
			var heightmap = new Heightmap((cell, x, z) -> {
				columns.incrementAndGet();
				cell.height = terrainHeight((int) x, (int) z);
			}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
				1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
			var lattice = new PreparationLattice(-13, 7, 4, 3, 3, true);
			byte land = HydrologyInput.LAND, ocean = HydrologyInput.OCEAN, outside = HydrologyInput.OUTSIDE;
			byte[] kinds = {land, outside, land, ocean, land, ocean, outside, land, land};
			byte[] owned = {1, 1, 0, 1, 1, 0, 1, 0, 1};
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9], new long[0], 5, 62.0F, 96);
			boolean[][] available = {{true, false, false}, {true, true, false}, {false, false, true}};
			// Start one block before each lattice origin. Halfway ties advance to the next node.
			int[] nearest = {-1, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, -1, -1, -1, -1, -1, -1};
			int edge = nearest.length, x0 = -14, z0 = 6;
			float[] frame = new float[edge * edge + 2];
			Arrays.fill(frame, -1.0F);
			List<Thread> workers = new ArrayList<>();
			var cancelled = new AtomicBoolean();
			var control = new SolveControl() {
				@Override public boolean cancelled() { return cancelled.get(); }
				@Override public void progress(String stage, double fraction) {}
			};
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 4, control, task -> {
				var thread = new Thread(task, "terrain-block-source-test");
				thread.setDaemon(true);
				workers.add(thread);
				return thread;
			}, options(scratch, false, Long.MAX_VALUE))) {
				assertEquals(0, columns.get(), "construction leaves all columns unsampled");
				assertThrows(IllegalArgumentException.class, () -> source.loadFrame(x0, z0, edge, new float[edge * edge - 1]));
				source.loadFrame(x0, z0, edge, frame);
				int frameColumns = columns.get();
				int finite = 0;
				for (int z = 0; z < edge; z++) {
					for (int x = 0; x < edge; x++) {
						int i = nearest[x], j = nearest[z];
						boolean present = i >= 0 && j >= 0 && available[j][i];
						if (present) finite++;
						float raw = present ? terrainHeight(x0 + x, z0 + z) * 96 : Float.NaN;
						int expected = Float.floatToRawIntBits(raw);
						assertEquals(expected, Float.floatToRawIntBits(frame[z * edge + x]), "frame at " + x + "," + z);
						assertEquals(expected, Float.floatToRawIntBits(source.height(x0 + x, z0 + z)), "point at " + x + "," + z);
					}
				}
				assertEquals(finite, frameColumns, "the frame samples only in-mask columns");
				assertEquals(-1.0F, frame[edge * edge]);
				assertEquals(-1.0F, frame[edge * edge + 1]);

				float[] first = frame.clone();
				int beforeRepeat = columns.get();
				Arrays.fill(frame, 123.0F);
				cancelled.set(true);
				assertThrows(CancellationException.class, () -> source.loadFrame(x0, z0, edge, frame));
				cancelled.set(false);
				source.loadFrame(x0, z0, edge, frame);
				assertEquals(beforeRepeat, columns.get(), "same frame needs no new terrain evaluations");
				for (int i = 0; i < edge * edge; i++) {
					assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(frame[i]));
				}
				assertEquals(123.0F, frame[edge * edge]);
				assertEquals(123.0F, frame[edge * edge + 1]);

				source.loadFrame(x0, z0, edge - 1, frame);
				assertTrue(columns.get() > beforeRepeat, "a different edge describes a different frame");
				int beforeSmallHit = columns.get();
				Arrays.fill(frame, 123.0F);
				source.loadFrame(x0, z0, edge - 1, frame);
				assertEquals(beforeSmallHit, columns.get(), "the smaller frame is also cached");
				assertEquals(123.0F, frame[(edge - 1) * (edge - 1)]);
				for (int z = 0; z < edge - 1; z++) {
					for (int x = 0; x < edge - 1; x++) {
						assertEquals(Float.floatToRawIntBits(first[z * edge + x]),
							Float.floatToRawIntBits(frame[z * (edge - 1) + x]));
					}
				}

				source.loadFrame(x0, z0, edge, frame);
				assertEquals(beforeSmallHit, columns.get(), "the smaller frame did not replace the larger one");
				for (int i = 0; i < edge * edge; i++) {
					assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(frame[i]));
				}
			}
			assertFalse(workers.isEmpty(), "multiple row bands use solve workers");
			assertFalse(workers.stream().anyMatch(Thread::isAlive), "closing drains all frame workers");
			int beforeNewSource = columns.get();
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 1, SolveControl.NONE, Thread::new)) {
				source.loadFrame(x0, z0, edge, frame);
				assertTrue(columns.get() > beforeNewSource, "a new solve has a fresh frame cache");
			}
		} finally {
			context.close();
		}
	}

	@Test
	void coastalPointAndFrameMatchFullTerrainHeights() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		preset.world().properties.shoreProfile = ShoreProfileMode.COASTAL;
		preset.world().properties.seabedMode = SeabedMode.UNCLAMPED;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -39796458, 3, 1, 2, null);
		try {
			var map = context.generator.getHeightmap();
			assertNotNull(map.coastalProfile());
			int x0 = 52796, z0 = -42692, edge = 11, units = map.levels().worldHeight;
			var lattice = new PreparationLattice(x0, z0, 4, 3, 3, true);
			byte[] kinds = new byte[9], owned = new byte[9];
			Arrays.fill(kinds, HydrologyInput.OCEAN);
			Arrays.fill(owned, (byte) 1);
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9],
				new long[0], 9, map.levels().water * units, units);
			float[] frame = new float[edge * edge];
			Cell full = new Cell();
			try (var source = new TerrainBlockSource(map, lattice, sampled, 4, SolveControl.NONE, Thread::new)) {
				source.loadFrame(x0, z0, edge, frame);
				for (int z = 0; z < edge; z++) {
					for (int x = 0; x < edge; x++) {
						float raw = Float.NaN;
						if (x < 10 && z < 10) {
							map.applyTerrain(full.reset(), x0 + x, z0 + z);
							raw = full.height * units;
						}
						int expected = Float.floatToRawIntBits(raw);
						assertEquals(expected, Float.floatToRawIntBits(frame[z * edge + x]));
						assertEquals(expected, Float.floatToRawIntBits(source.height(x0 + x, z0 + z)));
					}
				}
			}
		} finally {
			context.close();
		}
	}

	private static float terrainHeight(int x, int z) {
		return (120 + 3 * x - 5 * z) / 1024.0F;
	}

	@Test
	void savingAndReloadingAPresetPreservesItsCodecBytes() {
		var plain = TestContexts.preset();
		var encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, plain).getOrThrow();
		var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertEquals(encoded.toString(), Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow().toString());
		assertEquals(FluvialInputFingerprint.from(plain), FluvialInputFingerprint.from(decoded));
		assertEquals(CanonicalSettingsFingerprint.of(plain.fluvialErosion()),
			CanonicalSettingsFingerprint.of(decoded.fluvialErosion()));
	}

	@Test
	void prefetchReadsTheInstallationPerformanceConfig() throws IOException {
		Path file = PerformanceConfig.DEFAULT_FILE_PATH;
		Files.createDirectories(file.getParent());
		var identity = ArtifactFingerprint.hashUtf8("local-config-test");
		var reservations = new HeapReservations(AdmissionCollector.shared());
		Files.writeString(file, "threadCount=6\n");
		assertFalse(TerrainBlockSource.Options.configured(42, identity, reservations, () -> 0L).prefetch());
		try {
			Files.writeString(file, "threadCount=6\nprefetchExactHeights=true\n");
			assertTrue(TerrainBlockSource.Options.configured(42, identity, reservations, () -> 0L).prefetch());
		} finally {
			Files.writeString(file, "threadCount=6\nprefetchExactHeights=false\n");
		}
		assertFalse(TerrainBlockSource.Options.configured(42, identity, reservations, () -> 0L).prefetch());
	}

	@Test
	void oldPrefetchPresetKeyLoadsAndIsDroppedOnSave() {
		var codec = Preset.DIRECT_CODEC;
		var plain = TestContexts.preset().copy();
		plain.fluvialErosion().lakeAmount = 0.25;
		var baseline = codec.encodeStart(JsonOps.INSTANCE, plain).getOrThrow();
		var obsolete = baseline.deepCopy().getAsJsonObject();
		var fluvial = obsolete.getAsJsonObject("fluvialErosion");
		fluvial.addProperty("prefetchExactHeights", true);
		var decoded = codec.parse(JsonOps.INSTANCE, obsolete).getOrThrow();
		assertEquals(baseline, codec.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow());
		fluvial.addProperty("unrecognizedFluvialSetting", true);
		assertTrue(codec.parse(JsonOps.INSTANCE, obsolete).error().isPresent());
	}

	@Test
	void lowHeapUsesTheExactDemandPath(@TempDir Path dir) {
		try (var fixture = fixture(dir, 287L << 20, false)) {
			fixture.source.prefillFrames(0, 0, 8, 1, 1);
			assertEquals(0, fixture.samples.get(), "prefill must honor the heap margin");
			assertExact(fixture.source);
			assertEquals(81, fixture.samples.get());
		}
	}

	@Test
	void failedCacheReadRecomputesTheExactFrame(@TempDir Path dir) throws ReflectiveOperationException, IOException {
		try (var fixture = fixture(dir, Long.MAX_VALUE, false)) {
			fixture.source.prefillFrames(0, 0, 8, 1, 1);
			assertEquals(81, fixture.samples.get());
			assertExact(fixture.source);
			assertEquals(81, fixture.samples.get(), "the prefetched frame was used");
			var frames = TerrainBlockSource.class.getDeclaredField("frames");
			frames.setAccessible(true);
			var lease = TerrainFrameCache.class.getDeclaredField("lease");
			lease.setAccessible(true);
			((TerrainScratch.Lease) lease.get(frames.get(fixture.source))).file.truncate(0);
			assertExact(fixture.source);
			assertEquals(162, fixture.samples.get(), "short cached reads must trigger an exact resample");
		}
	}

	@Test
	void cancellationDuringPrefillClosesAttempt(@TempDir Path dir) throws IOException {
		try (var fixture = fixture(dir, Long.MAX_VALUE, true)) {
			assertThrows(CancellationException.class, () -> fixture.source.prefillFrames(0, 0, 8, 1, 1));
			assertTrue(fixture.samples.get() > 0, "cancellation arrived after sampling started");
		}
		try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
			assertFalse(files.iterator().hasNext(), "cancellation leaves no frame file or live attempt");
		}
	}

	@Test
	void liveCancellationStopsPrefillBeforeTheNextBandAndReleasesAttempt(@TempDir Path dir) throws IOException {
		try (var fixture = fixture(dir, Long.MAX_VALUE, true)) {
			assertThrows(CancellationException.class, () -> fixture.source.prefillFrames(0, 0, 8, 1, 1));
			int samples = fixture.samples.get();
			assertTrue(samples > 0 && samples <= 8 * 9, "the cancelled request never samples a second band");
			try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
				assertFalse(files.iterator().hasNext(), "prefill releases its attempt before returning cancellation");
			}
		}
	}

	private static void assertExact(TerrainBlockSource source) {
		float[] frame = new float[81];
		source.loadFrame(0, 0, 9, frame);
		for (int z = 0; z < 9; z++) {
			for (int x = 0; x < 9; x++) {
				assertEquals(Float.floatToRawIntBits(96 * terrainHeight(x, z)), Float.floatToRawIntBits(frame[z * 9 + x]),
					"fallback height bits");
			}
		}
	}

	private static TerrainBlockSource.Options options(Path dir, boolean prefetch, long heap) {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("frame-test"), ignored -> 32L << 30);
		return new TerrainBlockSource.Options(scratch, prefetch, new HeapReservations(AdmissionCollector.shared()), () -> heap);
	}

	private static Fixture fixture(Path dir, long heap, boolean cancelDuringSample) {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var original = context.generator.getHeightmap();
		var samples = new AtomicInteger();
		var cancelled = new AtomicBoolean();
		var map = new Heightmap((cell, x, z) -> {
			samples.incrementAndGet();
			if (cancelDuringSample) cancelled.set(true);
			cell.height = terrainHeight((int) x, (int) z);
		}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
			1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
		var lattice = new PreparationLattice(0, 0, 4, 3, 3, true);
		byte[] kinds = new byte[9], owned = new byte[9];
		Arrays.fill(kinds, HydrologyInput.LAND);
		Arrays.fill(owned, (byte) 1);
		var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9], new long[0], 9, 62.0F, 96);
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, cancelled::get);
		var control = new SolveControlAdapter(cancelled::get, (stage, fraction) -> {}).controlled(work);
		var threads = SharedRowBatches.factory(control, Thread::new);
		return new Fixture(context, new TerrainBlockSource(map, lattice, sampled, 4, control, threads,
			options(dir, true, heap)), samples);
	}

	private record Fixture(GeneratorContext context, TerrainBlockSource source, AtomicInteger samples) implements AutoCloseable {
		@Override public void close() {
			try {
				this.source.close();
			} finally {
				this.context.close();
			}
		}
	}
}
