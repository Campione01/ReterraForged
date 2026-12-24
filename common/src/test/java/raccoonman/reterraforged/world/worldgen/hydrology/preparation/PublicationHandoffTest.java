package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurveyTest.OWNED;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.*;

class PublicationHandoffTest {
	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static FluvialOverlay marks() {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell c, float x, float z) { c.erosionMask = x == 0; }
			@Override public boolean compose(Cell c, float x, float z) { throw new AssertionError(); }
		};
	}

	static PreparationMetrics.WorkSample sample(ChangeSet.Lease epoch, String phase) {
		var work = new WorkspacePlan.WorkKey("publication", 1, epoch.revision().identity(), "pages", 1, false);
		var timing = new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1);
		return new PreparationMetrics.WorkSample(work, phase, 1, phase, "publication", 0, timing, false, null);
	}

	@Test void seedsPublishOnlyFundedCoresAndCannotMaskAnOrderedFailure() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new Layout(1, 1, 1);
		int units = terrain.levels.worldHeight;
		var revision = RawHeightPagesTest.revision(0, units);
		var work = new WorkspacePlan.WorkKey("shore", 1, revision.identity(), "pages", 1, false);
		var pages = new RawHeightPages(work, 1, new RawHeightPages.Capacity(4, 4, 0, 0, 0), null, false, null);
		var overlay = marks();
		var context = new SurfaceView.Context(SurfaceView.Stage.SHORE, "shore", "lake", FiniteProofKey.filterVersion(),
			layout.toString(), layout.blocks().border(), "hybrid", 1, 0, 0);
		var key = new SurfaceView.Key(revision, SurfaceView.Layer.FILTERED, SurfaceView.Unit.NORMALIZED_FLOAT, context, 1);
		try (var epoch = new ChangeSet.Lease(revision); var rows = new RowParallel(2)) {
			var access = pages.bind(epoch, key);
			var plan = new HeightRetentionPlan(2);
			assertTrue(plan.requireFiltered(key, -1, 0));
			assertTrue(plan.requireFiltered(key, 0, 0));
			var cache = new PublicationHeightCache(access, plan.freeze(), overlay, layout);
			double expected;
			try (var point = new NativeAdaptivePlacementBase(terrain, overlay, layout, SolveControl.NONE);
				 var survey = new NativePublicationSurvey(terrain, overlay, layout, OWNED, box -> true,
					rows, SolveControl.NONE, n -> true)) {
				survey.bindShore(access, plan);
				var shore = survey.shoreline();
				shore.seed(-1, 0, 63);
				shore.renderSeeds();
				expected = point.height(-1, 0);
				assertEquals(expected, units * (double) cache.lookup(-1, 0));
				assertTrue(Float.isNaN(cache.lookup(-2, 0)), "unplanned");
				assertTrue(Float.isNaN(cache.lookup(0, 0)), "apron");
				assertEquals(expected, shore.height(-1, 0));
				assertEquals(point.height(0, 0), shore.height(0, 0));
				assertEquals(point.height(0, 0), units * (double) cache.lookup(0, 0));
			}
			var failure = new IllegalArgumentException("deferred");
			try (var survey = new NativePublicationSurvey(terrain, overlay, layout, OWNED, box -> {
				if (box.x0() == -layout.blocks().border()) throw failure;
				return true;
			}, rows, SolveControl.NONE, n -> true)) {
				survey.bindShore(cache);
				survey.observePages();
				var shore = survey.shoreline();
				shore.seed(0, 0, 63);
				shore.renderSeeds();
				assertEquals(expected, shore.height(-1, 0));
				assertSame(failure, assertThrows(IllegalArgumentException.class, () -> shore.height(0, 0)));
				var events = survey.drainPages(sample(epoch, "SHORE"));
				assertEquals(1, events.costs().filteredAlreadyPresent());
				assertEquals(0, events.costs().exactTileMiss());
				epoch.close();
				assertThrows(IllegalStateException.class, () -> shore.height(-1, 0));
			}
		} finally {
			pages.release(new WorkspacePlan.WorkState(work, 0, 5, false, true));
			terrain.close();
		}
	}

	@Test void finalPoolReceivesOnlyOrderedFullNumericReadsInItsOwnGeneration() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new Layout(1, 1, 1);
		var revision = RawHeightPagesTest.revision(0, terrain.levels.worldHeight);
		var work = new WorkspacePlan.WorkKey("final", 1, revision.identity(), "pages", 1, false);
		var pages = new RawHeightPages(work, 1, new RawHeightPages.Capacity(4, 4, 0, 0, 0), null, false, null);
		var context = FilterFiniteProofTest.testKey(layout).surface().context();
		var key = new SurfaceView.Key(revision, SurfaceView.Layer.PUBLICATION_BASE, SurfaceView.Unit.BLOCKS_DOUBLE, context, 1);
		try (var epoch = new ChangeSet.Lease(revision); var rows = new RowParallel(1);
			 var survey = new NativePublicationSurvey(terrain, marks(), layout, OWNED, b -> true,
				 rows, SolveControl.NONE, n -> true)) {
			var access = pages.bind(epoch, key);
			var filtered = pages.bind(epoch, new SurfaceView.Key(revision, SurfaceView.Layer.FILTERED,
				SurfaceView.Unit.NORMALIZED_FLOAT, context, 1));
			var plan = new HeightRetentionPlan(1);
			assertTrue(plan.requirePublicationBase(key, 1, 2));
			plan.freeze();
			var writes = new AtomicInteger();
			var hits = new AtomicInteger();
			assertThrows(IllegalArgumentException.class, () ->
				survey.bindFinalBase(filtered, plan, (x, z) -> fail(), (p, x, z, b) -> fail()));
			survey.bindFinalBase(access, plan, (x, z) -> {
				try (var pin = access.pin(RawHeightKey.address(x, z))) {
					var view = pin.view(x, z);
					if (!view.valid(view.key(), x, z)) return Double.NaN;
					hits.incrementAndGet();
					return Double.longBitsToDouble(view.bitsAt(view.key(), x, z));
				}
			}, (frozen, x, z, blocks) -> {
				assertSame(plan, frozen);
				writes.incrementAndGet();
				try (var pin = access.pin(RawHeightKey.address(x, z))) {
					var bounds = new AdaptiveDrainage.Bounds(x, z, x + 1, z + 1);
					var view = new SurfaceView(epoch, key, bounds, (a, b) -> Double.doubleToRawLongBits(blocks));
					return pin.retain(frozen, view, x, z);
				}
			});
			survey.bindFinite(filtered, "owned", 1);
			assertThrows(IllegalStateException.class, survey::shoreline);
			double expected = survey.probeHeight(1, 2);
			assertTrue(Double.isFinite(expected));
			assertEquals(expected, survey.candidateHeight(1, 2, new PublicationSurvey.Probe()));
			assertTrue(survey.finiteHeight(1, 2));
			assertTrue(Double.isFinite(survey.height(2, 2)));
			assertEquals(0, writes.get());
			for (int i = 0; i < 2; i++) {
				assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(survey.height(1, 2)));
			}
			assertEquals(1, writes.get());
			assertEquals(1, hits.get());
			epoch.close();
			assertThrows(IllegalStateException.class, () -> survey.height(1, 2));
		} finally {
			pages.release(new WorkspacePlan.WorkState(work, 0, 5, false, true));
			terrain.close();
		}
	}

	@Test void fullLookupsAreCountedOnceAndRejectedJobsPrecedeEvidence() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new Layout(1, 1, 1);
		var key = FilterFiniteProofTest.testKey(layout);
		var memory = new PublicationMemory() {
			@Override public boolean reserve(long bytes) { return true; }
			@Override public long surveyLimit() { return 0; }
		};
		try (var epoch = new ChangeSet.Lease(key.surface().revision()); var rows = new RowParallel(1);
			 var survey = new NativePublicationSurvey(terrain, marks(), layout, OWNED, b -> b.x0() < 0,
				 rows, SolveControl.NONE, memory)) {
			survey.bindFinite(epoch, key.surface(), key.ownership(), 2);
			assertThrows(IllegalStateException.class, () -> survey.bindFinite(epoch, key.surface(), "new-owner", 2));
			assertThrows(IllegalStateException.class, survey::shoreline);
			survey.observePages();
			survey.request(5, 5);
			survey.prepare();
			assertTrue(survey.batchProfiles());
			survey.stage("MEASURE");
			assertTrue(Double.isFinite(survey.height(5, 5)));
			assertTrue(Double.isFinite(survey.height(6, 5)));
			assertTrue(Double.isNaN(survey.height(40, 5)));
			var first = survey.drainPages(sample(epoch, "MEASURE"));
			assertEquals(2, first.volumes().filteredRequests());
			assertEquals(1, first.costs().filteredAlreadyPresent());
			assertEquals(1, first.volumes().exactTileRequests());
			assertEquals(1, first.costs().exactTileMiss());
			assertEquals(1, survey.finiteCounts().retainedPages());
			survey.stage("RESOLVE");
			assertTrue(survey.finiteHeight(7, 5));
			assertFalse(survey.finiteHeight(40, 5));
			assertEquals(0, survey.finiteCounts().requests(), "hit and rejected job both precede proof");
			assertTrue(survey.finiteHeight(-5, 5));
			assertTrue(survey.finiteHeight(-6, 5));
			assertEquals(1, survey.finiteCounts().fallbacks(), "custom overlay needs the real FULL renderer");
			assertEquals(1, survey.finiteCounts().renderedHits());
			var second = survey.drainPages(sample(epoch, "RESOLVE"));
			assertEquals(1, second.costs().exactTileMiss());
			assertEquals(0, second.volumes().filteredRequests());
			epoch.close();
			assertThrows(IllegalStateException.class, () -> survey.finiteHeight(7, 5));
		} finally {
			terrain.close();
		}
	}

	@Test void onlyEditsUsingExistingInputsCountAsCompositionAlone() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var layout = new Layout(1, 1, 1);
		var revision = RawHeightPagesTest.revision(0, terrain.levels.worldHeight);
		try (var epoch = new ChangeSet.Lease(revision); var rows = new RowParallel(1);
			 var survey = new NativePublicationSurvey(terrain, marks(), layout, OWNED, b -> true,
				 rows, SolveControl.NONE, n -> true)) {
			survey.observePages();
			var facts = BlockFacts.of(List.of(edit(2), edit(3)));
			survey.materialColumns(facts.columns());
			survey.stage("MATERIAL");
			assertTrue(Double.isFinite(survey.height(2, 2))); // one newly rendered edit
			assertTrue(Double.isFinite(survey.height(2, 1))); // same row, contact
			assertTrue(Double.isFinite(survey.height(3, 2))); // next edit needs no generation
			assertSame(facts, survey.finish(facts, new NativeQ4Placement(terrain.levels)));
			var events = survey.drainPages(sample(epoch, "MATERIAL"));
			assertEquals(3, events.volumes().filteredRequests());
			assertEquals(2, events.costs().filteredAlreadyPresent());
			assertEquals(1, events.volumes().exactTileRequests());
			assertEquals(1, events.costs().exactTileMiss());
			assertEquals(2, events.volumes().compositionRequests());
			assertEquals(1, events.costs().composeOnly());
		} finally {
			terrain.close();
		}
	}

	private static BlockFacts.Column edit(int x) {
		return new BlockFacts.Column(x, 2, 95, 99, Round6Contracts.WetKind.RIVER, Round6Contracts.Material.BASE,
			0, -1, false, 2, new BlockFacts.Section(101, 95, 1, 3), List.of());
	}

	@Test void nativeResolveProvesTheInlandRayBeforeRenderingTheFirstShelfQuery() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentSkipping = 0;
		preset.island().enableArchipelago = false;
		preset.terrain().general.crossFadeRegionBorders = false;
		preset.filters().erosion = new FilterSettings.Erosion(250, 32, 0.20017183F, 0.1F, 1, 0);
		preset.filters().smoothing = new FilterSettings.Smoothing(2, 1.8F, 0.20017183F);
		var layout = new Layout(3, 2, 2);
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
		try {
			var map = terrain.generator.getHeightmap();
			var cell = new Cell();
			float edge = map.controlPoints().inland + 0.04F;
			for (int top = -8192; top < 8192; top += 128) for (int left = -8192; left < 8192; left += 128) {
				int dry = -1, shelf = -1;
				for (int i = 0; i < 4; i++) {
					map.continent().apply(cell.reset(), left + (i & 1) * 96, top + (i >>> 1) * 96);
					float site = cell.continentEdgeBeforeBay;
					if (site >= edge) dry = i;
					if (site < edge && site > map.controlPoints().shallowOcean) shelf = i;
				}
				if (dry < 0 || shelf < 0) continue;
				int x = left + (dry & 1) * 96, z = top + (dry >>> 1) * 96;
				if (!InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + 8, z + 8)) continue;
				compareRay(terrain, layout, left, top, x, z, left + (shelf & 1) * 96, top + (shelf >>> 1) * 96);
				return;
			}
			fail("missing shelf fixture");
		} finally {
			terrain.close();
		}
	}

	private static void compareRay(GeneratorContext terrain, Layout layout, int left, int top, int x, int z, int sx, int sz) {
		var key = FilterFiniteProofTest.testKey(layout);
		var header = new StoredForm.Header(StoredForm.VERSION, left - 32, top - 32, 2, 128, 128, 62, new ReadParameters());
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		try (var reader = new FluvialReader(new StoredForm(header, new StoredForm.Tile[]{tile}, vectors));
			 var epoch = new ChangeSet.Lease(key.surface().revision()); var rows = new RowParallel(1)) {
			var island = new RealisticFluvialOverlay.Island(reader, left - 32, top - 32, left + 159, top + 159);
			var overlay = new RealisticFluvialOverlay(List.of(island), 256);
			try (var survey = new NativePublicationSurvey(terrain, overlay, layout, OWNED, b -> true, rows,
					SolveControl.NONE, n -> true)) {
				survey.bindFinite(epoch, key.surface(), key.ownership(), 1);
				survey.observePages();
				survey.stage("RESOLVE");
				assertTrue(survey.finiteHeight(x, z));
				assertEquals(1, survey.finiteCounts().proved());
				assertTrue(survey.finiteHeight(sx, sz));
				assertTrue(survey.finiteHeight(x, z));
				assertEquals(sx, survey.finiteCounts().firstFallbackX());
				assertEquals(sz, survey.finiteCounts().firstFallbackZ());
				assertEquals(1, survey.finiteCounts().renderedHits());
				var events = survey.drainPages(sample(epoch, "RESOLVE"));
				assertEquals(1, events.volumes().exactTileRequests());
				assertEquals(1, events.costs().exactTileMiss());
				assertEquals(0, events.volumes().filteredRequests());
			}
		}
	}
}
