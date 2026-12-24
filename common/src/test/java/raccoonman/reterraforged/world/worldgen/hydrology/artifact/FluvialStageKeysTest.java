package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings.Tuple;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.FluvialStageKeys.AdmissionContext;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.FluvialStageKeys.ReadyEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Budget;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Named;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.QualityRule;

class FluvialStageKeysTest {
	private static final Named BALANCED = new Named(FluvialQuality.BALANCED);
	private static final int NODE_BUDGET = BALANCED.nodeBudget();
	private static final String FOLLOW_EXPLORATION = "follows_exploration";
	private static final String PRECOMPUTED_SET = "precomputed_set_only";
	private static final AdmissionContext CONTEXT = new AdmissionContext(42L, ResourceLocation.parse("minecraft:overworld"),
		HydrologyMode.REALISTIC, digest("normalized world inputs"));
	private static final List<Edit> ROUND6_EDITS = List.of(
		new Edit(Key.LANDSCAPE_AGE, Stage.EVOLUTION, settings -> settings.landscapeAge = 45),
		new Edit(Key.SEDIMENT, Stage.BASE_FLOW, settings -> settings.sedimentTicks = 120),
		new Edit(Key.MEANDER_ACTIVITY, Stage.EVOLUTION, settings -> settings.meanderTicks = 120),
		new Edit(Key.HISTORY, Stage.EVOLUTION, settings -> settings.historyTicks = 120),
		new Edit(Key.DENSITY, Stage.EVOLUTION, settings -> settings.densityTicks = 120)
	);
	private static final Set<Key> ALL_ROUND6 = Set.of(Key.LANDSCAPE_AGE, Key.SEDIMENT, Key.MEANDER_ACTIVITY, Key.HISTORY, Key.DENSITY);

	@Test
	void activeRound6FieldsInvalidateFromTheirFirstLayer() {
		var defaults = FluvialErosionSettings.makeDefault();
		assertEquals(ALL_ROUND6, EffectiveFluvialSettings.resolve(defaults, NODE_BUDGET).effective().activeRound6Fields());
		var baseline = productionKeys(defaults);
		for (Edit edit : ROUND6_EDITS) {
			var changed = defaults.copy();
			edit.change().accept(changed);
			var actual = productionKeys(changed);
			assertInvalidatesFrom(edit.firstStage(), baseline, actual, edit.key().name());
		}
	}

	@Test
	void activatingDefaultsStartsAtTheFirstConsumingLayer() {
		var defaults = FluvialErosionSettings.makeDefault();
		var baseline = keys(EffectiveFluvialSettings.resolve(defaults, NODE_BUDGET, Set.of()).effective(), BALANCED);
		for (Edit edit : ROUND6_EDITS) {
			var effective = EffectiveFluvialSettings.resolve(defaults, NODE_BUDGET, Set.of(edit.key())).effective();
			assertInvalidatesFrom(edit.firstStage(), baseline, keys(effective, BALANCED), edit.key().name());
		}
	}

	@Test
	void pendingRound6EditsKeepKeysReusableForProducersWithoutThoseConsumers() {
		var defaults = FluvialErosionSettings.makeDefault();
		var baseline = keys(EffectiveFluvialSettings.resolve(defaults, NODE_BUDGET, Set.of()).effective(), BALANCED);
		for (Edit edit : ROUND6_EDITS) {
			var changed = defaults.copy();
			edit.change().accept(changed);
			var effective = EffectiveFluvialSettings.resolve(changed, NODE_BUDGET, Set.of()).effective();
			assertEquals(baseline, keys(effective, BALANCED), edit.key().name());
		}
	}

