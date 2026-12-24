package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession.Forecast;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession.State;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

// What the editor does with the estimate: wait for the input to settle, cancel what the input made stale, never leave a run behind.
class FluvialEstimateSessionTest {
	private static final Forecast ANSWER = new Forecast(new WallSeconds(3600, 4800, 10800), 1);

	private long now;
	private final List<Throwable> logged = new ArrayList<>();
	private final FluvialEstimateSession session = new FluvialEstimateSession(() -> this.now, 800L, this.logged::add);

	/** One started estimate: the run the launcher handed out and the flag it was given. */
	private static final class Started {
		final CompletableFuture<Optional<Forecast>> future = new CompletableFuture<>();
		BooleanSupplier cancelled;
	}

	private final List<Started> started = new ArrayList<>();

	private FluvialEstimateSession.Launch launch() {
		return cancelled -> {
			Started run = new Started();
			run.cancelled = cancelled;
			this.started.add(run);
			return run.future;
		};
	}

	private void settle() {
		this.now += 800L;
		this.session.tick(false);
	}

	@Test
	void nothingStartsUntilTheInputHasBeenStillForTheDebounceTime() {
		this.session.update("a", this.launch());
		assertEquals(State.ESTIMATING, this.session.state());
		assertFalse(this.session.allowsStart());
		this.now += 799L;
		this.session.tick(false);
		assertEquals(0, this.started.size());
		this.now += 1L;
		this.session.tick(false);
		assertEquals(1, this.started.size());
		assertTrue(this.session.running());
	}

	@Test
	void everyChangeRestartsTheWait() {
		this.session.update("a", this.launch());
		this.now += 700L;
		this.session.update("b", this.launch());
		this.now += 700L;
		this.session.tick(false);
		assertEquals(0, this.started.size(), "the second change moved the due time");
		this.now += 100L;
		this.session.tick(false);
		assertEquals(1, this.started.size());
	}

	@Test
	void anAnswerShowsTheForecast() {
		this.session.update("a", this.launch());
		this.settle();
		this.started.get(0).future.complete(Optional.of(ANSWER));
		assertEquals(State.READY, this.session.state());
		assertSame(ANSWER, this.session.forecast());
		assertFalse(this.session.running());
	}

	@Test
	void aChangedInputCancelsTheRunAndIgnoresItsLateAnswer() {
		this.session.update("a", this.launch());
		this.settle();
		Started first = this.started.get(0);
		assertFalse(first.cancelled.getAsBoolean());
		this.session.update("b", this.launch());
		assertTrue(first.cancelled.getAsBoolean(), "the stale run is told to stop");
		assertTrue(first.future.isCancelled(), "and its job is dropped from the queue");
		assertEquals(State.ESTIMATING, this.session.state());
		first.future.complete(Optional.of(ANSWER));
		assertNull(this.session.forecast(), "an answer for the old input never shows");
		this.settle();
		assertEquals(2, this.started.size());
		this.started.get(1).future.complete(Optional.of(new Forecast(new WallSeconds(60, 120, 180), 3)));
		assertEquals(120.0, this.session.forecast().seconds().central());
		assertEquals(3, this.session.forecast().islands());
	}

	@Test
	void theSameInputKeepsItsRunAndItsAnswer() {
		this.session.update("a", this.launch());
		this.settle();
		this.session.update("a", this.launch());
		this.settle();
		assertEquals(1, this.started.size());
		assertFalse(this.started.get(0).cancelled.getAsBoolean());
		this.started.get(0).future.complete(Optional.of(ANSWER));
		this.session.update("a", this.launch());
		this.settle();
		assertEquals(State.READY, this.session.state());
		assertEquals(1, this.started.size());
	}

	@Test
	void noRequestHidesTheLineAndCancelsTheRun() {
		this.session.update("a", this.launch());
		this.settle();
		this.session.update(null, null);
		assertTrue(this.started.get(0).cancelled.getAsBoolean());
		assertEquals(State.HIDDEN, this.session.state());
		this.settle();
		assertEquals(1, this.started.size(), "nothing starts for no request");
	}

	@Test
	void aFailureShowsUnavailableUntilTheInputChanges() {
		this.session.update("a", this.launch());
		this.settle();
		RuntimeException failure = new IllegalStateException("refused");
		this.started.get(0).future.completeExceptionally(failure);
		assertEquals(State.UNAVAILABLE, this.session.state());
		assertTrue(this.session.allowsStart(), "An unrelated ETA failure cannot prevent a computation");
		assertEquals(List.of(failure), this.logged);
		this.settle();
		assertEquals(1, this.started.size(), "a failed request is not retried every frame");
		this.session.update("b", this.launch());
		assertEquals(State.ESTIMATING, this.session.state());
	}

	@Test
	void aLauncherThatThrowsShowsUnavailable() {
		this.session.update("a", cancelled -> {
			throw new IllegalStateException("closed");
		});
		this.settle();
		assertEquals(State.UNAVAILABLE, this.session.state());
		assertFalse(this.session.running());
	}

	@Test
	void aModeWithoutAModelShowsNothing() {
		this.session.update("a", this.launch());
		this.settle();
		this.started.get(0).future.complete(Optional.empty());
		assertEquals(State.HIDDEN, this.session.state());
	}

	@Test
	void aRunTheExecutorDroppedIsNotAskedAgain() {
		this.session.update("a", this.launch());
		this.settle();
		this.started.get(0).future.completeExceptionally(new CancellationException("superseded"));
		assertEquals(State.HIDDEN, this.session.state());
		this.settle();
		this.settle();
		assertEquals(1, this.started.size());
	}

	@Test
	void pausingCancelsTheRunAndItStartsAgainAfterwards() {
		this.session.update("a", this.launch());
		this.settle();
		this.session.tick(true);
		assertTrue(this.started.get(0).cancelled.getAsBoolean());
		assertFalse(this.session.running());
		assertFalse(this.session.allowsStart());
		assertEquals(State.HIDDEN, this.session.state(), "no running estimate, nothing to show while paused");
		this.session.tick(true);
		assertEquals(1, this.started.size());
		this.session.tick(false);
		assertEquals(2, this.started.size());
		assertEquals(State.ESTIMATING, this.session.state());
	}

	@Test
	void anAnswerStaysOnShowWhilePaused() {
		this.session.update("a", this.launch());
		this.settle();
		this.started.get(0).future.complete(Optional.of(ANSWER));
		this.session.tick(true);
		assertEquals(State.READY, this.session.state());
		this.session.tick(false);
		assertEquals(1, this.started.size(), "a finished estimate is not computed again");
	}

	@Test
	void suspendingFreesTheExecutorForStart() {
		this.session.update("a", this.launch());
		this.settle();
		this.session.suspend();
		assertTrue(this.started.get(0).cancelled.getAsBoolean());
		assertFalse(this.session.running());
		this.session.tick(true);
		this.session.tick(false);
		assertEquals(2, this.started.size(), "it runs again once Start no longer holds the executor");
	}

	@Test
	void closingCancelsTheRunAndNothingAfterItStarts() {
		this.session.update("a", this.launch());
		this.settle();
		this.session.close();
		assertTrue(this.started.get(0).cancelled.getAsBoolean());
		assertEquals(State.HIDDEN, this.session.state());
		this.started.get(0).future.complete(Optional.of(ANSWER));
		assertNull(this.session.forecast());
		this.session.update("b", this.launch());
		this.settle();
		assertEquals(1, this.started.size());
		assertEquals(State.HIDDEN, this.session.state());
	}
}
