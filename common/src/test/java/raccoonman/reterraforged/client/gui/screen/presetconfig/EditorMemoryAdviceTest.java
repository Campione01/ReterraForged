package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.locale.Language;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorMemory;

// E10: the memory advice names only changes that fit, the cheapest first: Quick Hydrology at the same quality, then a lower quality.
// When nothing fits it names the smallest heap that would.
class EditorMemoryAdviceTest {
	private static final long GIB = 1L << 30;
	private static final long MAX = 4 * GIB;
	private static final long FREE = 3 * GIB;
	private final Language previous = Language.getInstance();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	private static EditorMemory.Option fits(FluvialQuality quality, boolean quick, long minimumHeap) {
		return new EditorMemory.Option(quality, quick, GIB, FREE, minimumHeap);
	}

	private static EditorMemory.Option tooBig(FluvialQuality quality, boolean quick, long minimumHeap) {
		return new EditorMemory.Option(quality, quick, 5 * GIB, FREE, minimumHeap);
	}

	private static EditorMemory report(EditorMemory.Option selected, EditorMemory.Option... alternatives) {
		return new EditorMemory(new EditorMemory.Heap(MAX, GIB, 0L, Long.MAX_VALUE, true, true), selected, List.of(alternatives));
	}

	private static String advice(String code, EditorMemory report) throws Exception {
		FluvialCalcPanelTest.use(code);
		return FluvialMessages.editorMemory(report, false).getString();
	}

	@Test
	void fullModeOffersQuickHydrologyFirstThenTheHighestLowerQualityThatFits() throws Exception {
		var report = report(tooBig(FluvialQuality.BALANCED, false, 6 * GIB), fits(FluvialQuality.BALANCED, true, 3 * GIB),
			fits(FluvialQuality.FAST, false, 3 * GIB), fits(FluvialQuality.FAST, true, 2 * GIB), fits(FluvialQuality.DRAFT, false, 2 * GIB),
			fits(FluvialQuality.DRAFT, true, 2 * GIB));
		assertEquals("These settings need about 6 GB total, including headroom. You have 4 GB allocated. You can turn on Quick Hydrology, or set Quality to Fast.",
			advice("en_us", report));
		assertEquals("按当前设置，游戏共需约 6 GB 内存（含预留空间），目前已分配 4 GB。可开启“简化水文”，或将质量调为“快速”。", advice("zh_cn", report));
	}

	@Test
	void aChangeThatDoesNotFitIsNeverOffered() throws Exception {
		var report = report(tooBig(FluvialQuality.BALANCED, false, 6 * GIB + (512L << 20)), tooBig(FluvialQuality.BALANCED, true, 5 * GIB),
			tooBig(FluvialQuality.FAST, false, 5 * GIB), fits(FluvialQuality.FAST, true, 3 * GIB), fits(FluvialQuality.DRAFT, false, 3 * GIB),
			fits(FluvialQuality.DRAFT, true, 2 * GIB));
		String english = advice("en_us", report);
		assertTrue(english.startsWith("These settings need about 6.5 GB"), english);
		assertTrue(english.endsWith("You can set Quality to Draft."), "Quick at Balanced and full Fast do not fit: " + english);
		assertTrue(advice("zh_cn", report).endsWith("可将质量调为“草稿”。"));

		var bothChanges = report(tooBig(FluvialQuality.BALANCED, false, 6 * GIB), tooBig(FluvialQuality.BALANCED, true, 5 * GIB),
			tooBig(FluvialQuality.FAST, false, 5 * GIB), fits(FluvialQuality.FAST, true, 3 * GIB), tooBig(FluvialQuality.DRAFT, false, 5 * GIB),
			fits(FluvialQuality.DRAFT, true, 2 * GIB));
		assertTrue(advice("en_us", bothChanges).endsWith("You can turn on Quick Hydrology and set Quality to Fast."), advice("en_us", bothChanges));
		assertTrue(advice("zh_cn", bothChanges).endsWith("可开启“简化水文”并将质量调为“快速”。"));

		var unplanned = report(tooBig(FluvialQuality.BALANCED, false, 6 * GIB), new EditorMemory.Option(FluvialQuality.BALANCED, true, -1, FREE, -1),
			tooBig(FluvialQuality.FAST, false, 5 * GIB));
		assertTrue(advice("en_us", unplanned).endsWith("Give the game at least 5 GB to run on the lowest settings."), "a plan without an estimate is not offered");
	}

