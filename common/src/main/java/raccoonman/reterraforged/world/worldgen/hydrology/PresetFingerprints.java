package raccoonman.reterraforged.world.worldgen.hydrology;

import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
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

	/** Canonical identity of the active erosion and smoothing passes, for filtered terrain only. */
	public static String filters(FilterSettings settings) {
		return PresetFingerprinting.sha256(FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, settings).getOrThrow());
	}

	/** Preparation and exploration preferences do not change the identity of existing landmasses. */
	public static String forAdmission(Preset preset) {
		var normalized = preset.fluvialErosion().copy();
		normalized.fastMode = FluvialErosionSettings.DEFAULT_FAST_MODE;
		normalized.exploreInFull = FluvialErosionSettings.DEFAULT_EXPLORE_IN_FULL;
		return whole(preset.withFluvialErosion(normalized));
	}
}
