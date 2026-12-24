package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;

// The creation receipt of a Start (FluvialPreparationResult.dispatch()) tells the editor which islands the world computes later.
class DeferredNoticeTest {
	private static DeferredIsland island(int index) {
		return new DeferredIsland(String.format("%032x", index + 1), index * 1024, 0, FluvialQuality.BALANCED);
	}

	@Test
	void aSpawnFirstStartSaysHowManyNeighboursTheWorldComputes() {
		var receipt = new FluvialPreparationDispatch(3, 1, 0, StopReason.DEFERRED_TO_EXPLORATION, List.of(island(0), island(1)));
		Component notice = PresetEditorPage.deferredNotice(receipt);
		TranslatableContents contents = (TranslatableContents) notice.getContents();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_SPAWN_FIRST, contents.getKey());
		assertArrayEquals(new Object[] { 2 }, contents.getArgs(), "the two deferred neighbours");
	}

	@Test
	void aTimeLimitSaysHowManyAreReadyAndHowManyWait() {
		var receipt = new FluvialPreparationDispatch(4, 2, 60, StopReason.TIME_BUDGET_EXHAUSTED, List.of(island(0), island(1)));
		TranslatableContents contents = (TranslatableContents) PresetEditorPage.deferredNotice(receipt).getContents();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_TIME_BUDGET, contents.getKey());
		assertArrayEquals(new Object[] { 2, 2 }, contents.getArgs());
	}

	// The neighbour search can stop at one of its caps; the strip then says the result holds only the islands it found.
	@Test
	void aSearchThatStoppedAtItsLimitSaysSo() {
		Component notice = PresetEditorPage.searchStoppedNotice(new FluvialPreparationDispatch(3, 3, 0, StopReason.COMPLETED, List.of(), false));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_SEARCH_STOPPED, ((TranslatableContents) notice.getContents()).getKey());
		assertNull(PresetEditorPage.searchStoppedNotice(new FluvialPreparationDispatch(3, 3, 0, StopReason.COMPLETED, List.of(), true)));
		assertNull(PresetEditorPage.searchStoppedNotice(null), "a result without a receipt");
	}

	// Beside another notice it follows as the next sentence: English with a space, Chinese without.
	@Test
	void twoNoticesJoinAsTheLanguageJoinsSentences() throws Exception {
		Component first = Component.literal("a"), second = Component.literal("b");
		assertNull(PresetEditorPage.joinedNotices(null, null));
		assertEquals(first, PresetEditorPage.joinedNotices(first, null));
		assertEquals(second, PresetEditorPage.joinedNotices(null, second));
		TranslatableContents both = (TranslatableContents) PresetEditorPage.joinedNotices(first, second).getContents();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_NOTICES, both.getKey());
		assertArrayEquals(new Object[] { first, second }, both.getArgs());
		assertEquals("%s %s", TranslationCoverageTest.lang("en_us").get(RTFTranslationKeys.GUI_FLUVIAL_NOTICES).getAsString());
		assertEquals("%s%s", TranslationCoverageTest.lang("zh_cn").get(RTFTranslationKeys.GUI_FLUVIAL_NOTICES).getAsString());
	}

	@Test
	void aCompleteOrUnknownStartNeedsNoNotice() {
		assertNull(PresetEditorPage.deferredNotice(new FluvialPreparationDispatch(1, 1, 0, StopReason.COMPLETED, List.of())));
		assertNull(PresetEditorPage.deferredNotice(null), "a result without a receipt");
		assertNull(PresetEditorPage.dispatch(null));
	}
}
