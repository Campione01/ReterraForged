package raccoonman.reterraforged.world.worldgen.hydrology;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Public face of the package-private PresetFingerprinting, for callers outside the hydrology package. */
public final class PresetFingerprints {
	private PresetFingerprints() {
	}

	/** SHA-256 of the canonical JSON of the whole preset (Preset.DIRECT_CODEC, keys sorted at every level). */
	public static String whole(Preset preset) {
		return PresetFingerprinting.sha256(PresetFingerprinting.encode(preset));
	}
}
