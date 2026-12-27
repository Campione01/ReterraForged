package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.Cancel;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.Control;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.Pregenerate;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Origin;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Quality;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.QueueState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.RequestState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.ControlResult;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.HydrologyService.Border;
import raccoonman.reterraforged.server.hydrology.HydrologyService.Peer;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController.Outcome;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController.Scan;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController.Target;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests.Request;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;

class ManualPregenerationControllerTest {
	private static final HydrologyStatusRequest OPEN_VIEW = new HydrologyStatusRequest(
		11, HydrologyStatusRequest.Action.OPEN, null, List.of(), false);

	@Test
	void publishesDurableAdmissionBeforeAOneTickNoLandResult() {
		Fixture fixture = new Fixture();
		RequestKey sea = new RequestKey(100, 100, 0);
		fixture.planner.plan(sea, 1);
		var views = new ArrayDeque<Runnable>();
		var updates = new ArrayList<HydrologyUpdate>();
		Peer operator = peer(() -> true, updates);
		try (var service = fixture.service(views::addLast)) {
			service.status(operator, OPEN_VIEW);
			views.removeFirst().run();
			updates.clear();
			service.control(operator, new HydrologyControlRequest(5, service.sessionId(), new Pregenerate(sea)));
			var queued = new ControlResult(5, Result.QUEUED, sea, 1);
			assertEquals(queued, updates.getLast().body());

			service.tick();
			assertEquals(List.of(stored(sea)), fixture.store.disk.requests(),
				"one-tick completion must wait for the admitted row to be published");
			assertEquals(List.of(queued), controlResults(updates));
			views.removeFirst().run();
			HydrologyUpdate admission = updates.getLast();
			assertEquals(service.sessionId(), admission.sessionId());
			assertEquals(OPEN_VIEW.viewId(), admission.viewId());
			var snapshot = assertInstanceOf(HydrologySnapshot.class, admission.body());
			assertEquals(1, snapshot.activity().manualPending());
			assertEquals(List.of(new HydrologySnapshot.Pending(sea, RequestState.QUEUED, Reason.NONE, 0, 0)), snapshot.pending());

			service.tick();
			var finished = new ControlResult(5, Result.NO_OWNED_LAND, sea, 0);
			assertEquals(List.of(queued, finished), controlResults(updates));
			assertEquals(0L, updates.getLast().viewId());
			assertTrue(updates.getLast().sequence() > admission.sequence());
			assertTrue(fixture.store.disk.requests().isEmpty());

			fixture.now += TimeUnit.SECONDS.toNanos(1);
			service.tick();
			views.removeFirst().run();
			var cleaned = assertInstanceOf(HydrologySnapshot.class, updates.getLast().body());
			assertEquals(0, cleaned.activity().manualPending());
			assertTrue(cleaned.pending().isEmpty());
		}
	}

	@Test
	void completionAndRefusalReportReadyCountsUnderTheirOriginalRequestIds() {
		Fixture fixture = new Fixture();
		RequestKey success = new RequestKey(40, 60, 64);
		RequestKey partial = new RequestKey(80, -60, 64);
		Flight first = fixture.flight(1);
		Flight second = fixture.flight(2);
		Flight refused = fixture.flight(3);
		refused.set(State.REFUSED, Reason.OVER_NODE_BUDGET);
		fixture.planner.plan(success, 1, first, second);
		fixture.planner.plan(partial, 1, second, refused);
		var updates = new ArrayList<HydrologyUpdate>();
		Peer operator = peer(() -> true, updates);
		try (var service = fixture.service(Runnable::run)) {
			service.control(operator, new HydrologyControlRequest(3, service.sessionId(), new Pregenerate(success)));
			service.tick();
			first.set(State.READY, Reason.NONE);
			service.tick();
			service.tick();
			second.set(State.READY, Reason.NONE);
			service.tick();
			service.control(operator, new HydrologyControlRequest(4, service.sessionId(), new Pregenerate(partial)));
			service.tick();
			service.tick();

			assertEquals(List.of(new ControlResult(3, Result.QUEUED, success, 1), new ControlResult(3, Result.APPLIED, success, 2),
				new ControlResult(4, Result.QUEUED, partial, 1), new ControlResult(4, Result.UNAVAILABLE, partial, 1)),
				controlResults(updates));
			assertEquals(List.of(1, 2), fixture.offers);
			assertTrue(fixture.store.disk.requests().isEmpty());
		}
	}

