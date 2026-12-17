package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;

/**
 * Both masks read one snapshot per render pass. Publication replaces the computation's ETA until both previews show the result.
 */
class PublishingProgressTest {
	private static final FluvialDraft DRAFT = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);
	private static final FluvialProgressSnapshot LATE = new FluvialProgressSnapshot(1, 2, FluvialPreparationStage.STORED_FORM, 0.4D, 0.93D, 61_000L, 7_000L);

	private FluvialPreviewCoordinator coordinator;
	private Consumer<FluvialProgressSnapshot> progress;
	private CompletableFuture<FluvialResult> completion;
	private FluvialResult result;
	private final PreviewRevealLatch latch = new PreviewRevealLatch();
	private final AtomicLong clock = new AtomicLong();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@BeforeEach
	void start() {
		this.coordinator = new FluvialPreviewCoordinator(Runnable::run, this.clock::get);
		this.result = RealisticPublicationTest.result();
		this.completion = new CompletableFuture<>();
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start((draft, progress) -> {
			this.progress = progress;
			return job(this.completion);
		}));
	}

	@Test
	void publishingKeepsTheDetailsButReplacesTheComputationEta() {
		this.progress.accept(LATE);
		this.completion.complete(this.result);
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
		this.assertPublishing();
		assertEquals(LATE, this.latch.progress(), "the last report stays intact");
	}

	@Test
	void theRepositoryAndBothFramesMustFinishBeforeTheEditorIsReady() {
		this.progress.accept(RealisticPreparation.snapshot(new FluvialPreparationProgress(2, 2, FluvialPreparationProgress.Stage.READY,
			1, 1, 61_000, 0)));
		assertEquals(FluvialPreviewState.COMPUTING, this.coordinator.state(), "the repository is still opening");
		this.assertPublishing();
		this.completion.complete(this.result);
		this.assertPublishing();
		this.coordinator.frameShown(false, this.result.identity().contentHash());
		this.assertPublishing();
		this.coordinator.frameShown(true, this.result.identity().contentHash());
		this.latch.beginPass(() -> {}, this.coordinator);
		assertFalse(this.latch.showsProgress(), "READY shows the previews");
		assertEquals(FluvialPreviewState.READY, this.latch.state());
		assertEquals(0L, this.latch.progress().estimatedRemainingMillis());
	}

	private void assertPublishing() {
		this.latch.beginPass(() -> {}, this.coordinator);
		assertTrue(this.latch.showsProgress());
		var view = new FluvialCalcPanel.View(this.latch.state(), false, this.latch.progress(), null, null, Locale.US);
		assertEquals(FluvialPreviewState.PUBLISHING, view.state());
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PUBLISHING,
			((TranslatableContents) view.text().remaining().getContents()).getKey());
		assertFalse(view.text().countdown());
	}

	@Test
	void withoutPreflightTheServiceSuffixSurvivesTheEditorCountdown() {
		this.progress.accept(RealisticPreparation.snapshot(new FluvialPreparationProgress(1, 2, FluvialPreparationProgress.Stage.VERIFYING,
			0.5, 0.4, 0, 605_000, 600_000)));
		this.clock.set(30_000);
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(600_000, this.latch.progress().suffixMillis());
		assertEquals(600_000, this.latch.progress().estimatedRemainingMillis());
		assertEquals("10:00", FluvialProgressText.of(this.latch.progress()).remaining().getString());
	}

	@Test
	void theMaskPrintsTheTimesAsOfThePassNotAsOfTheLastReport() {
		this.progress.accept(LATE);
		this.clock.set(3_000L);
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(61_000L, this.latch.progress().elapsedMillis(), "the report is ahead of the clock since Start");
		assertEquals(4_000L, this.latch.progress().estimatedRemainingMillis(), "the remaining time counted down since the report");
		this.clock.set(70_000L);
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(70_000L, this.latch.progress().elapsedMillis(), "with no report the elapsed time follows the clock");
		assertEquals(1_000L, this.latch.progress().estimatedRemainingMillis());
		assertEquals("0:01", FluvialProgressText.of(this.latch.progress()).remaining().getString());
		assertEquals(LATE.totalProgress(), this.latch.progress().totalProgress());
	}

	@Test
	void bothViewsPrintOneSnapshotPerPass() {
		FluvialProgressSnapshot early = new FluvialProgressSnapshot(0, 2, FluvialPreparationStage.SAMPLING, 0.5D, 0.2D, 9_000L, FluvialProgressSnapshot.ETA_ESTIMATING);
		this.progress.accept(early);
		this.latch.beginPass(() -> {}, this.coordinator);
		FluvialProgressSnapshot twoDimensional = this.latch.progress();
		// Progress arrives through the client executor, which can run between the two panes' draw calls.
		this.progress.accept(LATE);
		FluvialProgressSnapshot threeDimensional = this.latch.progress();
		assertEquals(early, twoDimensional);
		assertEquals(twoDimensional, threeDimensional, "3D prints the snapshot 2D printed in this pass");
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(LATE, this.latch.progress(), "the next pass shows the new numbers in both");
	}

	@Test
	void theStageLineCarriesBothPercentagesAndTheTimeLineTheEta() {
		FluvialProgressText text = FluvialProgressText.of(LATE);
		TranslatableContents stage = (TranslatableContents) text.stage().getContents();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE, stage.getKey());
		assertEquals(RTFTranslationKeys.fluvialStage(FluvialPreparationStage.STORED_FORM), ((TranslatableContents) ((Component) stage.getArgs()[0]).getContents()).getKey());
		assertEquals(List.of(40, 93), List.of(stage.getArgs()[1], stage.getArgs()[2]), "stage percent, then overall percent");
		TranslatableContents island = (TranslatableContents) text.island().getContents();
		assertEquals(List.of(1, 2), List.of(island.getArgs()[0], island.getArgs()[1]), "island 1 of 2");
		TranslatableContents time = (TranslatableContents) text.time().getContents();
		assertEquals("1:01", time.getArgs()[0]);
		assertEquals("0:07", ((Component) time.getArgs()[1]).getString(), "the ETA");
		FluvialProgressText estimating = FluvialProgressText.of(new FluvialProgressSnapshot(0, 1, FluvialPreparationStage.DOMAIN, 0.1D, 0.01D, 500L, FluvialProgressSnapshot.ETA_ESTIMATING));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ESTIMATING,
			((TranslatableContents) ((Component) ((TranslatableContents) estimating.time().getContents()).getArgs()[1]).getContents()).getKey());
	}

	@Test
	void theProgressLineHasThreeArgumentsInBothLanguages() throws Exception {
		for (String lang : List.of("en_us", "zh_cn")) {
			String stage = TranslationCoverageTest.lang(lang).get(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE).getAsString();
			assertEquals(3, TranslationCoverageTest.placeholders(stage), lang + " " + stage);
			String alone = TranslationCoverageTest.lang(lang).get(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE_ALONE).getAsString();
			assertEquals(2, TranslationCoverageTest.placeholders(alone), lang + " " + alone);
			String overall = TranslationCoverageTest.lang(lang).get(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_OVERALL).getAsString();
			assertEquals(1, TranslationCoverageTest.placeholders(overall), lang + " " + overall);
		}
	}

	@Test
	void aNarrowPreviewPutsTheOverallPercentageOnALineOfItsOwn() {
		FluvialProgressText text = FluvialProgressText.of(LATE);
		var widths = new IdentityHashMap<Component, Integer>();
		widths.put(text.stage(), 190);
		assertEquals(List.of(text.stage()), text.stageLines(190, widths::get), "one line while it fits");

		List<Component> split = text.stageLines(189, widths::get);
		assertEquals(2, split.size(), "too narrow: the stage, then the overall percentage");
		TranslatableContents alone = (TranslatableContents) split.get(0).getContents();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE_ALONE, alone.getKey());
		assertEquals(RTFTranslationKeys.fluvialStage(FluvialPreparationStage.STORED_FORM), ((TranslatableContents) ((Component) alone.getArgs()[0]).getContents()).getKey());
		assertEquals(40, alone.getArgs()[1], "the stage keeps its own percentage");
		TranslatableContents overall = (TranslatableContents) split.get(1).getContents();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_OVERALL, overall.getKey());
		assertEquals(List.of(93), List.of(overall.getArgs()), "the overall percentage");
	}

	private static FluvialComputation.Job job(CompletableFuture<FluvialResult> result) {
		return new FluvialComputation.Job() {
			@Override
			public CompletableFuture<FluvialResult> completion() {
				return result;
			}

			@Override
			public void cancel() {
				result.cancel(false);
			}
		};
	}
}
