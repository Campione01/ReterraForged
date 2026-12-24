package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

/**
 * Why a landmass is wanted. The constants are in the order they are served: of two landmasses waiting for a computation the one
 * with the earlier constant goes first, and among equals the one asked for first. A landmass keeps the most urgent reason anyone
 * gave for it.
 */
public enum LandmassPriority {
	/** A thread is waiting for it: chunk generation, a tile, a point query. */
	BLOCKING,
	/** A player is about to be there: the far side of a portal, the target of a teleport. */
	ARRIVAL,
	/** Ahead of a player: the ring around them and the way they are moving. */
	START_AHEAD,
	/** A far-view tile was put off until the landmass is there. */
	FAR_VIEW,
	/** Asked for ahead of exploration, from the hydrology screen or a command. */
	PREGENERATION,
	/** Speculative pre-computation admitted only with tick and CPU headroom. */
	IDLE;

	/**
	 * Whether someone waits for the landmass now or will within moments; everything else is background. Such work gets the
	 * waiting worker allowance, not the background limits. A legacy (restartable) job of this kind is never paused and never
	 * stopped for other work. A resumable job is different: only BLOCKING is immune to a pause, and a resumable ARRIVAL job is
	 * suspended in place for a pause or for more urgent work (BLOCKING), keeping its state.
	 */
	public boolean waiting() {
		return this == BLOCKING || this == ARRIVAL;
	}

	LandmassPriority orMoreUrgent(LandmassPriority other) {
		return other.ordinal() < this.ordinal() ? other : this;
	}
}
