package raccoonman.reterraforged.network.hydrology;

import java.util.Objects;

import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;

/** Control for a single exploration session, correlated by request id within a connection. */
public record HydrologyControlRequest(long requestId, long sessionId, Control control) {
	public HydrologyControlRequest {
		Objects.requireNonNull(control, "control");
		if (requestId <= 0 || sessionId <= 0) {
			throw new IllegalArgumentException("Invalid hydrology control identity");
		}
	}

	public sealed interface Control permits SetPaused, SetStartAhead, SetWorkers, SetQuality, SetFastMode, PregenerateLandmass, Pregenerate, Cancel {
	}

	public record SetPaused(boolean paused) implements Control {
	}

	public record SetStartAhead(int blocks) implements Control {
		public SetStartAhead {
			if (blocks < 0 || blocks > HydrologyLimits.MAX_START_AHEAD) {
				throw new IllegalArgumentException("Invalid start-ahead distance");
			}
		}
	}

	public record SetWorkers(int busy, int idle) implements Control {
		public SetWorkers {
			if (busy < 0 || idle < 0) {
				throw new IllegalArgumentException("Invalid worker count");
			}
		}
	}

	public record SetQuality(HydrologySnapshot.Quality quality) implements Control {
		public SetQuality {
			Objects.requireNonNull(quality, "quality");
		}
	}

	public record SetFastMode(HydrologySnapshot.FastMode fastMode) implements Control {
		public SetFastMode {
			Objects.requireNonNull(fastMode, "fastMode");
		}
	}

	public record PregenerateLandmass(String id, FastMode mode) implements Control {
		public PregenerateLandmass(String id) {
			this(id, FastMode.PRESET);
		}

		public PregenerateLandmass {
			HydrologyLimits.requireLandmassId(id);
			Objects.requireNonNull(mode, "mode");
		}
	}

	public record Pregenerate(RequestKey key, FastMode mode) implements Control {
		public Pregenerate(RequestKey key) {
			this(key, FastMode.PRESET);
		}

		public Pregenerate {
			Objects.requireNonNull(key, "key");
			Objects.requireNonNull(mode, "mode");
			if (key.radius() > HydrologyLimits.MAX_RADIUS) {
				throw new IllegalArgumentException("Pregeneration radius is too large");
			}
		}
	}

	public record Cancel(RequestKey key) implements Control {
		public Cancel {
			Objects.requireNonNull(key, "key");
		}
	}

	/** The existing persistent request identity. A radius of zero denotes a single block point. */
	public record RequestKey(int x, int z, int radius) {
		public RequestKey {
			if (!HydrologyLimits.isBlockCoordinate(x) || !HydrologyLimits.isBlockCoordinate(z) || radius < 0) {
				throw new IllegalArgumentException("Invalid pregeneration coordinates");
			}
		}
	}
}
