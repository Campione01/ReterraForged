package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor.SettingImpact;

public final class FluvialSettingCatalog {
	public static final WorldPolicySetting WORLD_POLICY = new WorldPolicySetting("fluvialErosion.worldPolicy",
		List.of(FluvialWorldPolicy.values()), FluvialWorldPolicy.FOLLOWS_EXPLORATION);

	public static final List<Attribution> EXISTING_SETTINGS = List.of(
		new Attribution("worldSeed", SettingImpact.REALISTIC_INPUT),
		new Attribution("world", SettingImpact.REALISTIC_INPUT),
		new Attribution("world.properties.seaLevel", SettingImpact.REALISTIC_INPUT),
		new Attribution("world.continent", SettingImpact.REALISTIC_INPUT),
		new Attribution("terrain", SettingImpact.REALISTIC_INPUT),
		new Attribution("climate", SettingImpact.REALISTIC_INPUT),
		new Attribution("island", SettingImpact.REALISTIC_INPUT),
		new Attribution("rivers.hydrologyMode", SettingImpact.REALISTIC_INPUT),
		new Attribution("rivers.seedOffset", SettingImpact.LEGACY_ONLY),
		new Attribution("rivers.wetlands", SettingImpact.LEGACY_ONLY),
		new Attribution("rivers.riverCount", SettingImpact.LEGACY_ONLY),
		new Attribution("rivers.mainRivers", SettingImpact.LEGACY_ONLY),
		new Attribution("rivers.branchRivers", SettingImpact.LEGACY_ONLY),
		new Attribution("rivers.lakes", SettingImpact.LEGACY_ONLY),
		new Attribution("filters", SettingImpact.REALISTIC_IGNORED),
		new Attribution("fakeWaterBiomes", SettingImpact.REALISTIC_IGNORED),
		new Attribution("caves", SettingImpact.REALISTIC_IGNORED),
		new Attribution("structures", SettingImpact.REALISTIC_IGNORED),
		new Attribution("miscellaneous", SettingImpact.REALISTIC_IGNORED),
		new Attribution("surface.materials", SettingImpact.REALISTIC_IGNORED)
	);

	private static final String SLIDER_KEY_PREFIX = "reterraforged.gui.slider.fluvial.";
	private static final int R28_DELTA = 12;
	private static final int K14_DELTA = 13;

	public static final Set<Key> ROUND6_FIELDS = Collections.unmodifiableSet(EnumSet.of(
		Key.LANDSCAPE_AGE, Key.SEDIMENT, Key.MEANDER_ACTIVITY, Key.HISTORY, Key.DENSITY));
	public static final List<String> PREVIEW_LEGEND_KEYS = List.of(
		"reterraforged.gui.fluvial.preview.erosion_depth", "reterraforged.gui.fluvial.preview.landform",
		"reterraforged.gui.fluvial.preview.paleochannel", "reterraforged.gui.fluvial.preview.sediment");

	private FluvialSettingCatalog() {
	}

