package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ExactProfileAssemblyTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RelictMouthTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PackedBlockFactsTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class NativePublicationSurveyTest {
	private static final String MEMORY = "rtf.fluvial.memoryMetrics";
	private static final String PUBLICATION = "rtf.fluvial.publicationMetrics";
	private String previousMemory, previousPublication;

	@BeforeEach
	void enableSurveyMetrics() {
		previousMemory = System.setProperty(MEMORY, "true");
		previousPublication = System.setProperty(PUBLICATION, "false");
	}

	@AfterEach
	void restoreMetrics() {
		if (previousMemory == null) System.clearProperty(MEMORY);
		else System.setProperty(MEMORY, previousMemory);
		if (previousPublication == null) System.clearProperty(PUBLICATION);
		else System.setProperty(PUBLICATION, previousPublication);
	}

	private static final Size SIZE = Size.blocks(1, 1);
	private static final Source SOURCE = new Source() {
		@Override public Site exactSample(int x, int z) {
			return new Site(x, z, new Sample(1, 1), x == 9 ? Kind.FOREIGN : Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
		}
		@Override public Coverage coverage(Bounds b) { return new Coverage(b.area(), 0, 0, 0); }
		@Override public Crossing crossing(Leaf a, Leaf b) { throw new AssertionError(); }
	};

	private static float raw(int x, int z) { return x == 0 && z == 0 ? -0f : x * 1.25f + z / 8f; }

	@Test @ResourceLock(Resources.SYSTEM_ERR)
	void demandSeparatesPrefetchLookupAndScalarGeneration() {
		var saved = System.err;
		var output = new java.io.ByteArrayOutputStream();
		System.setErr(new java.io.PrintStream(output));
		var times = new PublicationCounters();
		times.stage("GENERATE");
		try (var trace = new ExactDemand(BlockCompositionAssembly.Lease.none(), "FINAL", SIZE, times)) {
			int id = trace.render(-1, 2, 3000);
			times.stage("MEASURE");
			trace.cached(id, -1, 65, true, PublicationCounters.cpu());
			times.stage("SAFETY");
			trace.scalar(100, 31, true, true, PublicationCounters.cpu());
		} finally {
			System.setErr(saved);
		}
		String log = output.toString(java.nio.charset.StandardCharsets.UTF_8);
		assertTrue(log.contains("FINAL GENERATE render 1 -1 2 3000"));
		assertTrue(log.contains("FINAL MEASURE height 1 -1 65 "));
		assertTrue(log.contains("FINAL SAFETY scalar 2 "));
		assertTrue(log.contains("FINAL SAFETY first 0 100 31 0"));
	}

	@Test void shoreSeedsShareExactTilesAndOnlyOrderedReadsRaiseWorkerFailures() {
		var generated = new AtomicInteger();
		try (var rows = new RowParallel(2);
		     var scan = new NativePublicationSurvey(SIZE, 256, SOURCE, box -> true, rows, SolveControl.NONE,
				ignored -> true, 8192, () -> (page, check) -> {
					generated.incrementAndGet();
					if (page.x == -1) throw new IllegalArgumentException("late tile");
					for (int i = 0; i < page.values.length; i++) page.values[i] = raw(i % SIZE.size(), i / SIZE.size());
				}, (x, z) -> 11)) {
			var shore = scan.shoreline();
			shore.seed(0, 0, 63);
			shore.seed(2, 1, 63);
			shore.seed(-1, 2, 63);
			shore.renderSeeds();
			assertEquals(2, generated.get());
			assertEquals(-0.0, shore.height(0, 0));
			assertEquals(256.0 * raw(1, 3), shore.height(1, 3));
			assertTrue(Double.isNaN(shore.height(9, 0)));
			assertEquals(11, shore.height(64, 1));
			assertThrows(IllegalArgumentException.class, () -> shore.height(-1, 2));
		}
	}

	@Test
	void publicationProgressCountsOnlyFinishedTileBatchesOnTheCoordinator() {
		var events = new ArrayList<Double>();
		var finished = new AtomicInteger();
		var owner = Thread.currentThread();
		var control = new SolveControlAdapter(() -> false, (stage, fraction) -> {
			assertSame(owner, Thread.currentThread());
			if (fraction > 0.82 && fraction <= 0.91) assertEquals((820 + 90 * finished.get() / 8) / 1000.0, fraction);
			events.add(fraction);
		}).controlled(new PreparationWork() {
			@Override public boolean reportNativeProgress() { return true; }
			@Override public int checkpoint(boolean await) { return 2; }
			@Override public boolean cancelled() { return false; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		});
		control.progress("stored form", 1);
		control.progress("drainage joins", 1);
		try (var rows = new RowParallel(2);
		     var scan = new NativePublicationSurvey(SIZE, 256, SOURCE, box -> true, rows, control,
				ignored -> true, 8192, () -> (page, check) -> finished.incrementAndGet(), (x, z) -> 0)) {
			for (int i = 0; i < 8; i++) scan.request(32 * i + 8, 8);
			scan.prepare();
			scan.stage("MEASURE");
		}
		assertEquals(8, finished.get());
		assertTrue(events.contains(0.865));
		assertEquals(0.91, events.getLast());
		control.finishSolve();
		assertEquals(1.0, events.getLast());
	}

	@Test
	void batchedProgressFollowsConsumedCandidatesAndDoesNotRestartOnReplay() {
		System.setProperty(MEMORY, "false");
		var events = new ArrayList<Double>();
		var control = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(fraction)).controlled(new PreparationWork() {
			@Override public boolean reportNativeProgress() { return true; }
			@Override public int checkpoint(boolean await) { return 1; }
			@Override public boolean cancelled() { return false; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		});
		control.progress("stored form", 1);
		control.progress("drainage joins", 1);
		var memory = new PublicationMemory() {
			@Override public long surveyLimit() { return 4_400_000L; }
			@Override public boolean reserve(long bytes) { return true; }
		};
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, control, memory,
				4096, () -> (page, check) -> {}, (x, z) -> fail("scalar read"))) {
			scan.stage("PLAN");
			var coords = new int[5120];
			for (int i = 0; i < 2560; i++) {
				coords[2 * i] = (i % 256) * 32 + 4;
				coords[2 * i + 1] = 4;
				scan.request(coords[2 * i], 4);
			}
			scan.prepare();
			assertTrue(scan.batchProfiles());
			for (var stage : java.util.List.of("MEASURE", "REPLAY")) {
				scan.stage(stage);
				for (int i = 0; i < coords.length; i += 2048) {
					int[] batch = java.util.Arrays.copyOfRange(coords, i, Math.min(coords.length, i + 2048));
					double before = events.getLast();
					scan.materialBatch(batch, batch.length, () -> {
						for (int j = 0; j < batch.length; j += 2) scan.height(batch[j], 4);
						assertEquals(before, events.getLast());
					});
				}
				if (stage.equals("MEASURE")) scan.stage("RESOLVE");
			}
			scan.stage("COMPOSE");
			assertEquals(java.util.List.of(.5, .75, .820, .856, .892, .910, .913, .960), events);
			double[] visible = events.stream().skip(2).mapToDouble(FullModeProgress::publicationFraction).toArray();
			assertArrayEquals(new double[]{.3664, .49312, .61984, .6832, .69376, .8592}, visible, 1e-12);
		}
	}

	@Test
	void sparseColumnsAcrossNegativeSeamsPreserveBitsAndCertifiedAprons() {
		var coordinator = Thread.currentThread();
		var generations = new AtomicInteger();
		var scalar = new AtomicInteger();
		try (var rows = new RowParallel(4);
		     var scan = new NativePublicationSurvey(SIZE, 256, SOURCE, bounds -> {
				assertSame(coordinator, Thread.currentThread());
				assertEquals(64, bounds.x1() - bounds.x0());
				return bounds.x0() < 16;
			}, rows, SolveControl.NONE, ignored -> true, 8192, () -> (page, check) -> {
				assertNotSame(coordinator, Thread.currentThread());
				generations.incrementAndGet();
				page.allFinite = page.x >= 0;
				for (int slot = 0; slot < 1024; slot++) {
					int at = page.find(slot);
					if (at >= 0) page.values[at] = raw(page.x * 32 + slot % 32, page.z * 32 + slot / 32);
				}
			}, (x, z) -> {
				scalar.incrementAndGet();
				if (x == -11 && z == 11) throw new Refusal(Reason.MISSING_SURFACE, "nonfinite");
				return raw(x, z) * 256.0;
			})) {
			scan.request(-1, -1);
			scan.request(0, 0);
			scan.request(0, 0);
			scan.request(35, 8);
			scan.request(9, 9);
			scan.prepare();
			assertEquals(4, generations.get());
			for (int[] p : new int[][]{{0,0},{-1,-1},{-2,-1},{0,-1},{-1,0},{0,1},{1,0},{8,9}}) {
				assertEquals(Double.doubleToRawLongBits(raw(p[0], p[1]) * 256.0), Double.doubleToRawLongBits(scan.height(p[0], p[1])));
			}
			assertTrue(Double.isNaN(scan.height(35, 8)));
			assertTrue(Double.isNaN(scan.height(9, 9)));
			assertTrue(scan.finiteHeight(11, 11));
			assertFalse(scan.finiteHeight(9, 11));
			assertFalse(scan.finiteHeight(35, 8));
			assertEquals(0, scalar.get());
			assertThrows(Refusal.class, () -> scan.finiteHeight(-11, 11));
			assertEquals(1, scalar.get());
			assertEquals(raw(11, 11) * 256.0, scan.height(11, 11));
			assertEquals(2, scalar.get());
		}
	}

	@Test
	void dryPagesReuseTheGrantWithoutChangingPreparedRiverSlots() {
		var grants = new AtomicInteger();
		var renders = new AtomicInteger();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, bounds -> true, rows, SolveControl.NONE,
				bytes -> grants.incrementAndGet() == 1, 4096, () -> (page, check) -> {
					renders.incrementAndGet();
					for (int slot = 0; slot < 1024; slot++) {
						int at = page.find(slot);
						if (at >= 0) page.values[at] = raw(page.x * 32 + slot % 32, page.z * 32 + slot / 32);
					}
				}, (x, z) -> fail("unexpected scalar read at " + x + "," + z))) {
			scan.request(12, 12);
			scan.prepare();
			assertTrue(scan.reserve((1L << 20) - 8192));
			for (int x : new int[]{4, 40, 72}) {
				scan.materialBatch(new int[]{12, 12, x, 4}, 4, () -> {
					assertEquals(raw(12, 12), scan.height(12, 12));
					assertEquals(raw(x, 4), scan.height(x, 4));
				});
			}
			assertEquals(raw(12, 12), scan.height(12, 12));
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(4, renders.get(), "the first dry tile also has sparse river slots");
			assertEquals(4, metrics.get("generated").getAsInt());
			assertEquals(4, metrics.get("pageAllocations").getAsInt());
			assertEquals(3, metrics.get("distinctTiles").getAsInt());
			assertEquals(1, grants.get(), "each dry batch returns its page and worker budget");
		}
	}

	@Test
	void consecutiveDryBatchesUseOneCompleteTileWithinTheOriginalGrant() {
		var size = Size.blocks(3, 1);
		var renders = new AtomicInteger();
		var grants = new AtomicInteger();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(size, 256, SOURCE, b -> true, rows, SolveControl.NONE,
				bytes -> {
					assertEquals(1L << 20, bytes);
					return grants.incrementAndGet() == 1;
				}, 4096, () -> (page, check) -> {
					renders.incrementAndGet();
					for (int slot = 0; slot < 128 * 128; slot++) {
						int index = page.find(slot);
						if (index >= 0) page.values[index] = raw(slot % 128, slot / 128);
					}
				}, (x, z) -> fail("unexpected scalar read"))) {
			scan.stage("DRY_MATERIAL");
			assertTrue(scan.reserveMaterial(8208));
			int[] coords = new int[2048];
			for (int start : new int[]{8, 24, 40}) readDryStrip(scan, coords, start);
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(1, renders.get());
			assertEquals(1, grants.get());
			assertEquals(1L << 20, metrics.get("reservedBytes").getAsLong());
			assertEquals(768 + 3840 + 64 + 128 * 128 * 4, metrics.get("dryPagePeakBytes").getAsLong());
			assertEquals(1, metrics.get("generated").getAsInt());
		}
	}

	private static final NativeAdaptivePlacementBase.Layout NATIVE = new NativeAdaptivePlacementBase.Layout(3, 2, 2);

	private static final class ExactGrant implements PublicationMemory {
		final NativePublicationSurvey.LaneBudget lane;
		final long limit;
		int requests, renders, scalarReads;
		long granted, payload;

		ExactGrant() {
			TestContexts.bootstrapMinecraft();
			var preset = TestContexts.preset();
			preset.filters().erosion.dropletsPerChunk = 4;
			var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
			try {
				lane = NativePublicationSurvey.nativeLane(terrain, NATIVE);
				assertEquals(192L * 192 * (192 + 512) + 4096, lane.totalBytes() - lane.cacheBytes());
				assertEquals(1L << 20, lane.cacheBytes());
				// One coordinate buffer, one sparse page and directory, one native lane.
				limit = 8208 + 9408 + lane.totalBytes();
			} finally {
				terrain.close();
			}
		}

		@Override public boolean reserve(long bytes) {
			requests++;
			if (granted + bytes > limit) return false;
			granted += bytes;
			return true;
		}

		@Override public void retainedPages(long bytes) { payload = bytes; }

		NativePublicationSurvey survey(RowParallel rows) {
			return new NativePublicationSurvey(NATIVE.blocks(), 256, SOURCE, b -> true, rows, SolveControl.NONE,
				this, lane, () -> (page, check) -> {
					renders++;
					for (int slot = 0; slot < 128 * 128; slot++) {
						int index = page.find(slot);
						if (index >= 0) page.values[index] = raw(page.x * 128 + slot % 128, page.z * 128 + slot / 128);
					}
				}, (x, z) -> {
					scalarReads++;
					return raw(x, z) * 256.0;
				});
		}
	}

	private static void readDryStrip(NativePublicationSurvey scan, int[] coordinates, int start) {
		for (int i = 0; i < 1024; i++) {
			coordinates[2 * i] = 16 + i % 64;
			coordinates[2 * i + 1] = start + i / 64;
		}
		scan.materialBatch(coordinates, coordinates.length, () -> {
			for (int i = 0; i < coordinates.length; i += 2) {
				int x = coordinates[i], z = coordinates[i + 1];
				assertEquals(Double.doubleToRawLongBits(raw(x, z) * 256.0), Double.doubleToRawLongBits(scan.height(x, z)));
			}
			assertEquals(raw(15, start) * 256.0, scan.height(15, start));
		});
	}

	@Test
	void consecutiveDryBatchesReuseTileWithExactNativeLaneGrant() {
		var grant = new ExactGrant();
		try (var rows = new RowParallel(1); var scan = grant.survey(rows)) {
			scan.stage("DRY_MATERIAL");
			assertTrue(scan.reserveMaterial(8208));
			int[] coordinates = new int[2048];
			readDryStrip(scan, coordinates, 8);
			readDryStrip(scan, coordinates, 24);
			assertEquals(1, grant.renders);
			assertEquals(2, grant.requests);
			assertEquals(grant.limit, grant.granted);
			assertEquals(0, grant.scalarReads);
			assertEquals(70208, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("dryPagePeakBytes").getAsLong());

			// Only the west neighbour still uses the old page.
			coordinates[0] = 128;
			coordinates[1] = 24;
			scan.materialBatch(coordinates, 2, () -> {
				assertEquals(raw(127, 24) * 256.0, scan.height(127, 24));
				assertEquals(raw(128, 24) * 256.0, scan.height(128, 24));
			});
			assertEquals(2, grant.renders);
			assertEquals(2, grant.requests);
			assertEquals(0, grant.scalarReads);
		}
	}

	@Test
	void disjointDryBatchEvictsOldTileBeforeAdmission() {
		var grant = new ExactGrant();
		try (var rows = new RowParallel(1); var scan = grant.survey(rows)) {
			scan.stage("DRY_MATERIAL");
			assertTrue(scan.reserveMaterial(8208));
			int[] coordinates = new int[2048];
			readDryStrip(scan, coordinates, 8);
			// The 256 disjoint pages leave 52,544 bytes for the lane's cache, less than the old 69,440-byte tile.
			for (int i = 0; i < 256; i++) {
				coordinates[2 * i] = (i + 1) * 128 + 16;
				coordinates[2 * i + 1] = 8;
			}
			scan.materialBatch(coordinates, 512, () -> {
				for (int i = 0; i < 256; i++) {
					int x = coordinates[2 * i];
					assertEquals(raw(x, 8) * 256.0, scan.height(x, 8));
				}
			});
			assertEquals(2, grant.requests);
			assertEquals(257, grant.renders);
			assertEquals(0, grant.scalarReads);
			assertEquals(grant.limit, grant.granted);
			assertEquals(768 + 256 * (3840 + 64 + 5 * 4),
				JsonParser.parseString(scan.metrics()).getAsJsonObject().get("dryPagePeakBytes").getAsLong());
		}
	}

	@Test
	void repeatedDisjointDryBatchesDiscardOnlyTheIndexBeforeFundingTheFirstLane() {
		var grant = new ExactGrant();
		try (var rows = new RowParallel(1); var scan = grant.survey(rows)) {
			scan.stage("DRY_MATERIAL");
			scan.retainedMaterial(73);
			assertTrue(scan.reserveMaterial(8208));
			int[] coordinates = new int[2048];
			readDryStrip(scan, coordinates, 8);
			assertEquals(73L + 12L * 256 + 4L * 128 * 128, grant.payload);
			for (int batch = 1; batch <= 4; batch++) {
				for (int i = 0; i < 256; i++) {
					coordinates[2 * i] = ((batch - 1) * 256 + i + 1) * 128 + 16;
					coordinates[2 * i + 1] = 8;
				}
				scan.materialBatch(coordinates, 512, () -> {
					assertEquals(73L + 256L * (12 * 256 + 5 * 4), grant.payload);
					for (int i = 0; i < 256; i++) {
						int x = coordinates[2 * i];
						assertEquals(raw(x, 8) * 256.0, scan.height(x, 8));
					}
				});
				// 52,672 bytes remain for the first lane. The third batch inherits
				// 65,664 bytes of keys, while its own keys still belong to live pages.
				var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
				assertEquals(batch >= 3, metrics.get("incompleteDistinctCount").getAsBoolean());
				assertEquals(batch < 3 ? 128L * (1 + 256 * batch) : 0L, metrics.get("dryIndexBytes").getAsLong());
				assertEquals(73, grant.payload);
				assertEquals(2, grant.requests);
				assertEquals(grant.limit, grant.granted);
			}
			assertEquals(1025, grant.renders);
			assertEquals(0, grant.scalarReads);
			assertTrue(scan.reserve(grant.limit - 8208));
			assertEquals(2, grant.requests);
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(1));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void unplannedTileStatisticsCannotDisplaceTheMaterialBuffer(boolean report) {
		System.setProperty(PUBLICATION, Boolean.toString(report));
		var requests = new AtomicInteger();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE,
				bytes -> requests.incrementAndGet() == 1, 4096, () -> fail("no planning"), NativePublicationSurveyTest::raw)) {
			assertTrue(scan.reserve((1L << 20) - 8208));
			assertEquals(raw(12, 12), scan.height(12, 12));
			assertEquals(raw(13, 12), scan.height(13, 12));
			var before = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(report ? 1 : 0, before.get("distinctTiles").getAsInt());
			assertEquals(!report, before.get("incompleteDistinctCount").getAsBoolean());
			assertEquals(0, before.get("pageAllocations").getAsInt());
			assertTrue(scan.reserveMaterial(8208));
			assertEquals(1, requests.get());
			var after = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertTrue(after.get("incompleteDistinctCount").getAsBoolean());
			assertEquals(1L << 20, after.get("reservedBytes").getAsLong());
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(1));
		}
	}

	@Test
	void closeDropsTheDistinctIndexBeforeHandoffAndPreservesCompletedCounts() {
		System.setProperty(PUBLICATION, "true");
		var owner = new AtomicReference<NativePublicationSurvey>();
		var handoffs = new ArrayList<Long>();
		var memory = new PublicationMemory() {
			@Override public boolean reserve(long bytes) {
				assertEquals(1L << 20, bytes);
				return true;
			}
			@Override public void handoff(long material, java.util.function.BooleanSupplier cancelled) {
				handoffs.add(material);
				if (material == 0) assertFalse(owner.get().tracksDistinctTiles(), "index still reachable at exit admission");
			}
		};
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE,
				memory, 4096, () -> fail("no planning"), NativePublicationSurveyTest::raw)) {
			owner.set(scan);
			scan.retainedMaterial(73);
			assertTrue(scan.reserve(1));
			for (int i = 0; i < 4096; i++) scan.height(i * SIZE.size() + 12, 12);
			assertTrue(scan.tracksDistinctTiles());
			assertEquals(4096, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("distinctTiles").getAsInt());
		}
		assertEquals(java.util.List.of(73L, 0L), handoffs);
		var metrics = JsonParser.parseString(owner.get().metrics()).getAsJsonObject();
		assertEquals(4096, metrics.get("distinctTiles").getAsInt());
		assertEquals(4096, metrics.getAsJsonObject("stages").getAsJsonObject("START").get("distinctTiles").getAsInt());
		assertFalse(metrics.get("incompleteDistinctCount").getAsBoolean());
	}

	@Test
	void retainingACompleteTailTakesPriorityOverThePreviousDistinctCount() {
		var requests = new AtomicInteger();
		var renders = new AtomicInteger();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE,
				bytes -> requests.incrementAndGet() == 1, 4096, () -> (page, check) -> renders.incrementAndGet(),
				(x, z) -> fail("the complete tile should be reused"))) {
			long full = 768 + 768 + 12 * 16 + 64 + 4 * 1024 + 4096;
			assertTrue(scan.reserve((1L << 20) - full));
			for (int x : new int[]{4, 40, 48}) {
				scan.materialBatch(new int[]{x, 4}, 2, () -> assertEquals(0.0, scan.height(x, 4)));
			}
			assertEquals(2, renders.get());
			assertEquals(1, requests.get());
			assertTrue(JsonParser.parseString(scan.metrics()).getAsJsonObject().get("incompleteDistinctCount").getAsBoolean());
		}
	}

	@Test
	void reallocatedDryPagesCountOncePerTileAndKeepReplaySeparate() {
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE,
				bytes -> true, 4096, () -> (page, check) -> {}, (x, z) -> fail("unexpected scalar read"))) {
			scan.stage("MEASURE");
			assertTrue(scan.reserve(24576));
			scan.stage("DRY_MATERIAL");
			assertTrue(scan.reserveMaterial(8208));
			for (int x : new int[]{4, 40, 4}) {
				scan.materialBatch(new int[]{x, 4}, 2, () -> assertEquals(0.0, scan.height(x, 4)));
			}
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			var dry = metrics.getAsJsonObject("stages").getAsJsonObject("DRY_MATERIAL");
			assertEquals(3, dry.get("pageAllocations").getAsInt());
			assertEquals(2, dry.get("distinctTiles").getAsInt());
			assertEquals(2, metrics.get("distinctTiles").getAsInt());
			assertEquals(24576, metrics.get("replayBytes").getAsLong());
			assertEquals(8208, metrics.get("dryBufferBytes").getAsLong());
		}
	}

	static final Source OWNED = new Source() {
		@Override public Coverage coverage(Bounds b) { return new Coverage(b.area(), 0, 0, 0); }
		@Override public Site exactSample(int x, int z) {
			return new Site(x, z, new Sample(1, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
		}
		@Override public Crossing crossing(Leaf a, Leaf b) { throw new AssertionError(); }
	};

	@Test
	void failedSecondEditPageReleasesSettlementAtSurveyClose() {
		class Memory implements BlockCompositionAssembly.Lease, PublicationMemory {
			final IslandParts parts = new IslandParts((name, capacity, live) -> {});
			final CancellationException refusal = new CancellationException("second edit page");
			int pages;
			boolean released;
			@Override public boolean reserve(long bytes) { return true; }
			@Override public void reserveRequired(String name, long bytes) {
				if (name.equals("block-edits") && bytes == 262_272 && ++pages == 2) {
					assertTrue(parts.bytes("relict-rows") > 0);
					assertTrue(parts.bytes("block-edits") >= bytes);
					assertEquals(0, parts.bytes("mouth-stations"));
					throw refusal;
				}
				parts.reserveRequired(name, bytes);
			}
			@Override public void allocated(String name, long bytes) { parts.allocated(name, bytes); }
			@Override public void retire(String name, long bytes) { parts.retire(name, bytes); }
			@Override public void release() {
				assertEquals(0, parts.bytes());
				assertEquals(0, parts.live());
				released = true;
			}
		}
		var memory = new Memory();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, OWNED, b -> true, rows, SolveControl.NONE,
				memory, 4096, () -> (page, check) -> java.util.Arrays.fill(page.values, 96), (x, z) -> 96)) {
			var failure = assertThrows(CancellationException.class, () -> RelictMouthTest.compileOpenBranch(scan));
			assertSame(memory.refusal, failure);
			assertEquals(0, failure.getSuppressed().length);
			assertEquals(208, memory.parts.bytes("block-settlement"));
			assertEquals(208, memory.parts.bytes());
		}
		assertTrue(memory.released);
	}

	@Test
	void emptyLiftSlotsStayReservedUntilReturnedToTheIsland() {
		class Memory implements BlockCompositionAssembly.Lease, PublicationMemory {
			final IslandParts parts = new IslandParts((name, capacity, live) -> {});
			final List<Long> groups = new ArrayList<>();
			@Override public boolean reserve(long bytes) { return true; }
			@Override public void reserveRequired(String name, long bytes) { parts.reserveRequired(name, bytes); }
			@Override public void allocated(String name, long bytes) {
				if (name.equals("lift-groups")) groups.add(bytes);
				parts.allocated(name, bytes);
			}
			@Override public void retire(String name, long bytes) { parts.retire(name, bytes); }
		}
		var memory = new Memory();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(Size.make(8, 0), 1, OWNED, b -> true, rows, SolveControl.NONE,
				memory, 4096, () -> (page, check) -> {
					for (int slot = 0; slot < 64; slot++) {
						int at = page.find(slot);
						if (at >= 0) page.values[at] = riverHeight(page.x * 8 + slot % 8, page.z * 8 + slot / 8);
					}
				}, NativePublicationSurveyTest::riverHeight)) {
			ExactProfileAssemblyTest.twoRows(scan);
			assertEquals(128L, memory.groups.getFirst());
			assertEquals(0, memory.parts.bytes("lift-groups"));
		}
		assertEquals(0, memory.parts.bytes());
		assertEquals(0, memory.parts.live());
	}

	@Test
	void twoRowsOfEditsInSeventeenTilesLoadEachTileOnce() {
		var expected = ExactProfileAssemblyTest.twoRows(NativePublicationSurveyTest::riverHeight).facts().columns();
		for (int z : new int[]{1, 2}) {
			var tiles = expected.stream().filter(c -> c.z() == z && c.wet() == Round6Contracts.WetKind.RIVER)
				.map(c -> Math.floorDiv(c.x(), 8)).distinct().toList();
			assertEquals(java.util.stream.IntStream.rangeClosed(-8, 8).boxed().toList(), tiles);
		}
		var memory = new PublicationMemory() {
			@Override public long surveyLimit() { return 3_750_000L; }
			@Override public boolean reserve(long bytes) { return true; }
		};
		var full = new AtomicInteger();
		var renders = new AtomicInteger();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(Size.make(8, 0), 1, OWNED, b -> true, rows, SolveControl.NONE,
				memory, 4096, () -> (page, check) -> {
					renders.incrementAndGet();
					if (page.values.length == 64) full.incrementAndGet();
					for (int slot = 0; slot < 64; slot++) {
						int at = page.find(slot);
						if (at >= 0) page.values[at] = riverHeight(page.x * 8 + slot % 8, page.z * 8 + slot / 8);
					}
				}, (x, z) -> fail("scalar read"))) {
			// Cross the planning threshold before the fixture. The profile tail is not a lookup.
			for (int i = 0; i < 256; i++) scan.request(1000 + 8 * i, 1);
			assertTrue(scan.batchProfiles());
			var actual = ExactProfileAssemblyTest.twoRows(scan).facts().columns();
			assertEquals(expected, actual);
			int composeLoads = JsonParser.parseString(scan.metrics()).getAsJsonObject().get("lookupLoads").getAsInt();
			int profileAndCompose = full.get();
			int before = renders.get();
			// A section needs no height for its material. The same columns as edits do.
			var edits = actual.stream().filter(c -> c.wet() == Round6Contracts.WetKind.RIVER)
				.map(c -> new BlockFacts.Column(c.x(), c.z(), c.solidTopY(), c.waterTopY(), c.wet(), c.material(), c.materialDepth(),
					c.materialSource(), c.bareBedrock(), c.geometrySource(), c.section(), c.faces(), c.layers())).toList();
			scan.materialColumns(edits);
			scan.stage("MATERIAL");
			for (var column : edits) {
				int x = column.x(), z = column.z();
				assertEquals(riverHeight(x, z), scan.height(x, z));
				assertEquals(riverHeight(x, z == 1 ? 0 : 3), scan.height(x, z == 1 ? 0 : 3));
			}
			int total = JsonParser.parseString(scan.metrics()).getAsJsonObject().get("lookupLoads").getAsInt();
			assertAll(
				() -> assertEquals(0, composeLoads, "compose loads"),
				() -> assertEquals(0, profileAndCompose - 1, "full renders excluding the promoted profile tail"),
				() -> assertEquals(17, total - composeLoads, "material loads"),
				() -> assertEquals(17, renders.get() - before, "all material renders"),
				() -> assertEquals(16, full.get() - profileAndCompose, "full material renders"));
			scan.stage("SETTLE");
		}
	}

	private static float riverHeight(int x, int z) {
		return 96 + x / 32f + z / 8f;
	}

	@Test
	void fullPlanChargesUniqueHeightsAndKeepsTheExactBoundary() {
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		long tile = 64L * 64 * 704 + 16L * 32 * 32 * 4;
		long pages = 100L * (768 + 16 * 12 + 64 + 5 * 4);
		long exact = NativePublicationSurvey.boundedBytes(layout, tile, false) - 12_800 - 768 - 16 * (1024 + 4096) + pages;
		for (long limit : new long[]{exact, exact - 1}) {
			var memory = new PublicationMemory() {
				long granted;
				@Override public long surveyLimit() { return limit; }
				@Override public boolean reserve(long bytes) {
					assertTrue((granted += bytes) <= limit);
					return true;
				}
			};
			try (var rows = new RowParallel(1);
			     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE,
					memory, NativePublicationSurvey.nativeLane(tile, layout), () -> (page, check) -> {},
					(x, z) -> fail("unexpected scalar read"))) {
				for (int i = 0; i < 100; i++) {
					scan.request(i * 32 + 12, 12);
					scan.request(i * 32 + 12, 12);
				}
				scan.prepare();
				assertEquals(limit < exact, scan.batchProfiles());
				var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
				assertEquals(limit < exact ? 0 : pages, metrics.get("permanentPageBytes").getAsLong());
			}
		}
	}

	@Test
	void finiteHitProtectsTheOldestOfSixteenTiles() {
		var loads = new AtomicInteger();
		var memory = new PublicationMemory() {
			@Override public long surveyLimit() { return 4_400_000L; }
			@Override public boolean reserve(long bytes) { return true; }
		};
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE, memory,
				4096, () -> (page, check) -> {
					loads.incrementAndGet();
					page.allFinite = true;
				}, (x, z) -> fail("scalar read"))) {
			for (int i = 0; i < 256; i++) scan.request(32 * i, 4);
			scan.prepare();
			assertTrue(scan.batchProfiles());
			scan.stage("RESOLVE");
			for (int i = 0; i < 16; i++) scan.height(32 * i, 4);
			assertTrue(scan.finiteHeight(0, 4));
			scan.height(32 * 16, 4);
			scan.height(0, 4);
			assertEquals(17, loads.get());
			assertEquals(17, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("lookupLoads").getAsInt());
		}
	}

	@Test
	void boundedHeightPlanKeepsTheFirstRendererMandatory() {
		var limit = new PublicationMemory() {
			@Override public long surveyLimit() { return NativePublicationSurvey.boundedBytes(NATIVE, 4L << 20, false); }
			@Override public boolean reserve(long bytes) { return bytes == (1L << 20); }
		};
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(NATIVE.blocks(), 1, SOURCE, b -> true, rows, SolveControl.NONE,
				limit, NativePublicationSurvey.nativeLane(4L << 20, NATIVE),
				() -> fail("unfunded renderer"), (x, z) -> fail("unexpected scalar read"))) {
			for (int i = 0; i < 320; i++) scan.request(i * 128 + 16, 8);
			scan.prepare();
			assertTrue(scan.batchProfiles());
			assertThrows(IllegalStateException.class, () -> scan.materialBatch(new int[]{12, 12}, 2, () -> fail("no renderer")));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void materialFileIsReleasedOnCloseAndOnRecheckFailure(boolean failRecheck, @TempDir Path dir) throws IOException {
		var failure = new IOException("disk recheck");
		var readings = new AtomicInteger();
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("material release"), ignored -> {
			if (readings.incrementAndGet() == 2 && failRecheck) throw failure;
			return 32L << 30;
		});
		if (failRecheck) {
			assertSame(failure, assertThrows(IOException.class,
				() -> NativePublicationSurvey.MaterialReservation.reserve(scratch, 4097)));
		} else {
			try (var permit = NativePublicationSurvey.MaterialReservation.reserve(scratch, 4097)) {
				assertNotNull(permit);
			}
		}
		// Check before another open can reclaim an abandoned file.
		try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
			assertFalse(files.iterator().hasNext());
		}
	}

	@Test
	void externalMaterialMatchesResidentBytesAndBoundsFourWayReads(@TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("publication-segment"), ignored -> 20L << 30);
		var original = new ArrayList<BlockFacts.Column>();
		for (int i = 0; i < 18 * 1024; i++) {
			int x = i % 128 - 64, z = i / 128 - 72;
			if (i % 1024 == 960) {
				original.add(new BlockFacts.Column(x, z, 100, Round6Contracts.NO_Y, WetKind.DRY, Material.TALUS,
					4, 3, false, -1, null, List.of()));
			} else if (i % 1024 == 0) {
				original.add(new BlockFacts.Column(x, z, 98, Round6Contracts.NO_Y, WetKind.DRY, Material.TALUS,
					1, 1, false, -1, null, List.of(new BlockFacts.Face(0, 98, 98, Material.TALUS, 1)),
					List.of(new BlockFacts.Layer(Material.TALUS, 1, 98, 98)), false, true));
			} else {
				original.add(new BlockFacts.Column(x, z, 95 + (i % 4), 99, WetKind.RIVER, Material.BASE,
					0, -1, false, 2, new BlockFacts.Section(101, 95, -0.0, 3), List.of(), true));
			}
		}
		long bytes = 18L * (1022 * 71 + 82 + 47);
		try (var heights = new TerrainFrameCache(scratch); var arcs = new NativeAdaptiveArcStorage(scratch, 4)) {
			float[] samples = {1, 2, 3, 4};
			assertTrue(heights.reservePrefill(16));
			assertTrue(heights.remember(0, 0, 2, 4, samples));
			float[] elevations = {5, 6, 7, 8};
			assertTrue(arcs.append(0, new int[4], new int[4], elevations));
			// Hold a guaranteed upper bound even though this attempt borrows a smaller prefix.
			long reserved = bytes + 1;
			try (var permit = NativePublicationSurvey.MaterialReservation.reserve(scratch, reserved)) {
				assertNotNull(permit);
				assertEquals(reserved, permit.bytes());
				assertEquals(reserved, permit.chargedBytes());
				// The live height, arc and table leases leave less than 2 GiB of the shared quarter.
				var denied = NativePublicationSurvey.MaterialReservation.reserve(scratch, 2L << 30);
				assertNull(denied);
				var resident = new MaterialAccount(denied, bytes);
				var external = new MaterialAccount(permit, bytes);
				var expected = dress(original, resident);
				var actual = dress(original, external);
				assertEquals(expected.columns(), actual.columns());
				assertArrayEquals(PackedBlockFactsTest.encoded(expected), PackedBlockFactsTest.encoded(actual));
				assertEquals(19, external.centres.size()); // 18 centres and the open southern edge.
				assertEquals(resident.centres, external.centres);
				assertTrue(actual.column(0, -65).faces().size() > 0);

				var root = dir.resolve("cache/reterraforged/hydrology-scratch");
				try (var files = Files.newDirectoryStream(root, "rtf-frame-v1-*-" + reserved + "-s.frames")) {
					var attempts = files.iterator();
					assertEquals(bytes, Files.size(attempts.next()));
					assertFalse(attempts.hasNext());
				}
				try (var rest = scratch.open(1, false)) {
					assertNotNull(rest);
					assertEquals((1L << 30) - 16, rest.limit);
				}
				float[] read = new float[4];
				assertTrue(heights.read(0, 0, 2, 4, read));
				assertArrayEquals(samples, read);
				arcs.read(0, new int[4], new int[4], read);
				assertArrayEquals(elevations, read);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void batchedExternalPrefetchDoesNotReadPastTheCurrentPage(boolean sparseEdits, @TempDir Path dir) throws IOException {
		var original = new ArrayList<BlockFacts.Column>();
		for (int i = 0; i < 17 * 1024; i++) {
			int x = i % 128 - 64, z = i / 128 - 68;
			if (sparseEdits && i % 1024 == 448) {
				original.add(new BlockFacts.Column(x, z, 100, Round6Contracts.NO_Y, WetKind.DRY, Material.TALUS,
					4, 3, false, -1, null, List.of()));
			} else {
				original.add(new BlockFacts.Column(x, z, 95, 99, WetKind.RIVER, Material.BASE,
					0, -1, false, 2, new BlockFacts.Section(101, 95, -0.0, 3), List.of(), true));
			}
		}
		long bytes = 17L * (1024 * 71 - (sparseEdits ? 24 : 0));
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("batch-segment"), ignored -> 32L << 30);
		try (var permit = NativePublicationSurvey.MaterialReservation.reserve(scratch, bytes);
		     var rows = new RowParallel(1)) {
			assertNotNull(permit);
			var account = new MaterialAccount(permit, bytes) {
				@Override public long surveyLimit() { return 3_750_000L; }
			};
			try (var scan = new NativePublicationSurvey(Size.make(8, 0), 1, OWNED, b -> true, rows, SolveControl.NONE,
					account, 4096, () -> (page, check) -> java.util.Arrays.fill(page.values, 100),
					(x, z) -> fail("scalar read"))) {
				for (int i = 0; i < 256; i++) scan.request(1000 + 8 * i, 1);
				assertTrue(scan.batchProfiles());
				var result = PackedBlockFactsTest.dressOrdered(original, scan, scan);
				assertEquals(original.size(), result.columns().size());
				var stats = JsonParser.parseString(scan.metrics()).getAsJsonObject();
				var io = stats.getAsJsonObject("materialIo");
				assertEquals(17, io.get("loads").getAsLong());
				assertEquals(1, io.get("evictions").getAsLong());
				assertEquals(bytes, io.get("read").getAsLong());
				assertEquals(sparseEdits ? 17 : 0, stats.get("lookupLoads").getAsInt());
			}
		}
	}

	private static class MaterialAccount implements PublicationMemory, NativePublicationSurvey.MaterialStorage,
			BlockCompositionAssembly.Lease {
		final NativePublicationSurvey.MaterialReservation permit;
		final long bytes;
		long oldTable, cache;
		boolean notified;
		final List<String> centres = new ArrayList<>();

		MaterialAccount(NativePublicationSurvey.MaterialReservation permit, long bytes) {
			this.permit = permit;
			this.bytes = bytes;
		}

		@Override public boolean reserve(long bytes) { return true; }
		@Override public NativePublicationSurvey.MaterialReservation materialReservation(long bytes) { return permit; }
		@Override public void materialMode(long bytes, boolean external) {
			assertEquals(this.bytes, bytes);
			assertEquals(permit != null, external);
			notified = true;
		}
		@Override public void allocated(String part, long bytes) {
			if (part.equals("block-columns")) oldTable += bytes;
			if (part.equals("material-cache")) cache += bytes;
			if (part.equals("block-material")) assertEquals(permit == null, oldTable > 0);
		}
		@Override public void retire(String part, long bytes) {
			if (part.equals("block-columns")) oldTable -= bytes;
			if (part.equals("material-cache")) cache -= bytes;
		}
	}

	private static BlockFacts dress(List<BlockFacts.Column> original, MaterialAccount account) {
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, OWNED, b -> true, rows, SolveControl.NONE,
				account, 4096, () -> fail("no tile plan"), (x, z) -> {
					account.centres.add(x + "," + z);
					return 100;
				})) {
			var result = PackedBlockFactsTest.dressOrdered(original, scan, scan);
			assertTrue(account.notified);
			assertEquals(0, account.cache);
			var stats = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			if (account.permit != null) {
				var io = stats.getAsJsonObject("materialIo");
				assertEquals(account.bytes, io.get("written").getAsLong());
				assertEquals(account.bytes, io.get("read").getAsLong());
				assertEquals(18, io.get("loads").getAsLong());
				assertEquals(2, io.get("evictions").getAsLong());
				assertEquals(71, io.get("contactLookups").getAsLong());
				assertEquals(54, io.get("contactHits").getAsLong());
			} else assertFalse(stats.has("materialIo"));
			return result;
		}
	}

	@Test
	void replayReportsOnlyAttachedPayloadAlongsideLookupAndDryPages() {
		var memory = new PublicationMemory() {
			long live, held;
			int releases, notices;
			@Override public long surveyLimit() { return 4_400_000; }
			@Override public boolean reserve(long bytes) { held += bytes; return true; }
			@Override public void retainedPages(long bytes) { live = bytes; notices++; }
			@Override public void release() { releases++; }
		};
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, OWNED, b -> true, rows, SolveControl.NONE,
				memory, 4096, () -> (page, check) -> {}, (x, z) -> fail("scalar read"))) {
			for (int i = 0; i < 256; i++) scan.request(i * 32, 4);
			scan.prepare();
			assertTrue(scan.batchProfiles());
			scan.height(12, 12);
			long lookup = 16 * 12 + 1024 * 4;
			assertEquals(lookup, memory.live);
			long held = memory.held;
			assertTrue(scan.reserveReplay(25_088));
			assertEquals(lookup, memory.live);
			scan.replayAllocated(24_576);
			assertEquals(lookup + 24_576, memory.live);
			scan.stage("DRY_MATERIAL");
			scan.materialBatch(new int[]{48, 8}, 2, () -> {
				assertEquals(2 * lookup + 24_576, memory.live);
				scan.releaseReplay();
				assertEquals(2 * lookup, memory.live);
				int notices = memory.notices;
				scan.releaseReplay();
				assertEquals(notices, memory.notices);
				assertTrue(scan.reserveReplay(25_088));
				scan.replayAllocated(24_576);
				assertEquals(2 * lookup + 24_576, memory.live);
			});
			assertEquals(held, memory.held);
			assertEquals(0, memory.releases);
			scan.close();
			assertEquals(2 * lookup, memory.live);
		}
		assertEquals(1, memory.releases);
	}

	@ParameterizedTest
	@ValueSource(longs = {0, 20_992, 131_072})
	void boundedProfileReplaysOnlyCompleteRecordingsAndNeverUsesScalar(long replayRoom) {
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		long tile = 64L * 64 * 704 + 16L * 32 * 32 * 4;
		long minimum = NativePublicationSurvey.boundedBytes(layout, tile, false);
		assertEquals(12_800L + 8208 + 16 + 2 * 768 + (3073L + 16) * (768 + 12 * 16 + 64)
			+ 4L * (5120 + 18 * 1024) + tile + 4096 + (1L << 20) - 1, minimum);
		var memory = new PublicationMemory() {
			long granted, payload;
			@Override public long surveyLimit() { return minimum + replayRoom; }
			@Override public boolean reserve(long bytes) {
				if (granted + bytes > surveyLimit()) return false;
				granted += bytes;
				return true;
			}
			@Override public void retainedPages(long held) {
				assertTrue(held >= 0 && held <= granted);
				payload = held;
			}
		};
		try (var rows = new RowParallel(2);
		     var scan = new NativePublicationSurvey(SIZE, 1, OWNED, b -> true, rows, SolveControl.NONE,
				memory, NativePublicationSurvey.nativeLane(tile, layout), () -> (page, check) -> {
					page.allFinite = true;
					for (int i = 0; i < 1024; i++) {
						int at = page.find(i);
						if (at < 0) continue;
						int x = page.x * 32 + i % 32, z = page.z * 32 + i / 32;
						float value = x == 100_001 && z == 1 ? Float.NaN : (float) ExactProfileAssemblyTest.raw(x, z);
						page.values[at] = value;
						page.allFinite &= Float.isFinite(value);
					}
				}, (x, z) -> fail("unexpected scalar read at " + x + "," + z))) {
			// Plan a disjoint prefix large enough to switch in the middle of a page grant.
			for (int i = 0; i < 256; i++) scan.request((i + 500) * 32 + 16, 8);
			assertTrue(scan.batchProfiles());
			assertEquals(0, memory.payload);
			ExactProfileAssemblyTest.compareNativeWalk(scan);
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(replayRoom, metrics.get("replayLimit").getAsLong());
			assertEquals(0, metrics.get("replayBytes").getAsLong());
			assertEquals(replayRoom < 131_072, metrics.get("replayWalk").getAsBoolean());
			assertEquals(replayRoom < 131_072 ? 8 : 4, metrics.get("profileBatches").getAsInt());
			if (replayRoom < 131_072) assertEquals(replayRoom, metrics.get("replayPeakBytes").getAsLong());
			else assertTrue(metrics.get("replayPeakBytes").getAsLong() > 20_992);

			// Later transects must use full tiles, including the first nonfinite ordered column.
			assertTrue(scan.finiteHeight(100_000, 1));
			assertThrows(Refusal.class, () -> scan.finiteHeight(100_001, 1));
			for (int i = 0; i < 18; i++) assertTrue(scan.finiteHeight(100_000 + i * 32, 1));
			assertEquals(16L * (16 * 12 + 1024 * 4), memory.payload);
			scan.stage("DRY_MATERIAL");
			assertTrue(scan.reserveMaterial(8208));
			// A corner in each disjoint tile touches three pages. Both old and new
			// full tails are live when the last page is promoted.
			scan.materialBatch(new int[]{0, 0}, 2, () -> assertEquals(96.0, scan.height(0, 0)));
			var coords = new int[2048];
			for (int i = 0; i < 1024; i++) coords[2 * i] = i * 64;
			scan.materialBatch(coords, coords.length, () -> {
				assertEquals(96.0, scan.height(0, 0));
				assertEquals(96.0, scan.height(coords[2046], -1));
			});
			assertTrue(memory.granted <= memory.surveyLimit());
			assertEquals(17L * (16 * 12 + 1024 * 4), memory.payload);
			assertEquals(0, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("refusedGrant").getAsLong());
		}
	}

	@Test
	void disabledMetricsLeaveGrantsReplayAndBatchedReadsLive() {
		System.setProperty(MEMORY, "false");
		var grants = new AtomicLong();
		var memory = new PublicationMemory() {
			@Override public long surveyLimit() { return 4_400_000L; }
			@Override public boolean reserve(long bytes) {
				if (bytes > surveyLimit()) return false;
				grants.addAndGet(bytes);
				return true;
			}
		};
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, SolveControl.NONE,
				memory, 4096, () -> (page, check) -> java.util.Arrays.fill(page.values, 42), (x, z) -> fail("scalar read"))) {
			scan.stage("PLAN");
			for (int i = 0; i < 256; i++) scan.request(32 * i, 4);
			scan.prepare();
			assertTrue(scan.batchProfiles());
			scan.stage("MEASURE");
			scan.materialBatch(new int[]{4, 4}, 2, () -> assertEquals(42, scan.height(4, 4)));
			assertTrue(scan.reserve(25_088));
			assertFalse(scan.reserve(1L << 20));
			scan.stage("RESOLVE");
			assertEquals(42, scan.height(64, 4));
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(8L << 20));
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(grants.get(), metrics.get("reservedBytes").getAsLong());
			assertEquals(25_088, metrics.get("replayBytes").getAsLong());
			assertTrue(metrics.getAsJsonObject("stages").isEmpty());
			for (String name : java.util.List.of("mandatoryPeak", "mandatoryGrantPeak", "acceptedGrantPeak",
					"refusedGrantPeak", "refusedGrant", "firstRendererBytes", "firstRendererGrant",
					"replayPeakBytes", "profileBatches", "lookupLoads", "dryPagePeakBytes", "storedColumns")) {
				assertEquals(0, metrics.get(name).getAsLong(), name);
			}
			scan.releaseReplay();
			assertEquals(0, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("replayBytes").getAsLong());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void grantClassificationSurvivesDisabledMetricsAndRepeatedRefusals(boolean metrics) {
		System.setProperty(MEMORY, Boolean.toString(metrics));
		long mib = 1L << 20;
		class Memory implements PublicationMemory, PublicationCounters.GrantObserver, BlockCompositionAssembly.Lease {
			final List<Boolean> kinds = new ArrayList<>();
			long peak, parts;
			String stage;
			@Override public boolean reserve(long bytes) { return fail("unclassified request"); }
			@Override public boolean reserve(long bytes, boolean required) {
				kinds.add(required);
				return !required;
			}
			@Override public void reserveRequired(String part, long bytes) { parts += bytes; }
			@Override public void retire(String part, long bytes) { parts -= bytes; }
			@Override public void mandatoryPublicationGrant(long demand, String name) {
				if (77 + parts + demand > peak) {
					peak = 77 + parts + demand;
					stage = name;
				}
			}
		}
		var account = new Memory();
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, OWNED, b -> true, rows, SolveControl.NONE,
				account, 4096, () -> fail("no renderer"), (x, z) -> fail("no height"))) {
			assertTrue(scan.reserve(mib));
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(mib));
			scan.stage("MEASURE");
			scan.reserveRequired("stations", 288);
			scan.allocated("stations", 288);
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(mib));
			assertEquals(List.of(false, true, true), account.kinds);
			assertEquals(metrics ? 77 + 288 + 2 * mib : 0, account.peak);
			assertEquals(metrics ? "MEASURE" : null, account.stage);
		}
		assertEquals(0, account.parts);
	}

	@Test
	void mandatoryGrantsIncludeLaterRendererCacheAndKeepRejectedPeak() {
		long mib = 1L << 20;
		class Memory implements PublicationMemory, PublicationCounters.GrantObserver {
			long reserved, required;
			boolean deny;
			String stage;
			@Override public boolean reserve(long bytes) {
				if (deny) return false;
				reserved += bytes;
				return true;
			}
			@Override public void mandatoryPublicationGrant(long peak, String name) {
				required = 77 + peak;
				stage = name;
			}
		}
		var memory = new Memory();
		var lane = new NativePublicationSurvey.LaneBudget(3 * mib, mib);
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(NATIVE.blocks(), 1, SOURCE, b -> true, rows, SolveControl.NONE,
				memory, lane, () -> (page, check) -> {}, (x, z) -> fail("scalar read"))) {
			scan.prepare();
			scan.stage("DRY_MATERIAL");
			scan.reserveMaterial(8208);
			scan.materialBatch(new int[]{12, 12}, 2, () -> {});
			var coords = new int[600];
			for (int i = 0; i < 300; i++) {
				coords[2 * i] = (i + 1) * 128 + 12;
				coords[2 * i + 1] = 12;
			}
			scan.materialBatch(coords, coords.length, () -> {});
			long dry = 3 * mib + 1_186_176;
			var first = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(dry, memory.reserved);
			assertEquals(dry, first.get("acceptedGrantPeak").getAsLong());
			// The raw peak occurs after the renderer grant, when the five-column tail becomes full.
			assertEquals(dry - mib + (128 * 128 - 5) * 4L, first.get("mandatoryPeak").getAsLong());
			assertEquals("DRY_MATERIAL", first.get("acceptedGrantStage").getAsString());
			scan.stage("MATERIAL");
			memory.deny = true;
			assertFalse(scan.reserve(dry * 3));
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(dry));
			assertEquals(77 + dry + mib, memory.required);
			assertEquals("MATERIAL", memory.stage);
			memory.deny = false;
			scan.stage("SETTLE");
			scan.reserveMaterial(dry + 2 * mib);
			var last = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			assertEquals(dry + mib, last.get("refusedGrantPeak").getAsLong());
			assertEquals("MATERIAL", last.get("refusedGrantStage").getAsString());
			assertEquals(memory.reserved, last.get("mandatoryGrantPeak").getAsLong());
			assertEquals("SETTLE", last.get("mandatoryGrantStage").getAsString());
			assertEquals(77 + memory.reserved, memory.required);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void drainedOptionalCapacityFundsStationsWithoutReleasingLivePages(boolean replay) {
		System.setProperty(MEMORY, "false");
		long lane = 2L << 20;
		long limit = replay ? lane : 2068 + 2 * lane;
		class Memory implements PublicationMemory, NativePublicationSurvey.PartAdmission {
			long survey, optional, parts, offered;
			@Override public boolean reserve(long bytes) { return fail("unclassified grant"); }
			@Override public boolean reserve(long bytes, boolean required) {
				if (survey + parts + bytes > limit) return false;
				survey += bytes;
				if (!required) optional += bytes;
				return true;
			}
			@Override public void reserveRequired(String part, long bytes) { reserveRequired(part, bytes, 0); }
			@Override public long reserveRequired(String part, long bytes, long returnable) {
				offered = returnable;
				long reclaim = Math.max(0, survey + parts + bytes - limit);
				if (reclaim > returnable) throw new IllegalStateException("part denied");
				parts += bytes;
				optional -= reclaim;
				survey -= reclaim;
				return reclaim;
			}
			@Override public void retire(String part, long bytes) { parts -= bytes; }
		}
		var memory = new Memory();
		var renders = new AtomicInteger();
		try (var rows = new RowParallel(2);
		     var scan = new NativePublicationSurvey(SIZE, 1, OWNED, b -> true, rows, SolveControl.NONE, memory, lane,
				() -> (page, check) -> renders.incrementAndGet(), (x, z) -> fail("unexpected scalar read"))) {
			if (replay) {
				assertTrue(scan.reserve(lane));
				scan.replayAllocated(lane - 512);
				assertThrows(IllegalStateException.class, () -> scan.reserveRequired("stations", 288));
				assertEquals(0, memory.offered);
				scan.releaseReplay();
			} else {
				scan.request(31, 12);
				scan.prepare();
				assertEquals(2, renders.get());
			}
			assertEquals(limit, memory.survey);
			assertEquals(lane, memory.optional);
			assertThrows(IllegalStateException.class, () -> scan.reserveRequired("stations", lane + 1));
			assertEquals(limit, memory.survey);
			for (long size : new long[]{288, 262_288}) {
				long before = memory.optional;
				scan.reserveRequired("stations", size);
				scan.allocated("stations", size);
				assertEquals(before, memory.offered);
				assertEquals(limit, memory.parts + memory.survey);
				assertEquals(memory.survey, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("reservedBytes").getAsLong());
			}
			assertTrue(scan.reserve(limit - memory.parts - (replay ? 0 : 2068)));
			assertFalse(scan.reserve(1));
		}
		assertEquals(0, memory.parts);
	}

	@Test
	void drainedRendererWorkspaceCanFundReplayButNotAnotherConcurrentAllocation() {
		var requests = new AtomicInteger();
		var closed = new AtomicBoolean();
		var memory = (PublicationMemory) bytes -> requests.incrementAndGet() <= 2;
		try (var rows = new RowParallel(1);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, ignored -> true, rows, SolveControl.NONE,
				memory, 2L << 20, () -> new NativePublicationSurvey.Renderer() {
					@Override public void generate(NativePublicationSurvey.Page page, Runnable check) {
						assertFalse(closed.get());
						assertEquals(2, requests.get());
					}
					@Override public void close() { closed.set(true); }
				}, (x, z) -> fail("unexpected scalar read"))) {
			scan.request(12, 12);
			scan.prepare();
			assertTrue(closed.get());
			assertTrue(scan.reserve(2L << 20));
			assertEquals(2, requests.get());
			assertFalse(scan.reserve(1), "unprotected replay is optional on a live denial");
			assertEquals(0, JsonParser.parseString(scan.metrics()).getAsJsonObject().get("refusedGrant").getAsLong());
			assertThrows(IllegalStateException.class, () -> scan.reserveMaterial(1));
			var metrics = JsonParser.parseString(scan.metrics()).getAsJsonObject();
			long pages = 768L + 16 * 12 + 64 + 5 * 4;
			assertEquals(pages, metrics.get("permanentPageBytes").getAsLong());
			assertEquals(2L << 20, metrics.get("firstRendererBytes").getAsLong());
			assertEquals(pages + (2L << 20), metrics.get("firstRendererGrant").getAsLong());
			assertEquals(2L << 20, metrics.get("replayBytes").getAsLong());
			assertEquals(pages + (2L << 20) + 1, metrics.get("mandatoryPeak").getAsLong());
			assertEquals(pages + (3L << 20), metrics.get("refusedGrant").getAsLong());
		}
	}

	private static FluvialOverlay noRender() {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { fail("unexpected render"); }
			@Override public boolean compose(Cell cell, float x, float z) { return fail("unexpected render"); }
		};
	}

	private enum Revocation { GRANT_PROBE, GRANT_RETRY, ENTRY_PROBE, EXIT_PROBE }

	@ParameterizedTest
	@EnumSource(Revocation.class)
	void publicationRevokedAfterMeasurementReportsTheCollection(Revocation point) {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var noise = TestContexts.noise(preset);
		long max = 8L << 30, held = GraphAdmissionFixture.HELD;
		var free = new AtomicLong(max);
		var senior = new AtomicReference<HeapReservations.Reservation>();
		var collector = new AdmissionCollector(() -> 0L, () -> {
			// Collection restores ample heap, but the older flood now needs the junior to yield.
			free.set(max);
			senior.get().admit(held, held, 2 * held, HeapReservations.Snapshot.EMPTY);
		});
		var reservations = new HeapReservations(collector, () -> 0L, max, free::get);
		var preparation = new LandmassPreparation(preset, noise, 42, free::get, () -> fail("unexpected sampling"), collector);
		var plan = (LandmassPreparation.Plan) preparation.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Budget(500_000));
		var terrain = GeneratorContext.makeUncached(preset, noise, 42, 3, 2, 2, null);
		try (var flood = reservations.open(); var heap = preparation.new HeapAllowance(plan, reservations);
		     var rows = new RowParallel(1); var warnings = new PreparationDomainsTest.HeapWarnings()) {
			senior.set(flood);
			heap.adaptive(held);
			var control = new SolveControlAdapter(() -> {
				// Let the retry itself discover the revocation in the second grant case.
				if (point != Revocation.GRANT_RETRY) heap.checkRevoked();
				return false;
			}, (stage, progress) -> {});
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> {
				try (var survey = new NativePublicationSurvey(terrain, noRender(), NATIVE, SOURCE, ignored -> true, rows, control, heap)) {
					if (point == Revocation.EXIT_PROBE) survey.retainedMaterial(held);
					free.set(0);
					switch (point) {
						case GRANT_PROBE, GRANT_RETRY -> survey.request(12, 12);
						case ENTRY_PROBE -> survey.retainedMaterial(held);
						case EXIT_PROBE -> { } // close() hands back the retained material.
					}
				}
			});
			var failure = refused.report(FluvialPreparationProgress.Stage.STORED_FORM);
			assertTrue(failure.memory().shortage().othersInTheWay());
			assertEquals(held, failure.memory().shortage().heldByOthers());
			assertEquals(1, collector.collections());
			warnings.assertSingleStage("STORED_FORM");
			warnings.assertCollection(true);
		} finally {
			terrain.close();
		}
		assertEquals(0, reservations.reserved());
	}

	@Test
	void realPlacementReportsTheCollectionThatPrecededARequiredRefusal() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
		try (var fixture = new GraphAdmissionFixture((32L << 20) + GraphAdmissionFixture.HELD);
		     var rows = new RowParallel(1);
		     var survey = new NativePublicationSurvey(terrain, noRender(), NATIVE, SOURCE, ignored -> true,
				rows, SolveControl.NONE, fixture.publication());
		     var warnings = new PreparationDomainsTest.HeapWarnings()) {
			fixture.clock.set(AdmissionCollector.INTERVAL_NANOS);
			var failed = assertThrows(LandmassPreparation.HeapRefusal.class, () -> survey.request(12, 12));
			failed.report(FluvialPreparationProgress.Stage.STORED_FORM);
			assertEquals(2, fixture.collector.collections());
			warnings.assertSingleStage("STORED_FORM");
			warnings.assertCollection(true);
		} finally {
			terrain.close();
		}
	}

	@Test
	void unfundedPlanningStopsAtTheFirstPageWithTheRealMemoryRefusal() {
		long budget = (32L << 20) + GraphAdmissionFixture.HELD;
		try (var lease = new GraphAdmissionFixture(budget);
		     var rows = new RowParallel(4);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, ignored -> true, rows, SolveControl.NONE,
				lease.publication(), 4096, () -> fail("unexpected renderer"), (x,z) -> fail("unexpected scalar read"))) {
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> scan.request(17, 17)).outcome();
			assertEquals(LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY, refused.kind());
			assertEquals(budget + (1L << 20), refused.memory().requiredBytes());
			assertEquals(budget, refused.memory().availableBytes());
			assertEquals(GraphAdmissionFixture.HELD, lease.reservations.reserved());
		}
	}

	@Test
	void deniedFirstRendererNeverFallsBackToScalarReads() {
		var grants = new AtomicInteger();
		try (var rows = new RowParallel(4);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, ignored -> true, rows, SolveControl.NONE,
				bytes -> grants.incrementAndGet() == 1, 2L << 20, () -> fail("unexpected renderer"),
				(x,z) -> fail("unexpected scalar read"))) {
			scan.request(17, 17);
			assertThrows(IllegalStateException.class, scan::prepare);
			assertEquals(2, grants.get());
		}
	}

	@Test
	void generationFailuresSurfaceOnlyAtTheFirstOrderedOwnedRequest() {
		var early = new Refusal(Reason.MISSING_SURFACE, "early");
		var later = new Refusal(Reason.MISSING_SURFACE, "later");
		try (var rows = new RowParallel(4);
		     var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, ignored -> true, rows, SolveControl.NONE,
				bytes -> true, 4096, () -> (page, check) -> { throw page.x < 0 ? early : later; }, (x,z) -> 0)) {
			scan.request(14, 14);
			scan.request(-14, 14);
			scan.prepare();
			assertTrue(Double.isNaN(scan.height(9, 14)));
			assertSame(early, assertThrows(Refusal.class, () -> scan.height(-14, 14)));
		}
	}

	@Test
	void liveCancellationStopsInsideAnAdmittedTileAndDrainsBeforeRelease() {
		var owner = Thread.currentThread();
		var cancelled = new AtomicBoolean();
		var active = new AtomicInteger();
		var checkpoints = new AtomicInteger();
		var stoppedInTile = new AtomicInteger();
		var released = new AtomicBoolean();
		var live = new LiveSolveControl() {
			@Override public int checkpoint(boolean await) {
				if (await) assertSame(owner, Thread.currentThread());
				if (cancelled.get()) throw new CancellationException("cancelled during placement");
				return 4;
			}
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
			@Override public boolean cancelled() { return cancelled.get(); }
			@Override public void progress(String stage, double fraction) {}
		};
		var memory = new PublicationMemory() {
			@Override public boolean reserve(long bytes) { return true; }
			@Override public void release() {
				assertEquals(0, active.get());
				released.set(true);
			}
		};
		try (var rows = new RowParallel(4, SharedRowBatches.factory(live, null), live)) {
			assertThrows(CancellationException.class, () -> {
				try (var scan = new NativePublicationSurvey(SIZE, 1, SOURCE, b -> true, rows, live, memory, 4096,
					() -> (tile, check) -> {
						assertNotSame(owner, Thread.currentThread());
						active.incrementAndGet();
						try {
							checkpoints.incrementAndGet();
							cancelled.set(true);
							try {
								check.run();
							} catch (CancellationException stop) {
								stoppedInTile.incrementAndGet();
								throw stop;
							}
							fail("tile continued after cancellation");
						} finally {
							active.decrementAndGet();
						}
					}, (x, z) -> 0)) {
					for (int i = 0; i < 32; i++) scan.request(i * 32 + 3, 5);
					scan.prepare();
				}
			});
		}
		assertTrue(released.get());
		assertTrue(checkpoints.get() > 0 && checkpoints.get() <= 4);
		assertEquals(checkpoints.get(), stoppedInTile.get());
	}
}
