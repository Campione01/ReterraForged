package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialEstimateMemoryTest;

/** The button that starts and cancels the computation. */
class EditorHydrologyTest {
	private PresetConfigScreen screen;
	private EditorHydrology hydrology;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private void open(HydrologyMode mode) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = mode;
		this.screen = new PresetConfigScreen(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), Runnable::run, Runnable::run,
			new PresetEntry(Component.literal("Mine"), preset, false, button -> { }));
		this.hydrology = new EditorHydrology(this.screen);
	}

	@Test
	void theButtonIsThereOnlyForComputedRivers() {
		this.open(HydrologyMode.FLAT);
		assertNull(this.hydrology.action());
		this.screen.editedPreset().rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertNotNull(this.hydrology.action());
	}

	private String whyNotDone() {
		Component reason = this.hydrology.whyNotDone();
		if (reason == null) return "";
		String key = ((TranslatableContents) reason.getContents()).getKey();
		return key.substring("reterraforged.gui.fluvial.".length());
	}

	@Test
	void doneWaitsForAResultOfTheseSettingsAndSaysWhy() {
		this.open(HydrologyMode.FLAT);
		assertEquals("", this.whyNotDone(), "RTF's own rivers need no result");

		this.open(HydrologyMode.REALISTIC);
		var draft = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);
		var other = new FluvialDraft(RealisticPublicationTest.SEED, "input", "other settings", 0, 0);
		var coordinator = this.screen.fluvialCoordinator();
		coordinator.updateDraft(true, draft);
		assertEquals("status.no_result", this.whyNotDone());

		var refused = this.start(coordinator);
		assertEquals("", this.whyNotDone(), "the lock of the running computation holds it");
		refused.completeExceptionally(FluvialEstimateMemoryTest.forecastRefusal());
		assertEquals("panel.refused", this.whyNotDone(), "as over the preview");
		this.start(coordinator).completeExceptionally(new IllegalStateException("no space"));
		assertEquals("status.failed", this.whyNotDone());
		coordinator.updateDraft(true, other);
		assertEquals("status.no_result", this.whyNotDone(), "other settings have not failed");

		coordinator.updateDraft(true, draft);
		var result = RealisticPublicationTest.result();
		this.start(coordinator).complete(result);
		coordinator.frameShown(false, result.identity().contentHash());
		coordinator.frameShown(true, result.identity().contentHash());
		assertEquals("", this.whyNotDone());
		coordinator.updateDraft(true, other);
		assertEquals("status.stale", this.whyNotDone());
		coordinator.updateDraft(true, draft);
		assertEquals("", this.whyNotDone(), "taken back");
	}

	@Test
	void editsOfWhatAComputationReadsMakeItOutOfDateAtOnceAndUndoRestoresIt() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		try (var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			this.screen = EditorStandIn.screen(coordinator, new PresetEntry(Component.literal("Mine"), preset, false, button -> { }), 42L);
			this.hydrology = new EditorHydrology(this.screen);
			var panel = new SettingsPanel(this.screen, this.hydrology);
			this.hydrology.updateDraft();
			var initial = RealisticPreparation.draft(this.screen.editedPreset(), 42L);
			assertEquals(initial, coordinator.draft());
			this.start(coordinator).complete(new Held(new FluvialResultIdentity("manifest", "content", 42L, initial.inputFingerprint(), initial.settingsFingerprint(),
				initial.islands(), initial.policy(), initial.fastMode(), initial.rillsEnabled(), initial.timeBudgetSeconds(), initial.filterFingerprint())));
			coordinator.frameShown(false, "content");
			coordinator.frameShown(true, "content");
			this.assertUpToDate(true);

			panel.show(EditorTab.SURFACE);
			var surface = rows(panel);
			this.assertDragActsAndCanBeTakenBack((Slider) EditorStandIn.row(surface, RTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE));
			this.assertTurnActsAndCanBeTakenBack((CycleButton<?>) EditorStandIn.row(surface, RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY));

			panel.folds().set(RTFTranslationKeys.GUI_SECTION_FILTERS, true);
			panel.show(EditorTab.TERRAIN);
			var filters = rows(panel);
			this.assertDragActsAndCanBeTakenBack((Slider) EditorStandIn.row(filters, RTFTranslationKeys.GUI_SLIDER_EROSION_RATE));
			this.assertDragActsAndCanBeTakenBack((Slider) EditorStandIn.row(filters, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_RATE));
			this.assertTurnActsAndCanBeTakenBack((CycleButton<?>) EditorStandIn.row(filters, RTFTranslationKeys.GUI_BUTTON_EROSION_MODE));
			assertTrue(coordinator.readyFor(initial));
			this.screen.estimateSession().close();
		}
	}

	private static List<AbstractWidget> rows(SettingsPanel panel) {
		return panel.init(null, EditorLayout.of(640, 400)).children().stream().map(WidgetList.Entry::getWidget).toList();
	}

	private void assertDragActsAndCanBeTakenBack(Slider slider) {
		double before = slider.getValue();
		slider.setValue(before < 0.5D ? 0.9D : 0.1D);
		slider.applyValue();
		this.assertUpToDate(false);
		slider.setValue(before);
		slider.applyValue();
		this.assertUpToDate(true);
	}

	private void assertTurnActsAndCanBeTakenBack(CycleButton<?> button) {
		button.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		this.assertUpToDate(false);
		button.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		this.assertUpToDate(true);
	}

	private void assertUpToDate(boolean upToDate) {
		var coordinator = this.screen.fluvialCoordinator();
		assertEquals(upToDate ? FluvialPreviewState.READY : FluvialPreviewState.STALE, coordinator.state());
		assertEquals(upToDate, coordinator.drawnResult() != null);
		assertEquals(upToDate ? "" : "status.stale", this.whyNotDone());
		assertEquals(FluvialStartLabel.RECALCULATE, this.hydrology.action().message().get());
	}

	private record Held(FluvialResultIdentity identity) implements FluvialResult {
		@Override public boolean ownsAnchor(int x, int z) { return true; }
		@Override public FluvialOverlay overlay() { return null; }
		@Override public FluvialBundle bundle() { throw new UnsupportedOperationException(); }
		@Override public void release() {}
	}

	private CompletableFuture<FluvialResult> start(FluvialPreviewCoordinator coordinator) {
		var completion = new CompletableFuture<FluvialResult>();
		assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return completion; }
			@Override public void cancel() {}
		}));
		return completion;
	}

	@Test
	void everyLabelHasItsOwnHelpInBothLanguages() throws Exception {
		this.open(HydrologyMode.REALISTIC);
		var labels = this.hydrology.action().labels();
		var english = TranslationCoverageTest.lang("en_us");
		var chinese = TranslationCoverageTest.lang("zh_cn");
		assertEquals(4, labels.size(), "Start, Recalculate, Cancel and Cancelling");
		for (Component label : labels) {
			Component help = EditorHydrology.footerHelp(label);
			assertNotNull(help, "help for " + label.getString());
			String key = ((TranslatableContents) help.getContents()).getKey();
			assertEquals(((TranslatableContents) label.getContents()).getKey() + ".tooltip", key, "the help belongs to its own label");
			assertTrue(english.has(key) && chinese.has(key), "help " + key + " in both languages");
		}
	}
}
