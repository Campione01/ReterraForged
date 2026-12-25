package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * A prepared REALISTIC landscape is bound to the effective island mode and mushroom chance. The historical LEGACY terrain
 * projections keep their pins for explicit storage migration, while current identities include the complete filter identity.
 */
class IslandModeFingerprintTest {
	static final List<Function<Preset, String>> FINGERPRINTS = List.of(
		preset -> FluvialInputFingerprint.from(preset).value(),
		preset -> IslandDomainFingerprint.from(preset).value(),
		PresetFingerprints::whole
	);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theModeAndTheMushroomChanceChangeEveryFingerprint() {
		Preset legacy = Presets.makeRTFDefault();
		legacy.island().enableArchipelago = true;
		legacy.island().generationMode = IslandGenerationMode.LEGACY;
		Preset enhanced = legacy.copy();
		enhanced.island().generationMode = IslandGenerationMode.ENHANCED;
		Preset moreMushrooms = enhanced.copy();
		moreMushrooms.island().mushroomIslandChance = 0.3F;
		Preset fewerMushrooms = enhanced.copy();
		fewerMushrooms.island().mushroomIslandChance = 0.0F;
		for (Function<Preset, String> fingerprint : FINGERPRINTS) {
			assertNotEquals(fingerprint.apply(legacy), fingerprint.apply(enhanced));
			assertNotEquals(fingerprint.apply(enhanced), fingerprint.apply(moreMushrooms));
			assertNotEquals(fingerprint.apply(moreMushrooms), fingerprint.apply(fewerMushrooms));
			assertNotEquals(fingerprint.apply(enhanced), fingerprint.apply(fewerMushrooms));
		}
	}

	@Test
	void eachArchipelagoShapeInputInvalidatesTheDomainAndPreparedLandscape() {
		Preset base = Presets.makeRTFDefault();
		base.island().enableArchipelago = true;
		base.island().generationMode = IslandGenerationMode.ENHANCED;
		assertShapeChange(base, "enableArchipelago", p -> p.island().enableArchipelago = false);
		assertShapeChange(base, "islandDensity", p -> p.island().islandDensity *= 0.9F);
		assertShapeChange(base, "islandSize", p -> p.island().islandSize += 16);
		assertShapeChange(base, "islandHeight", p -> p.island().islandHeight *= 0.9F);
		assertShapeChange(base, "islandBaseScale", p -> p.island().islandBaseScale *= 0.9F);
		assertShapeChange(base, "islandVerticalScale", p -> p.island().islandVerticalScale *= 0.9F);
		assertShapeChange(base, "islandHorizontalScale", p -> p.island().islandHorizontalScale *= 0.9F);
		assertShapeChange(base, "mountainChance", p -> p.island().mountainChance *= 0.9F);
		assertShapeChange(base, "volcanoChance", p -> p.island().volcanoChance *= 0.9F);
		assertShapeChange(base, "offshoreDepth", p -> p.island().offshoreDepth *= 0.9F);
		assertShapeChange(base, "beachWidth", p -> p.island().beachWidth *= 0.9F);
		assertShapeChange(base, "beachCoverage", p -> p.island().beachCoverage *= 0.9F);
		assertShapeChange(base, "shallowOcean", p -> p.world().controlPoints.shallowOcean += 0.01F);
		assertShapeChange(base, "coast", p -> p.world().controlPoints.coast -= 0.01F);
	}

	private static void assertShapeChange(Preset base, String field, java.util.function.Consumer<Preset> edit) {
		Preset changed = base.copy();
		edit.accept(changed);
		for (var fingerprint : FINGERPRINTS) {
			assertNotEquals(fingerprint.apply(base), fingerprint.apply(changed), field);
			assertEquals(fingerprint.apply(changed), fingerprint.apply(changed.copy()), field + " after copy");
		}
	}

	@Test
	void filterChangesInvalidateCurrentIdentitiesButPreserveTheHistoricalProjection() {
		Preset preset = previousDefault();
		var currentInput = FluvialInputFingerprint.from(preset);
		var currentDomain = IslandDomainFingerprint.from(preset);
		var legacyInput = FluvialInputFingerprint.legacyFrom(preset, IslandGenerationMode.LEGACY);
		var legacyDomain = IslandDomainFingerprint.legacyFrom(preset, IslandGenerationMode.LEGACY);
		Preset phacelle = preset.copy();
		phacelle.filters().erosion.scale += 0.1F;
		Preset smoothing = preset.copy();
		smoothing.filters().smoothing.iterations++;
		for (Preset changed : List.of(phacelle, smoothing)) {
			assertNotEquals(currentInput, FluvialInputFingerprint.from(changed));
			assertNotEquals(currentDomain, IslandDomainFingerprint.from(changed));
			assertEquals(legacyInput, FluvialInputFingerprint.legacyFrom(changed, IslandGenerationMode.LEGACY));
			assertEquals(legacyDomain, IslandDomainFingerprint.legacyFrom(changed, IslandGenerationMode.LEGACY));
		}
	}

