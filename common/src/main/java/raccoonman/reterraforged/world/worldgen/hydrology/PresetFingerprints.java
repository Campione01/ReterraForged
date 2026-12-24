package raccoonman.reterraforged.world.worldgen.hydrology;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;

/** Public face of the package-private PresetFingerprinting, for callers outside the hydrology package. */
public final class PresetFingerprints {
	private PresetFingerprints() {
	}

	/** SHA-256 of the whole preset in the canonical identity encoding, with sorted JSON keys. */
	public static String whole(Preset preset) {
		return PresetFingerprinting.sha256(PresetFingerprinting.encode(preset));
	}

	/** Canonical world identity with the future preparation preference at its codec default. */
	public static String forAdmission(Preset preset) {
		var normalized = preset.fluvialErosion().copy();
		normalized.fastMode = FluvialErosionSettings.DEFAULT_FAST_MODE;
		return whole(preset.withFluvialErosion(normalized));
	}
}
