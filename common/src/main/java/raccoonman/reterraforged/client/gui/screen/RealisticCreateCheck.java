package raccoonman.reterraforged.client.gui.screen;

import java.util.List;
import java.util.concurrent.CancellationException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleCheckProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleHeader;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.CreateProof;

/**
 * The second half of the REALISTIC check at Create. Once the cheap checks have passed on the client thread, every landmass
 * payload of the pack that wins the world load is read off that thread, as the import reads it, before vanilla makes the world
 * folder or copies the packs. A check that ends within {@link #PROGRESS_DELAY_MILLIS} shows nothing; a longer one shows its
 * progress and a way back. A pass presses Create again, which goes on only while the packs and the request are the ones checked.
 */
public final class RealisticCreateCheck {
	public static final long PROGRESS_DELAY_MILLIS = 300;
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private RealisticCreateCheck() {
	}

	/**
	 * What a pass covers: the packs in load order, the files of the screen's datapack folder with their sizes and times, the
	 * binding that decides and the seed. Any change to them needs another check.
	 */
	public record Key(List<String> packs, List<String> files, ArtifactFingerprint binding, long seed) {
	}

	@FunctionalInterface
	public interface FullCheck {
		void run(Job progress) throws FluvialOverlayUnavailableException;
	}

	/** Where the check shows itself: on the client, Minecraft and its Create World screen. */
	public interface Host {
		/** Runs {@code task} on the client thread after {@code delayMillis}. */
		void later(long delayMillis, Runnable task);

		/** Runs {@code task} on the client thread. */
		void onClientThread(Runnable task);

		/** Runs {@code task} off the client thread. */
		void offClientThread(Runnable task);

		/** Whether the player is still on the Create World screen or on {@code job}'s progress screen. */
		boolean waiting(Job job);

		void showProgress(Job job);

		/** Shows the Create World screen with its settings as they were. */
		void showCreate();

		void showRefusal(FluvialWorldPreflight.Refusal refusal);

		/** Presses Create again. */
		void create();
	}

	/** What a Create World screen keeps between presses: the check on its way and what last passed. */
	public static final class State {
		@Nullable
		private Job running;
		@Nullable
		private Key passed;
		@Nullable
		private CreateProof proof;

		@Nullable CreateProof takeProof() {
			var result = this.proof;
			this.proof = null;
			return result;
		}

		public boolean checking() {
			return this.running != null;
		}

		/** Stops the check on its way, as leaving the Create World screen does; its result is not used. */
		public void cancel() {
			this.proof = null;
			if (this.running != null) {
				this.running.cancel();
				this.running = null;
			}
		}
	}

	/** One full check, followed by its progress screen from the check's own thread. */
	public static final class Job implements BundleCheckProgress {
		private final @Nullable Key key;
		@Nullable CreateProof proof;
		private volatile boolean committing;
		private final long pressedNanos;
		private final long cheapMillis;
		private volatile boolean cancelled;
		private volatile int outlineFiles;
		private volatile int outlineFilesDone;
		private volatile int landmasses;
		private volatile int landmassesDone;
		private volatile long payloadBytes;
		private volatile long bytesVerified;
		private volatile long bytesRead;

		Job(@Nullable Key key, long pressedNanos) {
			this.key = key;
			this.pressedNanos = pressedNanos;
			this.cheapMillis = (System.nanoTime() - pressedNanos) / 1_000_000L;
		}

		public @Nullable Key key() {
			return this.key;
		}

		@Override
		public void started(BundleHeader header) {
			this.outlineFiles = header.outlineFiles();
			this.landmasses = header.landmasses();
			this.payloadBytes = header.payloadBytes();
		}

		@Override
		public void outlineFiles(int done) {
			this.outlineFilesDone = done;
		}

		@Override
		public void landmasses(int done) {
			this.landmassesDone = done;
		}

		@Override
		public void bytes(long verified) {
			this.bytesVerified = verified;
		}

		@Override
		public void bytesRead(long read) {
			this.bytesRead = read;
		}

		@Override
		public boolean cancelled() {
			return this.cancelled;
		}

		@Override
		public synchronized void committing() {
			this.committing = true;
		}

		boolean cancellable() {
			return !this.committing && !this.cancelled;
		}

		synchronized void cancel() {
			if (!this.committing) this.cancelled = true;
		}

		public int outlineFilesTotal() {
			return this.outlineFiles;
		}

