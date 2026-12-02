package raccoonman.reterraforged.network.hydrology;

import java.util.List;
import java.util.Objects;

/** A bounded selection of river segments clipped to the tile, from already-computed landmasses. */
public record HydrologyRiverTile(HydrologyMapTile.Key key, Detail detail, List<Segment> segments) implements HydrologyUpdate.Body {
	public HydrologyRiverTile {
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(detail, "detail");
		segments = List.copyOf(segments);
		if (segments.size() > HydrologyLimits.MAX_RIVER_SEGMENTS || detail == Detail.NOT_RESIDENT && !segments.isEmpty()) {
			throw new IllegalArgumentException("Invalid hydrology river tile");
		}
	}

	@Override
	public HydrologyUpdate.Kind kind() {
		return HydrologyUpdate.Kind.RIVER_TILE;
	}

	/** AVAILABLE includes finished selections at the segment cap. PARTIAL means coverage or vectors are incomplete. */
	public enum Detail { AVAILABLE, PARTIAL, NOT_RESIDENT }

	public enum RiverKind { ACTIVE, OPEN_BRANCH, OXBOW, WETLAND, PALEOCHANNEL }

	/** Tile-local block coordinates. Order is an unsigned byte. */
	public record Segment(int x0, int z0, int x1, int z1, int order, RiverKind kind) {
		public Segment {
			Objects.requireNonNull(kind, "kind");
			if (!inTile(x0) || !inTile(z0) || !inTile(x1) || !inTile(z1) || order < 0 || order > 255) {
				throw new IllegalArgumentException("Invalid hydrology river segment");
			}
		}

		private static boolean inTile(int coordinate) {
			return coordinate >= 0 && coordinate <= HydrologyLimits.TILE_BLOCKS;
		}
	}
}
