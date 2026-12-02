package raccoonman.reterraforged.network.hydrology;

import java.util.List;
import java.util.Objects;

/** Opens a view or replaces its page and viewport. A positive id identifies a view within one connection. */
public record HydrologyStatusRequest(long viewId, Action action, String afterLandmassId, List<HydrologyMapTile.Key> tiles, boolean riverDetail) {
	public HydrologyStatusRequest {
		Objects.requireNonNull(action, "action");
		tiles = List.copyOf(tiles);
		if (viewId <= 0 || tiles.size() > HydrologyLimits.MAX_TILES || tiles.stream().distinct().count() != tiles.size()) {
			throw new IllegalArgumentException("Invalid hydrology view");
		}
		if (afterLandmassId != null) {
			HydrologyLimits.requireLandmassId(afterLandmassId);
		}
		if (action == Action.CLOSE && (afterLandmassId != null || !tiles.isEmpty() || riverDetail)) {
			throw new IllegalArgumentException("A closed view cannot request data");
		}
	}

	public enum Action { OPEN, REFRESH, CLOSE }
}
