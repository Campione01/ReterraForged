package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewComputeOverlay.BarColor;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewComputeOverlay.Line;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;

/** What stands over the preview while a computation runs and after it has failed, measured with the glyphs of the game's font. */
class PreviewComputeOverlayTest {
	private static final int LARGE = EditorLayout.of(640, 400).mapSize();
	private static final int SMALL = EditorLayout.of(480, 270).mapSize();
	private static final int X = 7, Y = 50;
	private static final int GLYPH = 9;
	private static final int BAR_HEIGHT = 5;
	private static final int WARNING = 0xFFF7D26A;
	private static final List<FluvialPreviewState> BUSY = List.of(FluvialPreviewState.COMPUTING, FluvialPreviewState.PUBLISHING, FluvialPreviewState.CANCELLING);
	private static final String LONG_FAILURE = "Not enough memory for this quality: it needs about 2400 MiB and 900 MiB are free. Close other programs, "
		+ "lower the quality or give the game more memory, then press Start again.";
	private final Language previous = Language.getInstance();

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	private static FluvialProgressSnapshot progress(int island, int islands, FluvialPreparationStage stage, double total, long remaining, MemoryDecision memory) {
		return new FluvialProgressSnapshot(island, islands, stage, 0.45D, total, 754_000L, remaining, 0L, memory);
	}

	// 41 % of one island, eroding, with 5:12 to go.
	private static FluvialProgressSnapshot running(MemoryDecision memory) {
		return progress(1, 1, FluvialPreparationStage.EVOLUTION, 0.41D, 312_000L, memory);
	}

	private static PreviewComputeOverlay overlay(String code, FluvialPreviewState state, FluvialProgressSnapshot progress, int size) {
		return PreviewComputeOverlay.running(state, progress, square(size), GameFontWidth.INSTANCE, GameLanguage.locale(code));
	}

	private static ScreenRectangle square(int size) {
		return new ScreenRectangle(X, Y, size, size);
	}

	private static List<String> texts(PreviewComputeOverlay overlay) {
		return overlay.lines().stream().map(Line::text).toList();
	}

	private static void assertInside(PreviewComputeOverlay overlay, int size, String at) {
		int bottom = Y;
		for (Line line : overlay.lines()) {
			int width = GameFontWidth.INSTANCE.applyAsInt(line.text());
			assertTrue(line.x() >= X + 12 && line.x() + width <= X + size - 12, at + " '" + line.text() + "' is too wide");
			assertTrue(line.y() >= bottom && line.y() + GLYPH <= Y + size, at + " '" + line.text() + "' at " + line.y());
			bottom = line.y() + GLYPH;
			var bar = overlay.bar();
			if (bar != null) assertTrue(line.y() + GLYPH <= bar.y() || line.y() >= bar.y() + BAR_HEIGHT, at + " '" + line.text() + "' is on the bar");
		}
	}

	@Test
	void aRunningComputationIsWholeAtBothSizesInBothLanguages() throws Exception {
		for (String code : List.of("zh_cn", "en_us")) {
			GameLanguage.use(code);
			for (int size : new int[] { LARGE, SMALL }) {
				for (FluvialPreviewState state : BUSY) {
					for (FluvialPreparationStage stage : FluvialPreparationStage.values()) {
						for (long remaining : new long[] { FluvialProgressSnapshot.ETA_ESTIMATING, 36_000_000L }) {
							var overlay = overlay(code, state, progress(12, 24, stage, 0.99D, remaining, MemoryDecision.ON_DEMAND), size);
							String at = code + " " + size + " " + state + " " + stage + " " + texts(overlay);
							assertInside(overlay, size, at);
							assertTrue(texts(overlay).stream().noneMatch(text -> text.contains(FluvialText.ELLIPSIS)), at);
							assertFalse(overlay.cut(), at);
							// Once the computation is over there is no stage any more to stand beside.
							assertEquals(stage == FluvialPreparationStage.READY, texts(overlay).contains("99%"), at);
						}
					}
				}
			}
		}
	}

