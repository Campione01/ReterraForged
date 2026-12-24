package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialStatusBadge;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;

class FluvialCalcPanelTest {
	// Island 1 of 1, eroding: 45% of the stage, 41% overall, 12:34 spent and 5:12 to go.
	private static final FluvialProgressSnapshot RUNNING = new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.EVOLUTION, 0.45D, 0.41D, 754_000L,
		312_000L);
	private static final int[] SIZES = {176, 118, 97, 94};
	private static final String LONG_FAILURE = "Not enough memory for this quality: it needs about 2400 MiB and 900 MiB are free. Close other programs, "
		+ "lower the quality or give the game more memory, then press Start again.";
	private final Language previous = Language.getInstance();

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	@Test
	void panelTextIsAlwaysFullSizeAndInsideThePreview() throws IOException {
		for (String code : List.of("zh_cn", "en_us")) {
			use(code);
			for (FluvialPreviewState state : FluvialPreviewState.values()) {
				for (boolean refused : new boolean[] {false, true}) {
					String message = state == FluvialPreviewState.FAILED || state == FluvialPreviewState.STALE ? LONG_FAILURE : null;
					var view = new FluvialCalcPanel.View(state, refused, RUNNING, message, run(), locale(code));
					for (FluvialCalcPanel.Side side : FluvialCalcPanel.Side.values()) {
						for (int size : SIZES) {
							RecordingCanvas canvas = new RecordingCanvas();
							FluvialCalcPanel.draw(canvas, view, side, 20, 30, size, size, true, new FluvialProgressBar.Smooth(), 0L);
							String at = code + " " + state + (refused ? " refused " : " ") + side + " " + size;
							assertTrue(canvas.of("scaled").isEmpty(), at + ": no text is scaled on the panel");
							assertFalse(canvas.of("text").isEmpty(), at);
							for (var text : canvas.of("text")) {
								assertTrue(text.x() >= 21 && text.right() <= 20 + size - 1, at + ": '" + text.text() + "' runs out at x " + text.x());
								assertTrue(text.y() >= 31 && text.bottom() <= 30 + size - 1, at + ": '" + text.text() + "' runs out at y " + text.y());
							}
						}
					}
				}
			}
			RecordingCanvas badge = new RecordingCanvas();
			FluvialStatusBadge.draw(badge, 0, 0, 170, StatusTone.STALE, FluvialCalcPanel.shortTitle(FluvialPreviewState.STALE, false), 0L);
			assertTrue(badge.of("scaled").isEmpty(), "the badge's label is full size too");
		}
	}

	@Test
	void theNormalPanelSaysEverythingInChineseWithoutCutting() throws IOException {
		use("zh_cn");
		var view = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, RUNNING, null, run(), Locale.SIMPLIFIED_CHINESE);
		RecordingCanvas gauge = new RecordingCanvas();
		assertFalse(FluvialCalcPanel.draw(gauge, view, FluvialCalcPanel.Side.GAUGE, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), 0L),
			"nothing left for the hover text");
		assertTrue(gauge.texts().containsAll(List.of("正在计算河流地貌", "41%", "第 1 座岛屿，共 1 座", "侵蚀演化 45%", "阶段 2/4", "采样", "演化", "河网", "校验",
			"已用时间", "12:34", "预估剩余", "5:12", "取消计算会保留先前的结果")), gauge.texts()::toString);
		RecordingCanvas stages = new RecordingCanvas();
		assertFalse(FluvialCalcPanel.draw(stages, view, FluvialCalcPanel.Side.STAGES, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), 0L));
		assertTrue(stages.texts().containsAll(List.of("计算阶段", "1. 定位与采样", "完成", "2. 排水与侵蚀", "45%", "3. 生成河网", "4. 保存与校验", "本次计算条件",
			"质量", "均衡", "参数", "年龄 30 · 简化 关", "种子", "42（演化 0）")), stages.texts()::toString);
		for (RecordingCanvas canvas : List.of(gauge, stages)) {
			assertTrue(canvas.texts().stream().noneMatch(text -> text.contains(FluvialText.ELLIPSIS)), canvas.texts()::toString);
		}
		assertTrue(gauge.texts().stream().noneMatch(stages.texts()::contains), "the two previews never print the same line");
	}

	@Test
	void bothPanelSizesAndHoverUseTheServiceIslandNumber() throws IOException {
		use("zh_cn");
		for (int index : new int[] {0, 1, 2}) {
			var progress = new FluvialProgressSnapshot(index, 2, FluvialPreparationStage.SAMPLING, 0.45, 0.41, 1_000, 900);
			var view = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, progress, null, null, Locale.SIMPLIFIED_CHINESE);
			String island = "第 " + index + " 座岛屿，共 2 座";
			String title = index == 0 ? "计算中" : "计算中 " + index + "/2";
			assertEquals(index > 0, FluvialCalcPanel.details(view).contains("座岛屿"));
			if (index > 0) assertTrue(FluvialCalcPanel.details(view).contains(island));
			for (int size : SIZES) {
				RecordingCanvas gauge = new RecordingCanvas();
				FluvialCalcPanel.draw(gauge, view, FluvialCalcPanel.Side.GAUGE, 0, 0, size, size, true, new FluvialProgressBar.Smooth(), 0L);
				if (size == 176) {
					assertEquals(index > 0, gauge.texts().contains(island), gauge.texts()::toString);
					assertTrue(gauge.texts().contains("0:01"), gauge.texts()::toString);
				} else {
					assertTrue(gauge.texts().contains(title), gauge.texts()::toString);
					assertTrue(gauge.texts().contains("剩余 0:01"), gauge.texts()::toString);
				}
			}
		}
	}

	@Test
	void recalculationShowsItsOwnPercentageAlongsideTheWholeJob() throws IOException {
		use("zh_cn");
		var data = new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.RECALCULATING, 0.37, 0.95, 90_000, 600_000);
		var view = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, data, null, null, Locale.SIMPLIFIED_CHINESE);
		assertTrue(view.text().stageAlone().getString().contains("重新计算"));
		assertTrue(view.text().stageAlone().getString().contains("37%"));
		assertEquals("95%", view.text().percent());
	}

	@Test
	void serviceReadyShowsPublicationWithoutACompletionTimeInBothPanelSizes() throws IOException {
		use("en_us");
		var ready = new FluvialProgressSnapshot(2, 2, FluvialPreparationStage.READY, 1, 1, 61_000, 0);
		for (var state : List.of(FluvialPreviewState.COMPUTING, FluvialPreviewState.PUBLISHING)) {
			var view = new FluvialCalcPanel.View(state, false, ready, null, null, Locale.US);
			assertEquals("Finalizing 100%", FluvialCalcPanel.badge(view));
			assertTrue(FluvialCalcPanel.details(view).contains("Elapsed 1:01"));
			assertFalse(FluvialCalcPanel.details(view).contains("remaining"));
			for (int size : SIZES) {
				RecordingCanvas gauge = new RecordingCanvas();
				FluvialCalcPanel.draw(gauge, view, FluvialCalcPanel.Side.GAUGE, 0, 0, size, size, true, new FluvialProgressBar.Smooth(), 0L);
				assertTrue(gauge.texts().contains("Finalizing"), gauge.texts()::toString);
				assertTrue(gauge.texts().stream().noneMatch(line -> line.contains("0:00") || line.contains("Done")), gauge.texts()::toString);
				if (size != 176) assertTrue(gauge.texts().stream().anyMatch(line -> line.endsWith(" 2/2")), gauge.texts()::toString);
			}
		}
	}

	@Test
	void theVeryNarrowPanelKeepsItsEnglishWhole() throws IOException {
		use("en_us");
		for (FluvialPreviewState state : List.of(FluvialPreviewState.COMPUTING, FluvialPreviewState.PUBLISHING, FluvialPreviewState.CANCELLING)) {
			var view = new FluvialCalcPanel.View(state, false, RUNNING, null, run(), Locale.US);
			RecordingCanvas gauge = new RecordingCanvas();
			assertTrue(FluvialCalcPanel.draw(gauge, view, FluvialCalcPanel.Side.GAUGE, 0, 0, 94, 94, true, new FluvialProgressBar.Smooth(), 0L),
				"the rest is in the hover text");
			String title = FluvialCalcPanel.shortTitle(state, false);
			assertTrue(gauge.texts().containsAll(List.of(title, "41%", "Eroding 45%")), gauge.texts()::toString);
			assertEquals(state != FluvialPreviewState.PUBLISHING, gauge.texts().contains("5:12 left"), gauge.texts()::toString);
			assertEquals("Hover for details", String.join(" ", gauge.texts().subList(gauge.texts().size() - 2, gauge.texts().size())),
				"the pointer wraps rather than being cut");
			RecordingCanvas stages = new RecordingCanvas();
			FluvialCalcPanel.draw(stages, view, FluvialCalcPanel.Side.STAGES, 0, 0, 94, 94, true, new FluvialProgressBar.Smooth(), 0L);
			assertTrue(stages.texts().containsAll(List.of("Sample", "Erode", "Rivers", "Verify", "45%")), stages.texts()::toString);
			for (RecordingCanvas canvas : List.of(gauge, stages)) {
				assertTrue(canvas.texts().stream().noneMatch(text -> text.contains(FluvialText.ELLIPSIS)), state + " " + canvas.texts());
				for (var text : canvas.of("text")) assertTrue(text.width() <= FluvialProgressBar.width(94), text.text());
			}
		}
	}

	// On the narrowest preview (94 at GUI 480x270) every state that is not running names itself whole, in both languages, on
	// both panels and on the other pages' badge; the long name is in the hover text.
	@Test
	void everyStateNamesItselfWholeOnTheNarrowestPanel() throws IOException {
		for (String code : List.of("en_us", "zh_cn")) {
			use(code);
			for (FluvialPreviewState state : FluvialPreviewState.values()) {
				if (state.busy()) continue;
				for (boolean refused : state == FluvialPreviewState.FAILED ? List.of(false, true) : List.of(false)) {
					var view = new FluvialCalcPanel.View(state, refused, RUNNING, null, null, locale(code));
					String name = FluvialCalcPanel.shortTitle(state, refused);
					for (FluvialCalcPanel.Side side : FluvialCalcPanel.Side.values()) {
						RecordingCanvas canvas = new RecordingCanvas();
						FluvialCalcPanel.draw(canvas, view, side, 0, 0, 94, 94, true, new FluvialProgressBar.Smooth(), 0L);
						String what = code + " " + state + (refused ? " refused " : " ") + side + " " + canvas.texts();
						assertTrue(canvas.texts().contains(name), what);
						assertTrue(canvas.texts().stream().noneMatch(text -> text.contains(FluvialText.ELLIPSIS)), what);
					}
					RecordingCanvas badge = new RecordingCanvas();
					assertFalse(FluvialStatusBadge.draw(badge, 0, 0, 94 - 6, view.tone(), FluvialCalcPanel.badge(view), 0L), code + " badge " + name);
				}
			}
		}
	}

	@Test
	void everyStateHasItsToneWaterAndIcon() {
		Map<FluvialPreviewState, StatusTone> tones = Map.of(FluvialPreviewState.NO_RESULT, StatusTone.IDLE, FluvialPreviewState.CANCELLED, StatusTone.IDLE,
			FluvialPreviewState.COMPUTING, StatusTone.COMPUTING, FluvialPreviewState.PUBLISHING, StatusTone.COMPUTING, FluvialPreviewState.CANCELLING,
			StatusTone.COMPUTING, FluvialPreviewState.READY, StatusTone.READY, FluvialPreviewState.STALE, StatusTone.STALE, FluvialPreviewState.FAILED,
			StatusTone.FAILED);
		for (FluvialPreviewState state : FluvialPreviewState.values()) {
			assertEquals(tones.get(state), FluvialCalcPanel.tone(state, false), state.toString());
			RecordingCanvas canvas = new RecordingCanvas();
			var view = new FluvialCalcPanel.View(state, false, RUNNING, null, null, Locale.US);
			FluvialCalcPanel.draw(canvas, view, FluvialCalcPanel.Side.GAUGE, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), 0L);
			int slot = tones.get(state).iconSlot;
			assertTrue(canvas.of("region").stream().anyMatch(op -> op.sprite().equals(FluvialUiSprites.STATUS_ICONS) && op.u() == slot % 8 * 8
				&& op.v() == slot / 8 * 8), state + " shows its icon");
			assertTrue(canvas.of("fill").stream().anyMatch(op -> op.color() == tones.get(state).accent), state + " shows its accent");
		}
		assertEquals(StatusTone.REFUSED, FluvialCalcPanel.tone(FluvialPreviewState.FAILED, true), "a refusal is not an error");
		assertEquals(0xFFFF9191, FluvialCalcPanel.tone(FluvialPreviewState.FAILED, false).accent);
		assertEquals(0xFFFFA37A, FluvialCalcPanel.tone(FluvialPreviewState.FAILED, true).accent);
		assertEquals(0xFFF7D26A, FluvialCalcPanel.tone(FluvialPreviewState.STALE, false).accent);
		assertEquals(0xFF7CE3AC, FluvialCalcPanel.tone(FluvialPreviewState.READY, false).accent);
		assertEquals(FluvialProgressBar.Mode.WATER, FluvialCalcPanel.mode(FluvialPreviewState.COMPUTING));
		assertEquals(FluvialProgressBar.Mode.PUBLISHING, FluvialCalcPanel.mode(FluvialPreviewState.PUBLISHING));
		assertEquals(FluvialProgressBar.Mode.CANCELLING, FluvialCalcPanel.mode(FluvialPreviewState.CANCELLING));
		assertNotEquals(FluvialProgressBar.Mode.WATER.surface, FluvialProgressBar.Mode.PUBLISHING.surface);
		assertNotEquals(FluvialProgressBar.Mode.WATER.surface, FluvialProgressBar.Mode.CANCELLING.surface);
	}

	@Test
	void cancellingFreezesTheGaugeOnThePanel() {
		assertEquals(panel(FluvialPreviewState.CANCELLING, 0L), panel(FluvialPreviewState.CANCELLING, 140L * 5));
		assertNotEquals(panel(FluvialPreviewState.COMPUTING, 0L), panel(FluvialPreviewState.COMPUTING, 140L));
	}

	@Test
	void stageMarksAreEvenQuartersAndGroupsFollowTheStages() {
		assertArrayEquals(new double[] {0.25D, 0.50D, 0.75D}, FluvialProgressText.GROUP_MARKS, 1e-9);
		int last = 0;
		for (FluvialPreparationStage stage : FluvialPreparationStage.values()) {
			int group = FluvialProgressText.group(stage);
			assertTrue(group >= last && group < FluvialProgressText.GROUPS, stage + " goes back or out of range");
			last = group;
		}
		assertEquals(0, FluvialProgressText.group(FluvialPreparationStage.SAMPLING));
		assertEquals(1, FluvialProgressText.group(FluvialPreparationStage.EVOLUTION));
		assertEquals(2, FluvialProgressText.group(FluvialPreparationStage.NETWORK));
		assertEquals(3, FluvialProgressText.group(FluvialPreparationStage.VERIFYING));
	}

	@Test
	void theReadyMaskLiftsInThreeSteps() {
		assertEquals(0xBF, FluvialCalcPanel.revealAlpha(0L), "75%");
		assertEquals(0xBF, FluvialCalcPanel.revealAlpha(59L));
		assertEquals(0x66, FluvialCalcPanel.revealAlpha(60L), "40%");
		assertEquals(0x66, FluvialCalcPanel.revealAlpha(119L));
		assertEquals(0, FluvialCalcPanel.revealAlpha(120L), "gone, 180 ms in all");
		assertEquals(0, FluvialCalcPanel.revealAlpha(5000L));
	}

	@Test
	void aLongFailureWrapsLeftAlignedAndPointsToTheRest() throws IOException {
		use("en_us");
		var view = new FluvialCalcPanel.View(FluvialPreviewState.FAILED, true, RUNNING, LONG_FAILURE, null, Locale.US);
		RecordingCanvas narrow = new RecordingCanvas();
		assertTrue(FluvialCalcPanel.draw(narrow, view, FluvialCalcPanel.Side.GAUGE, 0, 0, 94, 94, true, new FluvialProgressBar.Smooth(), 0L));
		var lines = narrow.of("text").subList(1, narrow.of("text").size());
		assertTrue(lines.stream().allMatch(op -> op.x() == FluvialProgressBar.pad(94)), "left-aligned at the margin");
		assertTrue(lines.getLast().text().startsWith("Hover"), "the last line says where the rest is: " + lines.getLast().text());
		assertTrue(FluvialCalcPanel.details(view).contains("2400 MiB"), "the hover text keeps numbers with their units");
		RecordingCanvas normal = new RecordingCanvas();
		var shortView = new FluvialCalcPanel.View(FluvialPreviewState.FAILED, false, RUNNING, "Could not write the files.", null, Locale.US);
		assertFalse(FluvialCalcPanel.draw(normal, shortView, FluvialCalcPanel.Side.GAUGE, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), 0L));
		assertTrue(normal.texts().contains("Could not write the files."));
	}

	@Test
	void aVerifiedPreviewFailureHasItsOwnTitleAtBothWidths() throws IOException {
		for (String code : List.of("en_us", "zh_cn")) {
			use(code);
			String title = code.equals("zh_cn") ? "无预览图" : "No preview";
			var view = new FluvialCalcPanel.View(FluvialPreviewState.FAILED, false, RUNNING, null, null, locale(code), false, true);
			assertEquals(title, FluvialCalcPanel.badge(view));
			assertEquals(title, FluvialCalcPanel.details(view));
			for (int width : new int[] {94, 176}) {
				var canvas = new RecordingCanvas();
				FluvialCalcPanel.draw(canvas, view, FluvialCalcPanel.Side.STAGES, 0, 0, width, width, true, new FluvialProgressBar.Smooth(), 0L);
				assertTrue(canvas.texts().contains(title));
			}
			var generic = new FluvialCalcPanel.View(FluvialPreviewState.FAILED, false, RUNNING, null, null, locale(code));
			assertThrows(AssertionError.class, () -> assertEquals(title, FluvialCalcPanel.badge(generic)));
		}
	}

	@Test
	void theOtherPagesBadgeNamesTheStateBriefly() throws IOException {
		use("zh_cn");
		assertEquals("设置已变更", FluvialCalcPanel.badge(new FluvialCalcPanel.View(FluvialPreviewState.STALE, false, RUNNING, null, null, Locale.ROOT)));
		assertEquals("计算中 41%", FluvialCalcPanel.badge(new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, RUNNING, null, null, Locale.ROOT)));
		assertEquals("无法计算", FluvialCalcPanel.badge(new FluvialCalcPanel.View(FluvialPreviewState.FAILED, true, RUNNING, null, null, Locale.ROOT)));
	}

	// E6: the preview at 640 x 360 (and 640 x 400) is 175 wide. Measured with the game's own glyph widths, every stage name, the stage
	// position and the cancel hint show whole there in both languages; a stage too long to share its line pushes the position up to
	// the island's line.
	@Test
	void theGaugeAt640WideShowsEveryStageAndTheCancelHintWhole() throws IOException {
		int size = 175;
		for (String code : List.of("en_us", "zh_cn")) {
			use(code);
			String hint = Language.getInstance().getOrDefault("reterraforged.gui.fluvial.panel.cancelHint");
			for (FluvialPreparationStage stage : FluvialPreparationStage.values()) {
				if (stage == FluvialPreparationStage.READY) continue;
				for (int island : new int[] {0, 2}) {
					var progress = new FluvialProgressSnapshot(island, 2, stage, 0.99D, 0.5D, 754_000L, 312_000L, 0L, MemoryDecision.GUARANTEED);
					var view = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, progress, null, run(), locale(code));
					var canvas = new MeasuredCanvas(GameFontWidth.INSTANCE);
					FluvialCalcPanel.draw(canvas, view, FluvialCalcPanel.Side.GAUGE, 7, 84, size, size, true, new FluvialProgressBar.Smooth(), 0L);
					String at = code + " " + stage + " island " + island + ": " + canvas.texts();
					String name = view.text().stageAlone().getString();
					String position = view.text().stagePosition().getString();
					assertTrue(canvas.texts().contains(name), at);
					assertTrue(canvas.texts().contains(position), at);
					assertTrue(canvas.texts().contains(hint), at);
					assertTrue(canvas.texts().stream().noneMatch(text -> text.contains(FluvialText.ELLIPSIS)), at);
					var stageOp = canvas.find(name);
					var positionOp = canvas.find(position);
					assertTrue(stageOp.y() != positionOp.y() || stageOp.right() + 6 <= positionOp.x(), "the stage and its position never overlap: " + at);
					if (island > 0) {
						var islandOp = canvas.find(view.text().island().getString());
						assertTrue(islandOp.y() != positionOp.y() || islandOp.right() + 6 <= positionOp.x(), "nor the island and the position: " + at);
					}
					for (var text : canvas.ops) {
						assertTrue(text.x() >= 8 && text.right() <= 7 + size - 1 && text.y() >= 85 && text.bottom() <= 84 + size - 1, at + " '" + text.text() + "'");
					}
				}
			}
		}
	}

	// E6: at 640 wide the English stale title ("Settings changed; calculation required") and the cancelling one were cut. Every state's
	// band shows a whole name there, in both languages and on both sides: the full title when it fits, else the short one, with the
	// full title in the hover text.
	@Test
	void everyBandAt640WideNamesItsStateWhole() throws IOException {
		int size = 175;
		for (String code : List.of("en_us", "zh_cn")) {
			use(code);
			for (FluvialPreviewState state : FluvialPreviewState.values()) {
				for (boolean refused : state == FluvialPreviewState.FAILED ? List.of(false, true) : List.of(false)) {
					var view = new FluvialCalcPanel.View(state, refused, RUNNING, null, run(), locale(code));
					String full = state.busy() ? FluvialCalcPanel.title(state, false) : FluvialCalcPanel.title(state, refused);
					String brief = FluvialCalcPanel.shortTitle(state, state.busy() ? false : refused);
					for (FluvialCalcPanel.Side side : FluvialCalcPanel.Side.values()) {
						var canvas = new MeasuredCanvas(GameFontWidth.INSTANCE);
						boolean omitted = FluvialCalcPanel.draw(canvas, view, side, 7, 84, size, size, true, new FluvialProgressBar.Smooth(), 0L);
						String at = code + " " + state + (refused ? " refused " : " ") + side + ": " + canvas.texts();
						assertTrue(canvas.texts().stream().noneMatch(text -> text.contains(FluvialText.ELLIPSIS)), at);
						if (state.busy() && side == FluvialCalcPanel.Side.STAGES) continue;
						assertTrue(canvas.texts().contains(full) || canvas.texts().contains(brief), at);
						if (!canvas.texts().contains(full)) {
							assertTrue(omitted, "the full name is in the hover text: " + at);
							assertTrue(FluvialCalcPanel.details(view).contains(full), at);
						}
					}
				}
			}
		}
	}

	// E7: with a result kept the footer reads Recalculate, and the hints that send the player to it said Start Calculation. Every hint
	// names the button as it reads.
	@Test
	void everyHintNamesTheFooterActionAsItReads() throws Exception {
		assertEquals(FluvialStartLabel.START, FluvialStartLabel.of(FluvialPreviewState.NO_RESULT, false));
		assertEquals(FluvialStartLabel.START, FluvialStartLabel.of(FluvialPreviewState.CANCELLED, false));
		assertEquals(FluvialStartLabel.RECALCULATE, FluvialStartLabel.of(FluvialPreviewState.CANCELLED, true), "a cancel keeps the earlier result");
		assertEquals(FluvialStartLabel.RECALCULATE, FluvialStartLabel.of(FluvialPreviewState.READY, false));
		assertEquals(FluvialStartLabel.RECALCULATE, FluvialStartLabel.of(FluvialPreviewState.PUBLISHING, false));
		for (String code : List.of("en_us", "zh_cn")) {
			use(code);
			String start = FluvialStartLabel.START.getString();
			String recalculate = FluvialStartLabel.RECALCULATE.getString();
			assertNotEquals(start, recalculate);
			for (boolean hasResult : new boolean[] {false, true}) {
				String button = hasResult ? recalculate : start;
				String other = hasResult ? start : recalculate;
				var view = new FluvialCalcPanel.View(FluvialPreviewState.CANCELLED, false, RUNNING, null, null, locale(code), hasResult);
				var canvas = new RecordingCanvas();
				FluvialCalcPanel.draw(canvas, view, FluvialCalcPanel.Side.GAUGE, 0, 0, 240, 240, true, new FluvialProgressBar.Smooth(), 0L);
				String hint = String.join("", canvas.texts());
				assertTrue(hint.contains(button) && !hint.contains(other), code + " " + hasResult + ": " + canvas.texts());

				var transaction = new DatapackPublicationTransaction(() -> 0L, () -> hasResult ? FluvialStartLabel.RECALCULATE : FluvialStartLabel.START);
				assertFalse(transaction.begin(false));
				String refusal = transaction.status().getString();
				assertTrue(refusal.contains(button) && !refusal.contains(other), code + " Done: " + refusal);
				String export = net.minecraft.network.chat.Component.translatable("reterraforged.gui.fluvial.exportNeedsResult", FluvialStartLabel.of(
					FluvialPreviewState.CANCELLED, hasResult)).getString();
				assertTrue(export.contains(button) && !export.contains(other), code + " export: " + export);
			}
		}
	}

	/** A canvas that records only text, measured with the given widths. */
	static final class MeasuredCanvas implements FluvialCanvas {
		record Text(String text, int x, int y, int width) {
			int right() {
				return this.x + this.width;
			}

			int bottom() {
				return this.y + RecordingCanvas.GLYPH;
			}
		}

		final List<Text> ops = new java.util.ArrayList<>();
		private final ToIntFunction<String> width;

		MeasuredCanvas(ToIntFunction<String> width) {
			this.width = width;
		}

		List<String> texts() {
			return this.ops.stream().map(Text::text).toList();
		}

		Text find(String text) {
			return this.ops.stream().filter(op -> op.text().equals(text)).findFirst().orElseThrow();
		}

		@Override public void fill(int x0, int y0, int x1, int y1, int color) {}
		@Override public void sprite(ResourceLocation sprite, int x, int y, int width, int height) {}
		@Override public void spriteRegion(ResourceLocation sprite, int textureWidth, int textureHeight, int u, int v, int x, int y, int width, int height) {}
		@Override public int width(String text) { return this.width.applyAsInt(text); }
		@Override public void scaledText(String text, int x, int y, float scale, int dx, int dy, int color) { throw new AssertionError("scaled " + text); }

		@Override
		public int text(String text, int x, int y, int color) {
			int w = this.width(text);
			this.ops.add(new Text(text, x, y, w));
			return w;
		}
	}

	private static FluvialProgressSnapshot withMemory(MemoryDecision decision) {
		return new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.EVOLUTION, 0.45D, 0.41D, 754_000L, 312_000L, 0L, decision);
	}

	private static FluvialCalcPanel.View memoryView(FluvialPreviewState state, MemoryDecision decision) {
		return new FluvialCalcPanel.View(state, false, withMemory(decision), null, run(), Locale.US);
	}

	@Test
	void theHoverTextHasOneMemoryLineWhileComputingOnly() throws IOException {
		use("en_us");
		String reserved = "Memory: reserved for the rest of this island.";
		String notReserved = "Memory: not reserved for this island, so calculation may stop if memory runs out. "
			+ "Close other programs, use Quick Hydrology, or lower the quality.";
		var guaranteed = List.of(FluvialCalcPanel.details(memoryView(FluvialPreviewState.COMPUTING, MemoryDecision.GUARANTEED)).split("\n"));
		var onDemand = List.of(FluvialCalcPanel.details(memoryView(FluvialPreviewState.COMPUTING, MemoryDecision.ON_DEMAND)).split("\n"));
		var unknown = List.of(FluvialCalcPanel.details(memoryView(FluvialPreviewState.COMPUTING, MemoryDecision.UNKNOWN)).split("\n"));
		assertTrue(guaranteed.contains(reserved) && !guaranteed.contains(notReserved), guaranteed::toString);
		assertTrue(onDemand.contains(notReserved) && !onDemand.contains(reserved), onDemand::toString);
		assertTrue(unknown.stream().noneMatch(line -> line.startsWith("Memory")), unknown::toString);
		int time = 0;
		while (!guaranteed.get(time).startsWith("Elapsed")) time++;
		assertEquals(reserved, guaranteed.get(time + 1), "right after the time line");
		assertEquals(notReserved, onDemand.get(time + 1));
		for (var state : List.of(FluvialPreviewState.PUBLISHING, FluvialPreviewState.CANCELLING, FluvialPreviewState.READY, FluvialPreviewState.FAILED)) {
			for (var decision : MemoryDecision.values()) {
				assertFalse(FluvialCalcPanel.details(memoryView(state, decision)).contains("Memory:"), state + " " + decision);
			}
		}
	}

	@Test
	void theNormalGaugeWarnsInPlaceOfTheCancelHintOnlyWhenTheMemoryIsOnDemand() throws IOException {
		use("en_us");
		int warning = StatusTone.STALE.accent;
		for (var decision : MemoryDecision.values()) {
			RecordingCanvas canvas = new RecordingCanvas();
			boolean omitted = FluvialCalcPanel.draw(canvas, memoryView(FluvialPreviewState.COMPUTING, decision), FluvialCalcPanel.Side.GAUGE, 0, 0, 176, 176, true,
				new FluvialProgressBar.Smooth(), 0L);
			boolean warned = canvas.texts().stream().anyMatch(text -> text.startsWith("May stop if memory"));
			assertEquals(decision == MemoryDecision.ON_DEMAND, warned, decision + " " + canvas.texts());
			assertEquals(!warned, canvas.texts().stream().anyMatch(text -> text.startsWith("Cancel keeps")), decision + " " + canvas.texts());
			if (warned) assertTrue(omitted, "the hover text carries the full sentence");
			if (warned) {
				var op = canvas.of("text").stream().filter(text -> text.text().startsWith("May stop if memory")).findFirst().orElseThrow();
				assertEquals(warning, op.color(), "the palette's warning accent");
			}
		}
		RecordingCanvas stages = new RecordingCanvas();
		FluvialCalcPanel.draw(stages, memoryView(FluvialPreviewState.COMPUTING, MemoryDecision.ON_DEMAND), FluvialCalcPanel.Side.STAGES, 0, 0, 176, 176, true,
			new FluvialProgressBar.Smooth(), 0L);
		assertTrue(stages.texts().stream().noneMatch(text -> text.contains("memory")), "the stage side says nothing about it");
		RecordingCanvas publishing = new RecordingCanvas();
		FluvialCalcPanel.draw(publishing, memoryView(FluvialPreviewState.PUBLISHING, MemoryDecision.ON_DEMAND), FluvialCalcPanel.Side.GAUGE, 0, 0, 176, 176, true,
			new FluvialProgressBar.Smooth(), 0L);
		assertTrue(publishing.texts().stream().noneMatch(text -> text.startsWith("May stop")));
	}

	@Test
	void theSmallGaugesReplaceTheHoverLinesWithAWrappedWarningThatStaysInside() throws IOException {
		for (String code : List.of("en_us", "zh_cn")) {
			use(code);
			String warning = Language.getInstance().getOrDefault("reterraforged.gui.fluvial.panel.memory.mayStop");
			String hover = Language.getInstance().getOrDefault("reterraforged.gui.fluvial.panel.hover");
			for (int size : new int[] {118, 97, 94}) {
				var view = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, withMemory(MemoryDecision.ON_DEMAND), null, run(), locale(code));
				RecordingCanvas canvas = new RecordingCanvas();
				assertTrue(FluvialCalcPanel.draw(canvas, view, FluvialCalcPanel.Side.GAUGE, 20, 30, size, size, true, new FluvialProgressBar.Smooth(), 0L));
				var lines = canvas.of("text").stream().filter(text -> text.color() == StatusTone.STALE.accent).toList();
				assertTrue(!lines.isEmpty() && lines.size() <= 2, code + " " + size + ": one or two warning lines: " + canvas.texts());
				String shown = String.join("", lines.stream().map(RecordingCanvas.Op::text).toList()).replace(" ", "");
				String whole = warning.replace(" ", "");
				assertTrue(shown.equals(whole) || shown.endsWith(FluvialText.ELLIPSIS) && whole.startsWith(shown.substring(0, shown.length() - FluvialText.ELLIPSIS.length())),
					code + " " + size + ": the warning, cut with an ellipsis at worst: " + shown);
				assertFalse(canvas.texts().stream().anyMatch(text -> text.contains(hover)), code + " " + size + ": the hover line is replaced");
				for (var text : canvas.of("text")) {
					assertTrue(text.x() >= 21 && text.right() <= 20 + size - 1 && text.y() >= 31 && text.bottom() <= 30 + size - 1,
						code + " " + size + ": '" + text.text() + "' runs out");
				}
				RecordingCanvas calm = new RecordingCanvas();
				FluvialCalcPanel.draw(calm, memoryView(FluvialPreviewState.COMPUTING, MemoryDecision.GUARANTEED), FluvialCalcPanel.Side.GAUGE, 20, 30, size, size, true,
					new FluvialProgressBar.Smooth(), 0L);
				assertTrue(calm.of("text").stream().noneMatch(text -> text.color() == StatusTone.STALE.accent), code + " " + size + ": no warning tone otherwise");
			}
		}
	}

	// The backend may upgrade an island from ON_DEMAND to GUARANTEED while it runs; the panel follows the latest report, through the
	// coordinator and the latch the previews read, and never keeps the warning of the earlier one.
	@Test
	void theWarningLeavesAndTheHoverLineChangesWhenTheDecisionIsUpgradedDuringTheRun() throws IOException {
		use("en_us");
		String reserved = "Memory: reserved for the rest of this island.";
		String notReserved = "Memory: not reserved for this island, so calculation may stop if memory runs out. "
			+ "Close other programs, use Quick Hydrology, or lower the quality.";
		var reports = new AtomicReference<Consumer<FluvialProgressSnapshot>>();
		var completion = new CompletableFuture<FluvialResult>();
		try (var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			coordinator.updateDraft(true, new FluvialDraft(42L, "input", "settings", 0, 0));
			assertTrue(coordinator.start((draft, progress) -> {
				reports.set(progress);
				return new FluvialComputation.Job() {
					@Override public CompletableFuture<FluvialResult> completion() { return completion; }
					@Override public void cancel() {}
				};
			}));
			var latch = new PreviewRevealLatch();
			reports.get().accept(withMemory(MemoryDecision.ON_DEMAND));
			latch.latch(coordinator);
			assertEquals(FluvialPreviewState.COMPUTING, latch.state());
			var before = new FluvialCalcPanel.View(latch.state(), false, latch.progress(), null, run(), Locale.US);
			assertTrue(before.memoryOnDemand());
			assertTrue(List.of(FluvialCalcPanel.details(before).split("\n")).contains(notReserved));

			reports.get().accept(withMemory(MemoryDecision.ON_DEMAND));
			latch.latch(coordinator);
			assertTrue(new FluvialCalcPanel.View(latch.state(), false, latch.progress(), null, run(), Locale.US).memoryOnDemand(), "a repeated report changes nothing");

			reports.get().accept(withMemory(MemoryDecision.GUARANTEED));
			latch.latch(coordinator);
			assertEquals(FluvialPreviewState.COMPUTING, latch.state(), "still the same run");
			var after = new FluvialCalcPanel.View(latch.state(), false, latch.progress(), null, run(), Locale.US);
			assertFalse(after.memoryOnDemand());
			var lines = List.of(FluvialCalcPanel.details(after).split("\n"));
			assertTrue(lines.contains(reserved) && !lines.contains(notReserved), lines::toString);

			for (int size : SIZES) {
				RecordingCanvas warned = new RecordingCanvas();
				FluvialCalcPanel.draw(warned, before, FluvialCalcPanel.Side.GAUGE, 0, 0, size, size, true, new FluvialProgressBar.Smooth(), 0L);
				RecordingCanvas calm = new RecordingCanvas();
				boolean omitted = FluvialCalcPanel.draw(calm, after, FluvialCalcPanel.Side.GAUGE, 0, 0, size, size, true, new FluvialProgressBar.Smooth(), 0L);
				assertTrue(warned.of("text").stream().anyMatch(text -> text.color() == StatusTone.STALE.accent), size + " warns before: " + warned.texts());
				assertTrue(calm.of("text").stream().noneMatch(text -> text.color() == StatusTone.STALE.accent), size + " stops warning: " + calm.texts());
				assertTrue(calm.texts().stream().noneMatch(text -> text.startsWith("May stop")), size + ": " + calm.texts());
				if (size == 176) {
					assertTrue(calm.texts().stream().anyMatch(text -> text.startsWith("Cancel keeps")), "the cancel hint is back: " + calm.texts());
					assertTrue(warned.texts().stream().noneMatch(text -> text.startsWith("Cancel keeps")), warned.texts()::toString);
				} else {
					assertTrue(omitted, size + ": the hover pointer is back");
					assertTrue(calm.texts().stream().anyMatch(text -> text.startsWith("Hover")), size + ": " + calm.texts());
					assertTrue(warned.texts().stream().noneMatch(text -> text.startsWith("Hover")), size + ": " + warned.texts());
				}
			}
		}
	}

	// The warning is what made the normal gauge say it left text out; once the upgrade removes it, the explanation of the reserved
	// memory must still be on hover, as mounted on the preview and not only in details().
	@Test
	void theNormalGaugeKeepsItsHoverTextWhenTheWarningLeaves() throws IOException {
		use("zh_cn");
		String reserved = Language.getInstance().getOrDefault("reterraforged.gui.fluvial.panel.memory.reserved");
		String notReserved = Language.getInstance().getOrDefault("reterraforged.gui.fluvial.panel.memory.notReserved");
		var gauge = FluvialCalcPanel.Side.GAUGE;
		var onDemand = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, withMemory(MemoryDecision.ON_DEMAND), null, run(), Locale.SIMPLIFIED_CHINESE);
		boolean warned = FluvialCalcPanel.draw(new RecordingCanvas(), onDemand, gauge, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), 0L);
		assertTrue(warned);
		assertTrue(FluvialCalcPanel.hover(onDemand, gauge, warned).contains(notReserved));

		var upgraded = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, withMemory(MemoryDecision.GUARANTEED), null, run(), Locale.SIMPLIFIED_CHINESE);
		boolean omitted = FluvialCalcPanel.draw(new RecordingCanvas(), upgraded, gauge, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), 0L);
		assertFalse(omitted, "every line fits again, so the panel itself asks for no hover text");
		String hover = FluvialCalcPanel.hover(upgraded, gauge, omitted);
		assertNotNull(hover, "but the reserved memory is explained only there");
		assertTrue(List.of(hover.split("\n")).contains(reserved), hover);
		assertFalse(hover.contains(notReserved));

		var unknown = new FluvialCalcPanel.View(FluvialPreviewState.COMPUTING, false, withMemory(MemoryDecision.UNKNOWN), null, run(), Locale.SIMPLIFIED_CHINESE);
		assertNull(FluvialCalcPanel.hover(unknown, gauge, false), "nothing to explain without a decision");
		assertNull(FluvialCalcPanel.hover(upgraded, FluvialCalcPanel.Side.STAGES, false), "the stage side has no memory line");
		var publishing = new FluvialCalcPanel.View(FluvialPreviewState.PUBLISHING, false, withMemory(MemoryDecision.GUARANTEED), null, run(), Locale.SIMPLIFIED_CHINESE);
		assertNull(FluvialCalcPanel.hover(publishing, gauge, false), "only a running calculation says it");
	}

	@Test
	void theBackendDecisionReachesTheSnapshotAndSurvivesTheFloor() {
		var report = new FluvialPreparationProgress(1, 2, FluvialPreparationProgress.Stage.SAMPLING, 0.5D, 0.3D, 10L, 100L)
			.withMemoryDecision(MemoryDecision.ON_DEMAND);
		assertEquals(MemoryDecision.ON_DEMAND, RealisticPreparation.snapshot(report).memoryDecision());
		assertEquals(MemoryDecision.UNKNOWN, RealisticPreparation.snapshot(report.withMemoryDecision(MemoryDecision.UNKNOWN)).memoryDecision());
		assertEquals(MemoryDecision.UNKNOWN, FluvialProgressSnapshot.idle().memoryDecision());
		var behind = withMemory(MemoryDecision.GUARANTEED);
		var earlier = new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.EVOLUTION, 0.5D, 0.2D, 1L, 100L, 0L, MemoryDecision.ON_DEMAND);
		var floored = earlier.monotonicAfter(behind);
		assertEquals(0.41D, floored.totalProgress());
		assertEquals(MemoryDecision.ON_DEMAND, floored.memoryDecision(), "the floor lifts the progress, not the decision");
	}

	private static List<RecordingCanvas.Op> panel(FluvialPreviewState state, long now) {
		RecordingCanvas canvas = new RecordingCanvas();
		var view = new FluvialCalcPanel.View(state, false, RUNNING, null, null, Locale.US);
		FluvialCalcPanel.draw(canvas, view, FluvialCalcPanel.Side.GAUGE, 0, 0, 176, 176, true, new FluvialProgressBar.Smooth(), now);
		return canvas.ops;
	}

	private static FluvialCalcPanel.Run run() {
		String quality = net.minecraft.network.chat.Component.translatable("reterraforged.enum.fluvialQuality.BALANCED").getString();
		return new FluvialCalcPanel.Run(quality, 30, false, 42L, 0);
	}

	private static Locale locale(String code) {
		return code.startsWith("zh") ? Locale.SIMPLIFIED_CHINESE : Locale.US;
	}

	// The game's language with this mod's strings, as the client loads it.
	static void use(String code) throws IOException {
		Map<String, String> strings = new HashMap<>();
		try (var in = FluvialCalcPanelTest.class.getResourceAsStream("/assets/reterraforged/lang/" + code + ".json")) {
			assertNotNull(in, code);
			JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject().entrySet()
				.forEach(entry -> strings.put(entry.getKey(), entry.getValue().getAsString()));
		}
		// The game's own on/off words, which the run's settings line uses for Quick Hydrology.
		strings.put("options.on", code.equals("zh_cn") ? "开" : "ON");
		strings.put("options.off", code.equals("zh_cn") ? "关" : "OFF");
		// And its name-and-value pattern, which option buttons use.
		strings.put("options.generic_value", code.equals("zh_cn") ? "%s：%s" : "%s: %s");
		Language.inject(new Language() {
			@Override
			public String getOrDefault(String key, String fallback) {
				return strings.getOrDefault(key, fallback);
			}

			@Override
			public boolean has(String key) {
				return strings.containsKey(key);
			}

			@Override
			public boolean isDefaultRightToLeft() {
				return false;
			}

			@Override
			public FormattedCharSequence getVisualOrder(FormattedText text) {
				return FormattedCharSequence.forward(text.getString(), Style.EMPTY);
			}
		});
	}
}
