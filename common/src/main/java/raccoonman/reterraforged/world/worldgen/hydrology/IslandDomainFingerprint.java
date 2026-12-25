package raccoonman.reterraforged.world.worldgen.hydrology;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;

public record IslandDomainFingerprint(String value) {
	/** 3: terrain offsets wrap at 32 bits again; prior ownership grids can describe different land. */
	public static final int VERSION = 3;

	public IslandDomainFingerprint {
		if (value == null || value.length() != 64) {
			throw new IllegalArgumentException("Island domain fingerprint must be a SHA-256 hex string");
		}
	}

	public static IslandDomainFingerprint from(Preset preset) {
		return from(preset, false, PresetFingerprinting.effectiveIslandMode(preset));
	}

	/** A predecessor projection retained for explicit historical storage migration. */
	public static IslandDomainFingerprint legacyFrom(Preset preset) {
		return legacyFrom(preset, preset.island().generationMode);
	}

	public static IslandDomainFingerprint legacyFrom(Preset preset, IslandGenerationMode previousMode) {
		return from(preset, true, previousMode);
	}

	private static IslandDomainFingerprint from(Preset preset, boolean legacy, IslandGenerationMode islandMode) {
		JsonObject encoded = PresetFingerprinting.encode(preset);
		JsonObject relevant = new JsonObject();
		// Keep the exact historical domain projection for explicit storage migration; current identities add filter identity.
		relevant.addProperty("domainFingerprintVersion", legacy ? 1 : VERSION);
		relevant.add("world", legacy ? PresetFingerprinting.domainWorld(encoded) : PresetFingerprinting.currentWorld(encoded, preset));
		if (!legacy) PresetFingerprinting.copyFilterIdentity(encoded, relevant);
		PresetFingerprinting.copy(encoded, relevant, "terrain");
		PresetFingerprinting.copyIsland(encoded, relevant, islandMode);
		if (!legacy && IslandGenerationPolicy.isEnhanced(preset.island())) {
			relevant.addProperty("enhancedCoastRevision", IslandGenerationPolicy.ENHANCED_LANDSHAPE_REVISION);
		}
		return new IslandDomainFingerprint(PresetFingerprinting.sha256(relevant));
	}
}
