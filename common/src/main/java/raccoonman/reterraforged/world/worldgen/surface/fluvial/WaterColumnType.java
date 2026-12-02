package raccoonman.reterraforged.world.worldgen.surface.fluvial;

/** How the water of one column is placed. */
public enum WaterColumnType {
	/** No fluvial water in the column. */
	NONE,
	/** Source water: no 4-neighbour holds water lower than this column. */
	STILL,
	/** Flowing water: the lowest lower 4-neighbour's surface is exactly one block lower (a rapid). */
	EDGE,
	/** Flowing water: a 4-neighbour's surface is two or more blocks lower (a fall). */
	WATERFALL
}
