package raccoonman.reterraforged.network.hydrology;

import java.util.regex.Pattern;

/** Shared limits for the v1 hydrology screen and command protocol. */
public final class HydrologyLimits {
	public static final int WORLD_LIMIT = 30_000_000;
	public static final int MAX_STATUS_ROWS = 64;
	public static final int MAX_PREPARATION_NEIGHBORS = 68;
	public static final int MAX_PENDING_ROWS = 16;
	public static final int MAX_TILES = 4;
	public static final int TILE_SIDE = 64;
	public static final int GRID_SPACING = 256;
	public static final int TILE_BLOCKS = TILE_SIDE * GRID_SPACING;
	public static final int MAX_TILE_OWNERS = 253;
	public static final int MAX_RIVER_SEGMENTS = 512;
	public static final int MAX_START_AHEAD = 8192;
	public static final int MAX_RADIUS = 4096;
	public static final int MAX_NEW_PENDING = 32;
	public static final int MAX_REQUEST_BYTES = 1024;
	public static final int MAX_UPDATE_BYTES = 16 * 1024;
	public static final int MAX_MAP_BYTES = 9 * 1024;
	public static final int MAX_RIVER_BYTES = 6 * 1024;
	private static final Pattern LANDMASS_ID = Pattern.compile("[0-9a-f]{32}");

	private HydrologyLimits() {
	}

	public static boolean isLandmassId(String value) {
		return value != null && LANDMASS_ID.matcher(value).matches();
	}

	public static void requireLandmassId(String value) {
		if (!isLandmassId(value)) {
			throw new IllegalArgumentException("Invalid landmass id");
		}
	}

	static boolean isBlockCoordinate(int coordinate) {
		return coordinate >= -WORLD_LIMIT && coordinate <= WORLD_LIMIT;
	}
}