	@Test
	void theLargePreviewHasTheTitleTheBarOfTheGameAndOneLine() throws Exception {
		GameLanguage.use("zh_cn");
		var overlay = overlay("zh_cn", FluvialPreviewState.COMPUTING, running(MemoryDecision.GUARANTEED), LARGE);
		assertEquals(List.of("正在计算河流地貌", "侵蚀演化 41% \u00B7 剩余 5:12"), texts(overlay));
		assertEquals("BLUE 182 74", overlay.bar().color() + " " + overlay.bar().width() + " " + overlay.bar().filled());
		assertEquals(X + (LARGE - 182) / 2, overlay.bar().x());
		assertEquals(SMALL - 24, overlay("zh_cn", FluvialPreviewState.COMPUTING, running(MemoryDecision.GUARANTEED), SMALL).bar().width());
	}

	@Test
	void overTwoPreviewsItStandsOnceInTheMiddleOfBoth() throws Exception {
		GameLanguage.use("zh_cn");
		var layout = EditorLayout.split(640, 400);
		var both = new ScreenRectangle(layout.mapX(), layout.mapY(), layout.pair().solidMapX() + layout.mapSize() - layout.mapX(), layout.mapSize());
		var overlay = PreviewComputeOverlay.running(FluvialPreviewState.COMPUTING, running(MemoryDecision.GUARANTEED), both, GameFontWidth.INSTANCE, GameLanguage.locale("zh_cn"));
		assertEquals("BLUE 182", overlay.bar().color() + " " + overlay.bar().width());
		assertEquals(220 + (412 - 182) / 2, overlay.bar().x());
		assertTrue(overlay.lines().getFirst().y() > both.top() && overlay.lines().getLast().y() + GLYPH < both.bottom());
		for (Line line : overlay.lines()) assertEquals(both.left() + both.width() / 2.0D, line.x() + GameFontWidth.INSTANCE.applyAsInt(line.text()) / 2.0D, 1.0D);
	}

	@Test
	void onTheSmallPreviewTheShareStandsWithTheTime() throws Exception {
		GameLanguage.use("en_us");
		var surveying = progress(1, 1, FluvialPreparationStage.CENSUS, 0.24D, 25_000L, MemoryDecision.GUARANTEED);
		assertEquals(List.of("Calculating landscape", "Surveying land and water", "24% \u00B7 0:25 left"), texts(overlay("en_us", FluvialPreviewState.COMPUTING, surveying, SMALL)));
		var cancelling = texts(overlay("en_us", FluvialPreviewState.CANCELLING, surveying, SMALL));
		assertTrue(cancelling.getLast().endsWith("water 24%"), cancelling::toString);
	}

	@Test
	void theBarShowsTheShareThatStandsBelowItAndIsFullAtTheEnd() throws Exception {
		GameLanguage.use("en_us");
		for (int size : new int[] { LARGE, SMALL }) {
			for (int percent = 0; percent <= 100; percent++) {
				var bar = overlay("en_us", FluvialPreviewState.PUBLISHING, progress(1, 1, FluvialPreparationStage.READY, percent / 100.0D, 0L, MemoryDecision.GUARANTEED), size).bar();
				assertEquals(percent / 100.0D, bar.filled() / (double) bar.width(), 1.0D / bar.width());
				if (percent == 100) assertEquals(bar.width(), bar.filled());
			}
		}
	}

	@Test
	void theBarIsGreenAtTheEndAndYellowWhileCancelling() throws Exception {
		GameLanguage.use("en_us");
		var opening = progress(1, 1, FluvialPreparationStage.READY, 1.0D, 0L, MemoryDecision.ON_DEMAND);
		for (FluvialPreviewState state : List.of(FluvialPreviewState.COMPUTING, FluvialPreviewState.PUBLISHING)) {
			var overlay = overlay("en_us", state, opening, LARGE);
			assertEquals(BarColor.GREEN, overlay.bar().color(), "the service is done, the result is still opened: " + state);
			assertEquals(List.of("Verifying and finalizing", "100%"), texts(overlay));
		}
		var cancelling = overlay("en_us", FluvialPreviewState.CANCELLING, running(MemoryDecision.ON_DEMAND), LARGE);
		assertEquals(BarColor.YELLOW, cancelling.bar().color());
		assertTrue(texts(cancelling).stream().noneMatch(text -> text.contains("left")), "no time for what is not finished: " + texts(cancelling));
	}