	@Test
	void inheritedControlsInvalidateOnlyTheirDependentLayers() {
		var defaults = FluvialErosionSettings.makeDefault();
		var baseline = productionKeys(defaults);
		assertInheritedEdit(defaults, baseline, Stage.BASE_FLOW, settings -> settings.lakeAmount = 1.5, "lake amount");
		assertInheritedEdit(defaults, baseline, Stage.BASE_FLOW, settings -> settings.evolutionSeed = -7, "evolution seed");
		assertInheritedEdit(defaults, baseline, Stage.EVOLUTION, settings -> settings.erosionStrength = 0.75, "erosion strength");
		assertInheritedEdit(defaults, baseline, Stage.EVOLUTION, settings -> settings.valleyWidth = 1.25, "valley width");

		var effective = EffectiveFluvialSettings.resolve(defaults, NODE_BUDGET);
		assertInvalidatesFrom(Stage.PREPARED_INPUT, baseline,
			keys(effective.withNodeBudget(NODE_BUDGET - 1).effective(), BALANCED), "resolved budget");
		assertInvalidatesFrom(Stage.PREPARED_INPUT, baseline,
			keys(effective.effective(), new Named(FluvialQuality.DETAILED)), "named quality");
		assertInvalidatesFrom(Stage.PREPARED_INPUT, baseline,
			keys(effective.effective(), new Budget(NODE_BUDGET)), "budget sampling rule");

		var largerRequest = defaults.copy();
		largerRequest.maximumComputedIslands = 5;
		assertEquals(baseline, productionKeys(largerRequest), "verified membership is unchanged");
	}

	@Test
	void domainUsesFullSeedDimensionAndVerifiedSources() {
		var ownership = digest("ownership");
		var terrain = digest("terrain");
		var baseline = FluvialStageKeys.domain(CONTEXT.worldSeed(), CONTEXT.dimension(), ownership, terrain, 1);
		assertNotEquals(baseline, FluvialStageKeys.domain(CONTEXT.worldSeed() + (1L << 32), CONTEXT.dimension(), ownership, terrain, 1));
		assertNotEquals(baseline, FluvialStageKeys.domain(CONTEXT.worldSeed(), ResourceLocation.parse("minecraft:the_nether"), ownership, terrain, 1));
		assertNotEquals(baseline, FluvialStageKeys.domain(CONTEXT.worldSeed(), CONTEXT.dimension(), digest("other coast"), terrain, 1));
		assertNotEquals(baseline, FluvialStageKeys.domain(CONTEXT.worldSeed(), CONTEXT.dimension(), ownership, digest("other terrain"), 1));
		assertNotEquals(baseline, FluvialStageKeys.domain(CONTEXT.worldSeed(), CONTEXT.dimension(), ownership, terrain, 2));
	}

	@Test
	void manifestBindsPolicyAndModeAtAdmission() {
		var defaults = FluvialErosionSettings.makeDefault();
		var baseline = productionKeys(defaults);
		var effective = EffectiveFluvialSettings.resolve(defaults, NODE_BUDGET).effective();
		var flat = new AdmissionContext(CONTEXT.worldSeed(), CONTEXT.dimension(), HydrologyMode.FLAT, CONTEXT.normalizedWorldInputs());
		assertInvalidatesFrom(Stage.MANIFEST, baseline, keys(effective, BALANCED, flat, FOLLOW_EXPLORATION), "hydrology mode");
		assertInvalidatesFrom(Stage.MANIFEST, baseline, keys(effective, BALANCED, CONTEXT, PRECOMPUTED_SET), "world policy");
	}

