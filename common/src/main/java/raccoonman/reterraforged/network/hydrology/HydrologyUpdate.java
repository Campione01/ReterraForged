package raccoonman.reterraforged.network.hydrology;

import java.util.Objects;

/** Connection-scoped update. View id zero is reserved for connection-wide updates and control results. */
public record HydrologyUpdate(long sessionId, long viewId, long sequence, Body body) {
	public HydrologyUpdate {
		Objects.requireNonNull(body, "body");
		if (sessionId < 0 || viewId < 0 || sequence <= 0 || (sessionId == 0 && !(body instanceof Availability || body instanceof ControlResult))) {
			throw new IllegalArgumentException("Invalid hydrology update identity");
		}
	}

	public enum Kind { SNAPSHOT, MAP_TILE, RIVER_TILE, AVAILABILITY, CONTROL_RESULT }

	public sealed interface Body permits HydrologySnapshot, HydrologyMapTile, HydrologyRiverTile, Availability, ControlResult {
		Kind kind();
	}

	public record Availability(HydrologyAvailability availability) implements Body {
		public Availability {
			Objects.requireNonNull(availability, "availability");
		}

		@Override
		public Kind kind() {
			return Kind.AVAILABILITY;
		}
	}

	public record ControlResult(long requestId, Result code, HydrologyControlRequest.RequestKey key, int affected) implements Body {
		public ControlResult {
			Objects.requireNonNull(code, "code");
			if (requestId <= 0 || affected < 0) {
				throw new IllegalArgumentException("Invalid hydrology control result");
			}
		}

		@Override
		public Kind kind() {
			return Kind.CONTROL_RESULT;
		}
	}

	public enum Result {
		APPLIED, QUEUED, ALREADY_QUEUED, ALREADY_COMMITTED, NO_OWNED_LAND, CANCELLED, NOT_FOUND,
		DENIED, UNAVAILABLE, INVALID, CAPACITY, PERSISTENCE_FAILED, RETRY_PENDING
	}
}
