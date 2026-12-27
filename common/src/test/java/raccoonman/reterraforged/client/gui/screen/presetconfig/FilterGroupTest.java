package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession.Placement;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession.QuickInputs;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The two kinds of erosion with their rows, and the smoothing they share. */
class FilterGroupTest {
	private static final List<String> PHACELLE = List.of("scale", "strengthMultiplier", "gullySharpness", "octaves", "lacunarity", "gain",
		"phacelleScale", "phacelleOffset", "phacelleNormalization", "slopeOnset", "slopeOnsetLength", "slopeOnsetPower", "roundingMin", "roundingMax");

	private final List<Placement> updates = new ArrayList<>();
	private Supplier<List<AbstractWidget>> rows;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theButtonExchangesTheErosionRowsAndOnlyTheSelectedValuesAreSaved() {
		var entry = entry();
		var filters = entry.getPreset().filters();
		this.open(entry);
		assertFalse(filters.erosion.isPhacelle());
		assertEquals(9, this.sliders().size());
		this.drag(0, 0.25D);
		var droplets = encode(filters);
		this.switchMode();
		assertTrue(filters.erosion.isPhacelle());
		var sliders = this.sliders();
		assertEquals(PHACELLE.size() + 3, sliders.size());
		assertEquals(RTFTranslationKeys.GUI_SLIDER_SMOOTHING_ITERATIONS, EditorStandIn.name(sliders.get(PHACELLE.size())));
		for (int i = 0; i < PHACELLE.size(); i++) {
			assertEquals("reterraforged.gui.slider.erosion." + PHACELLE.get(i), EditorStandIn.name(sliders.get(i)));
			this.drag(i, (i + 1.0D) / (PHACELLE.size() + 1.0D));
		}
		var edited = encode(filters);
		var erosion = edited.getAsJsonObject("erosion");
		assertEquals(Set.copyOf(PHACELLE), erosion.keySet());
		for (int i = 0; i < PHACELLE.size(); i++) {
			var slider = sliders.get(i);
			assertEquals((float) slider.scaleValue(slider.getValue()), erosion.get(PHACELLE.get(i)).getAsFloat(), PHACELLE.get(i));
		}
		this.switchMode();
		assertEquals(droplets, encode(filters));
		assertEquals(9, this.sliders().size());
		this.switchMode();
		assertEquals(edited, encode(filters));

		var parsed = FilterSettings.CODEC.parse(JsonOps.INSTANCE, edited).getOrThrow();
		var reopened = entry();
		var imported = reopened.getPreset().filters();
		imported.erosion = parsed.erosion;
		imported.smoothing = parsed.smoothing;
		this.open(reopened);
		assertEquals(PHACELLE.size() + 3, this.sliders().size());
		assertEquals(imported.erosion.phacelle.scale, (float) this.sliders().getFirst().getLerpedValue());
		this.switchMode();
		this.switchMode();
		assertEquals(edited, encode(imported));
	}

	@Test
	void inactivePhacelleValuesFollowOnlyTheEditedPresetThroughOtherTabsAndSizes() {
		var entry = entry();
		var filters = entry.getPreset().filters();
		var droplets = encode(filters);
		filters.erosion.phacelle = new FilterSettings.Phacelle();
		filters.erosion.phacelle.gain = 0.73F;
		var original = encode(filters);
		var panel = this.openPanel(entry);
		this.switchMode();
		assertEquals(droplets, encode(filters));
		assertFalse(entry.isDirty());
		var edited = this.rows;
		var other = entry();
		this.open(other);
		this.switchMode();
		assertEquals(new FilterSettings.Phacelle().gain, other.getPreset().filters().erosion.phacelle.gain);
		this.rows = edited;
		this.leaveAndReturn(panel);
		this.switchMode();
		assertEquals(original, encode(filters));
	}

	@Test
	void eachDropletAndSmoothingSliderRefreshesTheDraftWithoutRestartingTheSameMemoryCheck() {
		var entry = entry();
		var preset = entry.getPreset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = true;
		var filters = preset.filters();
		filters.smoothing = new FilterSettings.Smoothing(0, 1.5F, 1.0F);
		var draft = RealisticPreparation.draft(preset, 42L);
		var memory = new QuickInputs(draft, Placement.of(filters));
		this.open(entry);
		assertEquals(9, this.sliders().size());
		for (int index = 0; index < 9; index++) {
			this.drag(index, 0.25D);
			var edited = RealisticPreparation.draft(preset, 42L);
			assertEquals(index + 1, this.updates.size());
			assertNotEquals(draft.filterFingerprint(), edited.filterFingerprint());
			assertEquals(memory, new QuickInputs(edited, this.updates.getLast()));
			draft = edited;
		}
	}

	@Test
	void matchingBordersStillNeedSeparateEstimatesAndSmoothingCanWidenTheBorder() {
		var entry = entry();
		var filters = entry.getPreset().filters();
		filters.erosion.dropletLifetime = 12;
		filters.smoothing = new FilterSettings.Smoothing(0, 1.0F, 1.0F);
		var droplets = Placement.of(filters);
		this.open(entry);
		this.switchMode();
		var slope = Placement.of(filters);
		assertEquals(droplets.borderChunks(), slope.borderChunks());
		assertNotEquals(droplets, slope);
		assertEquals(List.of(slope), this.updates);
		this.drag(PHACELLE.size() + 1, 1.0D);
		assertEquals(List.of(slope, slope), this.updates, "refresh the draft even when its memory estimate stays the same");
		this.drag(0, 0.5D);
		assertEquals(List.of(slope, slope, slope), this.updates, "a new scale invalidates prepared heights");
		this.drag(PHACELLE.size(), 1.0D);
		assertEquals(3, this.updates.getLast().borderChunks());
		this.drag(PHACELLE.size() + 1, 0.0D);
		assertEquals(Placement.of(filters), this.updates.getLast());
		assertTrue(this.updates.getLast().borderChunks() < 3);
	}

