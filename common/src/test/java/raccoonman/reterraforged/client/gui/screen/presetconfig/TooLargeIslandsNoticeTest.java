package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;

/** The preset screen's notice: the number of islands a READY result left to RTF's own terrain because they were too large. */
class TooLargeIslandsNoticeTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theNoticeCountsTheTooLargeIslandsOfTheDrawnResultOnly(@TempDir Path scratch) {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().maximumComputedIslands = 3;
		var entry = new WorldFluvialManifest.IslandEntryV3(0, "0".repeat(32), ArtifactFingerprint.hashUtf8("islands-raster"),
			ArtifactFingerprint.hashUtf8("islands-vectors"), ArtifactFingerprint.hashUtf8("islands-stored"), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		var manifest = WorldFluvialManifest.V3.create(42L, FluvialInputFingerprint.from(preset), FluvialInputFingerprint.settings(preset.fluvialErosion()),
			new WorldFluvialManifest.IslandEntryV3[] { entry });
		var skipped = List.of(
			new FluvialPreparationResult.SkippedCandidate(100, 200, "domain-a", FluvialPreparationResult.SkipReason.TOO_LARGE, "4,100,000 nodes"),
			new FluvialPreparationResult.SkippedCandidate(300, 400, null, FluvialPreparationResult.SkipReason.NO_COASTAL_BASIN, ""),
			new FluvialPreparationResult.SkippedCandidate(500, 600, "domain-b", FluvialPreparationResult.SkipReason.TOO_LARGE, "extent"));
		var prepared = new FluvialPreparationResult(scratch, manifest, List.of(), 0L, skipped);
		RealisticPreparation preparation = new RealisticPreparation(scratch);
		try {
			var result = preparation.new ServiceResult(null, prepared, new FluvialRepository.Opened(null, null, manifest), preset.copy(), null);
			assertEquals(2, FluvialNotices.tooLargeIslands(result));
			var none = preparation.new ServiceResult(null, new FluvialPreparationResult(scratch, manifest, List.of(), 0L), new FluvialRepository.Opened(null, null,
				manifest), preset.copy(), null);
			assertEquals(0, FluvialNotices.tooLargeIslands(none), "no notice without too-large islands");
			assertEquals(0, FluvialNotices.tooLargeIslands(null));
		} finally {
			preparation.close();
		}
	}