	@Test
	void aQueuedCancellationFollowsTheAdmissionAndUsesBothRequestIds() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(70, 80, 0);
		var views = new ArrayDeque<Runnable>();
		var original = new ArrayList<HydrologyUpdate>();
		var cancelling = new ArrayList<HydrologyUpdate>();
		Peer operator = peer(() -> true, original);
		Peer canceller = peer(() -> true, cancelling);
		try (var service = fixture.service(views::addLast)) {
			service.status(operator, OPEN_VIEW);
			views.removeFirst().run();
			original.clear();
			service.control(operator, new HydrologyControlRequest(2, service.sessionId(), new Pregenerate(key)));
			service.control(canceller, new HydrologyControlRequest(7, service.sessionId(), new Cancel(key)));
			assertTrue(cancelling.isEmpty());
			views.removeFirst().run();

			assertEquals(List.of(new ControlResult(2, Result.QUEUED, key, 1), new ControlResult(2, Result.CANCELLED, key, 0)),
				controlResults(original));
			assertEquals(List.of(new ControlResult(7, Result.CANCELLED, key, 0)), controlResults(cancelling));
			assertEquals(key, assertInstanceOf(HydrologySnapshot.class, original.get(1).body()).pending().getFirst().key());
			assertTrue(fixture.store.disk.requests().isEmpty());
			assertTrue(fixture.planner.scans.isEmpty());
		}
	}

	@Test
	void permissionLossDiscardsTheAdmissionAndRedactsTheLaterResult() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(30, 40, 0);
		fixture.planner.plan(key, 1);
		var views = new ArrayDeque<Runnable>();
		var updates = new ArrayList<HydrologyUpdate>();
		var permission = new AtomicBoolean(true);
		Peer operator = peer(permission::get, updates);
		try (var service = fixture.service(views::addLast)) {
			service.status(operator, OPEN_VIEW);
			views.removeFirst().run();
			updates.clear();
			service.control(operator, new HydrologyControlRequest(2, service.sessionId(), new Pregenerate(key)));
			permission.set(false);
			views.removeFirst().run();
			service.tick();

			assertEquals(List.of(new ControlResult(2, Result.QUEUED, key, 1), new ControlResult(2, Result.DENIED, null, 0)),
				updates.stream().map(HydrologyUpdate::body).toList());
			assertTrue(fixture.store.disk.requests().isEmpty());
		}
	}

	@Test
	void admitsInRequestOrderAndMetersNearestTargetsThroughSharedFlights() {
		Fixture fixture = new Fixture();
		RequestKey radius = new RequestKey(0, 0, 4096);
		RequestKey later = new RequestKey(500, -80, 512);
		Flight nearest = fixture.flight(1);
		Flight shared = fixture.flight(2);
		Flight last = fixture.flight(3);
		fixture.planner.plan(radius, 1, nearest, shared);
		fixture.planner.plan(later, 1, shared, last);
		List<Outcome> replies = new ArrayList<>();

		assertEquals(Result.QUEUED, fixture.controller.enqueue(radius, replies::add).code());
		assertEquals(Result.QUEUED, fixture.controller.enqueue(later, replies::add).code());
		assertEquals(Result.ALREADY_QUEUED, fixture.controller.enqueue(radius, replies::add).code());
		assertEquals(List.of(stored(radius), stored(later)), fixture.store.disk.requests());
		assertEquals(2, fixture.store.saves);

		fixture.tick();
		fixture.tick();
		assertEquals(List.of(1), fixture.offers);
		assertEquals(List.of(radius), fixture.planner.scans);
		nearest.set(State.READY, Reason.NONE);
		fixture.tick();
		assertEquals(1, fixture.controller.pending().rows().getFirst().settled());
		fixture.tick();
		assertEquals(List.of(1, 2), fixture.offers);
		shared.set(State.READY, Reason.NONE);
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.APPLIED, radius, 2)), replies);
		assertEquals(List.of(stored(later)), fixture.store.disk.requests());

		fixture.tick();
		last.set(State.COMPUTING, Reason.NONE);
		fixture.tick();
		fixture.tick();
		assertEquals(List.of(radius, later), fixture.planner.scans);
		assertEquals(List.of(1, 2, 3), fixture.offers, "join an existing flight once as a manual request");
		last.set(State.READY, Reason.NONE);
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.APPLIED, radius, 2), new Outcome(Result.APPLIED, later, 2)), replies);
		assertTrue(fixture.store.disk.requests().isEmpty());
	}

	@Test
	void maximumRadiusDiscoveryUsesWorkerTimeAndYieldsToCancellationBetweenCells() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(-256, 32256, 4096);
		int side = 2 * key.radius() / 16 + 1;
		fixture.planner.plan(key, side * side, fixture.flight(1));
		Peer operator = new Peer(new Object(), () -> true, () -> true,
			() -> new Border(-100000, -100000, 100000, 100000), ignored -> {});
		List<Outcome> replies = new ArrayList<>();
		try (var service = fixture.service(Runnable::run)) {
			service.control(operator, new Pregenerate(key), replies::add);
			fixture.planner.visit = () -> {
				if (fixture.planner.visited == 1023) service.control(operator, new Cancel(key), replies::add);
			};
			service.tick();
			assertEquals(1024, fixture.planner.visited, "finish only the cell in progress when cancellation arrives");
			assertEquals(Result.CANCELLED, replies.getLast().code());
			assertTrue(fixture.store.disk.requests().isEmpty());
			assertTrue(fixture.offers.isEmpty());

			// A fresh request with a simulated microsecond per cell needs several bounded worker slices.
			service.control(operator, new Pregenerate(key), replies::add);
			fixture.planner.visit = () -> fixture.now += TimeUnit.MICROSECONDS.toNanos(1);
			service.tick();
			assertEquals(RequestState.DISCOVERING, fixture.controller.pending().rows().getFirst().state());
			assertTrue(fixture.offers.isEmpty());
			for (int i = 0; i < 9 && fixture.offers.isEmpty(); i++) service.tick();
			assertEquals(1024 + side * side, fixture.planner.visited);
			assertEquals(List.of(1), fixture.offers);
		}
	}

	@Test
	void pauseAndWorkerGateHoldDiscoveryAndAdmissionWithoutLosingProgress() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(5, 5, 4096);
		fixture.store.disk = PregenerationRequests.NONE.with(stored(key));
		Flight flight = fixture.flight(1);
		fixture.planner.plan(key, 17, flight);

		fixture.controller.tick(true, () -> false);
		assertEquals(1, fixture.store.loads);
		assertEquals(RequestState.QUEUED, fixture.controller.pending().rows().getFirst().state());
		assertTrue(fixture.planner.scans.isEmpty());
		fixture.planner.visit = () -> {
			if (fixture.planner.visited == 15) fixture.now += TimeUnit.MILLISECONDS.toNanos(50);
		};
		fixture.tick();
		assertEquals(16, fixture.planner.visited);
		assertEquals(RequestState.DISCOVERING, fixture.controller.pending().rows().getFirst().state());
		fixture.controller.tick(true, () -> true);
		assertEquals(16, fixture.planner.visited);

		AtomicBoolean mayContinue = new AtomicBoolean(true);
		fixture.planner.visit = () -> mayContinue.set(false);
		fixture.controller.tick(false, mayContinue::get);
		assertEquals(17, fixture.planner.visited);
		assertTrue(fixture.offers.isEmpty());
		fixture.tick();
		assertEquals(List.of(key), fixture.planner.scans);
		assertEquals(List.of(1), fixture.offers);
		assertEquals(1, fixture.controller.pending().count());
		flight.set(State.READY, Reason.NONE);
		fixture.controller.tick(true, () -> true);
		assertEquals(0, fixture.controller.pending().count());
	}

	@Test
	void cancellationPersistsBeforeDroppingRemainingTargetsAndLetsSharedFlightDrain() {
		Fixture fixture = new Fixture();
		RequestKey first = new RequestKey(-100, 20, 256);
		RequestKey second = new RequestKey(100, 20, 0);
		Flight admitted = fixture.flight(1);
		fixture.planner.plan(first, 1, admitted, fixture.flight(2));
		fixture.planner.plan(second, 1, fixture.flight(3));
		List<Outcome> original = new ArrayList<>();
		fixture.controller.enqueue(first, original::add);
		fixture.controller.enqueue(second, outcome -> {});
		fixture.tick();

		fixture.store.failNext = true;
		assertEquals(Result.PERSISTENCE_FAILED, fixture.controller.cancel(first).code());
		assertEquals(List.of(stored(first), stored(second)), fixture.store.disk.requests());
		assertEquals(2, fixture.controller.pending().count());
		assertTrue(original.isEmpty());

		Outcome cancelled = new Outcome(Result.CANCELLED, first, 0);
		assertEquals(cancelled, fixture.controller.cancel(first));
		assertEquals(List.of(cancelled), original);
		assertEquals(List.of(stored(second)), fixture.store.disk.requests());
		assertEquals(State.QUEUED, admitted.state);
		fixture.tick();
		assertEquals(List.of(1), fixture.offers);
		admitted.set(State.READY, Reason.NONE);
		fixture.tick();
		assertEquals(List.of(1, 3), fixture.offers);
	}

	@Test
	void replaysOneLogicalTupleAndKeepsLegacyRowsThatCannotEnterDiscovery() {
		Fixture fixture = new Fixture();
		RequestKey valid = new RequestKey(10, -8, 0);
		RequestKey oversized = new RequestKey(15, -8, 8192);
		Request unrepresentable = new Request(Integer.MAX_VALUE, 10, 0);
		fixture.store.disk = PregenerationRequests.NONE.with(stored(valid)).with(stored(oversized)).with(stored(valid)).with(unrepresentable);
		Flight ready = fixture.flight(1);
		ready.set(State.READY, Reason.NONE);
		fixture.planner.plan(valid, 1, ready);

		fixture.controller.tick(true, () -> true);
		ManualPregenerationController.Pending before = fixture.controller.pending();
		assertEquals(3, before.count());
		assertEquals(List.of(valid, oversized), before.rows().stream().map(row -> row.key()).toList());
		assertEquals(Reason.CAPACITY, before.rows().get(1).reason());
		assertEquals(0, fixture.store.saves);
		fixture.tick();
		fixture.tick();
		assertEquals(List.of(valid), fixture.planner.scans);
		assertTrue(fixture.offers.isEmpty());
		assertEquals(List.of(stored(oversized), unrepresentable), fixture.store.disk.requests());
		assertEquals(2, fixture.controller.pending().count());
		assertEquals(3, before.count());
		assertThrows(UnsupportedOperationException.class, () -> before.rows().clear());
		assertEquals(Result.CANCELLED, fixture.controller.cancel(oversized).code());
		assertEquals(List.of(unrepresentable), fixture.store.disk.requests());
	}

	@Test
	void changingModeReplacesOneDurableRowAndCancellationStillUsesTheArea() {
		var fixture = new Fixture();
		var key = new RequestKey(10, -8, 64);
		var queue = fixture.controller;
		assertEquals(Result.QUEUED, queue.enqueue(key, FastMode.FAST, ignored -> {}).code());
		fixture.store.failNext = true;
		assertEquals(Result.PERSISTENCE_FAILED, queue.enqueue(key, FastMode.STANDARD, ignored -> {}).code());
		assertEquals(FastMode.FAST, queue.pending().rows().getFirst().mode());
		assertEquals(Result.QUEUED, queue.enqueue(key, FastMode.STANDARD, ignored -> {}).code());
		assertEquals(Result.ALREADY_QUEUED, queue.enqueue(key, ignored -> {}).code());
		assertEquals(List.of(new Request(10, -8, 64, FastMode.STANDARD)), fixture.store.disk.requests());
		var reopened = new ManualPregenerationController(fixture.store, fixture.planner, () -> 0L);
		reopened.tick(true, () -> true);
		assertEquals(1, reopened.pending().count());
		assertEquals(FastMode.STANDARD, reopened.pending().rows().getFirst().mode());
		assertEquals(Result.CANCELLED, reopened.cancel(key).code());
		assertTrue(fixture.store.disk.requests().isEmpty());
	}

	@Test
	void appliesCapacityBeforeWritingAndNeverOffersAnUndurableAdmission() {
		Fixture fixture = new Fixture();
		RequestKey first = new RequestKey(0, 0, 0);
		fixture.planner.plan(first, 1, fixture.flight(1));
		fixture.store.failNext = true;
		assertEquals(Result.PERSISTENCE_FAILED, fixture.controller.enqueue(first, outcome -> {}).code());
		fixture.tick();
		assertEquals(0, fixture.controller.pending().count());
		assertTrue(fixture.planner.scans.isEmpty());
		assertTrue(fixture.store.disk.requests().isEmpty());

		for (int x = 0; x < HydrologyLimits.MAX_NEW_PENDING; x++) {
			assertEquals(Result.QUEUED, fixture.controller.enqueue(new RequestKey(x, 0, 0), outcome -> {}).code());
		}
		assertEquals(Result.CAPACITY, fixture.controller.enqueue(new RequestKey(-1, 0, 0), outcome -> {}).code());
		assertEquals(HydrologyLimits.MAX_NEW_PENDING + 1, fixture.store.saves);
		assertEquals(HydrologyLimits.MAX_NEW_PENDING, fixture.controller.pending().count());
		assertEquals(HydrologyLimits.MAX_PENDING_ROWS, fixture.controller.pending().rows().size());
		assertEquals(Result.ALREADY_QUEUED, fixture.controller.enqueue(first, outcome -> {}).code());
	}

	@Test
	void keepsReplayedCommitIdempotentAfterCleanupSaveFailure() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(6, -6, 0);
		Flight ready = fixture.flight(1);
		ready.set(State.READY, Reason.NONE);
		fixture.planner.plan(key, 1, ready);
		List<Outcome> replies = new ArrayList<>();
		fixture.controller.enqueue(key, replies::add);
		fixture.store.failNext = true;
		fixture.tick();

		assertEquals(List.of(new Outcome(Result.PERSISTENCE_FAILED, key, 1)), replies);
		assertEquals(Reason.IO_ERROR, fixture.controller.pending().rows().getFirst().reason());
		assertEquals(List.of(stored(key)), fixture.store.disk.requests());
		fixture.tick();
		assertEquals(2, fixture.store.saves);

		ManualPregenerationController reopened = new ManualPregenerationController(fixture.store, fixture.planner, () -> fixture.now);
		reopened.tick(true, () -> true);
		assertEquals(1, reopened.pending().count());
		assertEquals(Result.ALREADY_QUEUED, reopened.enqueue(key, replies::add).code());
		reopened.tick(false, () -> true);
		assertTrue(fixture.store.disk.requests().isEmpty());
		assertEquals(0, reopened.pending().count());
		assertTrue(fixture.offers.isEmpty());
	}

	@Test
	void distinguishesSynchronousVerifiedRecallFromAComputation() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(6, -6, 0);
		Flight cold = fixture.flight(1);
		Target verifiedRecall = new Target(cold.target().status(), () -> cold.set(State.READY, Reason.NONE));
		fixture.planner.plans.put(key, new Plan(1, List.of(verifiedRecall)));
		List<Outcome> replies = new ArrayList<>();
		fixture.controller.enqueue(key, replies::add);
		fixture.tick();
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.ALREADY_COMMITTED, key, 1)), replies);
		assertTrue(fixture.store.disk.requests().isEmpty());
		assertTrue(fixture.offers.isEmpty());
	}

	@Test
	void retriesCleanupInPlaceWithoutRediscoveringDurablySettledTargets() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(6, -6, 64);
		Flight ready = fixture.flight(1);
		Flight refused = fixture.flight(2);
		ready.set(State.READY, Reason.NONE);
		refused.set(State.REFUSED, Reason.OVER_NODE_BUDGET);
		fixture.planner.plan(key, 1, ready, refused);
		List<Outcome> replies = new ArrayList<>();
		fixture.controller.enqueue(key, replies::add);
		fixture.tick();
		assertEquals(1, fixture.controller.pending().rows().getFirst().settled());
		fixture.store.failNext = true;
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.PERSISTENCE_FAILED, key, 1)), replies);
		assertEquals(2, fixture.controller.pending().rows().getFirst().settled());
		assertEquals(List.of(stored(key)), fixture.store.disk.requests());

		fixture.now += TimeUnit.SECONDS.toNanos(1);
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.PERSISTENCE_FAILED, key, 1), new Outcome(Result.UNAVAILABLE, key, 1)), replies);
		assertEquals(List.of(key), fixture.planner.scans);
		assertTrue(fixture.store.disk.requests().isEmpty());
		assertTrue(fixture.offers.isEmpty());
	}

	@Test
	void exhaustsTransientRetriesThenContinuesWithTheNextTargetAndReportsPartialFailure() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(-6, 6, 64);
		Flight failing = fixture.flight(1);
		Flight flight = fixture.flight(2);
		fixture.planner.plan(key, 1, failing, flight);
		List<Outcome> initial = new ArrayList<>();
		fixture.controller.enqueue(key, initial::add);
		fixture.tick();
		for (int delay : List.of(30, 60, 120)) {
			int offers = fixture.offers.size();
			failing.set(State.TEMPORARILY_UNAVAILABLE, Reason.NOT_ENOUGH_MEMORY);
			fixture.tick();
			assertEquals(Reason.NOT_ENOUGH_MEMORY, fixture.controller.pending().rows().getFirst().reason());
			fixture.now += TimeUnit.SECONDS.toNanos(delay - 1);
			fixture.tick();
			assertEquals(offers, fixture.offers.size());
			fixture.now += TimeUnit.SECONDS.toNanos(1);
			fixture.tick();
			assertEquals(offers + 1, fixture.offers.size());
		}
		failing.set(State.TEMPORARILY_UNAVAILABLE, Reason.NOT_ENOUGH_MEMORY);
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.RETRY_PENDING, key, 0)), initial);
		assertEquals(List.of(1, 1, 1, 1), fixture.offers);
		assertEquals(List.of(new HydrologySnapshot.Pending(key, RequestState.ACTIVE, Reason.NONE, 2, 1)),
			fixture.controller.pending().rows());
		assertEquals(List.of(stored(key)), fixture.store.disk.requests());
		assertEquals(1, fixture.store.saves);

		fixture.tick();
		assertEquals(List.of(1, 1, 1, 1, 2), fixture.offers);
		flight.set(State.TEMPORARILY_UNAVAILABLE, Reason.NOT_ENOUGH_MEMORY);
		fixture.tick();
		assertEquals(RequestState.RETRY_PENDING, fixture.controller.pending().rows().getFirst().state(),
			"the second target has its own retry budget");

		RequestKey sea = new RequestKey(100, 100, 0);
		List<Outcome> retries = new ArrayList<>();
		fixture.planner.plan(sea, 1);
		fixture.controller.enqueue(sea, retries::add);
		fixture.tick();
		assertEquals(List.of(new Outcome(Result.NO_OWNED_LAND, sea, 0)), retries);
		assertEquals(List.of(stored(key)), fixture.store.disk.requests());
		assertEquals(Result.QUEUED, fixture.controller.enqueue(key, retries::add).code());
		fixture.tick();
		assertEquals(List.of(1, 1, 1, 1, 2, 2), fixture.offers);
		flight.set(State.READY, Reason.NONE);
		fixture.tick();
		assertEquals(new Outcome(Result.UNAVAILABLE, key, 1), retries.getLast());
		assertEquals(0, fixture.controller.pending().count());
		assertTrue(fixture.store.disk.requests().isEmpty());
	}

	@Test
	void finalTargetThrowingOnEveryOfferFinishesAsUnavailable() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(-6, 6, 0);
		Target failing = new Target(fixture.flight(1).target().status(), () -> {
			fixture.offers.add(1);
			throw LandmassUnavailableException.memory("simulated admission refusal", 512, null);
		});
		fixture.planner.plans.put(key, new Plan(1, List.of(failing)));
		List<Outcome> replies = new ArrayList<>();
		fixture.controller.enqueue(key, replies::add);
		fixture.tick();
		for (int delay : List.of(30, 60, 120)) {
			fixture.now += TimeUnit.SECONDS.toNanos(delay);
			fixture.tick();
		}
		assertEquals(List.of(1, 1, 1, 1), fixture.offers);
		assertEquals(List.of(new Outcome(Result.RETRY_PENDING, key, 0), new Outcome(Result.UNAVAILABLE, key, 0)), replies);
		assertEquals(0, fixture.controller.pending().count());
		assertTrue(fixture.store.disk.requests().isEmpty());
	}

	@Test
	void resumesAScanAtTheFailedCellAfterTypedMemoryRefusal() {
		Fixture fixture = new Fixture();
		RequestKey key = new RequestKey(5, 5, 512);
		fixture.planner.plan(key, 3, fixture.flight(1));
		AtomicBoolean failOnce = new AtomicBoolean(true);
		fixture.planner.visit = () -> {
			if (fixture.planner.visited == 1 && failOnce.getAndSet(false)) {
				throw LandmassUnavailableException.memory("simulated admission refusal", 512, null);
			}
		};
		List<Outcome> replies = new ArrayList<>();
		fixture.controller.enqueue(key, replies::add);
		fixture.tick();
		assertEquals(1, fixture.planner.visited);
		assertEquals(Reason.NOT_ENOUGH_MEMORY, fixture.controller.pending().rows().getFirst().reason());
		assertEquals(List.of(new Outcome(Result.RETRY_PENDING, key, 0)), replies);
		assertTrue(fixture.offers.isEmpty());

		fixture.now += TimeUnit.SECONDS.toNanos(30);
		fixture.tick();
		assertEquals(3, fixture.planner.visited);
		assertEquals(List.of(key), fixture.planner.scans);
		assertEquals(List.of(1), fixture.offers);
	}

	private static Request stored(RequestKey key) {
		return new Request(key.x(), key.z(), key.radius());
	}

	private static Peer peer(BooleanSupplier operator, List<HydrologyUpdate> updates) {
		return new Peer(new Object(), () -> true, operator, () -> new Border(-1024, -1024, 1024, 1024), updates::add);
	}

	private static List<ControlResult> controlResults(List<HydrologyUpdate> updates) {
		return updates.stream().map(HydrologyUpdate::body).filter(ControlResult.class::isInstance).map(ControlResult.class::cast).toList();
	}

	private static final class Fixture implements HydrologyService.World {
		final FakeStore store = new FakeStore();
		final FakePlanner planner = new FakePlanner(this.store);
		final List<Integer> offers = new ArrayList<>();
		long now;
		final ManualPregenerationController controller = new ManualPregenerationController(this.store, this.planner, () -> this.now);

		void tick() {
			this.controller.tick(false, () -> true);
		}

		Flight flight(int id) {
			return new Flight(id, this.offers);
		}

		HydrologyService service(Executor viewWorker) {
			return new HydrologyService(this, Runnable::run, viewWorker, Runnable::run, () -> this.now);
		}

		@Override
		public void advanceIndex() {
		}

		@Override
		public HydrologySnapshot snapshot(boolean detailed, String after, int limit, List<HydrologyMapTile.States> states) {
			var pending = this.controller.pending();
			var activity = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 0, pending.count(), 0, 0, 0, 0);
			var settings = new HydrologySnapshot.Settings(2048, 0, 0, 2, 4, 8, 1, Quality.PRESET, Quality.DRAFT, 12 << 20);
			return new HydrologySnapshot(activity, detailed ? settings : null, List.of(), null, true,
				detailed ? pending.rows() : List.of(), states);
		}

		@Override
		public HydrologyMapTile tile(HydrologyMapTile.Key key) {
			throw new AssertionError("No map tiles were requested");
		}

		@Override
		public HydrologyMapTile.States states(HydrologyMapTile tile) {
			throw new AssertionError("No map tiles were requested");
		}

		@Override
		public HydrologyRiverTile rivers(HydrologyMapTile.Key key) {
			throw new AssertionError("No river tiles were requested");
		}

		@Override
		public Outcome apply(Control control, Border border, Consumer<Outcome> terminal) {
			return switch (control) {
				case Pregenerate request -> this.controller.enqueue(request.key(), request.mode(), terminal);
				case Cancel cancel -> this.controller.cancel(cancel.key());
				default -> throw new AssertionError("Expected a pregeneration control");
			};
		}

		@Override
		public boolean hasPregenerationWork() {
			return this.controller.pending().count() > 0;
		}

		@Override
		public void advancePregeneration(BooleanSupplier mayContinue) {
			this.controller.tick(false, mayContinue);
		}
	}

	private static final class FakeStore implements ManualPregenerationController.Store {
		PregenerationRequests disk = PregenerationRequests.NONE;
		int loads;
		int saves;
		boolean failNext;

		@Override
		public PregenerationRequests load() {
			this.loads++;
			return this.disk;
		}

		@Override
		public void save(PregenerationRequests requests) throws IOException {
			this.saves++;
			if (this.failNext) {
				this.failNext = false;
				throw new IOException("simulated interrupted save");
			}
			this.disk = requests;
		}
	}

	private record Plan(int cells, List<Target> targets) {
	}

	private static final class FakePlanner implements ManualPregenerationController.Planner {
		final FakeStore store;
		final Map<RequestKey, Plan> plans = new HashMap<>();
		final List<RequestKey> scans = new ArrayList<>();
		int visited;
		Runnable visit = () -> {};

		FakePlanner(FakeStore store) {
			this.store = store;
		}

		void plan(RequestKey key, int cells, Flight... ordered) {
			List<Target> targets = new ArrayList<>();
			for (Flight flight : ordered) {
				targets.add(flight.target());
			}
			this.plans.put(key, new Plan(cells, targets));
		}

		@Override
		public Scan scan(RequestKey key) {
			assertTrue(this.store.disk.requests().contains(stored(key)));
			this.scans.add(key);
			Plan plan = this.plans.get(key);
			return new Scan() {
				int remaining = plan.cells();

				@Override
				public boolean advance(int maxCells, BooleanSupplier mayContinue) {
					for (int cell = 0; cell < maxCells && this.remaining > 0 && mayContinue.getAsBoolean(); cell++) {
						FakePlanner.this.visit.run();
						this.remaining--;
						FakePlanner.this.visited++;
					}
					return this.remaining == 0;
				}

				@Override
				public List<Target> targets() {
					assertEquals(0, this.remaining);
					return plan.targets();
				}
			};
		}
	}

	private static final class Flight {
		final int id;
		final List<Integer> offers;
		State state = State.UNCOMPUTED;
		Reason reason = Reason.NONE;

		Flight(int id, List<Integer> offers) {
			this.id = id;
			this.offers = offers;
		}

		void set(State state, Reason reason) {
			this.state = state;
			this.reason = reason;
		}

		Target target() {
			return new Target(() -> new Landmass(String.format("%032x", this.id), null, null, this.state, QueueState.NONE,
				null, null, -1, 0, null, 0, -1, -1, -1, this.reason, Origin.LIVE), () -> {
				this.offers.add(this.id);
				if (this.state != State.COMPUTING) {
					this.set(State.QUEUED, Reason.NONE);
				}
			});
		}
	}
}
