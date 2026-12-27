package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Active;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Choice;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.DecimalRange;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Descriptor;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Home;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.IntegerChoices;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.IntegerRange;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Inactive;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.InactiveReason;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Layer;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Page;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Parameter;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Pending;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Section;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.StageAttribution;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor.SettingImpact;

class Round6SettingCatalogTest {
	@Test
	void shapingControlsHaveTheFrozenPlacementAndReadDependencies() {
		assertEquals(List.of(Key.LANDSCAPE_AGE, Key.SEDIMENT, Key.MEANDER_ACTIVITY, Key.HISTORY, Key.DENSITY),
			List.copyOf(FluvialSettingCatalog.ROUND6_FIELDS));
		assertShaping(Key.LANDSCAPE_AGE, "landscapeAge", Page.MAIN, Layer.EVOLUTION, 6, "R19");
		assertShaping(Key.SEDIMENT, "sedimentTicks", Page.ADVANCED, Layer.BASE_FLOW, 7, "R18", "R6", "R5");
		assertShaping(Key.MEANDER_ACTIVITY, "meanderTicks", Page.ADVANCED, Layer.EVOLUTION, 9, "R12", "R13");
		assertShaping(Key.HISTORY, "historyTicks", Page.ADVANCED, Layer.EVOLUTION, 10, "R14", "R15");
		assertShaping(Key.DENSITY, "densityTicks", Page.ADVANCED, Layer.EVOLUTION, 9, "R27");
	}

	@Test
	void controlParametersPreserveExactTypesBoundsAndDefaults() {
		assertEquals(new IntegerChoices(List.of(15, 30, 45, 60), 15, 30), parameter(Key.LANDSCAPE_AGE));
		assertEquals(new IntegerRange(50, 200, 1, 100), parameter(Key.SEDIMENT));
		assertEquals(new IntegerRange(50, 150, 1, 100), parameter(Key.MEANDER_ACTIVITY));
		assertEquals(new IntegerRange(50, 150, 1, 100), parameter(Key.HISTORY));
		assertEquals(new IntegerRange(50, 200, 1, 100), parameter(Key.DENSITY));
		assertEquals(new Choice<>(List.of(HydrologyMode.FLAT, HydrologyMode.REALISTIC), HydrologyMode.FLAT,
			"reterraforged.enum.hydrologyMode."), parameter(Key.HYDROLOGY_MODE));
		assertEquals(new Choice<>(List.of(FluvialQuality.DRAFT, FluvialQuality.FAST, FluvialQuality.BALANCED, FluvialQuality.DETAILED),
			FluvialQuality.BALANCED, "reterraforged.enum.fluvialQuality."), parameter(Key.QUALITY));
		assertEquals(new IntegerRange(1, 5, 1, 1), parameter(Key.MAXIMUM_COMPUTED_ISLANDS));
		assertEquals(new DecimalRange(0.5, 1.0, 1.0), parameter(Key.EROSION_STRENGTH));
		assertEquals(new DecimalRange(2.0 / 3.0, 1.5, 1.0), parameter(Key.VALLEY_WIDTH));
		assertEquals(new DecimalRange(0.25, 2.0, 1.0), parameter(Key.LAKE_AMOUNT));
		assertEquals(new IntegerRange(Integer.MIN_VALUE, Integer.MAX_VALUE, 1, 0), parameter(Key.EVOLUTION_SEED));
		assertEquals(new IntegerRange(0, Integer.MAX_VALUE, 1, 0), parameter(Key.TIME_BUDGET_SECONDS));
	}

