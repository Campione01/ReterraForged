package raccoonman.reterraforged.world.worldgen.hydrology;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Public face of the package-private PresetFingerprinting, for callers outside the hydrology package. */
public final class PresetFingerprints {
	/** Shared identity version for the terrain filter pipeline, including Phacelle erosion and smoothing. */
	public static final int FILTER_ALGORITHM_VERSION = 2;

	private PresetFingerprints() {
	}

	/** SHA-256 of the canonical terrain-affecting preset settings plus the active filter algorithm version. Pure material controls are excluded. */
	public static String whole(Preset preset) {
		JsonObject identity = PresetFingerprinting.encode(preset);
		identity.remove("surface");
		JsonObject materials = identity.getAsJsonObject("miscellaneous");
		materials.remove("strataRegionSize");
		materials.remove("strataDecorator");
		materials.remove("oreCompatibleStoneOnly");
		materials.remove("erosionDecorator");
		materials.remove("plainStoneErosion");
		identity.addProperty("filterAlgorithmVersion", FILTER_ALGORITHM_VERSION);
		return PresetFingerprinting.sha256(identity);
	}
}
