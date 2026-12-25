package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;

/** The preset screen's notice: the number of islands a READY result left to RTF's own terrain because they were too large. */
class TooLargeIslandsNoticeTest {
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
			assertEquals(2, PresetEditorPage.tooLargeIslands(result));
			var none = preparation.new ServiceResult(null, new FluvialPreparationResult(scratch, manifest, List.of(), 0L), new FluvialRepository.Opened(null, null,
				manifest), preset.copy(), null);
			assertEquals(0, PresetEditorPage.tooLargeIslands(none), "no notice without too-large islands");
			assertEquals(0, PresetEditorPage.tooLargeIslands(null));
		} finally {
			preparation.close();
		}
	}

	/** Review m4: one island is "1 island was", several are "N islands were", in both languages. */
	@Test
	void oneIslandAndSeveralHaveTheirOwnSentencesInBothLanguages() throws Exception {
		var one = (net.minecraft.network.chat.contents.TranslatableContents) PresetEditorPage.tooLargeNotice(1).getContents();
		assertEquals(raccoonman.reterraforged.client.data.RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLAND, one.getKey());
		assertEquals(0, one.getArgs().length);
		var two = (net.minecraft.network.chat.contents.TranslatableContents) PresetEditorPage.tooLargeNotice(2).getContents();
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