	@Test
	void existingAndReservedControlsHaveTheirOwnHomes() {
		assertControl(Key.HYDROLOGY_MODE, "rivers.hydrologyMode", Home.PRESET, Page.MAIN, Section.NONE, Layer.MANIFEST,
			"reterraforged.gui.button.hydrologyMode");
		assertSlider(Key.QUALITY, "quality", Page.MAIN, Layer.BASE_FLOW);
		assertSlider(Key.MAXIMUM_COMPUTED_ISLANDS, "maximumComputedIslands", Page.MAIN, Layer.MANIFEST);
		assertSlider(Key.EROSION_STRENGTH, "erosionStrength", Page.MAIN, Layer.EVOLUTION);
		assertSlider(Key.VALLEY_WIDTH, "valleyWidth", Page.MAIN, Layer.EVOLUTION);
		assertSlider(Key.LAKE_AMOUNT, "lakeAmount", Page.MAIN, Layer.BASE_FLOW);
		assertSlider(Key.EVOLUTION_SEED, "evolutionSeed", Page.MAIN, Layer.BASE_FLOW);
		// One choice of the editor writes both of these, so neither has a control of its own.
		for (Key key : List.of(Key.WORLD_POLICY, Key.EXPLORE_IN_FULL)) {
			assertEquals(Home.PRESET, FluvialSettingCatalog.descriptor(key).home(), key.name());
			assertFalse(FluvialSettingCatalog.descriptor(key).editable(), key.name());
		}
		assertEquals(Layer.MANIFEST, Key.WORLD_POLICY.firstLayer());
		assertControl(Key.TIME_BUDGET_SECONDS, "preparation.timeBudgetSeconds", Home.PREPARE_REQUEST, Page.ADVANCED,
			Section.PREPARATION, Layer.NONE, "reterraforged.gui.fluvial.prepare.time_budget");
	}

