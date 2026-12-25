package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

/**
 * The REALISTIC settings fingerprint of settings version 1, which the builds before the landmass layout wrote into their bundles: it
 * also hashed the number of islands computed before the world starts, 1 to 5. A bundle is told apart from one prepared with other
 * settings by trying the five counts with this world's other settings. A bundle of version 1 prepared with other settings too has
 * no fingerprint to compare with and stays "other settings".
 * <p>
 * Version 1 is frozen: the fields, their order and the canonical JSON are those of FluvialInputFingerprint before settings version
 * 2, and the default settings give {@code 73972beb...a15cd8}, the pin of that time.
 */
final class SettingsVersionOne {
	static final int VERSION = 1;
	private static final int PUBLIC_PARAMETERS_VERSION = 2;
	private static final int MINIMUM_ISLANDS = 1, MAXIMUM_ISLANDS = 5;

	private SettingsVersionOne() {
	}

	/** Whether {@code found} is the version-1 fingerprint of {@code settings} with some number of islands. */
	static boolean names(ArtifactFingerprint found, FluvialErosionSettings settings) {
		for (int islands = MINIMUM_ISLANDS; islands <= MAXIMUM_ISLANDS; islands++) {
			if (fingerprint(settings, islands).equals(found)) {
				return true;
			}
		}
		return false;
	}

	static ArtifactFingerprint fingerprint(FluvialErosionSettings settings, int islands) {
		JsonObject relevant = new JsonObject();
		relevant.addProperty("settingsVersion", VERSION);
		relevant.addProperty("publicParametersVersion", PUBLIC_PARAMETERS_VERSION);
		relevant.addProperty("nodeBudget", settings.quality.nodeBudget());
		relevant.addProperty("maximumComputedIslands", islands);
		relevant.addProperty("erosionStrength", settings.erosionStrength);
		relevant.addProperty("valleyWidth", settings.valleyWidth);
		relevant.addProperty("lakeAmount", settings.lakeAmount);
		relevant.addProperty("evolutionSeed", settings.evolutionSeed);
		// Flat object of numbers: canonical JSON is its members sorted by name, each value as Gson prints a number.
		List<Map.Entry<String, JsonElement>> members = new ArrayList<>(relevant.entrySet());
		members.sort(Map.Entry.comparingByKey());
		List<String> parts = new ArrayList<>(members.size());
		for (Map.Entry<String, JsonElement> member : members) {
			parts.add(new JsonPrimitive(member.getKey()) + ":" + member.getValue());
		}
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(("{" + String.join(",", parts) + "}").getBytes(StandardCharsets.UTF_8));
			return ArtifactFingerprint.ofBytes(digest);
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 is unavailable", impossible);
		}
	}
}
