package raccoonman.reterraforged.world.worldgen.hydrology;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

public final class FluvialInputFingerprint {
	public static final int INPUT_VERSION = 2;
	/** 2: the number of islands computed before the world starts left the identity; it only says how many entries are seeded. */
	public static final int SETTINGS_VERSION = 2;
	public static final int PUBLIC_PARAMETERS_VERSION = 2;

	private FluvialInputFingerprint() {
	}

	public static ArtifactFingerprint from(Preset preset) {
		var properties = preset.world().properties;
		// The exact old terrain still has its old identity when both legacy settings select it.
		boolean legacy = properties.seabedMode == SeabedMode.LEGACY_ZERO && properties.shoreProfile != ShoreProfileMode.COASTAL
			&& !IslandGenerationPolicy.isEnhanced(preset.island());
		return from(preset, legacy ? 1 : INPUT_VERSION, false, PresetFingerprinting.effectiveIslandMode(preset));
	}

	/** The A7 input projection using the selected mode. */
	public static ArtifactFingerprint legacyFrom(Preset preset) {
		return legacyFrom(preset, preset.island().generationMode);
	}

	/** The A7 input projection using the mode that the earlier preset actually selected. */
	public static ArtifactFingerprint legacyFrom(Preset preset, IslandGenerationMode previousMode) {
		return from(preset, 1, true, previousMode);
	}

	private static ArtifactFingerprint from(Preset preset, int version, boolean legacyProjection, IslandGenerationMode islandMode) {
		JsonObject encoded = PresetFingerprinting.encode(preset);
		JsonObject relevant = new JsonObject();
		relevant.addProperty("inputFingerprintVersion", version);
		JsonObject world = legacyProjection ? PresetFingerprinting.domainWorld(encoded) : PresetFingerprinting.currentWorld(encoded, preset);
		if (version == INPUT_VERSION) {
			var properties = preset.world().properties;
			JsonObject identity = world.getAsJsonObject("properties");
			identity.addProperty("seabedMode", properties.seabedMode.getSerializedName());
			identity.addProperty("shoreProfile", properties.shoreProfile.getSerializedName());
			if (properties.seabedMode == SeabedMode.UNCLAMPED) {
				identity.addProperty("worldDepth", Math.max(0, properties.worldDepth));
			}
		}
		relevant.add("world", world);
		PresetFingerprinting.copy(encoded, relevant, "terrain");
		PresetFingerprinting.copyIsland(encoded, relevant, islandMode);
		if (version == INPUT_VERSION && IslandGenerationPolicy.isEnhanced(preset.island())) {
			relevant.addProperty("enhancedCoastRevision", 1);
		}
		PresetFingerprinting.copy(encoded, relevant, "climate");
		relevant.addProperty("hydrologyMode", preset.rivers().hydrologyMode.getSerializedName());
		return ArtifactFingerprint.parse(PresetFingerprinting.sha256(relevant));
	}

	/** Production's settings fingerprint (forcing {@link ErosionForcing#PRODUCTION}). */
	public static ArtifactFingerprint settings(FluvialErosionSettings settings) {
		return settings(settings, ErosionForcing.PRODUCTION);
	}

	/** Production's forcing is identified by PROD_ALGORITHM_VERSION; any other forcing is named, so it has an identity of its own. */
	public static ArtifactFingerprint settings(FluvialErosionSettings settings, ErosionForcing forcing) {
		return settings(settings, forcing, ErosionOverrides.PRODUCTION);
	}

	public static ArtifactFingerprint settings(FluvialErosionSettings settings, ErosionForcing forcing, ErosionOverrides overrides) {
		FluvialSettingDescriptor.validate(settings).ifPresent(error -> {
			throw new IllegalArgumentException(error);
		});
		JsonObject relevant = new JsonObject();
		relevant.addProperty("settingsVersion", SETTINGS_VERSION);
		relevant.addProperty("publicParametersVersion", PUBLIC_PARAMETERS_VERSION);
		relevant.addProperty("nodeBudget", settings.quality.nodeBudget());
		relevant.addProperty("erosionStrength", settings.erosionStrength);
		relevant.addProperty("valleyWidth", settings.valleyWidth);
		relevant.addProperty("lakeAmount", settings.lakeAmount);
		relevant.addProperty("evolutionSeed", settings.evolutionSeed);
		if (forcing != ErosionForcing.PRODUCTION) relevant.addProperty("erosionForcing", forcing.name());
		overrides.values().forEach(relevant::addProperty);
		return ArtifactFingerprint.parse(PresetFingerprinting.sha256(relevant));
	}

	public static int solverSeed(long worldSeed, int evolutionSeed) {
		long mixed = worldSeed ^ evolutionSeed;
		mixed = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L;
		mixed = (mixed ^ (mixed >>> 27)) * 0x94d049bb133111ebL;
		return (int) (mixed ^ (mixed >>> 31));
	}
}
