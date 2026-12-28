package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

/** The exact unfinished tile. A cache replacement at the same position is a different request. */
public interface PendingTile {
	long NO_CHUNK = Long.MIN_VALUE;
	long queuedBy();
	Object cache();
}