	@Test
	void ofSeveralIslandsTheTitleCountsFromTheFirstThatIsComputed() throws Exception {
		GameLanguage.use("en_us");
		for (int island : new int[] { 0, 1, 2 }) {
			var several = overlay("en_us", FluvialPreviewState.COMPUTING, progress(island, 2, FluvialPreparationStage.SAMPLING, 0.2D, 900L, MemoryDecision.UNKNOWN), LARGE);
			assertEquals("Calculating landscape" + (island == 0 ? "" : " (" + island + "/2)"), texts(several).getFirst());
		}
		assertEquals("Calculating landscape", texts(overlay("en_us", FluvialPreviewState.COMPUTING, running(MemoryDecision.UNKNOWN), LARGE)).getFirst());
	}

	@Test
	void theWarningIsThereWhileTheMemoryIsNotReserved() throws Exception {
		GameLanguage.use("en_us");
		var reports = new AtomicReference<Consumer<FluvialProgressSnapshot>>();
		try (var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			coordinator.updateDraft(true, new FluvialDraft(42L, "input", "settings", 0, 0));
			assertTrue(coordinator.start((draft, progress) -> {
				reports.set(progress);
				return new FluvialComputation.Job() {
					@Override public CompletableFuture<FluvialResult> completion() { return new CompletableFuture<>(); }
					@Override public void cancel() {}
				};
			}));
			var latch = new PreviewRevealLatch();
			for (MemoryDecision decision : List.of(MemoryDecision.UNKNOWN, MemoryDecision.ON_DEMAND, MemoryDecision.GUARANTEED)) {
				reports.get().accept(running(decision));
				latch.latch(coordinator);
				var overlay = overlay("en_us", latch.state(), latch.progress(), LARGE);
				var warnings = overlay.lines().stream().filter(line -> line.color() == WARNING).map(Line::text).toList();
				assertEquals(decision == MemoryDecision.ON_DEMAND ? List.of("May stop if memory runs out") : List.of(), warnings, decision.name());
				assertEquals(decision == MemoryDecision.ON_DEMAND, PreviewComputeOverlay.unsure(latch.state(), latch.progress()));
			}
		}
	}

	@Test
	void aFailureSaysItsReasonAndWhetherItIsCut() throws Exception {
		for (String code : List.of("zh_cn", "en_us")) {
			GameLanguage.use(code);
			String title = Component.translatable(PreviewStatus.titleKey(false, true)).getString();
			for (int size : new int[] { LARGE, SMALL }) {
				var whole = PreviewComputeOverlay.stopped(title, LONG_FAILURE, square(size), GameFontWidth.INSTANCE, GameLanguage.locale(code));
				assertInside(whole, size, code + " " + size);
				assertFalse(whole.cut());
				assertEquals(title, texts(whole).getFirst());
				assertTrue(texts(whole).stream().anyMatch(text -> text.contains("2400\u00A0MiB") || text.contains("2400 MiB")), texts(whole)::toString);
				assertNull(whole.bar());
				var endless = PreviewComputeOverlay.stopped(title, LONG_FAILURE.repeat(6), square(size), GameFontWidth.INSTANCE, GameLanguage.locale(code));
				assertInside(endless, size, code + " " + size);
				assertTrue(endless.cut(), "the rest is on hover");
			}
		}
	}

