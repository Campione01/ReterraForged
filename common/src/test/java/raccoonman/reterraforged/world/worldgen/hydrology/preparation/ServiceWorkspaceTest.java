package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.HeightReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePreparation.PublicationPages;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePreparation.SurveyReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.PageCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.PageVolumes;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.WorkSample;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LeaseEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

class ServiceWorkspaceTest {
	@Test void measuringAfterCancellationKeepsAllFivePublishedFiles(@TempDir Path directory) throws IOException {
		FluvialTransportTestBootstrap.bootstrap();
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.rivers().rillsEnabled = true;
		preset.fluvialErosion().fastMode = false;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), 42);
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var closed = new AtomicInteger();
		var off = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory.resolve("off")), 1, () -> 1L << 30, land, closed);
		var on = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory.resolve("on")), 1, () -> 1L << 30, land, closed);
		String property = "rtf.fluvial.memoryMetrics";
		String prior = System.setProperty(property, "false");
		try {
			var reference = off.prepare(request, () -> false, ignored -> {});
			System.setProperty(property, "true");
			assertThrows(CancellationException.class, () -> on.prepare(request, () -> false, event -> {
				if (event.stage() == FluvialPreparationProgress.Stage.STORED_FORM) throw new CancellationException();
			}));
			var measured = on.prepare(request, () -> false, ignored -> {});
			assertEquals(reference.manifestKey(), measured.manifestKey());
			var entry = measured.manifest().island(0);
			var keys = new ArrayList<ArtifactKey>(measured.canonicalLandmasses().get(entry.domainId()).geometryKeys());
			keys.addAll(List.of(entry.rasterKey(), entry.vectorsKey(), entry.rills(), measured.manifestKey()));
			assertEquals(5, keys.size());
			for (var key : keys) {
				assertEquals(-1L, Files.mismatch(reference.storeDirectory().resolve(key.fileName()),
					measured.storeDirectory().resolve(key.fileName())), key.fileName());
			}
		} finally {
			if (prior == null) System.clearProperty(property);
			else System.setProperty(property, prior);
		}
	}

	@Test void serviceCensusReusesSamplingAndRejectsIndependentReads() {
		FluvialTransportTestBootstrap.bootstrap();
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var closed = new AtomicInteger();
		var prep = CanonicalWorldFixture.preparation(preset, 42L, () -> 1L << 30, land, closed,
			new AdmissionCollector(System::nanoTime, () -> {}));
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var domain = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			prep.plan(domain, new LandmassPreparation.Named(FluvialQuality.DRAFT)));
		var observed = new AtomicReference<LandmassPreparation.CensusInput>();
		var receipts = new ArrayList<HeightReceipt>();
		prep.pageMetrics(receipts::add);
		prep.solveInputForTest(input -> {
			var control = assertInstanceOf(SolveControlAdapter.Controlled.class, input.control);
			var data = control.island.censusInput();
			assertNotNull(data);
			assertSame(data.completed().sampled().baseElevation(), input.baseElevation);
			assertEquals(1, data.access().epoch.revision().generation());
			var source = assertInstanceOf(NativeAdaptiveDrainage.class, input.adaptiveEpoch.domain().source());
			requireReusedHeights(source.censusMetrics());
			observed.set(data);
		});
		var result = assertInstanceOf(LandmassPreparation.Computed.class, prep.compute(plan, work));
		var data = observed.get();
		assertNotNull(data);
		assertEquals(result.lattice(), data.completed().lattice());
		assertThrows(IllegalStateException.class, data.access()::requireRaw);
		assertEquals(0, data.pages().retainedBytes());
		var key = receipts.getFirst().invoice().volumes().sample().key();
		long generation = 0;
		var phases = new ArrayList<String>();
		for (var receipt : receipts) {
			var volume = receipt.invoice().volumes();
			var cost = receipt.invoice().costs();
			var sample = volume.sample();
			assertSame(key, sample.key());
			assertSame(sample, cost.sample());
			if ("CENSUS".equals(sample.phase())) assertTrue(cost.rawAlreadyPresent() > 0);
			if (!"NativePublicationSurvey".equals(sample.source())) continue;
			phases.add(sample.phase());
			assertTrue(sample.generation() > generation);
			generation = sample.generation();
			assertEquals(-1, volume.filteredOffers());
			assertEquals(-1, cost.filteredRetainedAtGeneration());
			assertEquals(-1, cost.filteredRebuilt());
			assertTrue(cost.filteredAlreadyPresent() <= volume.filteredRequests());
			assertTrue(cost.composeOnly() <= volume.compositionRequests());
			assertTrue(cost.exactTileMiss() <= volume.exactTileRequests());
		}
		assertEquals(List.of("SHORE", "FINAL"), phases);

		// Mutation: the old overload receives the same grid and elevations but
		// no sampling handoff. One band suffices to detect independent reads.
		var world = CanonicalWorldFixture.context(preset, 42L, land, closed);
		try {
			var map = world.generator.getHeightmap();
			var owner = new LandmassOwnership(domain, TerrainSurfaceSampler.heightmap(map), () -> false, null, prep.topology());
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(map, domain, owner.adaptiveScope(), SolveControl.NONE, 1, null, null)) {
				var grid = result.lattice();
				var bounds = new Bounds(grid.originX(), grid.originZ(), grid.maxX() + 1, grid.maxZ() + 1);
				var old = terrain.census(bounds, grid, data.completed().sampled().baseElevation());
				int rows = NativeAdaptiveTerrain.bandRows(bounds);
				old.sampleBand(bounds.z0(), Math.min(bounds.z1(), bounds.z0() + rows - Math.floorMod(bounds.z0(), rows)), true);
				assertTrue(old.metrics.exactColumns > 0);
				assertThrows(AssertionError.class, () -> requireReusedHeights(old.metrics));
			}
		} finally {
			world.close();
		}
	}

	private static void requireReusedHeights(NativeCensusMetrics metrics) {
		// Fixed terminal probes are additional to the exact terrain pass.
		assertTrue(metrics.heightReads - metrics.fixedPinHeightReads < metrics.exactColumns,
			"Census evaluated every exact column independently");
	}

	@Test void sameSampleCannotChargeF11TwiceOrDrainTheNextRawInterval() {
		var key = new WorkKey("service", 7, RawHeightPagesTest.revision(0, 96).identity(), "island", 1, false);
		var parts = new IslandParts((name, bytes, live) -> {});
		assertNull(parts.openHeightPages(key, 0, 0, 0, null, true, null));
		var pages = parts.openHeightPages(key, 0, 1L << 20, 0, null, true, null);
		assertNotNull(pages);
		var rows = new ArrayList<HeightReceipt>();
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 6);
		long directory = PublicationPages.directoryBudget(layout);
		long evidence = PublicationPages.evidenceBudget(layout);
		assertEquals(98_816, directory);
		assertEquals(117_600, evidence);
		try (var session = new LandmassPreparation.HeightSession(key, 30, pages, rows::add)) {
			var grid = new PreparationLattice(-8, -8, 8, 3, 3, true);
			var sampled = new LatticeSampler.Sampled(new float[9], new byte[9], new byte[9], new float[9],
				new float[9], new long[0], 1, 0, 96);
			var raw = session.census(new LatticeSampler.SampledLattice(grid, sampled, 0)).access();
			var timing = new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1);
			var sample = new WorkSample(key, "SHORE/1", 1, "SHORE", "NativePublicationSurvey", 0, timing, false, null);
			// A complete F11 fixture: two generated offers, two resident reads and one rebuild.
			var volume = new PageVolumes(sample, -1, 3, 2, 0, 1, -1, -1);
			var cost = new PageCost(sample, -1, -1, -1, 2, 2, 1, 0, 1, -1);
			var shore = new SurveyReceipt(new NativePublicationSurvey.PageEvents(volume, cost), null, directory, 0);
			raw.raw(0, 0, true, (x, z) -> 1);
			session.survey(shore);
			raw.raw(0, 0, true, (x, z) -> fail("Lost RAW"));
			session.survey(shore);
			assertEquals(2, rows.size());
			var invoice = rows.getLast().invoice();
			assertSame(sample, invoice.volumes().sample());
			assertSame(sample, invoice.costs().sample());
			assertEquals(1, invoice.volumes().rawRequests());
			checkF11(invoice.volumes(), invoice.costs());

			// Mutation: append the F11 events from the very same sample to the merged totals.
			var merged = invoice.costs();
			var duplicate = new PageCost(sample, merged.rawAlreadyPresent(), merged.rawNewlyEvaluated(),
				merged.rawRecomputed(), merged.filteredAlreadyPresent(),
				merged.filteredRetainedAtGeneration() + cost.filteredRetainedAtGeneration(),
				merged.filteredRebuilt() + cost.filteredRebuilt(), merged.composeOnly(), merged.exactTileMiss(),
				merged.evictedBeforeUse());
			assertThrows(AssertionError.class, () -> checkF11(invoice.volumes(), duplicate));

			session.retry();
			var tail = rows.getLast();
			assertEquals("DISCARD", tail.invoice().volumes().sample().phase());
			assertEquals(1, tail.invoice().costs().rawAlreadyPresent());
			var end = new WorkSample(key, "FINAL/2", 2, "FINAL", "NativePublicationSurvey", 0, timing, true, null);
			var events = new NativePublicationSurvey.PageEvents(new PageVolumes(end, -1, 0, -1, 0, 0, -1, -1),
				new PageCost(end, -1, -1, -1, 0, -1, -1, 0, 0, -1));
			session.survey(new SurveyReceipt(events, null, directory, evidence));
			var retry = rows.getLast();
			assertEquals(key.attemptId() + 1, retry.attempt());
			assertTrue(retry.invoice().costs().sample().cancelled());
			assertEquals(0, retry.invoice().volumes().rawRequests());
			assertEquals(-1, retry.invoice().costs().filteredRebuilt());
			assertEquals(216_416, rows.stream().mapToLong(r -> r.directoryBytes() + r.evidenceBytes()).max().orElseThrow());
			assertEquals(0, parts.requiredBytes());
		}
		assertEquals(2, rows.stream().mapToLong(r -> r.invoice().volumes().rawRequests()).sum());
		assertEquals(0, parts.bytes());
	}

	private static void checkF11(PageVolumes volume, PageCost cost) {
		assertSame(volume.sample(), cost.sample());
		assertAll(() -> assertEquals(volume.filteredOffers(), cost.filteredRetainedAtGeneration()),
			() -> assertEquals(volume.filteredRequests(), cost.filteredAlreadyPresent() + cost.filteredRebuilt()));
	}

	@Test void samplingAndCensusUseOneChargeAndPreserveOriginalFloatBits() {
		var key = new WorkKey("service", 1, RawHeightPagesTest.revision(0, 96).identity(), "island", 1, false);
		var events = new ArrayList<LeaseEvent>();
		var parts = new IslandParts((part, capacity, live) -> {});
		var pages = parts.openHeightPages(key, 0, 1L << 20, 0, null, true, event -> events.add(event.event()));
		assertNotNull(pages);
		long grant = parts.bytes();
		var grid = new PreparationLattice(-8, -8, 8, 3, 3, true);
		var sampled = new LatticeSampler.Sampled(new float[9], new byte[9], new byte[9], new float[9],
			new float[9], new long[0], 1, 0, 96);
		var completed = new LatticeSampler.SampledLattice(grid, sampled, 2);
		LandmassPreparation.CensusInput census;
		try (var session = new LandmassPreparation.HeightSession(key, 30, pages, HeightReceipt::log)) {
			var old = session.sampling();
			int bits = 0x3e800001;
			old.raw(-8, 0, true, (x, z) -> Float.intBitsToFloat(bits));
			census = session.census(completed);
			assertSame(completed, census.completed());
			assertSame(pages, census.pages());
			assertEquals(grant, parts.bytes());
			assertThrows(IllegalStateException.class, old::requireRaw);
			var frames = TerrainBlockSource.Options.NONE.withPages(census.access());
			assertEquals(bits, Float.floatToRawIntBits(frames.pages().raw(-8, 0, true, (x, z) -> fail("Lost raw page"))));
		}
		assertThrows(IllegalStateException.class, census.access()::requireRaw);
		assertEquals(0, parts.bytes());
		assertEquals(List.of(LeaseEvent.GRANT, LeaseEvent.ALLOCATE, LeaseEvent.HANDOFF, LeaseEvent.RETIRE, LeaseEvent.RELEASE), events);
	}

	@Test void lastReaderReleasesTheAfterSnapshotAndDetectsTheBeforeSnapshotMutation() {
		FluvialTransportTestBootstrap.bootstrap();
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		var prep = CanonicalWorldFixture.preparation(preset, 42L, () -> 4L << 30,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new java.util.concurrent.atomic.AtomicInteger());
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var domain = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			prep.plan(domain, new LandmassPreparation.Named(FluvialQuality.DRAFT)));
		var account = new HeapReservations(AdmissionCollector.shared());
		try (var heap = prep.new HeapAllowance(plan, account)) {
			var control = new SolveControlAdapter(() -> false, (stage, fraction) -> {}).controlled(work);
			control.island = heap;
			var full = SpillWorkspacePlan.forGrid(512, 3, 3, 1, false, true, false);
			var before = new SpillWorkspacePlan.Retained(1, 0, 0, 1, 13_225_968, 40_960, 0);
			var after = new SpillWorkspacePlan.Retained(0, 0, 0, 0, 0, 0, 0);
			control.spillWorkspace(full);
			assertEquals(full.footprint().totalBytes(), account.reserved());
			control.spillReleased(before, after);
			assertEquals(0, account.reserved());

			// Replay a mutated notification with the pre-release inventory as the survivor.
			control.spillWorkspace(full);
			control.spillReleased(before, before);
			assertEquals(before.bytes(), account.reserved());
			assertThrows(IllegalStateException.class, () -> control.spillWorkspace(full));
			control.spillReleased(before, after);
			assertEquals(0, account.reserved());
		}
	}

	@Test void smallIslandRejectsTheFixedSixteenSlotMutation() {
		var grid = new PreparationLattice(0, 0, 8, 49, 49, true);
		var requested = SpillWorkspacePlan.forGrid(512, 2, 2, 16, false, true, false);
		var bounded = FullModeWorkspace.c4Join(requested, grid);
		var fixed = FullModeWorkspace.c4Join(requested, 512);
		assertEquals(4 * 14_451_040L, bounded.workers());
		assertEquals(requested.proof(), bounded.proof());
		assertEquals(requested.queue(), bounded.queue());
		long available = bounded.footprint().totalBytes();
		var account = new HeapReservations(AdmissionCollector.shared());
		try (var lease = account.open()) {
			var baseline = account.snapshot();
			var parts = new IslandParts((name, capacity, live) -> lease.parts(capacity, live, 0, 0, available, baseline));
			parts.spillWorkspace(bounded);
			assertEquals(available, account.reserved());
			parts.spillRetained(new WorkspacePlan.JoinCarry(0, 0));
			assertThrows(HeapReservations.Shortage.class, () -> parts.spillWorkspace(fixed));
			assertEquals(0, account.reserved());
		}
	}

	@Test void drainedPlacementTilesCoverOnlyWorkersUntilShore() {
		var grid = new PreparationLattice(0, 0, 8, 121, 121, true);
		var requested = SpillWorkspacePlan.forGrid(512, 3, 3, 12, false, true, false);
		var plan = FullModeWorkspace.c4Join(requested, grid);
		assertEquals(9 * 14_451_040L, plan.workers());
		long tile = 27_004_928L;
		long shared = FullModeWorkspace.sharedJoinWorkers(plan, tile, true);
		assertEquals(2 * tile, shared);
		assertEquals(plan.workers(), FullModeWorkspace.sharedJoinWorkers(plan, plan.workers(), true));
		var parts = new IslandParts((name, capacity, live) -> {});
		parts.spillWorkspace(plan, shared);
		parts.reserveRequired("seam-proof", plan.proof());
		assertEquals(plan.footprint().totalBytes() - shared, parts.bytes());
		parts.releaseReserved("seam-proof", plan.proof());
		parts.spillRetained(new WorkspacePlan.JoinCarry(100_000_000, 1024));
		assertEquals(100_001_024, parts.bytes());
		parts.spillRetained(new WorkspacePlan.JoinCarry(0, 0));
		assertEquals(0, parts.bytes());
	}

	@Test void startUsesTheSamePortExtentAsTheFinalCertification() {
		var grid = new PreparationLattice(-2000, -1500, 12, 3297, 2913, true);
		var params = raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters.builder()
			.set("epochFlow", "true").build();
		var full = SpillWorkspacePlan.forGrid(512, 79, 70, 16, false, true, false);
		var expected = params.uplift() ? FullModeWorkspace.c4Join(full, 512) : full;
		assertEquals(expected.footprint().totalBytes(), FullModeWorkspace.joinBytes(grid, 16, params, 0));
		assertEquals(779_172_528L, FullModeWorkspace.c4Join(full, grid).footprint().totalBytes());
		var second = new PreparationLattice(0, 0, 16, 2785, 2857, true);
		var secondPlan = SpillWorkspacePlan.forGrid(512, 89, 91, 16, false, true, false);
		assertEquals(1_033_269_504L, FullModeWorkspace.c4Join(secondPlan, second).footprint().totalBytes());
	}
}
