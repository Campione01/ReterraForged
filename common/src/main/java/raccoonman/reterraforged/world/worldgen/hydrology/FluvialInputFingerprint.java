package raccoonman.reterraforged.world.worldgen.hydrology;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.core.registries.BuiltInRegistries;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.tags.StrataRocks;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicSettings;

public final class FluvialInputFingerprint {
	public static final int INPUT_VERSION = 2;
	/** 2: the number of islands computed before the world starts left the identity; it only says how many entries are seeded. */
	public static final int SETTINGS_VERSION = 2;
	public static final int PUBLIC_PARAMETERS_VERSION = PublicSettings.MAPPING_VERSION;

	private enum Projection { LEGACY, TERRAIN, ROCK, SOFT_WATERS, WATERFALLS }

	private FluvialInputFingerprint() {
	}

	public static ArtifactFingerprint from(Preset preset) {
		return from(preset, strata(preset, 0L, ignored -> {}));
	}

	/** The seed is already a separate key field. Hash the same ordered inputs the request will solve. */
	public static ArtifactFingerprint from(Preset preset, NativeStrata.Input strata) {
		return forProducer(preset, strata, StoredFormFiles.PROD_ALGORITHM_VERSION);
	}

	/** A sealed world's producer selects the terrain projection independently of the switches of the running build. */
	public static ArtifactFingerprint forProducer(Preset preset, NativeStrata.Input strata, int producer) {
		Projection projection = switch (producer) {
			case StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION, StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION -> Projection.TERRAIN;
			case StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION -> Projection.ROCK;
			case StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION -> Projection.SOFT_WATERS;
			case StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION -> Projection.WATERFALLS;
			default -> throw new IllegalArgumentException("Unknown terrain projection for producer " + producer);
		};
		return from(preset, projection, PresetFingerprinting.effectiveIslandMode(preset), strata);
	}

