package raccoonman.reterraforged.world.worldgen.hydrology.backend;

public record HydrologyBackendAvailability(boolean available, String detail) {
	public HydrologyBackendAvailability {
		if (detail == null) throw new IllegalArgumentException("Hydrology backend availability detail must not be null");
	}

	public static HydrologyBackendAvailability available(String detail) {
		return new HydrologyBackendAvailability(true, detail);
	}

	public static HydrologyBackendAvailability unavailable(String detail) {
		return new HydrologyBackendAvailability(false, detail);
	}
}