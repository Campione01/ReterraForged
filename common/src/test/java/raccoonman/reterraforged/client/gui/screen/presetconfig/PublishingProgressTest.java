package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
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

/**
 * K7 progress: the mask keeps its bar, island, stage and both percentages, elapsed time and ETA while the result is published, and
 * the 2D and 3D masks print the numbers of one snapshot per render pass.
 */
class PublishingProgressTest {
	private static final FluvialDraft DRAFT = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);
	private static final FluvialProgressSnapshot LATE = new FluvialProgressSnapshot(1, 2, FluvialPreparationStage.STORED_FORM, 0.4D, 0.93D, 61_000L, 7_000L);

	private FluvialPreviewCoordinator coordinator;
	private Consumer<FluvialProgressSnapshot> progress;
	private CompletableFuture<FluvialResult> completion;
	private FluvialResult result;
	private final PreviewRevealLatch latch = new PreviewRevealLatch();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@BeforeEach
	void start() {
		this.coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		this.result = RealisticPublicationTest.result();
		this.completion = new CompletableFuture<>();
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start((draft, progress) -> {
			this.progress = progress;
			return job(this.completion);
		}));
	}

	@Test
	void publishingKeepsTheDetailsAndTheEta() {
		this.progress.accept(LATE);
		this.completion.complete(this.result);
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
		this.latch.beginPass(() -> {}, this.coordinator);
		assertTrue(this.latch.showsProgress(), "publishing keeps the bar and the details");
		assertEquals(LATE, this.latch.progress(), "the last snapshot, with its ETA, stays on the mask");

		this.coordinator.frameShown(false, this.result.identity().contentHash());
		this.coordinator.frameShown(true, this.result.identity().contentHash());
		this.latch.beginPass(() -> {}, this.coordinator);
		assertFalse(this.latch.showsProgress(), "READY shows the previews");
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
		assertEquals(List.of(2, 2), List.of(island.getArgs()[0], island.getArgs()[1]), "island 2 of 2");
		TranslatableContents time = (TranslatableContents) text.time().getContents();
		assertEquals("1:01", time.getArgs()[0]);
		assertEquals("0:07", ((Component) time.getArgs()[1]).getString(), "the ETA");
		FluvialProgressText estimating = FluvialProgressText.of(new FluvialProgressSnapshot(0, 1, FluvialPreparationStage.DOMAIN, 0.1D, 0.01D, 500L, FluvialProgressSnapshot.ETA_ESTIMATING));
		assertEquals(1, FluvialProgressText.percent(0.0001D), "visible non-zero work must not be rounded down to 0%");
		assertEquals(0, FluvialProgressText.percent(0.0D), "a stage that has not started remains at 0%");
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ESTIMATING,
			((TranslatableContents) ((Component) ((TranslatableContents) estimating.time().getContents()).getArgs()[1]).getContents()).getKey());
	}

	@Test
	void theProgressLineHasThreeArgumentsInBothLanguages() throws Exception {
		for (String lang : List.of("en_us", "zh_cn")) {
			String stage = TranslationCoverageTest.lang(lang).get(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE).getAsString();
			assertEquals(3, TranslationCoverageTest.placeholders(stage), lang + " " + stage);
		}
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