	@Test
	void switchingFiltersReplacesTheQuickMemoryCheckWithoutBlockingStart() {
		var entry = entry();
		var preset = entry.getPreset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = true;
		var filters = preset.filters();
		var draft = RealisticPreparation.draft(preset, 42L);
		this.open(entry);
		try (var session = new FluvialEstimateSession(() -> 0L, 0L, failure -> { throw new AssertionError(failure); })) {
			var old = new QuickInputs(draft, Placement.of(filters));
			var pending = new CompletableFuture<Optional<FluvialEstimateSession.Forecast>>();
			session.update(old, cancelled -> pending);
			session.tick(false);
			assertTrue(session.recordPrimary(old, "island"));
			this.switchMode();
			var next = new QuickInputs(draft, this.updates.getLast());
			session.update(next, cancelled -> CompletableFuture.completedFuture(Optional.empty()));
			assertTrue(pending.isCancelled());
			assertEquals("island", session.primary());
			assertTrue(session.allowsStart());
			assertEquals(FluvialEstimateSession.State.HIDDEN, session.state());
		}
	}

	@Test
	void switchingBackRestoresUneditedDropletSmoothingOutsideTheSliderRanges() {
		var entry = entry();
		var filters = entry.getPreset().filters();
		filters.smoothing = new FilterSettings.Smoothing(9, 7.0F, -0.5F);
		var original = encode(filters);
		var panel = this.openPanel(entry);
		assertEquals(original, encode(filters));
		this.switchMode();
		var bounded = encode(filters).getAsJsonObject("smoothing");
		assertEquals(5, bounded.get("iterations").getAsInt());
		assertEquals(5.0F, bounded.get("smoothingRadius").getAsFloat());
		assertEquals(0.0F, bounded.get("smoothingRate").getAsFloat());
		this.leaveAndReturn(panel);
		this.switchMode();
		assertEquals(original, encode(filters));
		this.switchMode();
		this.drag(PHACELLE.size() + 2, 0.5D);
		this.switchMode();
		assertEquals(9, filters.smoothing.iterations);
		assertEquals(7.0F, filters.smoothing.smoothingRadius);
		assertEquals(0.5F, filters.smoothing.smoothingRate);
	}

	private static PresetEntry entry() {
		return new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, button -> {});
	}

	/** The group alone; what a computation would have to be asked with goes to {@link #updates}. */
	private void open(PresetEntry entry) {
		var group = new FilterGroup(new Host(entry.getPreset(), new Folds()));
		((FoldButton) EditorStandIn.rows(group).getFirst()).onPress();
		this.rows = () -> EditorStandIn.rows(group);
	}

	private SettingsPanel openPanel(PresetEntry entry) {
		var screen = EditorStandIn.screen(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), entry, 42L);
		var panel = new SettingsPanel(screen, new EditorHydrology(screen));
		this.show(panel, EditorLayout.of(480, 270));
		((FoldButton) EditorStandIn.row(this.rows.get(), RTFTranslationKeys.GUI_SECTION_FILTERS)).onPress();
		return panel;
	}

	private void show(SettingsPanel panel, EditorLayout layout) {
		panel.show(EditorTab.TERRAIN);
		var list = panel.init(null, layout);
		this.rows = () -> {
			var all = list.children().stream().map(WidgetList.Entry::getWidget).toList();
			return all.subList(all.indexOf(EditorStandIn.row(all, RTFTranslationKeys.GUI_SECTION_FILTERS)), all.size());
		};
	}

	private void leaveAndReturn(SettingsPanel panel) {
		panel.show(EditorTab.WORLD);
		this.show(panel, EditorLayout.of(640, 400));
	}

	private void switchMode() {
		var rows = this.rows.get();
		assertEquals(RTFTranslationKeys.GUI_LABEL_EROSION, EditorStandIn.name(rows.get(1)));
		assertEquals(RTFTranslationKeys.GUI_BUTTON_EROSION_MODE, EditorStandIn.name(rows.get(2)));
		((CycleButton<?>) rows.get(2)).mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
	}

	private List<Slider> sliders() {
		return this.rows.get().stream().filter(Slider.class::isInstance).map(Slider.class::cast).toList();
	}

	private void drag(int index, double value) {
		var slider = this.sliders().get(index);
		slider.setValue(value);
		slider.applyValue();
	}

	private static JsonObject encode(FilterSettings filters) {
		return FilterSettings.CODEC.encodeStart(JsonOps.INSTANCE, filters).getOrThrow().getAsJsonObject();
	}

	private final class Host implements SettingsHost {
		private final Preset preset;
		private final Folds folds;

		private Host(Preset preset, Folds folds) {
			this.preset = preset;
			this.folds = folds;
		}

		@Override
		public Preset preset() {
			return this.preset;
		}

		@Override
		public void changed(Change what) {
			assertEquals(Change.COMPUTATION, what, "a computation reads every filter setting");
			FilterGroupTest.this.updates.add(Placement.of(this.preset.filters()));
		}

		@Override
		public void showRows() {
		}

		@Override
		public Folds folds() {
			return this.folds;
		}

		@Override
		public EditorLayout layout() {
			return EditorLayout.of(640, 400);
		}
	}
}
