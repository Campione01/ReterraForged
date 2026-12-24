package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FoundationAttemptBoundaryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FoundationEpochBoundaryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4CertificateTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.Admission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.FilteredBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.PackedRefusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class FoundationRetryReplayTest {
	private static final int SEED = 42;
	private final CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
	@TempDir Path directory;

	@BeforeAll static void bootstrap() { FluvialTransportTestBootstrap.bootstrap(); }

	@Test void lastDryConnectionReplaysOnceAndCancellationLeavesTheAcceptedStoreIntact() throws Exception {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.rivers().rillsEnabled = true;
		preset.fluvialErosion().fastMode = false;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), SEED);

		var reference = new Run(false, false);
		var retry = new Run(true, false);
		var old = prepare("direct", request, reference);
		var current = prepare("published", request, retry);
		assertFalse(reference.bound.isEmpty());
		assertEquals(reference.bound, retry.bound, "N2 bind images of direct and recomputed solve");
		assertEquals(reference.resumes, retry.resumes);
		assertFalse(retry.resumes.isEmpty());
		// RESUME admits live workspace again even on a fixture with no
		// material parcels and no optional publication pages to allocate.
		assertTrue(retry.firstPeak > 0 && retry.peak() > 0);
		assertEquals(reference.account.requested, retry.account.requested - retry.firstGranted);
		assertEquals(1, retry.restarts);
		assertEquals(1, retry.account.discards);
		assertEquals(2, retry.account.finishes);
		assertEquals(1, reference.account.finishes);
		assertEquals(1, retry.rills);
		assertEquals(old.manifestKey(), current.manifestKey());
		assertEquals(old.manifest().contentHash(), current.manifest().contentHash());
		assertEquals(old.islands().getFirst().storedFormHash(), current.islands().getFirst().storedFormHash());
		assertEquals(old.islands().getFirst().inputContentHash(), current.islands().getFirst().inputContentHash());
		var entry = current.manifest().island(0);
		assertNotNull(entry.rills());
		var keys = new ArrayList<>(current.canonicalLandmasses().get(entry.domainId()).geometryKeys());
		keys.addAll(List.of(entry.rasterKey(), entry.vectorsKey(), entry.rills(), current.manifestKey()));
		assertEquals(5, keys.size());
		var snapshots = new ArrayList<byte[]>();
		for (var key : keys) {
			var target = current.storeDirectory().resolve(key.fileName());
			assertEquals(-1L, Files.mismatch(old.storeDirectory().resolve(key.fileName()), target), key.fileName());
			snapshots.add(Files.readAllBytes(target));
		}
		var contents = files(current.storeDirectory());

		var cancelled = new Run(true, true);
		var stop = assertThrows(CancellationException.class, () -> prepare("published", request, cancelled));
		assertTrue(cancelled.cancelled);
		assertEquals(1, cancelled.account.finishes);
		assertEquals(0, cancelled.account.discards);
		assertEquals(0, cancelled.restarts);
		assertEquals(0, cancelled.rills);
		assertNotNull(cancelled.original);
		assertTrue(List.of(stop.getSuppressed()).contains(cancelled.original));
		assertSame(cancelled.closeFailure, cancelled.original.getSuppressed()[0]);
		assertEquals(contents, files(current.storeDirectory()));
		for (int i = 0; i < keys.size(); i++) {
			assertArrayEquals(snapshots.get(i), Files.readAllBytes(current.storeDirectory().resolve(keys.get(i).fileName())));
		}

		var expected = FluvialRepository.Identity.of(preset, SEED);
		try (var direct = FluvialRepository.open(old.storeRoot(), old.manifestKey(), expected, 96);
			 var reopened = FluvialRepository.open(current.storeRoot(), current.manifestKey(), expected, 96)) {
			assertEquals(direct.manifest().island(0), reopened.manifest().island(0));
			for (int x : new int[]{-16, 0, 16}) assertArrayEquals(read(direct, x), read(reopened, x));
		}
		System.out.println("N4 five files equal, cancelled store unchanged, reader equal; binds=" + retry.bound.size()
			+ " resumes=" + retry.resumes.size() + " graphPeak=" + retry.firstPeak + "/" + retry.peak()
			+ " publication=" + retry.firstGranted + "/" + reference.account.requested);
	}

	private static List<String> files(Path directory) throws IOException {
		try (var files = Files.list(directory)) {
			return files.map(path -> path.getFileName().toString()).sorted().toList();
		}
	}

	private static int[] read(FluvialRepository.Opened repository, int x) {
		var cell = new Cell();
		cell.height = (float) (repository.identity().seaLevel() / repository.identity().unitsPerNormalized())
			+ .05F + Math.floorMod(x, 7) / 4096F;
		cell.terrain = TerrainType.FLATS;
		assertTrue(repository.overlay().owns(x, 0));
		repository.overlay().mark(cell, x, 0);
		repository.overlay().compose(cell, x, 0);
		return new int[]{Float.floatToRawIntBits(cell.height), Float.floatToRawIntBits(cell.fluvialWaterLevel),
			cell.fluvialLandform, cell.terrain.getId()};
	}

	private FluvialPreparationResult prepare(String target, FluvialPreparationRequest request, Run run) throws IOException {
		var store = FluvialPreparationServiceTest.store(directory.resolve(target));
		var service = CanonicalWorldFixture.service(store, 1, () -> 512L << 20, land, new AtomicInteger());
		service.computeForTest((plan, ordinal) -> {
			try {
				return compute(plan, request, run);
			} catch (IOException failure) {
				throw new UncheckedIOException(failure);
			}
		});
		return service.prepare(request, () -> false, ignored -> {});
	}

	private LandmassPreparation.Computed compute(LandmassPreparation.Plan plan, FluvialPreparationRequest request,
			Run run) throws IOException {
		var preset = request.preset();
		var descriptor = plan.descriptor();
		var world = CanonicalWorldFixture.context(preset, SEED, land, new AtomicInteger());
		var map = world.generator.getHeightmap();
		var budget = plan.rule().nodeBudget();
		var settings = request.effectiveSettings().withNodeBudget(budget).effective();
		var climate = SolveBackends.runoffPresetFingerprint(preset, settings);
		var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(map), () -> false);
		try (var scheduler = HydrologyScheduler.production(1)) {
			owner.prepare();
			owner.beginSamplingAttempt();
			var metrics = new LatticeSampler.SamplingMetrics(climate == null ? null :
				(heightmap, grid, samples) -> FluvialDriverSampler.climateRunoff(heightmap, grid, SEED, climate,
					SolveControl.NONE, samples), null);
			var completed = LatticeSampler.sampleCanonicalGrowing(world, plan.coverageLattice(), descriptor, scheduler,
				() -> false, ignored -> {}, budget, (current, next, reclaimable, added) -> {}, null, true, owner, metrics);
			var grid = completed.lattice();
			var sampled = completed.sampled();
			var sampleHash = SampledInputFingerprint.of(grid, sampled, () -> false);
			var limits = plan.nativeLimits(grid, NativeAdaptivePreparation.censusColumns(grid), budget);
			var adaptive = new NativeAdaptivePreparation(world, descriptor, owner.adaptiveScope(), grid, sampled,
				limits, SEED, climate == null ? request.inputFingerprint() : climate, bytes -> assertTrue(bytes >= 0),
				(total, resident, material, kind, deferred, increment, index) -> {
					if (kind == AdaptiveDrainage.Allocation.RESUME) {
						run.resumes.add(new Resume(total, resident, material, deferred, increment));
					}
				}, 0, null);
			adaptive.publicationMemory(run.account);
			var control = new SolveControlAdapter(() -> run.cancelled, run::progress)
				.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
			int seed = FluvialInputFingerprint.solverSeed(SEED, settings.evolutionSeed());
			try (adaptive; var prepared = SolveBackends.input(world, grid, sampled, settings, settings.runoffProfile(),
					ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, SEED, climate, seed, 1, control,
					Thread::new, TerrainBlockSource.Options.NONE, adaptive, completed.climate(), request.strata())) {
				var watched = new SolveBackends.PreparedInput(run.observe(prepared.input()), prepared.source());
				var result = RillPreparation.solve(watched, map, descriptor.id().value());
				run.rills++;
				var solved = result.core().withCurrentStoredFormVersion();
				assertFalse(solved.empty);
				run.account.verify(solved.stored.blockFacts());
				run.checkSupport(solved.stored.adaptiveFacts().coverage());
				if (run.reject) {
					assertEquals(List.of(), solved.statistics.get("q4Admissions"));
					assertSame(run.original, solved.statistics.get("q4PackedFallbackFailure"));
					assertSame(run.closeFailure, run.original.getSuppressed()[0]);
					assertEquals(run.original.getMessage(), solved.statistics.get("q4PackedFallback"));
					// Mutation: carry the first solve's coverage through the retry.
					var mismatch = assertThrows(IllegalStateException.class, () -> run.checkSupport(run.rejectedSupport));
					assertTrue(mismatch.getMessage().contains("Coverage does not belong"));
					System.out.println("N4 rejected stale support before reopen: " + mismatch.getMessage());
				}
				return new LandmassPreparation.Computed(descriptor, grid,
					PreparedOwnership.ofBounded(grid, solved.stored, () -> false), solved,
					SampledInputFingerprint.bindRunoff(sampleHash, settings.runoffProfile(), solved),
					sampled.riverContinents(), sampled.landNodes(), map.levels().worldHeight, sampled.seaLevel(), completed.growthSteps(),
					1, new LandmassPreparation.Timings(0, 0, 0, 0), owner.geometryArtifacts(), owner.subgridStats(), result.plan());
			}
		} finally {
			world.close();
		}
	}

	private record Resume(long total, long resident, long material, long deferred, long increment) {}

	private static final class Run {
		final boolean reject, cancel;
		final FoundationFinalWaterTest.Settlement account = new FoundationFinalWaterTest.Settlement();
		final List<String> bound = new ArrayList<>();
		final RuntimeException closeFailure = new IllegalStateException("final view close");
		final List<Resume> resumes = new ArrayList<>();
		int restarts, rills;
		long firstGranted, firstPeak;
		boolean cancelled;
		PackedRefusal original;
		NativeAdaptiveDrainage source;
		AdaptiveCoverage rejectedSupport;

		Run(boolean reject, boolean cancel) {
			this.reject = reject;
			this.cancel = cancel;
		}

		long peak() { return resumes.stream().mapToLong(Resume::total).max().orElseThrow(); }

		void progress(Stage stage, double fraction) {
			if (stage != Stage.RECALCULATING) return;
			assertEquals(1, ++restarts);
			assertEquals(1, account.discards);
			assertTrue(account.atDiscard > 0);
			assertEquals(0, account.q4);
			assertFalse(resumes.isEmpty());
			assertFalse(bound.isEmpty());
			assertThrows(IllegalStateException.class, () -> source.censusFor(rejectedSupport));
			firstGranted = account.requested;
			firstPeak = peak();
			resumes.clear();
			bound.clear();
		}

		void checkSupport(AdaptiveCoverage support) {
			assertNotNull(source.censusFor(support));
			assertNull(source.publicationPages());
		}

		HydrologyInput observe(HydrologyInput input) {
			var epoch = input.adaptiveEpoch;
			source = (NativeAdaptiveDrainage) epoch.domain().source();
			var watched = new AdaptiveEpochInput(epoch.domainKey(), epoch.domain(), (state, topology) -> {
				bound.add(FoundationEpochBoundaryTest.identity(state, topology));
				return epoch.surface().bind(state, topology);
			}, epoch.corridors(), epoch.channelArea(), epoch.shore(), (form, state, control) -> {
				var facts = epoch.exactFinish().compile(form, state, control);
				account.verify(facts);
				checkSupport(form.adaptiveFacts().coverage());
				assertEquals(reject && restarts == 0, FoundationAttemptBoundaryTest.hasGate(state));
				if (reject && restarts == 0) {
					rejectedSupport = form.adaptiveFacts().coverage();
					// Inject at the exit of the genuine exact finish. Run the same
					// verifyFinal as a naturally admitted site, without editing its list.
					original = assertThrows(PackedRefusal.class, () -> FoundationAttemptBoundaryTest.verifyPacked(
						state, form.withBlockFacts(facts), disconnectedInlet(), new NativeQ4Placement(new Levels(256, 8)),
						(reader, trial, solve) -> {
							assertFalse(trial);
							return finalView();
						}, control));
					assertTrue(original.getMessage().startsWith("Packed Q4 land lost its dry inlet connection"), original::getMessage);
					throw original;
				}
				return facts;
			}, epoch.strata());
			var configured = input.withAdaptiveEpoch(watched);
			return reject ? configured : FoundationAttemptBoundaryTest.ordinary(configured);
		}

		private FilteredBase finalView() {
			var view = Q4CertificateTest.view(true, null);
			return new FilteredBase() {
				@Override public double height(int x, int z) { return view.height(x, z); }
				@Override public boolean sample(int x, int z, BlockSample sample) { return view.sample(x, z, sample); }
				@Override public void close() {
					view.close();
					cancelled = cancel;
					throw closeFailure;
				}
			};
		}

		// Keep the certified wet frame, paid sites and protected columns. Omit
		// only the inlet so that the last dry join fails after native placement.
		private static Admission disconnectedInlet() {
			var a = Q4CertificateTest.receipt();
			var support = new HashSet<>(a.drySupport());
			assertTrue(support.remove(a.inlet()));
			return new Admission(a.epoch(), a.lakeKey(), a.inlet(), a.wetReceiver(), a.wetAnchor(), a.outlet(),
				a.latticeSpacing(), a.paidArea(), a.paidColumns(), a.wetBefore(), a.paidVolume(), a.refundedVolume(),
				a.lakeWater(), a.paidBlocks(), a.frame(), a.retainedWet(), a.protectedBlocks(), support, a.minimumMeanDepth());
		}
	}
}