	public static NativeStrata.Input strata(Preset preset, long seed, Consumer<String> warning) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC || !NativeStrata.layeredIncision()) {
			return NativeStrata.Input.defaults(seed, NativeStrata.DEFAULT_SCALE);
		}
		var registry = BuiltInRegistries.BLOCK;
		var groups = List.of(RTFBlockTags.SOIL, RTFBlockTags.SEDIMENT, RTFBlockTags.CLAY, RTFBlockTags.ROCK);
		var tags = groups.stream().map(tag -> registry.getTag(tag).stream().flatMap(set -> set.stream())
			.map(holder -> holder.unwrapKey().orElseThrow().location().toString()).toList()).toList();
		return NativeStrata.Input.snapshot(seed, preset.miscellaneous().strataRegionSize, withRocksOf(preset, tags), warning);
	}

	/**
	 * The editor computes landmasses before the data pack of their world is loaded. The rock tag is empty then, or still holds the rocks of
	 * another preset. What a preset wrote there gives way to this one's rocks, what another data pack wrote stays.
	 */
	private static List<List<String>> withRocksOf(Preset preset, List<List<String>> tags) {
		var filled = tags.stream().allMatch(List::isEmpty) ? NativeStrata.Input.defaults(0L, NativeStrata.DEFAULT_SCALE).tags() : tags;
		var rocks = StrataRocks.namesOf(preset);
		if (filled.getLast().equals(rocks) || !StrataRocks.areOfAPreset(filled.getLast())) return tags;
		var groups = new ArrayList<>(filled);
		groups.set(groups.size() - 1, rocks);
		return groups;
	}

	/** Identity of the terrain and climate inputs sampled by the native runoff producer. */
	public static ArtifactFingerprint climateRunoff(Preset preset) {
		return climateRunoff(preset, PresetFingerprinting.encode(preset));
	}

	private static ArtifactFingerprint climateRunoff(Preset preset, JsonObject encoded) {
		var terrain = terrainProjection(preset, encoded, false, PresetFingerprinting.effectiveIslandMode(preset));
		return ArtifactFingerprint.parse(PresetFingerprinting.sha256(terrain));
	}

	private static int inputVersion(Preset preset) {
		var properties = preset.world().properties;
		// Both legacy terrain settings select the version-1 terrain projection.
		boolean legacy = properties.seabedMode == SeabedMode.LEGACY_ZERO && properties.shoreProfile != ShoreProfileMode.COASTAL
			&& !IslandGenerationPolicy.isEnhanced(preset.island());
		return legacy ? 1 : INPUT_VERSION;
	}

	/** The A7 input projection using the selected mode. */
	public static ArtifactFingerprint legacyFrom(Preset preset) {
		return legacyFrom(preset, preset.island().generationMode);
	}

	/** The A7 input projection using the mode that the earlier preset actually selected. */
	public static ArtifactFingerprint legacyFrom(Preset preset, IslandGenerationMode previousMode) {
		return from(preset, Projection.LEGACY, previousMode, null);
	}

	private static ArtifactFingerprint from(Preset preset, Projection projection, IslandGenerationMode islandMode, NativeStrata.Input strata) {
		var inputs = inputs(preset, projection, islandMode, strata);
		placement(inputs, preset, projection);
		return ArtifactFingerprint.parse(PresetFingerprinting.sha256(inputs));
	}

	/** The editor estimates the raw island and accounts for filter memory separately. Only the full key admits a result. */
	public record EditorInputs(String input, String estimate, String filter) {}

	public static EditorInputs forEditor(Preset preset) {
		var inputs = inputs(preset, Projection.WATERFALLS, PresetFingerprinting.effectiveIslandMode(preset), strata(preset, 0L, ignored -> {}));
		String estimate = PresetFingerprinting.sha256(inputs);
		String filter = placement(inputs, preset, Projection.WATERFALLS);
		return new EditorInputs(PresetFingerprinting.sha256(inputs), estimate, filter);
	}

	private static JsonObject inputs(Preset preset, Projection projection, IslandGenerationMode islandMode, NativeStrata.Input strata) {
		boolean legacyProjection = projection == Projection.LEGACY;
		JsonObject encoded = PresetFingerprinting.encode(preset, projection == Projection.WATERFALLS);
		JsonObject relevant = terrainProjection(preset, encoded, legacyProjection, islandMode);
		if (usesClimateRunoff(preset)) {
			String runoffPreset = legacyProjection ? climateRunoff(preset, encoded).value() : PresetFingerprinting.sha256(relevant);
			relevant.addProperty("runoffProfile", preset.fluvialErosion().runoffProfile.getSerializedName());
			relevant.addProperty("runoffPreset", runoffPreset);
		}
		// Falls and ice shape the solved landmass after its terrain and rainfall have been sampled.
		PresetFingerprinting.copyWater(encoded, relevant);
		relevant.addProperty("hydrologyMode", preset.rivers().hydrologyMode.getSerializedName());
		// Absence unambiguously means the original scale and ordered catalogue. Preserve that exact
		// preimage, including when the registry explicitly contains the four built-in groups.
		if (!legacyProjection && !strata.standardLayout()) {
			JsonArray groups = new JsonArray();
			for (var tag : strata.tags()) {
				JsonArray entries = new JsonArray();
				tag.forEach(entries::add);
				groups.add(entries);
			}
			relevant.addProperty("strataRegionSize", strata.scale());
			relevant.addProperty("orderedStrataTags", ArtifactFingerprint.hashUtf8(groups.toString()).value());
		}
		if (projection == Projection.ROCK || projection == Projection.SOFT_WATERS || projection == Projection.WATERFALLS) {
			// The kinds of the rivers ask for the rock as the world generates it. Its rules version and its seed are named elsewhere.
			var surface = preset.miscellaneous();
			JsonObject rock = new JsonObject();
			rock.addProperty("strataRegionSize", surface.strataRegionSize);
			rock.addProperty("strataDecorator", surface.strataDecorator);
			rock.addProperty("oreCompatibleStoneOnly", surface.oreCompatibleStoneOnly);
			relevant.add("rock", rock);
		}
		return relevant;
	}

	// Lake heads, shores and the final survey read filtered ground from producer 34 on. Quick and Full share a world key.
	private static String placement(JsonObject inputs, Preset preset, Projection projection) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) return "";
		if (projection == Projection.WATERFALLS && preset.glaciersEnabled()) {
			// The ice survey also rejects placed rills.
			inputs.addProperty("glacierRills", preset.rivers().rillsEnabled);
		}
		boolean phacelle = preset.filters().erosion.isPhacelle();
		if (!phacelle && projection != Projection.SOFT_WATERS && projection != Projection.WATERFALLS) return "";
		String filter = PresetFingerprints.filters(preset.filters());
		inputs.addProperty(phacelle ? "phacellePlacement" : "dropletPlacement", filter);
		return filter;
	}

	static boolean usesClimateRunoff(Preset preset) {
		return preset.rivers().hydrologyMode == HydrologyMode.REALISTIC
			&& preset.fluvialErosion().runoffProfile != FluvialRunoffProfile.LEGACY;
	}

	private static JsonObject terrainProjection(Preset preset, JsonObject encoded, boolean legacyProjection, IslandGenerationMode islandMode) {
		int version = legacyProjection ? 1 : inputVersion(preset);
		JsonObject relevant = new JsonObject();
		relevant.addProperty("inputFingerprintVersion", version);
		JsonObject world = legacyProjection ? PresetFingerprinting.domainWorld(encoded, preset) : PresetFingerprinting.currentWorld(encoded, preset);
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
		PresetFingerprinting.copyRules(encoded, relevant);
		if (encoded.has(BiomeSettings.KEY)) PresetFingerprinting.copy(encoded, relevant, BiomeSettings.KEY);
		return relevant;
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
		relevant.addProperty("publicParametersVersion", publicParametersVersion(forcing));
		relevant.addProperty("nodeBudget", settings.quality.nodeBudget());
		relevant.addProperty("erosionStrength", settings.erosionStrength);
		relevant.addProperty("valleyWidth", settings.valleyWidth);
		relevant.addProperty("lakeAmount", settings.lakeAmount);
		relevant.addProperty("evolutionSeed", settings.evolutionSeed);
		if (forcing == ErosionForcing.PRODUCTION) {
			relevant.addProperty("landscapeAge", settings.landscapeAge);
			relevant.addProperty("sedimentTicks", settings.sedimentTicks);
			relevant.addProperty("meanderTicks", settings.meanderTicks);
			relevant.addProperty("historyTicks", settings.historyTicks);
			relevant.addProperty("densityTicks", settings.densityTicks);
		}
		if (forcing != ErosionForcing.PRODUCTION) relevant.addProperty("erosionForcing", forcing.name());
		if (settings.runoffProfile != FluvialRunoffProfile.LEGACY) {
			relevant.addProperty("runoffProfile", settings.runoffProfile.getSerializedName());
		}
		overrides.values().forEach(relevant::addProperty);
		var model = forcing == ErosionForcing.PRODUCTION ? CanonicalSettingsFingerprint.modelOverrides(NativeStrata.Model.active())
			: CanonicalSettingsFingerprint.controlOverrides();
		if (model.size() != 0) relevant.add("strata", model);
		return ArtifactFingerprint.parse(PresetFingerprinting.sha256(relevant));
	}

	public static int publicParametersVersion(ErosionForcing forcing) {
		return forcing == ErosionForcing.PRODUCTION ? PUBLIC_PARAMETERS_VERSION : PublicSettings.LEGACY_MAPPING_VERSION;
	}

	public static int solverSeed(long worldSeed, int evolutionSeed) {
		long mixed = worldSeed ^ evolutionSeed;
		mixed = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L;
		mixed = (mixed ^ (mixed >>> 27)) * 0x94d049bb133111ebL;
		return (int) (mixed ^ (mixed >>> 31));
	}
}
