package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

public enum ExportFailure {
	LIMIT_EXCEEDED,
	UNKNOWN_OR_UNREADY_ISLAND,
	SNAPSHOT_INVALID,
	TERRAIN_UNPORTABLE,
	IN_PROGRESS,
	WORLD_CLOSED,
	IO,
	/** The world was begun by an older producer. A datapack carries landmasses of this build's producer only. */
	OLDER_WORLD
}
