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

import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.GlacierSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.StratovolcanoSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WaterfallSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;

final class PresetFingerprinting {
	private PresetFingerprinting() {
	}

	static JsonObject encode(Preset preset) {
		return encode(preset, true);
	}

	static JsonObject encode(Preset preset, boolean currentProjection) {
		JsonObject encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset)
			.result()
			.orElseThrow(() -> new IllegalStateException("Failed to encode preset for fingerprint"))
			.getAsJsonObject();
		// Only the regional hard limit clips the terrain at the top of the air sections.
		var general = preset.terrain().general;
		if (general.regionalMountainVariation == 0.0F || general.extendedRelief) {
			encoded.getAsJsonObject("world").getAsJsonObject("properties").remove(WorldHeight.AIR_SECTIONS);
		}
		// Rules 9 change the scale floor and noise lattices even with every option off.
		// Earlier producers keep the terrain projection they sealed.
		int lastShared = currentProjection ? WorldRules.BEACH_TURF : WorldRules.WIDE_LATTICES;
		// Cinders lie on the finished surface. They do not change the inputs of a stored landscape.
		int rules = preset.rulesVersion() == WorldRules.CRATER_FLOOR ? WorldRules.WIDE_LATTICES : preset.rulesVersion();
		if (rules != preset.rulesVersion()) encoded.addProperty(WorldRules.KEY, rules);
		if (rules >= WorldRules.EXTRA_AIR && rules <= lastShared) {
			encoded.addProperty(WorldRules.KEY, WorldRules.LARGE_LANDMASSES);
		}
		landscapeSettings(encoded, preset, currentProjection);
		// Snow layers lie on the finished ground, so no landscape depends on them and changing them keeps every stored one.
		encoded.getAsJsonObject("miscellaneous").remove(SnowLayerSettings.KEY);
		// The biome management changes the climate a landscape is computed from, by its size and nothing else.
		encoded.remove(BiomeSettings.KEY);
		if (preset.managesBiomes()) {
			var climate = new JsonObject();
			climate.addProperty(BiomeSettings.SIZE_PERCENT.key(), preset.biomes().sizePercent);
			encoded.add(BiomeSettings.KEY, climate);
		}
		// No landscape depends on the biomes of its caves.
		JsonObject biomeShape = encoded.getAsJsonObject("climate").getAsJsonObject("biomeShape");
		ClimateSettings.BiomeShape.UNDERGROUND_KEYS.forEach(biomeShape::remove);
		// Keep the previous identity field convention independently of the preset's new omitted default.
		var profile = preset.fluvialErosion().runoffProfile;
		var settings = encoded.getAsJsonObject("fluvialErosion");
		if (profile == FluvialRunoffProfile.LEGACY) {
			if (settings != null) {
				settings.remove("runoffProfile");
				if (settings.equals(defaultFluvialFields())) encoded.remove("fluvialErosion");
			}
		} else {
			if (settings == null) {
				settings = defaultFluvialFields();
				encoded.add("fluvialErosion", settings);
			}
			settings.addProperty("runoffProfile", profile.getSerializedName());
		}
		return encoded;
	}

	private static void landscapeSettings(JsonObject encoded, Preset preset, boolean currentProjection) {
		var terrain = encoded.getAsJsonObject("terrain");
		var rivers = encoded.getAsJsonObject("rivers");
		terrain.remove(StratovolcanoSettings.KEY);
		terrain.remove("subOctaveDetail");
		rivers.remove(WaterfallSettings.KEY);
		encoded.remove(GlacierSettings.KEY);
		rivers.remove("flowPushesSwimmers");
		rivers.remove("quietFlowParticles");
		encoded.getAsJsonObject("structures").remove("fitVillageSlope");
		if (!currentProjection) return;

		// Name even the values the save codec omits, so a change of default cannot reuse another landscape.
		if (preset.stratovolcanoEnabled()) {
			var settings = preset.terrain().stratovolcano;
			var volcano = new JsonObject();
			volcano.addProperty("revision", WorldRules.STRATOVOLCANOES);
			volcano.addProperty("chance", settings.chance);
			volcano.addProperty("oceanicChance", settings.oceanicChance);
			volcano.addProperty("activeCraterChance", settings.activeCraterChance);
			volcano.addProperty("radialErosion", settings.radialErosion);
			volcano.addProperty("parasiticCones", settings.parasiticCones);
			volcano.addProperty("remnantRangeChance", settings.remnantRangeChance);
			volcano.addProperty("footprintScale", settings.footprintScale);
			volcano.addProperty("heightScale", settings.heightScale);
			terrain.add(StratovolcanoSettings.KEY, volcano);
		}
		if (preset.subOctaveDetailEnabled()) terrain.addProperty("subOctaveDetailRevision", WorldRules.SUB_OCTAVE_DETAIL);
		if (preset.waterfallsEnabled()) {
			var falls = new JsonObject();
			falls.addProperty("revision", WorldRules.WATERFALLS);
			falls.addProperty("tallFalls", preset.tallFallsEnabled());
			rivers.add(WaterfallSettings.KEY, falls);
		}
		if (preset.glaciersEnabled()) {
			var settings = preset.glaciers();
			var glaciers = new JsonObject();
			glaciers.addProperty("revision", WorldRules.GLACIERS);
			glaciers.addProperty("count", settings.count);
			glaciers.addProperty("reach", settings.reach);
			glaciers.addProperty("thickness", settings.thickness);
			glaciers.addProperty("cold", settings.cold);
			glaciers.addProperty("crevasses", settings.crevasses);
			glaciers.addProperty("mountains", settings.mountains);
			glaciers.addProperty("tunnels", settings.tunnels);
			glaciers.addProperty("meltwater", settings.meltwater);
			encoded.add(GlacierSettings.KEY, glaciers);
		}
	}

	static void copyWater(JsonObject encoded, JsonObject target) {
		var rivers = encoded.getAsJsonObject("rivers");
		if (rivers.has(WaterfallSettings.KEY)) copy(rivers, target, WaterfallSettings.KEY);
		if (encoded.has(GlacierSettings.KEY)) copy(encoded, target, GlacierSettings.KEY);
	}

	private static JsonObject defaultFluvialFields() {
		return FluvialErosionSettings.CODEC.encodeStart(JsonOps.INSTANCE, FluvialErosionSettings.makeDefault())
			.getOrThrow().getAsJsonObject();
	}

	/** The world settings that shape the land, with the depth of the sea it is made with instead of the one asked for. */
	static JsonObject domainWorld(JsonObject encoded, Preset preset) {
		JsonObject world = encoded.getAsJsonObject("world").deepCopy();
		JsonObject properties = world.getAsJsonObject("properties");
		properties.remove("spawnType");
		properties.remove("spawnX");
		properties.remove("spawnZ");
		properties.remove("lavaLevel");
		properties.remove("worldDepth");
		properties.remove("seabedMode");
		properties.remove("shoreProfile");
		int oceanDepth = preset.oceanDepth();
		if (oceanDepth != preset.world().properties.oceanDepth) {
			// The codec leaves the default out; the same land has to have the same form.
			if (oceanDepth == WorldSettings.Properties.DEFAULT_OCEAN_DEPTH) properties.remove("oceanDepth");
			else properties.addProperty("oceanDepth", oceanDepth);
		}
		return world;
	}

	// Only the active legacy distance ramp can contribute its numeric field to a terrain projection.
	static JsonObject currentWorld(JsonObject encoded, Preset preset) {
		JsonObject world = domainWorld(encoded, preset);
		if (preset.world().properties.shoreProfile != ShoreProfileMode.LEGACY_DEPTH
			|| preset.world().properties.shoreDepth <= 0) {
			world.getAsJsonObject("properties").remove("shoreDepth");
		}
		return world;
	}

	static IslandGenerationMode effectiveIslandMode(Preset preset) {
		var island = preset.island();
		return island.enableArchipelago ? island.generationMode : IslandGenerationMode.LEGACY;
	}

	// Keep the original fingerprint field convention when the save codec changes its omitted value.
	static void copyIsland(JsonObject source, JsonObject target, IslandGenerationMode mode) {
		// The codec leaves the group out again where a datapack had none.
		JsonObject island = source.has("island") ? source.getAsJsonObject("island").deepCopy()
			: IslandSettings.CODEC.encodeStart(JsonOps.INSTANCE, IslandSettings.makeDefault()).getOrThrow().getAsJsonObject();
		if (mode == IslandGenerationMode.LEGACY) {
			island.remove("generationMode");
		} else {
			island.addProperty("generationMode", mode.getSerializedName());
		}
		target.add("island", island);
	}

	/** The rules decide what the terrain settings do. A world with the original rules has no such field, here as in its preset. */
	static void copyRules(JsonObject source, JsonObject target) {
		if (source.has(WorldRules.KEY)) copy(source, target, WorldRules.KEY);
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