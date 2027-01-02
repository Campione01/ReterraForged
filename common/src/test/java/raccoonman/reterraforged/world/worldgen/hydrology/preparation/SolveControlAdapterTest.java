package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeEvolutionFixture;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ProposalRenewalTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress.Step;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

@NativeEvolutionFixture
class SolveControlAdapterTest {
	@Test
	void evolutionCompletesOnlyWhenTheNetworkActuallyStarts() {
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)), 0.95);
		adapter.progress("erosion", 0.0);
		adapter.progress("erosion", 0.5);
		adapter.progress("erosion", 1.0);
		assertEquals(List.of(new Event(Stage.EVOLUTION, 0.0), new Event(Stage.EVOLUTION, 0.475), new Event(Stage.EVOLUTION, 0.95)), events);
		adapter.progress("network", 0.0);
		adapter.progress("network", 1.0);
		adapter.progress("statistics", 0.0);
		adapter.progress("statistics", 1.0);
		assertEquals(List.of(new Event(Stage.EVOLUTION, 1.0), new Event(Stage.NETWORK, 0.0), new Event(Stage.NETWORK, 1.0)), events.subList(3, events.size()));
	}

	@Test
	void cancellationDuringSettlingCannotAnnounceEvolutionCompletionOrNetwork() {
		var cancelled = new AtomicBoolean();
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(cancelled::get, (stage, fraction) -> events.add(new Event(stage, fraction)));
		adapter.progress("erosion", 1.0);
		cancelled.set(true);
		assertThrows(CancellationException.class, adapter::check, "the core can stop at a settling checkpoint");
		assertThrows(CancellationException.class, () -> adapter.progress("network", 0.0));
		assertEquals(1, events.size());
		assertEquals(Stage.EVOLUTION, events.getFirst().stage());
		assertTrue(events.getFirst().fraction() < 1.0);
	}

	@Test
	void emptyCoreSolveStopsAtExclusionWithoutInventingLaterProgress() {
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)));
		var input = new HydrologyInput(0, 0, 8, 3, 3, 0.0, new float[9], new byte[9], new byte[9], new float[9], new float[9],
			ErosionParameters.builder().set("seaLevel", "0").build(), new ChannelNetwork.Parameters(), new ReadParameters(), adapter);
		assertTrue(HydrologySolver.solve(input).empty);
		assertEquals(List.of(new Event(Stage.EXCLUSION, 0.0), new Event(Stage.EXCLUSION, 1.0)), events);
		assertFalse(events.stream().anyMatch(event -> event.stage() == Stage.READY));
	}

	@Test
	void packedRefusalNotifiesTheTrackerOnlyAfterReleaseAndBeforeTheSecondSolve() {
		var events = new ArrayList<Event>();
		var released = new AtomicBoolean();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {
			// Inject a refusal at the first callback of a tiny solve to exercise the real retry handoff.
			if (stage == Stage.EXCLUSION && !released.get()) throw new Q4PlacementGate.PackedRefusal("test");
			assertTrue(released.get());
			events.add(new Event(stage, fraction));
		});
		var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
		var input = new HydrologyInput(0, 0, 8, 3, 3, 0.0, new float[9], new byte[9], new byte[9], new float[9], new float[9],
			ErosionParameters.builder().set("seaLevel", "0").set("epochFlow", "true").set("steps", "15")
				.set("sediment", "true").build(), new ChannelNetwork.Parameters(), new ReadParameters(), control)
			.withQ4Placement(new NativeQ4Placement(new Levels(256, 64)), (reader, epoch, callback) -> {
				throw new AssertionError("empty solve has no placement");
			}, 0, () -> released.set(true));
		assertTrue(HydrologySolver.solve(input).empty);
		assertEquals(List.of(new Event(Stage.RECALCULATING, 0), new Event(Stage.EXCLUSION, 0),
			new Event(Stage.EXCLUSION, 1)), events);
	}

	@Test
	void plainQ4ReleaseRebuildsTheGraphAfterRetiringItsArcPages() {
		var source = new ProposalRenewalTest.BackedRows();
		var adaptive = source.adaptive((total, resident, material, allocation, increment, index) -> {}, (state, topology) -> {});
		var ordinary = ProposalRenewalTest.input(SolveControl.NONE).withAdaptiveEpoch(adaptive);
		var candidate = ordinary.withQ4Placement(new NativeQ4Placement(new Levels(256, 64)),
			(reader, epoch, control) -> {
				assertFalse(epoch);
				throw new Q4PlacementGate.PackedRefusal("retire both arc pages");
			}, 0, () -> {
				assertEquals(1, source.ready);
				source.release();
				assertFalse(source.backed());
			});
		var retry = HydrologySolver.solveForPreparation(candidate).result;
		assertEquals("retire both arc pages", retry.statistics.get("q4PackedFallback"));
		assertEquals(2, source.opened);
		assertEquals(2, source.ready, "both graphs must read their own two backed pages");
		assertTrue(source.backed());
		source.release();

		var direct = HydrologySolver.solveForPreparation(ordinary).result;
		assertEquals(direct.contentHash, retry.contentHash);
		assertEquals(direct.statistics.get("bootstrapFlowFingerprint"), retry.statistics.get("bootstrapFlowFingerprint"));
		source.release();
	}

	@Test
	void packedQ4RefusalRebuildsTheProjectionAndRepeatsOnlyCurrentMaterialCredits() {
		record Resume(long total, long resident, long material, long deferred, long increment) {}
		var first = new ArrayList<Resume>();
		var retry = new ArrayList<Resume>();
		var firstProgress = new ArrayList<Double>();
		var retryProgress = new ArrayList<Double>();
		var source = new ProposalRenewalTest.BackedRows();
		var closed = new AtomicBoolean();
		var released = new AtomicBoolean();
		var recalculating = new AtomicBoolean();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {
			if (stage == Stage.RECALCULATING) {
				assertTrue(released.get());
				assertTrue(source.backed());
				assertFalse(recalculating.getAndSet(true));
			}
			if (stage == Stage.CONDITIONING) {
				var progress = recalculating.get() ? retryProgress : firstProgress;
				if (!progress.isEmpty()) assertTrue(fraction > progress.getLast(), progress::toString);
				progress.add(fraction);
			}
		});
		var input = ProposalRenewalTest.input(adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false)));
		var working = new NativeAdaptivePreparation.EpochProjection(input, 65L * 65);
		long initialDeferred = working.deferredBytes(300, 500, false);
		var budget = NativeAdaptivePreparation.graphWorkspace((total, resident, material, allocation, deferred, increment, indexCost) -> {
			if (allocation == AdaptiveDrainage.Allocation.RESUME) {
				(released.get() ? retry : first).add(new Resume(total, resident, material, deferred, increment));
			}
		}, 300, 0, () -> 0, validating -> working.deferredBytes(300, 500, validating));
		var states = new ArrayList<ErosionState>();
		var topologies = new ArrayList<Round6Contracts.Topology>();
		var adaptive = source.adaptive(budget, (state, topology) -> {
			if (topology.key().epoch() == 0) {
				assertEquals(released.get(), recalculating.get());
				states.add(state);
				topologies.add(topology);
			}
			working.bind(state, topology);
		});
		var candidate = input.withAdaptiveEpoch(adaptive).withQ4Placement(new NativeQ4Placement(new Levels(256, 64)),
			missingColumn(source, closed, null), 0, new HydrologyInput.Q4Retry() {
				@Override public void run() {
					assertTrue(closed.get());
					assertTrue(source.backed());
					assertFalse(released.getAndSet(true));
					assertEquals(initialDeferred - 200, working.deferredBytes(300, 500, false));
					working.release();
					assertEquals(initialDeferred, working.deferredBytes(300, 500, false));
				}
				@Override public void close() {
					assertTrue(recalculating.get());
					assertEquals(first.size(), retry.size());
					working.release();
					source.release();
				}
			});
		var rebuilt = HydrologySolver.solveForPreparation(candidate);
		assertFalse(rebuilt.result.empty);
		assertTrue(rebuilt.result.statistics.get("q4PackedFallback").toString().contains("missing exact column"));
		assertEquals(2, states.size());
		assertNotSame(states.getFirst(), states.getLast());
		assertNotSame(topologies.getFirst(), topologies.getLast());
		assertEquals(3 + 2 * input.erosion.steps, first.size());
		assertEquals(first, retry);
		assertEquals(1, source.opened);
		assertEquals(1, source.ready);
		assertFalse(source.backed());
		assertEquals(0.0, retryProgress.getFirst());
		assertEquals(1.0, retryProgress.getLast());
		// Only graph construction is skipped. Even the first flood starts with fresh hints.
		assertTrue(retryProgress.stream().anyMatch(p -> p > 0.65 && p < 0.72));
		assertFalse(firstProgress.stream().anyMatch(p -> p > 0.87 && p < 0.92),
			"the opening flood must actually reuse the base route hints in this fixture");
		assertEquals(firstProgress.stream().filter(p -> p >= 0.65).toList(),
			retryProgress.stream().filter(p -> p >= 0.65).toList());
		assertEquals(input.erosion.steps, rebuilt.solve.stepReport.size());
		var ordinary = ProposalRenewalTest.input(SolveControl.NONE).withAdaptiveEpoch(
			source.adaptive((total, resident, material, allocation, increment, index) -> {}, (state, topology) -> {}));
		var direct = HydrologySolver.solveForPreparation(ordinary);
		assertEquals(2, source.opened, "an independent solve must open its own backing");
		assertEquals(2, source.ready);
		assertEquals(direct.result.contentHash, rebuilt.result.contentHash);
		assertEquals(direct.result.statistics.get("bootstrapFlowFingerprint"), rebuilt.result.statistics.get("bootstrapFlowFingerprint"));
		source.release();
	}

	private static Q4PlacementGate.FilteredBaseFactory missingColumn(ProposalRenewalTest.BackedRows source, AtomicBoolean closed,
			RuntimeException viewFailure) {
		return (reader, epoch, control) -> {
			assertFalse(epoch);
			assertTrue(source.backed());
			return new Q4PlacementGate.FilteredBase() {
				@Override public double height(int x, int z) { return 0; }
				@Override public boolean sample(int x, int z, BlockSample out) { return false; }
				@Override public void close() {
					closed.set(true);
					if (viewFailure != null) throw viewFailure;
				}
			};
		};
	}

	@Test
	void solveEndPricingPreservesMaterialHandoffAndCancellation() {
		for (boolean cancel : new boolean[]{false, true}) {
			var retry = new PublicationRetry();
			var input = retry.input(cancel);
			var gate = (NativeQ4Placement) input.q4Placement.gate();
			var ends = new ArrayList<String>();
			var diagnostic = new java.io.UncheckedIOException(new java.io.IOException("trace write"));
			gate.pricing(event -> {
				if (event.startsWith("Q4_SOLVE_END ")) {
					ends.add(event);
					throw diagnostic;
				}
			});
			if (cancel) {
				var failure = assertThrows(CancellationException.class, () -> HydrologySolver.solveForPreparation(input));
				assertEquals(1, failure.getSuppressed().length);
				assertSame(diagnostic, failure.getSuppressed()[0]);
			} else {
				var solved = HydrologySolver.solveForPreparation(input);
				try {
					assertFalse(solved.result.empty);
					assertTrue(solved.solve.adaptiveFlow != null);
				} finally {
					solved.solve.releaseMaterial();
				}
			}
			assertEquals(List.of("Q4_SOLVE_END attempt=2 result=" + (cancel ? "FAILED" : "PASS")), ends);
			retry.assertRetired();
		}
	}

	@Test
	void publicationRetryRereadsUnprojectedArcPagesBeforeClosingTheLease() {
		var retry = new PublicationRetry();
		var rebuilt = HydrologySolver.solveForPublication(retry.input(false));
		retry.assertRetired();
		assertNull(rebuilt.solve.adaptiveFlow);
		assertTrue(rebuilt.result.statistics.get("q4PackedFallback").toString().contains("missing exact column"));

		var source = new ProposalRenewalTest.BackedRows();
		var direct = HydrologySolver.solveForPublication(ProposalRenewalTest.input(SolveControl.NONE).withAdaptiveEpoch(
			source.adaptive((total, resident, material, allocation, increment, index) -> {}, (state, topology) -> {})));
		assertEquals(direct.result.contentHash, rebuilt.result.contentHash);
		assertEquals(direct.result.statistics.get("bootstrapFlowFingerprint"), rebuilt.result.statistics.get("bootstrapFlowFingerprint"));
		source.release();
	}

	@Test
	void successfulFallbackKeepsThePackedRefusalAndSuppressedViewCloseCause() {
		var retry = new PublicationRetry();
		retry.viewFailure = new IllegalStateException("filtered view close", new IllegalArgumentException("inner close cause"));
		var result = HydrologySolver.solveForPublication(retry.input(false)).result;
		retry.assertRetired();
		var reason = result.statistics.get("q4PackedFallback").toString();
		assertTrue(reason.contains("missing exact column"));
		var original = (Q4PlacementGate.PackedRefusal) result.statistics.get("q4PackedFallbackFailure");
		assertEquals(reason, original.getMessage());
		assertEquals(1, original.getSuppressed().length);
		assertSame(retry.viewFailure, original.getSuppressed()[0]);
		assertEquals("inner close cause", original.getSuppressed()[0].getCause().getMessage());
	}

	@Test
	void cancelledFallbackKeepsBothTheOuterCloseAndTheRejectedViewFailure() {
		var retry = new PublicationRetry();
		retry.viewFailure = new IllegalStateException("filtered view close");
		retry.closeFailure = new IllegalStateException("graph close");
		var cancelled = assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(retry.input(true)));
		retry.assertRetired();
		assertEquals(2, cancelled.getSuppressed().length);
		assertSame(retry.closeFailure, cancelled.getSuppressed()[0]);
		var rejection = cancelled.getSuppressed()[1];
		assertTrue(rejection instanceof Q4PlacementGate.PackedRefusal);
		assertSame(retry.viewFailure, rejection.getSuppressed()[0]);
	}

	@Test
	void publicationRetryCancellationPreservesTheCloseFailureAsSuppressed() {
		var retry = new PublicationRetry();
		retry.closeFailure = new IllegalStateException("close after cancellation");
		var cancelled = assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(retry.input(true)));
		retry.assertRetired();
		assertEquals(1, cancelled.getSuppressed().length);
		assertSame(retry.closeFailure, cancelled.getSuppressed()[0]);
	}

	@Test
	void publicationRetryPropagatesTheCloseFailureAfterSuccess() {
		var retry = new PublicationRetry();
		retry.closeFailure = new IllegalStateException("close after success");
		var failure = assertThrows(IllegalStateException.class, () -> HydrologySolver.solveForPublication(retry.input(false)));
		assertSame(retry.closeFailure, failure);
		retry.assertRetired();
	}

	private static final class PublicationRetry implements HydrologyInput.Q4Retry {
		private final ProposalRenewalTest.PartialRows source = new ProposalRenewalTest.PartialRows();
		private final AtomicBoolean closed = new AtomicBoolean();
		private IllegalStateException viewFailure, closeFailure;
		private int readsAtRelease, closes;
		private boolean retrying;

		HydrologyInput input(boolean cancelOnRetry) {
			var cancelled = new AtomicBoolean();
			var adapter = new SolveControlAdapter(cancelled::get, (stage, fraction) -> {
				if (stage == Stage.RECALCULATING) {
					assertTrue(readsAtRelease > 0 && source.backed());
					assertFalse(retrying);
					retrying = true;
				}
				if (cancelOnRetry && retrying && stage == Stage.EVOLUTION && source.tailReads() > readsAtRelease) {
					cancelled.set(true);
				}
			});
			var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
			return ProposalRenewalTest.input(control).withAdaptiveEpoch(source.adaptive())
				.withQ4Placement(new NativeQ4Placement(new Levels(256, 64)), missingColumn(source, closed, viewFailure), 0, this);
		}

		@Override public void run() {
			assertTrue(closed.get());
			assertEquals(0, readsAtRelease);
			readsAtRelease = source.tailReads();
		}

		@Override public void close() {
			closes++;
			source.release();
			if (closeFailure != null) throw closeFailure;
		}

		void assertRetired() {
			assertTrue(retrying);
			assertTrue(source.tailReads() > readsAtRelease, "the retry must fetch uncached arcs from the original lease");
			assertEquals(1, source.opened);
			assertEquals(1, source.ready);
			assertEquals(1, closes);
			assertFalse(source.backed());
		}
	}

	@Test
	void fiveDProgressCompletesStoredFormOnlyAfterTheSolveFinishes() {
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)), 0.95);
		var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
		// The d-11 core's order: HydrologySolver.solveLevel, TerraceDrainage.certify, then DrainageJoins.certify after the solve.
		control.progress("erosion", 1.0);
		control.progress("network", 0.0);
		control.progress("belt planing", 0.0);
		control.progress("belt planing", 1.0);
		control.progress("belt outlets", 0.0);
		control.progress("belt outlets", 0.5);
		control.progress("belt outlets", 1.0);
		control.progress("network", 1.0);
		control.progress("statistics", 0.0);
		control.progress("statistics", 1.0);
		control.progress("stored form", 0.0);
		control.progress("terrace drainage", 0.0);
		control.progress("terrace drainage", 1.0);
		control.progress("stored form", 1.0);
		control.progress("drainage joins", 0.0);
		control.progress("drainage joins", 1.0);
		var beforeFinish = List.of(new Event(Stage.EVOLUTION, 0.95), new Event(Stage.EVOLUTION, 1.0),
			new Event(Stage.NETWORK, 0.0), new Event(Stage.NETWORK, 0.25), new Event(Stage.NETWORK, 0.75),
			new Event(Stage.NETWORK, 0.75), new Event(Stage.NETWORK, 0.8125), new Event(Stage.NETWORK, 0.875), new Event(Stage.NETWORK, 1.0),
			new Event(Stage.STORED_FORM, 0.0), new Event(Stage.STORED_FORM, 0.25), new Event(Stage.STORED_FORM, 0.375),
			new Event(Stage.STORED_FORM, 0.5), new Event(Stage.STORED_FORM, 0.5), new Event(Stage.STORED_FORM, 0.75));
		assertEquals(beforeFinish, events);
		assertMonotone(events);
		control.finishSolve();
		control.finishSolve();
		assertEquals(beforeFinish.size() + 1, events.size());
		assertEquals(new Event(Stage.STORED_FORM, 1.0), events.getLast());
		assertMonotone(events);
		assertEquals(1, events.stream().filter(event -> event.stage() == Stage.NETWORK && event.fraction() == 1.0).count(),
			"only the network's own completion reaches 1.0");
	}

	@Test
	void everyStepCountsInItsOwnPhaseOnlyAndTheWholeSolveOnlyRises() {
		var events = new ArrayList<Event>();
		var control = reporting(events, true);
		control.progress("exclusion", 1.0);
		control.progress("conditioning", 1.0);
		assertSteps(control, events, null);
		control.progress("erosion", 0.0);
		assertSteps(control, events, SolveSteps.Phase.EPOCHS);
		control.progress("erosion", 1.0);
		assertSteps(control, events, SolveSteps.Phase.ROUTING);
		control.progress("network", 0.0);
		assertSteps(control, events, null);
		control.progress("network", 1.0);
		control.progress("stored form", 0.0);
		assertSteps(control, events, SolveSteps.Phase.PACKING);
		control.progress("stored form", 1.0);
		assertSteps(control, events, SolveSteps.Phase.PUBLISHING);
		control.finishSolve();
		assertSteps(control, events, null);
		assertEquals(new Event(Stage.STORED_FORM, 1.0), events.getLast());
		assertMonotone(events);
	}

	private static void assertSteps(SolveControlAdapter.Controlled control, List<Event> events, SolveSteps.Phase phase) {
		for (var step : Step.values()) {
			if (step == Step.VALLEYS && phase == SolveSteps.Phase.PUBLISHING) control.progress("drainage joins", 1.0);
			int before = events.size();
			for (int done = 0; done <= 2; done++) PublicationProgress.report(control, step, done, 2);
			var span = SolveSteps.of(step);
			if (span.phase() != phase) {
				assertEquals(before, events.size(), step + " during " + phase);
				continue;
			}
			double end = span.to() / 1000.0;
			assertEquals(switch (phase) {
				case EPOCHS -> new Event(Stage.EVOLUTION, 0.95 * end);
				case ROUTING -> new Event(Stage.EVOLUTION, 0.95 + (1 - 0.95) * end);
				case PACKING, PUBLISHING -> new Event(Stage.STORED_FORM, end);
			}, events.getLast(), step.name());
			for (int i = before; i < events.size(); i++) assertTrue(events.get(i).fraction() > events.get(i - 1).fraction(), step + " stood still");
		}
	}

	@Test
	void aStepNeverGoesBehindTheCommittedEpochs() {
		var events = new ArrayList<Event>();
		var control = reporting(events, true);
		control.progress("erosion", 0.0);
		PublicationProgress.report(control, Step.EPOCH, 1, 60);
		control.progress("erosion", 0.5);
		PublicationProgress.report(control, Step.EPOCH, 29, 60);
		PublicationProgress.report(control, Step.EPOCH, 31, 60);
		PublicationProgress.report(control, Step.EPOCH, 31, 60);
		assertEquals(List.of(new Event(Stage.EVOLUTION, 0), new Event(Stage.EVOLUTION, 0.95 * 0.016),
			new Event(Stage.EVOLUTION, 0.95 * 0.5), new Event(Stage.EVOLUTION, 0.95 * 0.516)), events);
		control.recalculating();
		PublicationProgress.report(control, Step.EPOCH, 40, 60);
		assertEquals(Stage.RECALCULATING, events.getLast().stage(), "the rejected solve has no steps any more");
	}

	@Test
	void aConsumerThatAsksForNoStepsGetsNone() {
		var events = new ArrayList<Event>();
		var control = reporting(events, false);
		control.progress("erosion", 0.0);
		PublicationProgress.report(control, Step.EPOCH, 1, 2);
		control.progress("stored form", 1.0);
		PublicationProgress.report(control, Step.GENERATE, 1, 2);
		assertEquals(List.of(new Event(Stage.EVOLUTION, 0), new Event(Stage.STORED_FORM, 0.5)), events);
	}

	@Test
	void theWaitingCoordinatorReportsTheUnitsThatTheWorkersOfABatchHaveDone() {
		var events = new CopyOnWriteArrayList<Event>();
		var reporters = new CopyOnWriteArrayList<Thread>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {
			reporters.add(Thread.currentThread());
			events.add(new Event(stage, fraction));
		}, 0.95);
		var control = adapter.controlled(new PreparationWork() {
			@Override public boolean reportNativeProgress() { return true; }
			@Override public int checkpoint(boolean await) { return 1; }
			@Override public boolean cancelled() { return false; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		});
		var span = SolveSteps.of(Step.GROUPS);
		int units = 3;
		var done = new AtomicInteger();
		control.progress("stored form", 0.0);
		try (var rows = new RowParallel(1, SharedRowBatches.factory(control, null), control)) {
			PublicationProgress.following(control, Step.GROUPS, done::get, units, () -> rows.forTasks(units, task -> {
				var expected = new Event(Stage.STORED_FORM, span.at(done.incrementAndGet(), units) / 1000.0);
				// The batch goes on only when the bar has the unit: nobody but the waiting coordinator can bring it there.
				long late = System.nanoTime() + 30_000_000_000L;
				while (!events.getLast().equals(expected)) {
					assertTrue(System.nanoTime() < late, () -> "no report of " + expected + " in " + events);
					LockSupport.parkNanos(1_000_000L);
				}
			}));
		}
		assertEquals(List.of(Thread.currentThread()), reporters.stream().distinct().toList());
		// The stage, the begin of the batch and each unit.
		assertEquals(2 + units, events.size());
		assertEquals(new Event(Stage.STORED_FORM, SolveSteps.begins(Step.GROUPS)), events.get(1));
		done.set(2 * units);
		control.checkpoint(false);
		PublicationProgress.following(control, Step.GENERATE, () -> 1, 1, () -> control.checkpoint(false));
		assertEquals(2 + units, events.size(), "neither behind the batch nor for a step of another phase");
	}

	private static SolveControlAdapter.Controlled reporting(List<Event> events, boolean steps) {
		return new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)), 0.95)
			.controlled(new PreparationWork() {
				@Override public boolean reportNativeProgress() { return steps; }
				@Override public int checkpoint(boolean await) { return 1; }
				@Override public boolean cancelled() { return false; }
				@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
			});
	}

	@Test
	void stagesTheD11CoreNoLongerEmitsAreRefused() {
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {}, 0.95);
		for (String retired : List.of("terrace seams", "drainage seams")) {
			var refused = assertThrows(IllegalArgumentException.class, () -> adapter.progress(retired, 0.5), retired);
			assertEquals("Unknown core solve stage: " + retired, refused.getMessage());
		}
	}

	@Test
	void aViolationIsReportedOnceAndTheSolveGoesOn() {
		var warnings = new ArrayList<String>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {}, 0.95, warnings::add);
		var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
		// At most one call per finishing stage: the belt outlets and the terrace drainage.
		control.violation("Belt outlets: 3 columns stay closed deeper than 4.0 blocks after all restored ground was taken back (65 measures)");
		adapter.violation("Terrace drainage: 2 columns stay closed by treads after all treads were taken back (9 measures)");
		assertEquals(List.of("Belt outlets: 3 columns stay closed deeper than 4.0 blocks after all restored ground was taken back (65 measures)",
			"Terrace drainage: 2 columns stay closed by treads after all treads were taken back (9 measures)"), warnings);
	}

	private static void assertMonotone(List<Event> events) {
		for (int i = 1; i < events.size(); i++) {
			Event before = events.get(i - 1), after = events.get(i);
			int order = Integer.compare(after.stage().ordinal(), before.stage().ordinal());
			assertTrue(order > 0 || order == 0 && after.fraction() >= before.fraction(), "progress went back at " + i + ": " + events);
		}
	}

	private record Event(Stage stage, double fraction) {}
}