	@Test
	void theLineAboutChangedSettingsIsNeverCut() throws Exception {
		for (String code : List.of("zh_cn", "en_us")) {
			GameLanguage.use(code);
			for (EditorLayout layout : List.of(EditorLayout.of(640, 400), EditorLayout.of(480, 270))) {
				String line = PreviewStatus.outdatedLine(GameFontWidth.INSTANCE, layout.sideWidth()).getString();
				assertTrue(GameFontWidth.INSTANCE.applyAsInt(line) <= layout.sideWidth(), code + " " + line);
			}
		}
		assertEquals("Outdated", PreviewStatus.outdatedLine(GameFontWidth.INSTANCE, EditorLayout.of(480, 270).sideWidth()).getString());
	}

	@Test
	void everyKindOfFailureHasItsTitle() {
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PREVIEW_FAILED, PreviewStatus.titleKey(true, true));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REFUSED, PreviewStatus.titleKey(false, true), "a refusal is not an error");
		assertEquals(RTFTranslationKeys.fluvialStatus(FluvialPreviewState.FAILED), PreviewStatus.titleKey(false, false));
	}

	// E7: every hint names the button as it reads.
	@Test
	void everyHintNamesTheFooterActionAsItReads() throws Exception {
		assertEquals(FluvialStartLabel.START, FluvialStartLabel.of(FluvialPreviewState.NO_RESULT, false));
		assertEquals(FluvialStartLabel.START, FluvialStartLabel.of(FluvialPreviewState.CANCELLED, false));
		assertEquals(FluvialStartLabel.RECALCULATE, FluvialStartLabel.of(FluvialPreviewState.CANCELLED, true), "a cancel keeps the earlier result");
		assertEquals(FluvialStartLabel.RECALCULATE, FluvialStartLabel.of(FluvialPreviewState.READY, false));
		assertEquals(FluvialStartLabel.RECALCULATE, FluvialStartLabel.of(FluvialPreviewState.PUBLISHING, false));
		for (String code : List.of("en_us", "zh_cn")) {
			GameLanguage.use(code);
			String start = FluvialStartLabel.START.getString();
			String recalculate = FluvialStartLabel.RECALCULATE.getString();
			assertNotEquals(start, recalculate);
			for (boolean hasResult : new boolean[] { false, true }) {
				String button = hasResult ? recalculate : start;
				String other = hasResult ? start : recalculate;
				var transaction = new DatapackPublicationTransaction(() -> 0L, () -> hasResult ? FluvialStartLabel.RECALCULATE : FluvialStartLabel.START);
				assertFalse(transaction.begin(false));
				String refusal = transaction.status().getString();
				assertTrue(refusal.contains(button) && !refusal.contains(other), code + " Done: " + refusal);
				String export = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_EXPORT_NEEDS_RESULT, FluvialStartLabel.of(FluvialPreviewState.CANCELLED, hasResult)).getString();
				assertTrue(export.contains(button) && !export.contains(other), code + " export: " + export);
			}
		}
	}

	@Test
	void theBackendDecisionReachesTheSnapshotAndSurvivesTheFloor() {
		var report = new FluvialPreparationProgress(1, 2, FluvialPreparationProgress.Stage.SAMPLING, 0.5D, 0.3D, 10L, 100L)
			.withMemoryDecision(MemoryDecision.ON_DEMAND);
		assertEquals(MemoryDecision.ON_DEMAND, RealisticPreparation.snapshot(report).memoryDecision());
		assertEquals(MemoryDecision.UNKNOWN, RealisticPreparation.snapshot(report.withMemoryDecision(MemoryDecision.UNKNOWN)).memoryDecision());
		assertEquals(MemoryDecision.UNKNOWN, FluvialProgressSnapshot.idle().memoryDecision());
		var earlier = new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.EVOLUTION, 0.5D, 0.2D, 1L, 100L, 0L, MemoryDecision.ON_DEMAND);
		var floored = earlier.monotonicAfter(running(MemoryDecision.GUARANTEED));
		assertEquals(0.41D, floored.totalProgress());
		assertEquals(MemoryDecision.ON_DEMAND, floored.memoryDecision(), "the floor lifts the progress, not the decision");
	}
}
