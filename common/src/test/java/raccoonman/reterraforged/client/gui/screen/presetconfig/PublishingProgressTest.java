package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.locale.Language;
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
 * What is drawn over the preview reads one snapshot per render pass. Publication says nothing of a time until the preview shows the result.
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
	private final Language previous = Language.getInstance();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	@BeforeEach
	void start() throws IOException {
		GameLanguage.use("en_us");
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
		assertEquals(PreviewRevealLatch.Cover.NONE, this.latch.cover(), "READY shows the preview");
		assertEquals(FluvialPreviewState.READY, this.latch.state());
		assertEquals(0L, this.latch.progress().estimatedRemainingMillis());
	}

	private void assertPublishing() {
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(PreviewRevealLatch.Cover.PROGRESS, this.latch.cover());
		var overlay = PreviewComputeOverlay.running(this.latch.state(), this.latch.progress(), new ScreenRectangle(0, 0, 270, 270), GameFontWidth.INSTANCE, Locale.US);
		assertEquals(PreviewComputeOverlay.BarColor.GREEN, overlay.bar().color());
		assertTrue(overlay.lines().stream().noneMatch(line -> line.text().contains("left")), overlay.lines()::toString);
	}

	private String remaining() {
		return FluvialProgressText.of(this.latch.progress(), false).remaining();
	}

	@Test
	void withoutPreflightTheServiceSuffixSurvivesTheEditorCountdown() {
		this.progress.accept(RealisticPreparation.snapshot(new FluvialPreparationProgress(1, 2, FluvialPreparationProgress.Stage.VERIFYING,
			0.5, 0.4, 0, 605_000, 600_000)));
		this.clock.set(30_000);
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(600_000, this.latch.progress().suffixMillis());
		assertEquals(600_000, this.latch.progress().estimatedRemainingMillis());
		assertEquals("10:00 left", this.remaining());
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
		assertEquals("0:01 left", this.remaining());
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
	void theStageStandsWithTheShareOfTheWholeAndTheTimeLeft() throws Exception {
		assertEquals(new FluvialProgressText("Building the result", "93%", "0:07 left", " (1/2)"), FluvialProgressText.of(LATE, false));
		assertEquals(new FluvialProgressText("Building the result", "93%", null, " (1/2)"), FluvialProgressText.of(LATE, true));
		var estimating = new FluvialProgressSnapshot(0, 1, FluvialPreparationStage.DOMAIN, 0.1D, 0.01D, 500L, FluvialProgressSnapshot.ETA_ESTIMATING);
		assertEquals(new FluvialProgressText("Finding the island's shore", "1%", "estimating", ""), FluvialProgressText.of(estimating, false));
		GameLanguage.use("zh_cn");
		assertEquals("（第 1/2 座）", FluvialProgressText.of(LATE, false).island(), "the wide bracket needs no blank before it");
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
