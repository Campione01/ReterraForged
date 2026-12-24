package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.TimeUnit;

/**
 * Who waits for the memory of a landmass right now. It says how long a shortage is waited out before a running game may be asked for an
 * explicit collection, and how soon after the last one ({@link AdmissionCollector#collectForPlayer}).
 */
public enum MemoryWaiter {
	/** Background work gives the game's own collections some time and never asks for one. */
	NOBODY,
	/** A player who has asked for the landmass by hand, with the command or on the hydrology screen. */
	REQUEST("a player has asked for the landmass", 3, 60),
	/** A chunk, while the server runs. */
	CHUNK("a player's chunk waits", 20, 60),
	/** A travel or an arrival, while the server runs. */
	ARRIVAL("a player waits for a travel or an arrival", 3, 60),
	/** The server thread itself, or either of the two above while it stands still. */
	SERVER("the server stands still", 3, 20),
	/** A chunk that a stopping server has to finish before it can save the world. */
	STOPPING("the server stops", 0, 5),
	/** The world is closed, or a stopping server has waited long enough: a shortage is refused at once. */
	STOPPED;

	/** For the log. */
	final String reason;
	/** The time the game's own collections get first, and the least time since the last explicit one of the whole program. */
	final long graceNanos, intervalNanos;

	MemoryWaiter() {
		this.reason = "";
		this.graceNanos = this.intervalNanos = Long.MAX_VALUE;
	}

	MemoryWaiter(String reason, long graceSeconds, long intervalSeconds) {
		this.reason = reason;
		this.graceNanos = TimeUnit.SECONDS.toNanos(graceSeconds);
		this.intervalNanos = TimeUnit.SECONDS.toNanos(intervalSeconds);
	}

	/** Whether the landmass is waited for, so that a refused computation is parked instead of failing. */
	public boolean waits() { return this != NOBODY && this != STOPPED; }

	/** Whether nothing in the world goes on meanwhile. */
	public boolean serverStands() { return this == SERVER || this == STOPPING; }

	/** Whether the wait may end without certainty, because somebody needs an answer. A stopping server decides nothing that way. */
	public boolean endsInDecision() { return this.waits() && this != STOPPING; }
}
