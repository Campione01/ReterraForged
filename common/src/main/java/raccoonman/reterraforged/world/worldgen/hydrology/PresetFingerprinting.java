package raccoonman.reterraforged.world.worldgen.hydrology;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;

final class PresetFingerprinting {
	private PresetFingerprinting() {
	}

	static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset)
			.result()
			.orElseThrow(() -> new IllegalStateException("Failed to encode preset for fingerprint"))
			.getAsJsonObject();
	}

	static JsonObject domainWorld(JsonObject encoded) {
		JsonObject world = encoded.getAsJsonObject("world").deepCopy();
		JsonObject properties = world.getAsJsonObject("properties");
		properties.remove("spawnType");
		properties.remove("spawnX");
		properties.remove("spawnZ");
		properties.remove("lavaLevel");
		properties.remove("worldDepth");
		properties.remove("seabedMode");
		properties.remove("shoreProfile");
		return world;
	}

	// Both land classification and solver samples use the filtered field, including its coastal neighbours.
	static JsonObject currentWorld(JsonObject encoded, Preset preset) {
		JsonObject world = domainWorld(encoded);
		var properties = preset.world().properties;
		JsonObject identity = world.getAsJsonObject("properties");
		identity.addProperty("seabedMode", properties.seabedMode.getSerializedName());
		identity.addProperty("shoreProfile", properties.shoreProfile.getSerializedName());
		if (properties.seabedMode == SeabedMode.UNCLAMPED) {
			identity.addProperty("worldDepth", Math.max(0, properties.worldDepth));
		}
		if (properties.shoreProfile == ShoreProfileMode.LEGACY_DEPTH && properties.shoreDepth > 0) {
			identity.addProperty("shoreDepth", properties.shoreDepth);
		} else {
			identity.remove("shoreDepth");
		}
		return world;
	}

	static IslandGenerationMode effectiveIslandMode(Preset preset) {
		var island = preset.island();
		return island.enableArchipelago ? island.generationMode : IslandGenerationMode.LEGACY;
	}

	// Keep the original fingerprint field convention when the save codec changes its omitted value.
	static void copyIsland(JsonObject source, JsonObject target, IslandGenerationMode mode) {
		JsonObject island = source.getAsJsonObject("island").deepCopy();
		if (mode == IslandGenerationMode.LEGACY) {
			island.remove("generationMode");
		} else {
			island.addProperty("generationMode", mode.getSerializedName());
		}
		target.add("island", island);
	}

	static void copyFilterIdentity(JsonObject source, JsonObject target) {
		target.addProperty("filterAlgorithmVersion", PresetFingerprints.FILTER_ALGORITHM_VERSION);
		copy(source, target, "filters");
	}

	static void copy(JsonObject source, JsonObject target, String name) {
		JsonElement value = source.get(name);
		if (value == null) {
			throw new IllegalStateException("Encoded preset is missing fingerprint field: " + name);
		}
		target.add(name, value);
	}

	static String sha256(JsonElement element) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical(element).getBytes(StandardCharsets.UTF_8));
			StringBuilder result = new StringBuilder(digest.length * 2);
			for (byte part : digest) result.append(String.format("%02x", part & 0xFF));
			return result.toString();
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 is unavailable", impossible);
		}
	}

	private static String canonical(JsonElement element) {
		if (element == null || element instanceof JsonNull) return "null";
		if (element instanceof JsonPrimitive primitive) return primitive.toString();
		if (element instanceof JsonArray array) {
			List<String> values = new ArrayList<>(array.size());
			for (JsonElement value : array) values.add(canonical(value));
			return "[" + String.join(",", values) + "]";
		}
		JsonObject object = element.getAsJsonObject();
		List<Map.Entry<String, JsonElement>> entries = new ArrayList<>(object.entrySet());
		entries.sort(Comparator.comparing(Map.Entry::getKey));
		List<String> values = new ArrayList<>(entries.size());
		for (Map.Entry<String, JsonElement> entry : entries) {
			values.add(new JsonPrimitive(entry.getKey()) + ":" + canonical(entry.getValue()));
		}
		return "{" + String.join(",", values) + "}";
	}
}