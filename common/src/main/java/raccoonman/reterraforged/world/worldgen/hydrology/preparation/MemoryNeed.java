package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.jetbrains.annotations.Nullable;

/**
 * What a step that was refused for memory needs.
 *
 * @param bytes the whole workspace of the step in bytes, with what it already held; negative when unknown
 * @param besideReserve whether the reserve of an in-game computation has to stay free beside it; a read of a stored entry keeps none
 * @param alone whether no other workspace held memory from the start of the work to the refusal
 * @param round the round of collections that was made for this very step before it was refused again; null when there was none
 * @param forecast whether bytes is the estimated peak of the whole computation. Only idle work has to fit as a whole before it
 *        begins, so this says nothing about any other request for the same landmass
 */
public record MemoryNeed(long bytes, boolean besideReserve, boolean alone, MemoryVerdict.@Nullable Round round, boolean forecast) {
	/** A refusal that names no amount. */
	public static final MemoryNeed UNKNOWN = new MemoryNeed(-1L, true, false);

	public MemoryNeed(long bytes, boolean besideReserve, boolean alone) {
		this(bytes, besideReserve, alone, null, false);
	}

	public boolean known() { return this.bytes >= 0L; }

	MemoryNeed after(MemoryVerdict.Round round) { return new MemoryNeed(this.bytes, this.besideReserve, this.alone, round, this.forecast); }
}