		public int outlineFilesDone() {
			return this.outlineFilesDone;
		}

		public int landmassesTotal() {
			return this.landmasses;
		}

		public int landmassesDone() {
			return this.landmassesDone;
		}

		/** The share of the payload bytes verified so far, from 0 to 1; bytes the check reads again do not move it. */
		public float fraction() {
			long total = this.payloadBytes;
			return total <= 0 ? 0.0F : (float) Math.min(1.0, (double) this.bytesVerified / total);
		}

		long elapsedMillis() {
			return (System.nanoTime() - this.pressedNanos) / 1_000_000L;
		}

		String summary() {
			return "checks without payloads " + this.cheapMillis + " ms; " + this.outlineFilesDone + "/" + this.outlineFiles + " outline files, " + this.landmassesDone + "/" + this.landmasses
				+ " landmasses, " + this.bytesVerified + " of " + this.payloadBytes + " payload bytes verified, " + this.bytesRead + " bytes read";
		}
	}

	sealed interface Outcome permits Passed, Refused, Cancelled, Unchecked {
	}

	record Passed() implements Outcome {
	}

	record Refused(FluvialWorldPreflight.Refusal refusal) implements Outcome {
	}

	record Cancelled() implements Outcome {
	}

	/** The check could not run here; the import when the world loads decides, as for packs this screen cannot read. */
	record Unchecked(Throwable failure) implements Outcome {
	}

	/**
	 * Called on Create once the cheap checks have passed; true when vanilla may go on, because these packs and this request
	 * passed before. Otherwise the full check starts, unless one is on its way, and {@code resources} stay open until it ends.
	 */
	public static boolean proceed(State state, Key key, FullCheck check, AutoCloseable resources, Host host, long pressedNanos) {
		if (key.equals(state.passed)) {
			close(resources);
			return true;
		}
		if (state.running != null) {
			close(resources);
			return false;
		}
		Job job = new Job(key, pressedNanos);
		state.running = job;
		host.later(PROGRESS_DELAY_MILLIS, () -> {
			if (state.running == job && host.waiting(job)) {
				host.showProgress(job);
			}
		});
		host.offClientThread(() -> {
			Outcome outcome;
			try {
				check.run(job);
				outcome = job.cancelled() ? new Cancelled() : new Passed();
			} catch (CancellationException stopped) {
				outcome = new Cancelled();
			} catch (FluvialOverlayUnavailableException refused) {
				LOGGER.warn("REALISTIC landscape check refused the world being created", refused);
				outcome = new Refused(FluvialWorldPreflight.Realistic.refusal(refused, true, false));
			} catch (Throwable failure) {
				LOGGER.warn("Could not check the REALISTIC landscape of the world being created; the check when it loads decides", failure);
				outcome = new Unchecked(failure);
			} finally {
				close(resources);
			}
			Outcome result = outcome;
			host.onClientThread(() -> finish(state, job, result, host));
		});
		return false;
	}

	/** The progress screen's Cancel: back to the Create World screen, leaving the check's result unused. */
	public static void cancel(State state, Job job, Host host) {
		job.cancel();
		if (state.running == job) {
			state.running = null;
		}
		host.showCreate();
	}

	static void finish(State state, Job job, Outcome outcome, Host host) {
		LOGGER.info("REALISTIC check of the selected datapack {} {} ms after Create ({})", describe(outcome), job.elapsedMillis(), job.summary());
		if (state.running != job) {
			return;
		}
		state.running = null;
		if (!host.waiting(job)) {
			return;
		}
		switch (outcome) {
			case Passed passed -> {
				state.passed = job.key;
				state.proof = job.proof;
				host.showCreate();
				host.create();
			}
			case Unchecked unchecked -> {
				state.passed = job.key;
				state.proof = null;
				host.showCreate();
				host.create();
			}
			case Refused refused -> host.showRefusal(refused.refusal());
			case Cancelled cancelled -> host.showCreate();
		}
	}

	private static String describe(Outcome outcome) {
		return switch (outcome) {
			case Passed passed -> "passed";
			case Refused refused -> "refused";
			case Cancelled cancelled -> "stopped";
			case Unchecked unchecked -> "could not run";
		};
	}

	private static void close(AutoCloseable resources) {
		try {
			resources.close();
		} catch (Exception failure) {
			LOGGER.warn("Could not close the datapacks of the REALISTIC check", failure);
		}
	}
}
