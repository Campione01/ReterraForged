package raccoonman.reterraforged.world.worldgen.hydrology.backend;

public record HydrologyBackendDecision(
	HydrologyBackendType requested,
	HydrologyBackendType used,
	boolean fallback,
	String detail
) {
	public HydrologyBackendDecision {
		if (requested == null || used == null || detail == null) {
			throw new IllegalArgumentException("Hydrology backend decision fields must not be null");
		}
	}

	public static HydrologyBackendDecision initial() {
		return new HydrologyBackendDecision(HydrologyBackendType.CPU_REFERENCE, HydrologyBackendType.CPU_REFERENCE, false, "not-started");
	}
}