	@Test
	void quickHydrologyOffersALowerQualityAndNamesTheSmallestHeapWhenNothingFits() throws Exception {
		var lower = report(tooBig(FluvialQuality.BALANCED, true, 5 * GIB), tooBig(FluvialQuality.FAST, false, 6 * GIB),
			fits(FluvialQuality.FAST, true, 3 * GIB), fits(FluvialQuality.DRAFT, false, 3 * GIB), fits(FluvialQuality.DRAFT, true, 2 * GIB));
		assertTrue(advice("en_us", lower).endsWith("You can set Quality to Fast."), advice("en_us", lower));

		var none = report(tooBig(FluvialQuality.BALANCED, true, 5 * GIB + 1), tooBig(FluvialQuality.FAST, false, 7 * GIB),
			tooBig(FluvialQuality.FAST, true, 5 * GIB - (256L << 20)), tooBig(FluvialQuality.DRAFT, true, 6 * GIB));
		assertTrue(advice("en_us", none).endsWith("Give the game at least 5 GB to run on the lowest settings."), advice("en_us", none));
		assertTrue(advice("zh_cn", none).endsWith("最低设置也需 5 GB，请为游戏分配更多内存。"), advice("zh_cn", none));

		var unknown = report(new EditorMemory.Option(FluvialQuality.DRAFT, true, 5 * GIB, FREE, -1));
		assertTrue(advice("en_us", unknown).endsWith("Give the game more memory."), advice("en_us", unknown));
	}

	// With Quick Hydrology already on, a fitting full-mode plan at the same quality must not come back as "turn on Quick Hydrology".
	@Test
	void quickHydrologyOnNeverAdvisesTurningItOn() throws Exception {
		var report = report(tooBig(FluvialQuality.BALANCED, true, 5 * GIB), fits(FluvialQuality.BALANCED, false, 3 * GIB),
			fits(FluvialQuality.FAST, true, 2 * GIB));
		String english = advice("en_us", report);
		assertTrue(english.endsWith("You have 4 GB allocated. You can set Quality to Fast."), english);
		assertFalse(english.contains("turn on Quick Hydrology"), english);
		String chinese = advice("zh_cn", report);
		assertTrue(chinese.endsWith("目前已分配 4 GB。可将质量调为“快速”。"), chinese);
		assertFalse(chinese.contains("开启“简化水文”"), chinese);

		var nothingLower = report(tooBig(FluvialQuality.FAST, true, 5 * GIB), fits(FluvialQuality.FAST, false, 3 * GIB),
			tooBig(FluvialQuality.DRAFT, true, 4 * GIB + (512L << 20)));
		String none = advice("en_us", nothingLower);
		assertFalse(none.contains("Quick Hydrology"), none);
		assertTrue(none.endsWith(" GB to run on the lowest settings."), none);
	}

	// The row's short wording carries the same numbers and the same advice, and both come from the one refusal.
	@Test
	void theEstimateRowOffersTheShortWordingWithTheSameNumbersAndAdvice() throws Exception {
		var report = report(tooBig(FluvialQuality.BALANCED, false, 6 * GIB), fits(FluvialQuality.BALANCED, true, 3 * GIB));
		FluvialCalcPanelTest.use("en_us");
		var row = FluvialMessages.estimateRow(EditorAdmissionFixture.refusal(report)).stream().map(line -> line.getString()).toList();
		assertEquals(List.of("These settings need about 6 GB total, including headroom. You have 4 GB allocated. You can turn on Quick Hydrology.",
			"Needs about 6 GB, 4 GB allocated. You can turn on Quick Hydrology."), row);
		assertEquals(row.getFirst(), FluvialMessages.describe(EditorAdmissionFixture.refusal(report), "").getString());
		FluvialCalcPanelTest.use("zh_cn");
		assertEquals("约需 6 GB 内存，已分配 4 GB。可开启“简化水文”。",
			FluvialMessages.estimateRow(EditorAdmissionFixture.refusal(report)).getLast().getString());
	}
}
