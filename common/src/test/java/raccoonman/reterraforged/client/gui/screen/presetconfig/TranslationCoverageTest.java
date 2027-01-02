package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.data.PackOutput;
import raccoonman.reterraforged.client.data.RTFLanguageProvider;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;

/** Every value an enum cycle can show and every state and message of the REALISTIC flow has an English and a Chinese name. */
public class TranslationCoverageTest {

	@Test
	void everyCycleValueAndFluvialTextIsTranslated() throws Exception {
		List<String> keys = new ArrayList<>();
		for (Class<? extends Enum<?>> type : List.<Class<? extends Enum<?>>>of(ContinentType.class, DistanceFunction.class, SpawnType.class, ClimateSettings.BiomeNoise.EdgeType.class, RenderMode.class,
			FluvialQuality.class, HydrologyMode.class, FluvialOverlayUnavailableException.Reason.class, FluvialOverlayUnavailableException.DamagedMark.Damage.class)) {
			for (Enum<?> value : type.getEnumConstants()) {
				keys.add(RTFTranslationKeys.enumValue(value));
			}
		}
		for (FluvialPreviewState state : FluvialPreviewState.values()) {
			keys.add(RTFTranslationKeys.fluvialStatus(state));
		}
		for (FluvialPreparationStage stage : FluvialPreparationStage.values()) {
			keys.add(RTFTranslationKeys.fluvialStage(stage));
		}
		for (FluvialSettingDescriptor.SettingGroup group : FluvialSettingDescriptor.SettingGroup.values()) {
			keys.add(RTFTranslationKeys.GUI_LABEL_FLUVIAL_GROUP_PREFIX + group.name().toLowerCase(Locale.ROOT));
		}
		for (FluvialQuality quality : FluvialQuality.values()) {
			keys.add(RTFTranslationKeys.GUI_FLUVIAL_QUALITY_PREFIX + quality.name());
		}
		List<String> realistic = List.of(RTFTranslationKeys.GUI_REALISTIC_SETTINGS_TITLE, RTFTranslationKeys.GUI_BUTTON_HYDROLOGY_MODE, Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_HYDROLOGY_MODE),
			RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND, Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND), RTFTranslationKeys.GUI_LABEL_REALISTIC,
			RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_OVERALL, RTFTranslationKeys.GUI_FLUVIAL_PANEL_ISLAND_COUNT, RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT,
			RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ESTIMATING, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OFF,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_LAND, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_BASIN, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY_LOWER, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EXCLUDED, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_UNREADABLE,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TERRAIN_TYPES, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_RIVER_MAPS, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OCEAN_GUARD,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OCEAN_GUARD_NO_COORDINATES, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ISLAND_NOT_ENCLOSED,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_FULL_MODE_TOO_LARGE,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ADAPTIVE_SUPPORT_UNCERTIFIED,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TEMPORARY_FILE_IO,
			RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLAND, RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS,
			RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLAND, RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLANDS,
			RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED.name(),
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_SPAWN_NOT_ON_LAND, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_SPAWN_NOT_ON_ISLAND,
			RTFTranslationKeys.GUI_FLUVIAL_EXPORT_NEEDS_RESULT, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_TITLE, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE,
			RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_USE_SEED,
			RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR, Tooltips.translationKey(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR), RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED,
			RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT, RTFTranslationKeys.GUI_FLUVIAL_CACHE_NOT_REMOVED, RTFTranslationKeys.GUI_FLUVIAL_CACHE_EMPTY,
			RTFTranslationKeys.GUI_FLUVIAL_CACHE_FAILED);
		keys.addAll(realistic);
		keys.addAll(SAVED_REFUSALS);
		keys.addAll(CREATE_REFUSALS);
		keys.addAll(List.of(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL, RTFTranslationKeys.GUI_BUTTON_RECALCULATE_FLUVIAL, RTFTranslationKeys.GUI_BUTTON_CANCEL_FLUVIAL,
			RTFTranslationKeys.GUI_BUTTON_CANCELLING_FLUVIAL, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORTING, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLYING,
			RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED, RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, RTFTranslationKeys.GUI_FLUVIAL_SEED_CHANGED,
			RTFTranslationKeys.GUI_FLUVIAL_SEED_CHANGED_DETAIL));
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		List<String> missing = new ArrayList<>();
		for (String key : keys) {
			if (!english.has(key)) {
				missing.add("en_us " + key);
			}
			if (!chinese.has(key)) {
				missing.add("zh_cn " + key);
			}
		}
		assertTrue(missing.isEmpty(), "untranslated: " + missing);
		for (String key : keys) {
			assertEquals(placeholders(english.get(key).getAsString()), placeholders(chinese.get(key).getAsString()), "placeholders of " + key);
		}
		for (String key : realistic) {
			assertNotEquals(english.get(key).getAsString(), chinese.get(key).getAsString(), "zh_cn " + key + " is translated");
		}
		String edges = chinese.get(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_BIOME_EDGE_TYPE)).getAsString();
		assertFalse(edges.matches("(?s).*[A-Za-z]{4,}.*"), "the Chinese edge-type tooltip names the noise types in Chinese: " + edges);
		assertTrue(english.get(RTFTranslationKeys.GUI_FLUVIAL_SEED_CHANGED_DETAIL).getAsString().contains("%s"));
		assertTrue(chinese.get(RTFTranslationKeys.GUI_BUTTON_SPAWN_TYPE + ".tooltip").getAsString().contains("\u624B\u52A8\u9009\u5B9A"), "the Chinese spawn tooltip names the selected position");
	}

	@Test
	void theEnglishTextsOfTheEditorAreThoseOfTheirDatagen(@TempDir Path output) throws Exception {
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		var keys = english.keySet().stream().filter(key -> key.matches("reterraforged\\.gui\\.(tab|section|terrain|unsavedChanges|fluvial\\.(panel|progress))\\..*"))
			.collect(Collectors.toCollection(ArrayList::new));
		assertTrue(keys.contains(RTFTranslationKeys.GUI_TERRAIN_DEEP_LAGOON) && keys.contains(RTFTranslationKeys.GUI_FLUVIAL_PANEL_ISLAND_COUNT), keys::toString);
		for (String button : List.of(RTFTranslationKeys.GUI_BUTTON_HYDROLOGY_MODE, RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND)) keys.add(Tooltips.translationKey(button));
		keys.addAll(List.of(RTFTranslationKeys.GUI_LABEL_PREVIEW_HEIGHT, RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, RTFTranslationKeys.GUI_FLUVIAL_EXPORT_NEEDS_RESULT));
		for (String key : keys) assertTrue(chinese.has(key), "zh_cn " + key);
		assertDatagenMatches(output, english, keys);
	}

	@Test
	void theSentencesOfTheBiomeAreaSearchAreTranslated(@TempDir Path output) throws Exception {
		var keys = List.of("unknown", "searching", "none", "cancelled", "source", "timeout", "incomplete", "missed", "found", "provisional").stream()
			.map(name -> "reterraforged.command.locate.area." + name).toList();
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		for (String key : keys) {
			assertTrue(english.has(key) && chinese.has(key), key);
			assertNotEquals(english.get(key), chinese.get(key), key);
			assertEquals(placeholders(english.get(key).getAsString()), placeholders(chinese.get(key).getAsString()), key);
		}
		assertDatagenMatches(output, english, keys);
	}

	@Test
	void seabedAndShoreControlsAreTranslated(@TempDir Path output) throws Exception {
		List<String> keys = new ArrayList<>();
		for (String control : List.of(RTFTranslationKeys.GUI_BUTTON_SEABED_MODE, RTFTranslationKeys.GUI_BUTTON_SHORE_PROFILE, RTFTranslationKeys.GUI_SLIDER_SHORE_DEPTH)) {
			keys.add(control);
			keys.add(Tooltips.translationKey(control));
		}
		for (SeabedMode mode : SeabedMode.values()) {
			keys.add(RTFTranslationKeys.enumValue(mode));
		}
		for (ShoreProfileMode profile : ShoreProfileMode.values()) {
			keys.add(RTFTranslationKeys.enumValue(profile));
		}
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		for (String key : keys) {
			assertTrue(english.has(key), "missing en_us " + key);
			assertTrue(chinese.has(key), "missing zh_cn " + key);
			assertNotEquals(english.get(key), chinese.get(key), "zh_cn " + key + " is translated");
			assertEquals(placeholders(english.get(key).getAsString()), placeholders(chinese.get(key).getAsString()), "placeholders of " + key);
		}
		assertDatagenMatches(output, english, keys);
	}

	// What happened, then what to do: a saved world names its own landscape and is restored from a backup, a world being created
	// names the selected datapack and the Create World controls. Only the version refusals, raised before anything is written,
	// say that the world was not changed.
	@Test
	void refusalsSayWhatHappenedThenWhatToDoInThePlayersTerms(@TempDir Path output) throws Exception {
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		List<String> all = new ArrayList<>(SAVED_REFUSALS);
		all.addAll(CREATE_REFUSALS);
		for (String key : all) {
			String en = english.get(key).getAsString();
			String zh = chinese.get(key).getAsString();
			assertFalse(en.matches("(?is).*\\b(receipts?|records?|stores?|builds?|hydrology)\\b.*"), "en " + key + " names an internal term: " + en);
			for (String internal : List.of("\u56DE\u6267", "\u8BB0\u5F55", "\u6C34\u6587\u5B58\u50A8")) {
				assertFalse(zh.contains(internal), "zh " + key + " names '" + internal + "': " + zh);
			}
			boolean unchanged = key.equals(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY) || key.equals(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER_REMEDY);
			assertEquals(unchanged, en.contains("The world was not changed."), "en " + key);
			assertEquals(unchanged, zh.contains("\u4E16\u754C\u6CA1\u6709\u88AB\u6539\u52A8"), "zh " + key);
		}
		for (String key : List.of(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER,
			RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED,
			RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY)) {
			assertTrue(chinese.get(key).getAsString().contains("\u8FD9\u4E2A\u4E16\u754C\u7684\u771F\u5B9E\u6C34\u6587\u5730\u8C8C"), "zh " + key + " names this world's landscape");
			assertTrue(english.get(key).getAsString().contains("this world's REALISTIC landscape") || english.get(key).getAsString().startsWith("This world's REALISTIC landscape"),
				"en " + key);
		}
		for (String key : List.of(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER,
			RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_UNSUPPORTED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED,
			RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET,
			RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SETTINGS, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_IDENTITY,
			RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY)) {
			assertTrue(chinese.get(key).getAsString().contains("\u6240\u9009\u6570\u636E\u5305\u91CC\u7684\u5730\u8C8C"), "zh " + key + " names the selected datapack's landscape");
			assertTrue(english.get(key).getAsString().contains("the landscape in the selected datapack")
				|| english.get(key).getAsString().startsWith("The landscape in the selected datapack"), "en " + key);
		}
		// The coordinator's drafts, adjusted to the Create World labels Data Packs and Customize.
		assertEquals("\u8FD9\u4E2A\u4E16\u754C\u7684\u771F\u5B9E\u6C34\u6587\u5730\u8C8C\u7531\u65E7\u7248\u672C\u751F\u6210\uFF0C\u5F53\u524D\u7248\u672C\u65E0\u6CD5\u8BFB\u53D6\u3002",
			chinese.get(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER).getAsString());
		assertEquals("\u4E16\u754C\u6CA1\u6709\u88AB\u6539\u52A8\u3002\u8BF7\u7528\u751F\u6210\u5B83\u7684\u7248\u672C\u6253\u5F00\uFF0C\u6216\u521B\u5EFA\u65B0\u4E16\u754C\u3002",
			chinese.get(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY).getAsString());
		assertEquals("\u8BF7\u4ECE\u5907\u4EFD\u6062\u590D\u8FD9\u4E2A\u4E16\u754C\u3002", chinese.get(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE).getAsString());
		assertEquals("Restore the world from a backup.", english.get(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE).getAsString());
		assertEquals("Use seed %s, or recalculate the landscape for seed %s under Customize.",
			english.get(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY).getAsString());
		assertEquals("\u65E0\u6CD5\u521B\u5EFA\u6B64\u4E16\u754C", chinese.get(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE).getAsString());
		assertEquals("Cannot create this world", english.get(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE).getAsString());
		assertEquals("\u65E0\u6CD5\u52A0\u8F7D\u6B64\u4E16\u754C", chinese.get(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_TITLE).getAsString());
		all.add(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_TITLE);
		all.add(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE);
		all.add(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_USE_SEED);
		assertDatagenMatches(output, english, all);
	}

	public static final List<String> SAVED_REFUSALS = List.of(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY,
		RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER_REMEDY, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED,
		RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED_REMEDY, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH,
		RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED_MARK, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED_MARK_REMEDY,
		RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY_REMEDY,
		RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DATAPACK_MISSING, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DATAPACK_MISSING_REMEDY);
	public static final List<String> CREATE_REFUSALS = List.of(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_UNSUPPORTED,
		RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER_REMEDY,
		RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISSING, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISSING_REMEDY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED,
		RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED_REMEDY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY,
		RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SETTINGS, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_IDENTITY,
		RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY_REMEDY);

	// English continues a sentence with its own leading space; Chinese needs none between sentences.
	@Test
	void previewCacheLinesJoinSentencesInEachLanguage(@TempDir Path output) throws Exception {
		List<String> keys = List.of(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR, Tooltips.translationKey(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEAR),
			RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED, RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT, RTFTranslationKeys.GUI_FLUVIAL_CACHE_NOT_REMOVED,
			RTFTranslationKeys.GUI_FLUVIAL_CACHE_EMPTY, RTFTranslationKeys.GUI_FLUVIAL_CACHE_FAILED);
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		for (String key : List.of(RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT, RTFTranslationKeys.GUI_FLUVIAL_CACHE_NOT_REMOVED)) {
			assertTrue(english.get(key).getAsString().startsWith(" "), key);
			assertFalse(chinese.get(key).getAsString().startsWith(" "), key);
		}
		assertDatagenMatches(output, english, keys);
	}

	// Below sea level the badlands option gives an ocean biome (FakeWaterBiomeResolver), so its name and help say ocean, not river.
	@Test
	void theBadlandsOptionNamesTheOceanItGives(@TempDir Path output) throws Exception {
		String button = RTFTranslationKeys.GUI_BUTTON_BADLANDS_FAKE_OCEANS;
		List<String> keys = List.of(button, Tooltips.translationKey(button));
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		assertEquals("Badlands Fake Oceans", english.get(button).getAsString());
		assertEquals("恶地假海洋", chinese.get(button).getAsString());
		for (String key : keys) {
			String en = english.get(key).getAsString().toLowerCase(Locale.ROOT);
			String zh = chinese.get(key).getAsString();
			assertTrue(en.contains("ocean") && !en.contains("river"), "en " + key + ": " + en);
			assertTrue(zh.contains("海洋") && !zh.contains("河流"), "zh " + key + ": " + zh);
		}
		assertDatagenMatches(output, english, keys);
	}

	// The Chinese continent help names each value as its button shows it, not by the English constant; the file has no BOM.
	@Test
	void theChineseContinentHelpNamesTheValuesAsTheButtonsDo() throws Exception {
		JsonObject chinese = lang("zh_cn");
		// The values each button cycles through (WorldGroup).
		List<List<? extends Enum<?>>> cycles = List.of(List.of(DistanceFunction.values()),
			List.of(ContinentType.MULTI, ContinentType.SINGLE, ContinentType.MULTI_IMPROVED));
		List<String> buttons = List.of(RTFTranslationKeys.GUI_BUTTON_CONTINENT_SHAPE, RTFTranslationKeys.GUI_BUTTON_CONTINENT_TYPE);
		for (int i = 0; i < buttons.size(); i++) {
			String help = chinese.get(Tooltips.translationKey(buttons.get(i))).getAsString();
			assertFalse(help.matches("(?s).*[A-Z_]{4,}.*"), "no English constant in " + help);
			for (Enum<?> value : cycles.get(i)) {
				assertTrue(help.contains("\n" + chinese.get(RTFTranslationKeys.enumValue(value)).getAsString() + "："), value + " in " + help);
			}
		}
		try (InputStream stream = TranslationCoverageTest.class.getResourceAsStream("/assets/reterraforged/lang/zh_cn.json")) {
			byte[] head = stream.readNBytes(3);
			assertFalse(head[0] == (byte) 0xEF && head[1] == (byte) 0xBB && head[2] == (byte) 0xBF, "zh_cn.json starts without a BOM");
		}
	}

	private static void assertDatagenMatches(Path output, JsonObject english, List<String> keys) {
		AtomicReference<JsonObject> generated = new AtomicReference<>();
		new RTFLanguageProvider.EnglishUS(new PackOutput(output)).run((file, bytes, hash) ->
			generated.set(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject())).join();
		assertNotNull(generated.get());
		for (String key : keys) {
			assertEquals(english.get(key), generated.get().get(key), "English datagen must preserve " + key);
		}
	}

	static int placeholders(String text) {
		return text.replace("%%", "").split("%s", -1).length - 1;
	}

	public static JsonObject lang(String name) throws Exception {
		try (InputStream stream = TranslationCoverageTest.class.getResourceAsStream("/assets/reterraforged/lang/" + name + ".json")) {
			assertNotNull(stream, name);
			String text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
			if (text.startsWith("\uFEFF")) {
				text = text.substring(1);
			}
			return JsonParser.parseString(text).getAsJsonObject();
		}
	}
}
