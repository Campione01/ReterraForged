package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleHeader;

/** R6: the payload half of the REALISTIC check at Create runs off the client thread and shows itself only when it takes a while. */
class RealisticCreateCheckTest {
	static final RealisticCreateCheck.Key KEY = key(List.of("vanilla", "file/pack.zip"), List.of("pack.zip 100 1"), 20261126L);

	@Test
	void aQuickCheckShowsNothingAndCreateGoesOnOnceItPassed() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		var resources = new Resources();
		int[] runs = {0};
		RealisticCreateCheck.FullCheck check = (progress) -> runs[0]++;

		assertFalse(RealisticCreateCheck.proceed(state, KEY, check, resources, host, System.nanoTime()), "Create waits for the payloads");
		assertTrue(state.checking());
		assertEquals(List.of(RealisticCreateCheck.PROGRESS_DELAY_MILLIS), host.delays, "the progress screen waits for the delay");
		host.runChecks();
		host.runClient();
		host.runTimers();
		assertEquals(List.of("create screen", "create"), host.events, "a check that ends within the delay shows nothing");
		assertTrue(resources.closed, "the check closes the packs it read");
		assertFalse(state.checking());

		var again = new Resources();
		assertTrue(RealisticCreateCheck.proceed(state, KEY, check, again, host, System.nanoTime()), "the same packs and request pass at once");
		assertEquals(1, runs[0], "the payloads are read once");
		assertTrue(again.closed);
	}

	@Test
	void aSlowCheckShowsItsProgressAfterTheDelayAndThenCreates() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		RealisticCreateCheck.proceed(state, KEY, (progress) -> {}, new Resources(), host, System.nanoTime());
		host.runTimers();
		assertEquals(List.of("progress"), host.events, "a check still running after the delay shows its progress");
		host.runChecks();
		host.runClient();
		assertEquals(List.of("progress", "create screen", "create"), host.events);
	}

	@Test
	void pressingCreateAgainWhileTheCheckRunsStartsNothing() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		int[] runs = {0};
		RealisticCreateCheck.proceed(state, KEY, (progress) -> runs[0]++, new Resources(), host, System.nanoTime());
		var second = new Resources();
		assertFalse(RealisticCreateCheck.proceed(state, KEY, (progress) -> runs[0]++, second, host, System.nanoTime()));
		assertTrue(second.closed, "the second press keeps no packs open");
		host.runChecks();
		assertEquals(1, runs[0], "one check per Create");
	}

	// Cancel during the check returns to Create World at once; whatever the check then finds is not used, and Create is not pressed.
	@Test
	void cancelMidCheckReturnsToCreateWorldAndUsesNoResult() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		var resources = new Resources();
		boolean[] stopped = {false};
		RealisticCreateCheck.proceed(state, KEY, (progress) -> {
			RealisticCreateCheck.cancel(state, (RealisticCreateCheck.Job) progress, host);
			stopped[0] = progress.cancelled();
		}, resources, host, System.nanoTime());
		host.runTimers();
		host.runChecks();
		host.runClient();
		assertTrue(stopped[0], "the check sees that it was cancelled");
		assertEquals(List.of("progress", "create screen"), host.events, "back to Create World, and Create is not pressed");
		assertFalse(state.checking());
		assertTrue(resources.closed);

		var thrown = new RealisticCreateCheck.State();
		var other = new FakeHost();
		RealisticCreateCheck.proceed(thrown, KEY, (progress) -> {
			RealisticCreateCheck.cancel(thrown, (RealisticCreateCheck.Job) progress, other);
			throw new CancellationException("stopped while reading");
		}, new Resources(), other, System.nanoTime());
		other.runChecks();
		other.runClient();
		assertEquals(List.of("create screen"), other.events, "a check stopped mid-read shows nothing more");
	}

	@Test
	void leavingCreateWorldStopsTheCheckAndDropsItsResult() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		boolean[] stopped = {false};
		RealisticCreateCheck.proceed(state, KEY, (progress) -> stopped[0] = progress.cancelled(), new Resources(), host, System.nanoTime());
		state.cancel();
		host.waiting = false;
		host.runTimers();
		host.runChecks();
		host.runClient();
		assertTrue(stopped[0], "leaving Create World stops the check");
		assertEquals(List.of(), host.events, "nothing is shown over the screen the player went to");
	}

	// A refusal found in the payloads is shown with the way back to the same Create World screen; Create is not pressed.
	@Test
	void aRefusalReturnsToCreateWorldWithItsSettings() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		RealisticCreateCheck.proceed(state, KEY, (progress) -> {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "fixture raster damaged");
		}, new Resources(), host, System.nanoTime());
		host.runChecks();
		host.runClient();
		assertEquals(List.of("refusal"), host.events);
		var refusal = host.refusals.getFirst();
		assertTrue(refusal.creatingWorld(), "the refusal is for a world being created");
		var choices = RealisticRefusalScreen.choices(refusal, host::showCreate, null);
		choices.getLast().action().run();
		assertEquals(List.of("refusal", "create screen"), host.events, "Back shows the Create World screen as it was");
		assertFalse(state.checking());
	}

	// What passed is tied to the packs, the folder's files, the binding and the seed: a change to any of them is checked again,
	// also when it happens between the pass and the press that the pass makes.
	@Test
	void aChangedStackOrRequestIsCheckedAgain() {
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		int[] runs = {0};
		RealisticCreateCheck.FullCheck check = (progress) -> runs[0]++;
		pass(state, KEY, check, host);
		assertTrue(RealisticCreateCheck.proceed(state, KEY, check, new Resources(), host, System.nanoTime()));
		var changes = List.of(
			key(List.of("file/pack.zip", "vanilla"), KEY.files(), KEY.seed()),
			key(KEY.packs(), List.of("pack.zip 100 2"), KEY.seed()),
			key(KEY.packs(), List.of("pack.zip 100 1", "other.zip 5 1"), KEY.seed()),
			key(KEY.packs(), KEY.files(), KEY.seed() + 1),
			new RealisticCreateCheck.Key(KEY.packs(), KEY.files(), ArtifactFingerprint.hashUtf8("another binding"), KEY.seed()));
		int expected = 1;
		for (var changed : changes) {
			assertFalse(RealisticCreateCheck.proceed(state, changed, check, new Resources(), host, System.nanoTime()), "changed: " + changed);
			host.runChecks();
			host.runClient();
			assertEquals(++expected, runs[0], "a changed stack or request is read again: " + changed);
		}
		assertFalse(RealisticCreateCheck.proceed(state, KEY, check, new Resources(), host, System.nanoTime()),
			"only the last stack that passed goes on without a check");
	}

	@Test
	void keyFreezesTheFileAndPackListsAndDistinguishesTheUpperSeedBits() {
		var packs = new ArrayList<>(KEY.packs());
		var files = new ArrayList<>(KEY.files());
		var snapshot = key(packs, files, KEY.seed());
		packs.clear();
		files.clear();
		assertEquals(KEY, snapshot);
		var host = new FakeHost();
		var state = new RealisticCreateCheck.State();
		pass(state, snapshot, progress -> {}, host);
		var changed = key(KEY.packs(), KEY.files(), KEY.seed() ^ (1L << 45));
		assertFalse(RealisticCreateCheck.proceed(state, changed, progress -> {}, new Resources(), host, System.nanoTime()));
		assertFalse(RealisticCreateCheck.proceed(state, KEY, progress -> {}, new Resources(), host, System.nanoTime()),
			"the previous pass cannot bypass a running check");
		state.cancel();
		host.runChecks();
		host.runClient();
		assertFalse(RealisticCreateCheck.proceed(state, KEY, progress -> {}, new Resources(), host, System.nanoTime()),
			"cancelling the new check must not resurrect the previous pass");
	}

	@Test
	void theProgressScreenFollowsTheCheck() {
		var job = new RealisticCreateCheck.Job(KEY, System.nanoTime());
		job.started(new BundleHeader(ArtifactFingerprint.hashUtf8("binding"), 6, 6, 1000));
		job.outlineFiles(3);
		job.landmasses(2);
		job.bytes(250);
		assertEquals(3, job.outlineFilesDone());
		assertEquals(6, job.outlineFilesTotal());
		assertEquals(2, job.landmassesDone());
		assertEquals(0.25F, job.fraction());
		job.bytes(5000);
		assertEquals(1.0F, job.fraction(), "re-read pages never fill the bar past its end");
	}

	private static void pass(RealisticCreateCheck.State state, RealisticCreateCheck.Key key, RealisticCreateCheck.FullCheck check, FakeHost host) {
		RealisticCreateCheck.proceed(state, key, check, new Resources(), host, System.nanoTime());
		host.runChecks();
		host.runClient();
	}

	static RealisticCreateCheck.Key key(List<String> packs, List<String> files, long seed) {
		return new RealisticCreateCheck.Key(packs, files, ArtifactFingerprint.hashUtf8("binding"), seed);
	}

	static final class Resources implements AutoCloseable {
		boolean closed;

		@Override
		public void close() {
			this.closed = true;
		}
	}

	/** Runs the check's thread, the client thread and the delay one step at a time, and records what the player would see. */
	static final class FakeHost implements RealisticCreateCheck.Host {
		final List<String> events = new ArrayList<>();
		final List<Long> delays = new ArrayList<>();
		final List<FluvialWorldPreflight.Refusal> refusals = new ArrayList<>();
		final Deque<Runnable> timers = new ArrayDeque<>();
		final Deque<Runnable> checks = new ArrayDeque<>();
		final Deque<Runnable> client = new ArrayDeque<>();
		RealisticCreateCheck.Job shown;
		boolean waiting = true;

		@Override
		public void later(long delayMillis, Runnable task) {
			this.delays.add(delayMillis);
			this.timers.add(task);
		}

		@Override
		public void onClientThread(Runnable task) {
			this.client.add(task);
		}

		@Override
		public void offClientThread(Runnable task) {
			this.checks.add(task);
		}

		@Override
		public boolean waiting(RealisticCreateCheck.Job job) {
			return this.waiting && (this.shown == null || this.shown == job);
		}

		@Override
		public void showProgress(RealisticCreateCheck.Job job) {
			this.shown = job;
			this.events.add("progress");
		}

		@Override
		public void showCreate() {
			this.shown = null;
			this.events.add("create screen");
		}

		@Override
		public void showRefusal(FluvialWorldPreflight.Refusal refusal) {
			this.refusals.add(refusal);
			this.events.add("refusal");
		}

		@Override
		public void create() {
			this.events.add("create");
		}

		void runTimers() {
			drain(this.timers);
		}

		void runChecks() {
			drain(this.checks);
		}

		void runClient() {
			drain(this.client);
		}

		private static void drain(Deque<Runnable> tasks) {
			while (!tasks.isEmpty()) {
				tasks.poll().run();
			}
		}
	}
}
