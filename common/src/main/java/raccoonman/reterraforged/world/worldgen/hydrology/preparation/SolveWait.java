package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;

/**
 * A running solve waits for the memory of its next step. It keeps what it holds, because it would have to start over otherwise, and tries the step
 * again when the heap can have changed: after a collection of the game, after another workspace has given memory back, and when enough seems to be
 * free. It never asks for a collection. Only a locked admission grants anything, so a wrong guess costs one more try.
 * <p>
 * The game comes first. It can grow while the solve waits, and nothing else would give this memory back in time. So the wait ends when a collection
 * shows that the game has begun to use the other half of the reserve, or that the step is out of reach.
 * <p>
 * All steps of one wait share its time. Its owner's coordinator uses it, holding no lock.
 */
final class SolveWait {
	/** The game can go on for a minute or longer without a collection. */
	static final long LONGEST_NANOS = TimeUnit.MINUTES.toNanos(5);
	/** How long background work has to stop once a player's landmass waits for its memory. */
	private static final long TURN_NANOS = TimeUnit.SECONDS.toNanos(10);
	private static final long LOOK_NANOS = TimeUnit.MILLISECONDS.toNanos(25), RETRY_NANOS = TimeUnit.SECONDS.toNanos(1);

	private final HeapReservations account;
	private final HeapReservations.Reservation workspace;
	private final BooleanSupplier cancelled, playerWaits, placeWanted;
	private final boolean drained;
	private final long begun;
	/** The collection that the account went by when the wait began. What it found is older than the refusal. */
	private final long before;
	/** Since when nothing but garbage has been in the way, and the collection that the account went by then. */
	private long garbageSince, beforeGarbage;

	/**
	 * @param playerWaits whether a player waits for this landmass now
	 * @param placeWanted whether something more urgent wants the slot of this solve
	 * @param drained whether no lane of the solve works now, so that it can give up its slot for the time of the wait. Otherwise it stays in it
	 *        and never waits there for another landmass while that one or a more urgent one needs the slot
	 */
	SolveWait(HeapReservations account, HeapReservations.Reservation workspace, BooleanSupplier cancelled, BooleanSupplier playerWaits,
			BooleanSupplier placeWanted, boolean drained) {
		this.account = account;
		this.workspace = workspace;
		this.cancelled = cancelled;
		this.playerWaits = playerWaits;
		this.placeWanted = placeWanted;
		this.drained = drained;
		this.begun = this.garbageSince = account.nanoTime();
		this.before = this.beforeGarbage = account.countedCollection();
	}

	/**
	 * @param refused why the step was refused
	 * @param step throws {@link HeapReservations.Shortage} while it does not fit
	 * @return the refusal that has ended the wait; null once the step is admitted
	 */
	HeapReservations.@Nullable Shortage await(HeapReservations.Shortage refused, Runnable step) {
		// A collection that has ended since the refusal would go unnoticed.
		boolean pause = !this.account.seesCollections();
		try {
			for (;;) {
				this.workspace.waitsFor(refused);
				if (refused.othersInTheWay()) {
					this.garbageSince = this.account.nanoTime();
					this.beforeGarbage = this.account.countedCollection();
				}
				if (!this.goesOn(refused)) return refused;
				long collections = this.account.collections(), releases = this.account.releases();
				if (pause) {
					var reason = refused;
					Runnable wait = () -> this.pause(reason, collections, releases);
					if (this.drained && Thread.currentThread() instanceof AdmissionCollector.GraphCoordinator coordinator) coordinator.awaitCollection(wait);
					else wait.run();
				}
				pause = true;
				LatticeSampler.checkCancelled(this.cancelled);
				try {
					step.run();
					return null;
				} catch (HeapReservations.Shortage again) {
					refused = again;
				}
			}
		} finally {
			this.workspace.waitsFor(null);
		}
	}

	/** Whether the step may still be admitted without a collection made for it, and whether this solve is the one that goes on waiting. */
	private boolean goesOn(HeapReservations.Shortage refused) {
		long now = this.account.nanoTime(), waited = now - this.begun;
		if (waited >= LONGEST_NANOS) return false;
		if (this.account.countedCollection() != this.before && this.account.crowded()) return false;
		boolean player = this.playerWaits.getAsBoolean();
		boolean slotNeeded = !this.drained && (this.placeWanted.getAsBoolean() || this.workspace.holdsUpAnother(player));
		// Where the JVM does not tell of its collections, nothing shows that more patience helps. A solve that stays in its slot leaves it in time.
		if (waited >= AdmissionCollector.INTERVAL_NANOS && (!this.account.seesCollections() || slotNeeded || player && !this.drained)) return false;
		if (!refused.othersInTheWay()) {
			// Garbage. For a player it can be collected.
			long limit = this.account.maxHeapBytes() - Origin.OTHER.headroom(this.account.maxHeapBytes());
			if (player || !refused.besideReserve() || refused.required() > limit) return false;
			// What a collection leaves can still hold old garbage, so the first ones do not decide.
			return now - this.garbageSince < AdmissionCollector.INTERVAL_NANOS || this.account.countedCollection() == this.beforeGarbage
				|| !this.workspace.farOff(refused);
		}
		return !slotNeeded && this.workspace.revoked() == null && (!this.workspace.blocksAnEarlierWait() || player && waited < TURN_NANOS);
	}

	private void pause(HeapReservations.Shortage refused, long collections, long releases) {
		long since = this.account.nanoTime();
		while (this.goesOn(refused) && !this.changed(refused, collections, releases, since)) {
			LatticeSampler.checkCancelled(this.cancelled);
			if (refused.othersInTheWay() && this.playerWaits.getAsBoolean()
				&& this.account.nanoTime() - this.begun >= MemoryWaiter.SERVER.graceNanos) this.account.askForRoom();
			this.account.pause(LOOK_NANOS);
		}
	}

	private boolean changed(HeapReservations.Shortage refused, long collections, long releases, long since) {
		if (this.account.collections() != collections || this.account.releases() != releases) return true;
		return refused.othersInTheWay() ? this.account.nanoTime() - since >= RETRY_NANOS
			: this.workspace.freeForProjection() >= refused.required();
	}
}
