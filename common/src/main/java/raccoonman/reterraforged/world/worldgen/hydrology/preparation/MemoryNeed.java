package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.jetbrains.annotations.Nullable;

/**
 * What a step that was refused for memory needs.
 *
 * @param bytes the whole workspace of the step in bytes, with what it already held; negative when unknown
 * @param besideReserve whether the reserve of an in-game computation has to stay free beside it; a read of a stored entry keeps none
 * @param alone whether no other workspace held memory from the start of the work to the refusal
 * @param round the round of collections that was made for this very step before it was refused again; null when there was none
 * @param forecast whether bytes is an estimate from before the work began: what it needs until its first routing, or in all when it is QUICK.
 *        Only background work has to have that much before it begins, so this says nothing about a request that somebody waits for
 * @param lostBytes how much less room than before the work had when it was refused for its own sake: it holds more than it has named, or the
 *        game has grown. 0 when others were in its way or nothing was lost
 */
public record MemoryNeed(long bytes, boolean besideReserve, boolean alone, MemoryVerdict.@Nullable Round round, boolean forecast, long lostBytes) {
	/** A refusal that names no amount. */
	public static final MemoryNeed UNKNOWN = new MemoryNeed(-1L, true, false);

	public MemoryNeed(long bytes, boolean besideReserve, boolean alone) {
		this(bytes, besideReserve, alone, null, false, 0L);
	}

	public boolean known() { return this.bytes >= 0L; }

	MemoryNeed after(MemoryVerdict.Round round) {
		return new MemoryNeed(this.bytes, this.besideReserve, this.alone, round, this.forecast, this.lostBytes);
	}

	/**
	 * What background work needs before it begins the same landmass once more. It had room for its first steps and lost some of it on the way.
	 * The same would happen again, so there has to be room for that too.
	 */
	public MemoryNeed again() {
		return this.lostBytes == 0L ? this
			: new MemoryNeed(this.bytes + this.lostBytes, this.besideReserve, this.alone, this.round, this.forecast, 0L);
	}
}
