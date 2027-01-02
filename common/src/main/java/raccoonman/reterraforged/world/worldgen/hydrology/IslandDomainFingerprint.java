package raccoonman.reterraforged.world.worldgen.hydrology;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;

public record IslandDomainFingerprint(String value) {
	public static final int VERSION = 1;

	public IslandDomainFingerprint {
		if (value == null || value.length() != 64) {
			throw new IllegalArgumentException("Island domain fingerprint must be a SHA-256 hex string");
		}
	}

	public static IslandDomainFingerprint from(Preset preset) {
		return from(preset, false, PresetFingerprinting.effectiveIslandMode(preset));
	}

	public static IslandDomainFingerprint legacyFrom(Preset preset) {
		return legacyFrom(preset, preset.island().generationMode);
	}

	public static IslandDomainFingerprint legacyFrom(Preset preset, IslandGenerationMode previousMode) {
		return from(preset, true, previousMode);
	}

	private static IslandDomainFingerprint from(Preset preset, boolean legacy, IslandGenerationMode islandMode) {
		JsonObject encoded = PresetFingerprinting.encode(preset, !legacy);
		JsonObject relevant = new JsonObject();
		relevant.addProperty("domainFingerprintVersion", VERSION);
		relevant.add("world", legacy ? PresetFingerprinting.domainWorld(encoded, preset) : PresetFingerprinting.currentWorld(encoded, preset));
		PresetFingerprinting.copy(encoded, relevant, "terrain");
		PresetFingerprinting.copyIsland(encoded, relevant, islandMode);
		if (!legacy && IslandGenerationPolicy.isEnhanced(preset.island())) {
			relevant.addProperty("enhancedCoastRevision", 1);
		}
		PresetFingerprinting.copyRules(encoded, relevant);
		return new IslandDomainFingerprint(PresetFingerprinting.sha256(relevant));
	}
}