	// A fixed set whose primary island succeeded keeps the neighbour that failed certification; the summary says how many, next to the
	// too-large ones, and counts nothing else.
	@Test
	void theSummaryCountsTheNeighboursThatFailedCertificationNextToTheTooLargeOnes(@TempDir Path scratch) {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().maximumComputedIslands = 3;
		var entry = new WorldFluvialManifest.IslandEntryV3(0, "0".repeat(32), ArtifactFingerprint.hashUtf8("islands-raster"),
			ArtifactFingerprint.hashUtf8("islands-vectors"), ArtifactFingerprint.hashUtf8("islands-stored"), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		var manifest = WorldFluvialManifest.V3.create(42L, FluvialInputFingerprint.from(preset), FluvialInputFingerprint.settings(preset.fluvialErosion()),
			new WorldFluvialManifest.IslandEntryV3[] { entry });
		var skipped = List.of(
			new FluvialPreparationResult.SkippedCandidate(100, 200, "1".repeat(32), FluvialPreparationResult.SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED, "UNCERTIFIED_TERMINAL"),
			new FluvialPreparationResult.SkippedCandidate(300, 400, null, FluvialPreparationResult.SkipReason.NO_COASTAL_BASIN, ""),
			new FluvialPreparationResult.SkippedCandidate(500, 600, "2".repeat(32), FluvialPreparationResult.SkipReason.TOO_LARGE, "extent"),
			new FluvialPreparationResult.SkippedCandidate(700, 800, "3".repeat(32), FluvialPreparationResult.SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED, "UNCERTIFIED_TERMINAL"));
		RealisticPreparation preparation = new RealisticPreparation(scratch);
		try {
			var result = preparation.new ServiceResult(null, new FluvialPreparationResult(scratch, manifest, List.of(), 0L, skipped),
				new FluvialRepository.Opened(null, null, manifest), preset.copy(), null);
			assertEquals(2, FluvialNotices.uncertifiedCounts(result).quickHydrology());
			assertEquals(1, FluvialNotices.tooLargeIslands(result));
			var summary = (net.minecraft.network.chat.contents.TranslatableContents) FluvialNotices.skippedNotice(result).getContents();
			assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_NOTICES, summary.getKey());
			assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLAND,
				((net.minecraft.network.chat.contents.TranslatableContents) ((net.minecraft.network.chat.Component) summary.getArgs()[0]).getContents()).getKey());
			var uncertified = (net.minecraft.network.chat.contents.TranslatableContents) ((net.minecraft.network.chat.Component) summary.getArgs()[1]).getContents();
			assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS, uncertified.getKey());
			assertEquals(List.of(2), List.of(uncertified.getArgs()));
			var none = preparation.new ServiceResult(null, new FluvialPreparationResult(scratch, manifest, List.of(), 0L), new FluvialRepository.Opened(null, null,
				manifest), preset.copy(), null);
			assertEquals(0, FluvialNotices.uncertifiedCounts(none).quickHydrology());
			org.junit.jupiter.api.Assertions.assertNull(FluvialNotices.skippedNotice(none), "no strip without a skipped island");
			assertEquals(0, FluvialNotices.uncertifiedCounts(null).quickHydrology());
		} finally {
			preparation.close();
		}
	}

	// The primary island is ready, one neighbour failed certification and another was left for lack of time: the summary says both.
	@Test
	void aSkippedNeighbourAndATimeLimitDeferralAreBothInTheSummary() {
		var late = new FluvialPreparationDispatch.DeferredIsland("a".repeat(32), 512, 0, raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality.DRAFT);
		var dispatch = new FluvialPreparationDispatch(3, 1, 60, FluvialPreparationDispatch.StopReason.TIME_BUDGET_EXHAUSTED, List.of(late), false);
		var summary = FluvialNotices.summaryNotice(0, 1, 0, dispatch);
		var keys = new java.util.ArrayList<String>();
		collect(summary, keys);
		assertEquals(List.of(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_NOTICES, raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_NOTICES,
			raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLAND, raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_TIME_BUDGET,
			raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_SEARCH_STOPPED), keys);
		org.junit.jupiter.api.Assertions.assertNull(FluvialNotices.summaryNotice(0, 0, 0, null));
		assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_TIME_BUDGET,
			((net.minecraft.network.chat.contents.TranslatableContents) FluvialNotices.summaryNotice(0, 0, 0,
				new FluvialPreparationDispatch(3, 1, 60, FluvialPreparationDispatch.StopReason.TIME_BUDGET_EXHAUSTED, List.of(late))).getContents()).getKey());
	}

	private static void collect(net.minecraft.network.chat.Component component, List<String> keys) {
		if (component.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents translatable) {
			keys.add(translatable.getKey());
			for (Object argument : translatable.getArgs()) {
				if (argument instanceof net.minecraft.network.chat.Component nested) collect(nested, keys);
			}
		}
		component.getSiblings().forEach(sibling -> collect(sibling, keys));
	}

	@Test
	void oneUncertifiedIslandAndSeveralHaveTheirOwnSentencesInBothLanguages() throws Exception {
		var one = (net.minecraft.network.chat.contents.TranslatableContents) FluvialNotices.uncertifiedNotice(1).getContents();
		assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLAND, one.getKey());
		assertEquals(0, one.getArgs().length);
		var two = (net.minecraft.network.chat.contents.TranslatableContents) FluvialNotices.uncertifiedNotice(2).getContents();
		assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS, two.getKey());
		assertEquals(List.of(2), List.of(two.getArgs()));
		for (String language : List.of("en_us", "zh_cn")) {
			com.google.gson.JsonObject lang;
			try (var input = TooLargeIslandsNoticeTest.class.getResourceAsStream("/assets/reterraforged/lang/" + language + ".json")) {
				lang = com.google.gson.JsonParser.parseString(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
			}
			String single = lang.get(one.getKey()).getAsString(), several = lang.get(two.getKey()).getAsString();
			org.junit.jupiter.api.Assertions.assertTrue(single.startsWith("1 ") && !single.contains("%s"), language + ": " + single);
			org.junit.jupiter.api.Assertions.assertTrue(several.startsWith("%s "), language + ": " + several);
		}
	}

	/** Review m4: one island is "1 island was", several are "N islands were", in both languages. */
	@Test
	void oneIslandAndSeveralHaveTheirOwnSentencesInBothLanguages() throws Exception {
		var one = (net.minecraft.network.chat.contents.TranslatableContents) FluvialNotices.tooLargeNotice(1).getContents();
		assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLAND, one.getKey());
		assertEquals(0, one.getArgs().length);
		var two = (net.minecraft.network.chat.contents.TranslatableContents) FluvialNotices.tooLargeNotice(2).getContents();
		assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLANDS, two.getKey());
		assertEquals(List.of(2), List.of(two.getArgs()));
		for (String language : List.of("en_us", "zh_cn")) {
			com.google.gson.JsonObject lang;
			try (var input = TooLargeIslandsNoticeTest.class.getResourceAsStream("/assets/reterraforged/lang/" + language + ".json")) {
				lang = com.google.gson.JsonParser.parseString(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
			}
			String single = lang.get(one.getKey()).getAsString(), several = lang.get(two.getKey()).getAsString();
			org.junit.jupiter.api.Assertions.assertTrue(single.startsWith("1 ") && !single.contains("%s"), language + ": " + single);
			org.junit.jupiter.api.Assertions.assertTrue(several.startsWith("%s "), language + ": " + several);
			if (language.equals("en_us")) {
				org.junit.jupiter.api.Assertions.assertTrue(single.contains("1 island was") && single.contains("keeps"), single);
				org.junit.jupiter.api.Assertions.assertTrue(several.contains("islands were") && several.contains("keep "), several);
			}
		}
	}
}