	public static SettingImpact impactOf(String path) {
		return EXISTING_SETTINGS.stream()
			.filter(entry -> entry.path.equals(path))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("Unclassified fluvial setting path: " + path))
			.impact;
	}

	public static Descriptor descriptor(Key key) {
		return key.descriptor;
	}

	/**
	 * Status for existing widgets, which check the neighbour budget's request policy separately.
	 * Use {@link #editorStatus} for profile and request applicability.
	 */
	public static FieldStatus status(Key key, Set<Key> activeRound6Fields) {
		return switch (key) {
			case WORLD_POLICY, TIME_BUDGET_SECONDS -> new Active();
			default -> ROUND6_FIELDS.contains(key) && !activeRound6Fields.contains(key)
				? new Pending(R28_DELTA) : new Active();
		};
	}

	/** Availability for the profile that will actually execute and the frozen request's dispatch policy. */
	public static FieldStatus status(Key key, Set<Key> activeRound6Fields, ComputationProfile profile, boolean eagerNeighbors) {
		if (key == Key.TIME_BUDGET_SECONDS) {
			return eagerNeighbors ? new Active() : new Inactive(InactiveReason.NO_EAGER_NEIGHBORS);
		}
		if (profile != null && profile.isFast() && ROUND6_FIELDS.contains(key)) {
			return new Inactive(InactiveReason.BYPASSED_IN_FAST);
		}
		return status(key, activeRound6Fields);
	}

	public static FieldStatus editorStatus(Key key, FluvialErosionSettings settings, ContinentType continent) {
		var effective = EffectiveFluvialSettings.resolve(settings).effective();
		var profile = settings.fastMode ? ComputationProfile.FAST : ComputationProfile.STANDARD;
		boolean eagerNeighbors = settings.worldPolicy == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY
			&& settings.effectiveMaximumComputedIslands(continent) > 1;
		return status(key, effective.activeRound6Fields(), profile, eagerNeighbors);
	}

	public enum Key {
		LANDSCAPE_AGE(preset("landscapeAge", Page.MAIN, Layer.EVOLUTION, landscapeAge(),
			stages(6, "R19"), stages(R28_DELTA, "R28"))),
		SEDIMENT(preset("sedimentTicks", Page.ADVANCED, Layer.BASE_FLOW,
			new IntegerRange(FluvialErosionSettings.SEDIMENT_TICKS_MIN, FluvialErosionSettings.SEDIMENT_TICKS_MAX, 1,
				FluvialErosionSettings.DEFAULT_SEDIMENT_TICKS), stages(7, "R18", "R6", "R5"), stages(R28_DELTA, "R28"))),
		MEANDER_ACTIVITY(preset("meanderTicks", Page.ADVANCED, Layer.EVOLUTION,
			new IntegerRange(FluvialErosionSettings.MEANDER_TICKS_MIN, FluvialErosionSettings.MEANDER_TICKS_MAX, 1,
				FluvialErosionSettings.DEFAULT_MEANDER_TICKS), stages(9, "R12", "R13"), stages(R28_DELTA, "R28"))),
		HISTORY(preset("historyTicks", Page.ADVANCED, Layer.EVOLUTION,
			new IntegerRange(FluvialErosionSettings.HISTORY_TICKS_MIN, FluvialErosionSettings.HISTORY_TICKS_MAX, 1,
				FluvialErosionSettings.DEFAULT_HISTORY_TICKS), stages(10, "R14", "R15"), stages(R28_DELTA, "R28"))),
		DENSITY(preset("densityTicks", Page.ADVANCED, Layer.EVOLUTION,
			new IntegerRange(FluvialErosionSettings.DENSITY_TICKS_MIN, FluvialErosionSettings.DENSITY_TICKS_MAX, 1,
				FluvialErosionSettings.DEFAULT_DENSITY_TICKS), stages(9, "R27"), stages(R28_DELTA, "R28"))),

		HYDROLOGY_MODE(control("rivers.hydrologyMode", Home.PRESET, Page.MAIN, Section.NONE, Layer.MANIFEST,
			"reterraforged.gui.button.hydrologyMode",
			new Choice<>(List.of(HydrologyMode.values()), HydrologyMode.FLAT, "reterraforged.enum.hydrologyMode."),
			stages(0, "world_admission"))),
		QUALITY(preset("quality", Page.MAIN, Layer.BASE_FLOW,
			new Choice<>(List.of(FluvialQuality.values()), FluvialErosionSettings.DEFAULT_QUALITY,
				"reterraforged.enum.fluvialQuality."), stages(8, "K2", "R11"))),
		MAXIMUM_COMPUTED_ISLANDS(preset("maximumComputedIslands", Page.MAIN, Layer.MANIFEST,
			new IntegerRange(FluvialErosionSettings.MAXIMUM_COMPUTED_ISLANDS_MIN, FluvialErosionSettings.MAXIMUM_COMPUTED_ISLANDS_MAX,
				1, FluvialErosionSettings.DEFAULT_MAXIMUM_COMPUTED_ISLANDS), stages(K14_DELTA, "K14"))),
		EROSION_STRENGTH(preset("erosionStrength", Page.MAIN, Layer.EVOLUTION,
			new DecimalRange(FluvialErosionSettings.STRENGTH_MIN, FluvialErosionSettings.STRENGTH_MAX,
				FluvialErosionSettings.DEFAULT_EROSION_STRENGTH), stages(R28_DELTA, "R28"))),
		VALLEY_WIDTH(preset("valleyWidth", Page.MAIN, Layer.EVOLUTION,
			new DecimalRange(FluvialErosionSettings.VALLEY_WIDTH_MIN, FluvialErosionSettings.VALLEY_WIDTH_MAX,
				FluvialErosionSettings.DEFAULT_VALLEY_WIDTH), stages(R28_DELTA, "R28"))),
		LAKE_AMOUNT(preset("lakeAmount", Page.MAIN, Layer.BASE_FLOW,
			new DecimalRange(FluvialErosionSettings.LAKE_AMOUNT_MIN, FluvialErosionSettings.LAKE_AMOUNT_MAX,
				FluvialErosionSettings.DEFAULT_LAKE_AMOUNT), stages(R28_DELTA, "R28"))),
		EVOLUTION_SEED(preset("evolutionSeed", Page.MAIN, Layer.BASE_FLOW,
			new IntegerRange(Integer.MIN_VALUE, Integer.MAX_VALUE, 1, FluvialErosionSettings.DEFAULT_EVOLUTION_SEED),
			stages(6, "R19"))),
		WORLD_POLICY(control("fluvialErosion.worldPolicy", Home.PRESET, Page.MAIN, Section.WORLD_CREATION, Layer.MANIFEST,
			"reterraforged.gui.fluvial.world_policy",
			new Choice<>(List.of("follows_exploration", "precomputed_set_only"), "follows_exploration",
				"reterraforged.gui.fluvial.world_policy."), stages(K14_DELTA, "K14"), stages(0, "M1"))),
		FAST_MODE(derived("fluvialErosion.fastMode", Home.PRESET, Layer.NONE, stages(0, "execution"))),
		TIME_BUDGET_SECONDS(control("preparation.timeBudgetSeconds", Home.PREPARE_REQUEST, Page.ADVANCED, Section.PREPARATION,
			Layer.NONE, "reterraforged.gui.fluvial.prepare.time_budget", new IntegerRange(0, Integer.MAX_VALUE, 1, 0),
			stages(K14_DELTA, "K14"))),

		BASE_LEVEL_HISTORY(derived("DriverFields.baseLevelHistory", Home.CORE_PROFILE, Layer.BASE_FLOW,
			stages(7, "R18"), stages(9, "R16"))),
		UPLIFT_RATE(derived("DriverFields.upliftRate", Home.CORE_PROFILE, Layer.BASE_FLOW, stages(7, "R18"))),
		CLIMATE_PULSE(derived("DriverFields.climatePulse", Home.CORE_PROFILE, Layer.NONE, stages(7, "R18"))),
		ERODIBILITY(derived("DriverFields.erodibility", Home.CORE_PROFILE, Layer.BASE_FLOW, stages(7, "R18", "R6", "R7", "R5", "Q4"))),
		RUNOFF(derived("DriverFields.runoff", Home.CORE_PROFILE, Layer.BASE_FLOW, stages(7, "R18", "R6", "R7", "R5", "Q4"))),
		BANK_RESISTANCE(derived("DriverFields.bankResistance", Home.CORE_PROFILE, Layer.BASE_FLOW,
			stages(7, "R18", "R6", "R7", "R5", "Q4"))),
		SEDIMENT_SUPPLY(derived("DriverFields.sedimentSupply", Home.CORE_PROFILE, Layer.BASE_FLOW,
			stages(7, "R18", "R6", "R7", "R5", "Q4"))),
		STREAM_POWER(derived("solverProfile.streamPower", Home.CORE_PROFILE, Layer.EVOLUTION,
			stages(0, "Q5"), stages(7, "R5", "R6", "R7"))),
		SAMPLED_HIERARCHY(derived("sampledHierarchy", Home.CORE_PROFILE, Layer.BASE_FLOW, stages(8, "K2", "R11"))),
		EVENT_LIMITS(derived("EventLimits", Home.CORE_PROFILE, Layer.EVOLUTION,
			stages(9, "R9", "R12", "R13", "R27"), stages(10, "R10", "R14", "R15"))),
		COMMITTED_EPOCH(derived("EpochKey", Home.RECEIPT, Layer.EVOLUTION, stages(6, "R19"))),
		FINAL_FACTS(derived("PointFacts", Home.CORE_PROFILE, Layer.FLUVIAL,
			stages(11, "R22", "R23", "R24", "R25", "Q9"), stages(0, "K12"))),
		EXECUTION_POLICY(derived("executionPolicy", Home.EXECUTION_POLICY, Layer.NONE, stages(0, "execution"))),
		EXPLORATION_SETTINGS(derived("exploration.settings", Home.EXECUTION_POLICY, Layer.NONE, stages(0, "execution"))),
		PREVIEW_PRESENTATION(new Descriptor("preview", Home.PRESENTATION, Page.MAIN, Section.NONE, Layer.NONE,
			Optional.empty(), List.of(stages(R28_DELTA, "R30"))));

		private final Descriptor descriptor;

		Key(Descriptor descriptor) {
			this.descriptor = descriptor;
		}

		public Layer firstLayer() {
			return this.descriptor.firstLayer();
		}

		private static IntegerChoices landscapeAge() {
			int step = FluvialErosionSettings.LANDSCAPE_AGE_STEP;
			var values = IntStream.iterate(FluvialErosionSettings.LANDSCAPE_AGE_MIN,
				age -> age <= FluvialErosionSettings.LANDSCAPE_AGE_MAX, age -> age + step).boxed().toList();
			return new IntegerChoices(values, step, FluvialErosionSettings.DEFAULT_LANDSCAPE_AGE);
		}

		private static StageAttribution stages(int delta, String... stageIds) {
			return new StageAttribution(delta, List.of(stageIds));
		}

		private static Descriptor preset(String field, Page page, Layer layer, Parameter parameter, StageAttribution... attributionStages) {
			return control("fluvialErosion." + field, Home.PRESET, page, Section.NONE, layer, SLIDER_KEY_PREFIX + field,
				parameter, attributionStages);
		}

		private static Descriptor control(String path, Home home, Page page, Section section, Layer layer, String labelKey,
			Parameter parameter, StageAttribution... attributionStages) {
			return new Descriptor(path, home, page, section, layer, Optional.of(new Control(labelKey, labelKey + ".tooltip", parameter)),
				List.of(attributionStages));
		}

		private static Descriptor derived(String path, Home home, Layer layer, StageAttribution... attributionStages) {
			return new Descriptor(path, home, Page.NONE, Section.NONE, layer, Optional.empty(), List.of(attributionStages));
		}
	}

	public enum Layer { DOMAIN, BASE_FLOW, EVOLUTION, FLUVIAL, MANIFEST, NONE }
	public enum Home { PRESET, PREPARE_REQUEST, CORE_PROFILE, RECEIPT, EXECUTION_POLICY, PRESENTATION }
	public enum Page { MAIN, ADVANCED, NONE }
	public enum Section { WORLD_CREATION, PREPARATION, NONE }

	public record Descriptor(String path, Home home, Page page, Section section, Layer firstLayer,
		Optional<Control> control, List<StageAttribution> attributionStages) {
		public Descriptor {
			attributionStages = List.copyOf(attributionStages);
		}

		public boolean editable() {
			return this.control.isPresent();
		}
	}

	public record Control(String labelKey, String helpKey, Parameter parameter) {}

	/** A delta of zero marks attribution without a named Round 6 delivery delta. */
	public record StageAttribution(int delta, List<String> stageIds) {
		public StageAttribution {
			stageIds = List.copyOf(stageIds);
		}
	}

	public sealed interface Parameter permits IntegerRange, IntegerChoices, DecimalRange, Choice {}
	public record IntegerRange(int minimum, int maximum, int step, int defaultValue) implements Parameter {}
	public record IntegerChoices(List<Integer> values, int step, int defaultValue) implements Parameter {
		public IntegerChoices {
			values = List.copyOf(values);
		}
	}
	public record DecimalRange(double minimum, double maximum, double defaultValue) implements Parameter {}
	public record Choice<T>(List<T> values, T defaultValue, String optionKeyPrefix) implements Parameter {
		public Choice {
			values = List.copyOf(values);
		}
	}

	public sealed interface FieldStatus permits Active, Pending, Inactive {}
	public enum InactiveReason { BYPASSED_IN_FAST, NO_EAGER_NEIGHBORS }
	public record Inactive(InactiveReason reason) implements FieldStatus {}
	public record Active() implements FieldStatus {}
	public record Pending(int delta) implements FieldStatus {}

	public record Attribution(String path, SettingImpact impact) {
	}

	public record WorldPolicySetting(String path, List<FluvialWorldPolicy> values, FluvialWorldPolicy defaultValue) {
		public WorldPolicySetting {
			values = List.copyOf(values);
		}

		public FluvialWorldPolicy get(FluvialErosionSettings settings) {
			return settings.worldPolicy;
		}

		public void set(FluvialErosionSettings settings, FluvialWorldPolicy value) {
			settings.worldPolicy = Objects.requireNonNull(value);
		}
	}
}