	@Test
	void historicalLegacyProjectionsSurviveTheNewDefault() {
		// The RTF default writes shoreDepth 16 since the shore slope; at 0 it keeps the values printed at 8571e88.
		assertFingerprints(previousDefault(), false,
			"3dd43cd5e64942d822a2e797725fc8b42491428840d7acb45fb65251f8ecf874",
			"21a8b57b7922c4e54bd6bc7da20df0e2b422e75b24d5479e6fd36578de26c017");
		assertFingerprints(previousDefault(), true,
			"712b44827b2f7b75a8914b1a69e5cef035bed9b42855700037ab1c09d14ec75b",
			"bbc56b76c83e9855cdda170467220b8a7c5474ee1771148f85b632153f3ab202");
		assertFingerprints(withoutShore(Presets.makeRTFDefault()), false,
			"46445064d8bc63561aeaebf5ab6b39b4b46ac522bb50dd9ddc66723d15d8cf59",
			"dfc9cc4aa6b954a2056af357c3ee7b7e91d11ac0b4108744d76db092dbcafdaa");
		assertFingerprints(withoutShore(Presets.makeRTFDefault()), true,
			"acc26f60d04a9322ccdc45f02b86724e61bf4ecfaa860423cdb959bc0ad08d47",
			"a0b76f02505f44da8411337b76d78b819f32f1370f2e27ea9a12567c9b878a75");
		assertFingerprints(Presets.makeLegacyDefault(), true,
			"b64cb6b1f85dc09e57fe2fe4497f6215faf4b40532c49347af9f58d39405dd15",
			"5a132018a3712f73fed89ceab9e0cfec6fbbd244e1c760217a13798920a2bacd");
		assertFingerprints(Presets.makeLegacyHugeBiomes(), false,
			"2993d08b4e95f8e594da31bedf724dc03933a65cd6ea958527c8aa12f231564d",
			"6b1f224f5a29f95947a28346246ebaf57692ebfaffe7023db030a4f29f8d95bb");
	}

	private static Preset previousDefault() {
		Preset preset = Presets.makeRTFDefault();
		preset.world().properties.shoreDepth = 16;
		return preset;
	}

	private static Preset withoutShore(Preset preset) {
		preset.world().properties.shoreDepth = 0;
		return preset;
	}

	private static void assertFingerprints(Preset preset, boolean archipelago, String... expected) {
		preset.island().enableArchipelago = archipelago;
		Preset explicit = preset.copy();
		explicit.island().generationMode = IslandGenerationMode.LEGACY;
		explicit.island().mushroomIslandChance = IslandSettings.DEFAULT_MUSHROOM_ISLAND_CHANCE;
		assertEquals(IslandGenerationMode.ENHANCED, preset.island().generationMode);
		for (Preset arm : List.of(preset, explicit)) {
			assertEquals(expected[0], FluvialInputFingerprint.legacyFrom(arm, IslandGenerationMode.LEGACY).value());
			assertEquals(expected[1], IslandDomainFingerprint.legacyFrom(arm, IslandGenerationMode.LEGACY).value());
		}
		// The complete preset remains part of the editor identity, while historical terrain projections stay stable.
		assertNotEquals(PresetFingerprints.whole(preset), PresetFingerprints.whole(explicit));
		if (archipelago) {
			assertNotEquals(FluvialInputFingerprint.from(explicit), FluvialInputFingerprint.from(preset));
			assertNotEquals(IslandDomainFingerprint.from(explicit), IslandDomainFingerprint.from(preset));
			assertNotEquals(FluvialInputFingerprint.legacyFrom(preset), FluvialInputFingerprint.from(preset));
			assertNotEquals(IslandDomainFingerprint.legacyFrom(preset), IslandDomainFingerprint.from(preset));
		} else {
			assertEquals(FluvialInputFingerprint.from(explicit), FluvialInputFingerprint.from(preset));
			assertEquals(IslandDomainFingerprint.from(explicit), IslandDomainFingerprint.from(preset));
		}
	}
}