	@Test
	void manifestBindsOrderedVerifiedMembersWithTheirRecordedBudgets() {
		var defaults = FluvialErosionSettings.makeDefault();
		var spawn = entry("spawn", productionKeys(defaults).fluvial());
		var fast = new Named(FluvialQuality.FAST);
		var effective = EffectiveFluvialSettings.resolve(defaults, fast.nodeBudget());
		var neighbor = entry("neighbor", keys(effective.effective(), fast).fluvial());
		var baseline = FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn, neighbor));
		assertEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn, neighbor)));
		assertNotEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(neighbor, spawn)));
		assertNotEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn)));

		var rebudgeted = effective.withNodeBudget(fast.nodeBudget() - 1);
		var sameFactsDifferentBudget = entry("neighbor", keys(rebudgeted.effective(), fast).fluvial());
		assertNotEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn, sameFactsDifferentBudget)));
		var otherCoverage = new ReadyEntry(neighbor.fluvial(), digest("changed coverage"), neighbor.artifacts(), neighbor.geometry());
		assertNotEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn, otherCoverage)));
		var otherArtifacts = new ReadyEntry(neighbor.fluvial(), neighbor.coverage(), digest("changed artifacts"), neighbor.geometry());
		assertNotEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn, otherArtifacts)));
		var otherGeometry = new ReadyEntry(neighbor.fluvial(), neighbor.coverage(), neighbor.artifacts(), digest("changed geometry"));
		assertNotEquals(baseline, FluvialStageKeys.manifest(CONTEXT, FOLLOW_EXPLORATION, List.of(spawn, otherGeometry)));
	}

	private static void assertInheritedEdit(FluvialErosionSettings defaults, Keys baseline, Stage first,
			Consumer<FluvialErosionSettings> edit, String name) {
		var changed = defaults.copy();
		edit.accept(changed);
		assertInvalidatesFrom(first, baseline, productionKeys(changed), name);
	}

	private static void assertInvalidatesFrom(Stage first, Keys before, Keys after, String edit) {
		var original = before.ordered();
		var changed = after.ordered();
		for (Stage stage : Stage.values()) {
			int index = stage.ordinal();
			String message = edit + " at " + stage;
			if (index < first.ordinal()) {
				assertEquals(original.get(index), changed.get(index), message);
			} else {
				assertNotEquals(original.get(index), changed.get(index), message);
			}
		}
	}

	private static Keys productionKeys(FluvialErosionSettings settings) {
		return keys(EffectiveFluvialSettings.resolve(settings, NODE_BUDGET).effective(), BALANCED);
	}

	private static Keys keys(Tuple settings, QualityRule quality) {
		return keys(settings, quality, CONTEXT, FOLLOW_EXPLORATION);
	}

	private static Keys keys(Tuple settings, QualityRule quality, AdmissionContext context, String policy) {
		var domain = FluvialStageKeys.domain(context.worldSeed(), context.dimension(), digest("ownership guard and outlets"), digest("domain terrain"), 1);
		var prepared = FluvialStageKeys.preparedInput(domain, digest("sample terrain"), digest("noise registry"), quality, settings.nodeBudget(), 1);
		var base = FluvialStageKeys.baseFlow(prepared, digest("sampled inputs"), digest("bootstrap inputs"), 1, settings);
		var evolution = FluvialStageKeys.evolution(base, digest("initial flow"), digest("forcing"), 1, 1, settings);
		var fluvial = FluvialStageKeys.fluvial(evolution, digest("evolved facts"), digest("compiler profile"), digest("post-filter base"), 1);
		var manifest = FluvialStageKeys.manifest(context, policy, List.of(entry("spawn", fluvial)));
		return new Keys(domain, prepared, base, evolution, fluvial, manifest);
	}

	private static ReadyEntry entry(String id, ArtifactFingerprint fluvial) {
		return new ReadyEntry(fluvial, digest(id + " coverage"), digest(id + " artifacts"), digest(id + " geometry"));
	}

	private static ArtifactFingerprint digest(String value) {
		return ArtifactFingerprint.hashUtf8(value);
	}

	private enum Stage {
		DOMAIN, PREPARED_INPUT, BASE_FLOW, EVOLUTION, FLUVIAL, MANIFEST
	}

	private record Edit(Key key, Stage firstStage, Consumer<FluvialErosionSettings> change) {
	}

	private record Keys(ArtifactFingerprint domain, ArtifactFingerprint preparedInput, ArtifactFingerprint baseFlow,
			ArtifactFingerprint evolution, ArtifactFingerprint fluvial, ArtifactFingerprint manifest) {
		private List<ArtifactFingerprint> ordered() {
			return List.of(this.domain, this.preparedInput, this.baseFlow, this.evolution, this.fluvial, this.manifest);
		}
	}
}