	@Test
	void statusRequiresTheMatchingRound6Consumer() {
		for (Key key : FluvialSettingCatalog.ROUND6_FIELDS) {
			assertEquals(new Pending(12), FluvialSettingCatalog.status(key, Set.of()), key.name());
			assertEquals(new Active(), FluvialSettingCatalog.status(key, Set.of(key)), key.name());
		}
		assertEquals(new Pending(12), FluvialSettingCatalog.status(Key.LANDSCAPE_AGE, Set.of(Key.SEDIMENT)));
		for (Key key : FluvialSettingCatalog.ROUND6_FIELDS) {
			assertEquals(new Active(), FluvialSettingCatalog.status(key, Set.of(key), ComputationProfile.STANDARD, true));
			// Channel starts read the density in Quick Hydrology too.
			assertEquals(key == Key.DENSITY ? new Active() : new Inactive(InactiveReason.BYPASSED_IN_FAST),
				FluvialSettingCatalog.status(key, Set.of(key), ComputationProfile.FAST, true), key.name());
		}
		for (var profile : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST)) {
			assertEquals(new Active(), FluvialSettingCatalog.status(Key.EROSION_STRENGTH, Set.of(), profile, true));
			assertEquals(new Active(), FluvialSettingCatalog.status(Key.TIME_BUDGET_SECONDS, Set.of(), profile, true));
			assertEquals(new Inactive(InactiveReason.NO_EAGER_NEIGHBORS),
				FluvialSettingCatalog.status(Key.TIME_BUDGET_SECONDS, Set.of(), profile, false));
		}
		// Existing widgets check the neighbour budget's request policy when deciding whether it is usable.
		for (Key key : List.of(Key.WORLD_POLICY, Key.TIME_BUDGET_SECONDS, Key.HYDROLOGY_MODE, Key.QUALITY, Key.MAXIMUM_COMPUTED_ISLANDS, Key.EROSION_STRENGTH,
			Key.VALLEY_WIDTH, Key.LAKE_AMOUNT, Key.EVOLUTION_SEED)) {
			assertEquals(new Active(), FluvialSettingCatalog.status(key, Set.of()), key.name());
		}
	}

	@Test
	void diagnosticRowsHaveAttributionAndNoEditableControl() {
		assertEquals(Key.values().length, Arrays.stream(Key.values()).map(FluvialSettingCatalog::descriptor)
			.map(Descriptor::path).distinct().count());
		for (Key key : List.of(Key.BASE_LEVEL_HISTORY, Key.UPLIFT_RATE, Key.CLIMATE_PULSE, Key.ERODIBILITY, Key.RUNOFF,
			Key.BANK_RESISTANCE, Key.SEDIMENT_SUPPLY, Key.STREAM_POWER, Key.SAMPLED_HIERARCHY, Key.EVENT_LIMITS,
			Key.COMMITTED_EPOCH, Key.FINAL_FACTS, Key.EXECUTION_POLICY, Key.EXPLORATION_SETTINGS, Key.PREVIEW_PRESENTATION)) {
			Descriptor descriptor = FluvialSettingCatalog.descriptor(key);
			assertFalse(descriptor.editable(), key.name());
			assertFalse(descriptor.attributionStages().isEmpty(), key.name());
		}
		assertEquals(Layer.BASE_FLOW, Key.BASE_LEVEL_HISTORY.firstLayer());
		assertEquals(Layer.NONE, Key.CLIMATE_PULSE.firstLayer());
		assertEquals(Layer.EVOLUTION, Key.COMMITTED_EPOCH.firstLayer());
		assertEquals(Layer.FLUVIAL, Key.FINAL_FACTS.firstLayer());
		assertEquals(Layer.NONE, Key.EXECUTION_POLICY.firstLayer());
		assertEquals(Layer.NONE, Key.PREVIEW_PRESENTATION.firstLayer());
		assertEquals(List.of("reterraforged.gui.fluvial.preview.erosion_depth", "reterraforged.gui.fluvial.preview.landform",
			"reterraforged.gui.fluvial.preview.paleochannel", "reterraforged.gui.fluvial.preview.sediment"),
			FluvialSettingCatalog.PREVIEW_LEGEND_KEYS);
	}

	@Test
	void legacyControlsAndImpactAttributionKeepTheirOriginalScope() {
		assertEquals(List.of("quality", "maximumComputedIslands", "erosionStrength", "valleyWidth", "lakeAmount", "evolutionSeed"),
			FluvialSettingDescriptor.SETTINGS.stream().map(FluvialSettingDescriptor::id).toList());
		assertEquals(20, FluvialSettingCatalog.EXISTING_SETTINGS.size());
		assertEquals(SettingImpact.REALISTIC_INPUT, FluvialSettingCatalog.impactOf("rivers.hydrologyMode"));
		assertEquals(SettingImpact.LEGACY_ONLY, FluvialSettingCatalog.impactOf("rivers.seedOffset"));
		assertEquals(SettingImpact.REALISTIC_IGNORED, FluvialSettingCatalog.impactOf("filters"));
		assertThrows(IllegalArgumentException.class, () -> FluvialSettingCatalog.impactOf("fluvialErosion.landscapeAge"));
	}

	private static Parameter parameter(Key key) {
		return FluvialSettingCatalog.descriptor(key).control().orElseThrow().parameter();
	}

	private static void assertShaping(Key key, String field, Page page, Layer layer, int delta, String... stageIds) {
		assertSlider(key, field, page, layer);
		assertEquals(List.of(new StageAttribution(delta, List.of(stageIds)), new StageAttribution(12, List.of("R28"))),
			FluvialSettingCatalog.descriptor(key).attributionStages(), key.name());
	}

	private static void assertSlider(Key key, String field, Page page, Layer layer) {
		assertControl(key, "fluvialErosion." + field, Home.PRESET, page, Section.NONE, layer, "reterraforged.gui.slider.fluvial." + field);
	}

	private static void assertControl(Key key, String path, Home home, Page page, Section section, Layer layer, String labelKey) {
		Descriptor descriptor = FluvialSettingCatalog.descriptor(key);
		assertEquals(path, descriptor.path(), key.name());
		assertEquals(home, descriptor.home(), key.name());
		assertEquals(page, descriptor.page(), key.name());
		assertEquals(section, descriptor.section(), key.name());
		assertEquals(layer, key.firstLayer(), key.name());
		assertTrue(descriptor.editable(), key.name());
		var control = descriptor.control().orElseThrow();
		assertEquals(labelKey, control.labelKey(), key.name());
		assertEquals(labelKey + ".tooltip", control.helpKey(), key.name());
	}
}
