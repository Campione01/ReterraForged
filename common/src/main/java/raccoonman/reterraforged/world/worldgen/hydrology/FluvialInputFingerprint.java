package raccoonman.reterraforged.world.worldgen.hydrology;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

public final class FluvialInputFingerprint {
	/** 4: region-based rainfall and the original terrain seed stream; reject point-climate preparations. */
	public static final int INPUT_VERSION = 4;
	/** 2: the number of islands computed before the world starts left the identity; it only says how many entries are seeded. */
	public static final int SETTINGS_VERSION = 2;
	public static final int PUBLIC_PARAMETERS_VERSION = 2;

	private FluvialInputFingerprint() {
	}

	public static ArtifactFingerprint from(Preset preset) {
		return from(preset, INPUT_VERSION, false, PresetFingerprinting.effectiveIslandMode(preset));
	}

	/** The historical input projection, retained unchanged for explicit predecessor recognition. */
	public static ArtifactFingerprint legacyFrom(Preset preset) {
		return legacyFrom(preset, preset.island().generationMode);
	}

	/** The historical input projection using the earlier mode selection. */
	public static ArtifactFingerprint legacyFrom(Preset preset, IslandGenerationMode previousMode) {
		return from(preset, 1, true, previousMode);
	}

	private static ArtifactFingerprint from(Preset preset, int version, boolean legacyProjection, IslandGenerationMode islandMode) {
		JsonObject encoded = PresetFingerprinting.encode(preset);
		JsonObject relevant = new JsonObject();
		relevant.addProperty("inputFingerprintVersion", version);
		JsonObject world = legacyProjection ? PresetFingerprinting.domainWorld(encoded) : PresetFingerprinting.currentWorld(encoded, preset);
		// Keep the exact historical input projection for explicit storage migration; current identities add filter identity.
		relevant.add("world", world);
		if (!legacyProjection) PresetFingerprinting.copyFilterIdentity(encoded, relevant);
		PresetFingerprinting.copy(encoded, relevant, "terrain");
		PresetFingerprinting.copyIsland(encoded, relevant, islandMode);
		if (version == INPUT_VERSION && IslandGenerationPolicy.isEnhanced(preset.island())) {
			relevant.addProperty("enhancedCoastRevision", IslandGenerationPolicy.ENHANCED_LANDSHAPE_REVISION);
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
