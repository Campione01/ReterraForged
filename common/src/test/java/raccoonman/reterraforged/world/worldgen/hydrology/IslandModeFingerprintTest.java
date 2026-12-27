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
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * A prepared REALISTIC landscape is bound to the effective island mode and mushroom chance. The historical LEGACY
 * terrain projections keep the pins recorded at 8571e88, independent of the save codec's default mode.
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
	void historicalLegacyProjectionsSurviveTheNewDefault() {
		// The RTF default writes shoreDepth 16 since the shore slope; at 0 it keeps the values printed at 8571e88.
		assertFingerprints(previousDefault(), false,
			"3dd43cd5e64942d822a2e797725fc8b42491428840d7acb45fb65251f8ecf874",
			"21a8b57b7922c4e54bd6bc7da20df0e2b422e75b24d5479e6fd36578de26c017",
			"ba80075eadb3ac3ac8b9a767a096647588c032cd6fb0fbb2f09352d081a1fa9a");
		assertFingerprints(previousDefault(), true,
			"712b44827b2f7b75a8914b1a69e5cef035bed9b42855700037ab1c09d14ec75b",
			"bbc56b76c83e9855cdda170467220b8a7c5474ee1771148f85b632153f3ab202",
			"1918d8b0f42e647ca98b1aaea748cd2e0c1deb725de74ee9d9c4ced48f94cd4e");
		assertFingerprints(withoutShore(), false,
			"46445064d8bc63561aeaebf5ab6b39b4b46ac522bb50dd9ddc66723d15d8cf59",
			"dfc9cc4aa6b954a2056af357c3ee7b7e91d11ac0b4108744d76db092dbcafdaa",
			"723f448df0291fbed8697fa66ae788e1504f3352baf0369190338891b124aa09");
		assertFingerprints(withoutShore(), true,
			"acc26f60d04a9322ccdc45f02b86724e61bf4ecfaa860423cdb959bc0ad08d47",
			"a0b76f02505f44da8411337b76d78b819f32f1370f2e27ea9a12567c9b878a75",
			"6c8a1e40dea9989b6c684d0305263b6ad1cdaca83a6590b08a80484ac9388947");
		assertFingerprints(withUsages(Presets.makeLegacyDefault(), 0.4F, 0.4F), true,
			"b64cb6b1f85dc09e57fe2fe4497f6215faf4b40532c49347af9f58d39405dd15",
			"5a132018a3712f73fed89ceab9e0cfec6fbbd244e1c760217a13798920a2bacd",
			"746ca275aa1c8edbaba9be94d31e9ad5e5fcb97a1f0eef48fbf736dd493eb171");
		assertFingerprints(withUsages(Presets.makeLegacyHugeBiomes(), 0.902F, 0.945F), false,
			"2993d08b4e95f8e594da31bedf724dc03933a65cd6ea958527c8aa12f231564d",
			"6b1f224f5a29f95947a28346246ebaf57692ebfaffe7023db030a4f29f8d95bb",
			"0fcdf63c5f23f8849a48e1115a01bea94e9f1957009788f4679f1e09aaf69643");
	}

	private static Preset previousDefault() {
		Preset preset = withUsages(Presets.makeRTFDefault(), 0.4F, 0.4F);
		preset.world().properties.shoreDepth = 16;
		return preset;
	}

	private static Preset withoutShore() {
		Preset preset = previousDefault();
		preset.world().properties.shoreDepth = 0;
		return preset;
	}

	/** The mountain and volcano biome usage a preset had when its values were printed. */
	private static Preset withUsages(Preset preset, float mountains, float volcanoes) {
		preset.miscellaneous().mountainBiomeUsage = mountains;
		preset.miscellaneous().volcanoBiomeUsage = volcanoes;
		return preset;
	}

	private static void assertFingerprints(Preset preset, boolean archipelago, String... expected) {
		withPinnedSurface(preset).fluvialErosion().runoffProfile = FluvialRunoffProfile.LEGACY;
		preset.island().enableArchipelago = archipelago;
		Preset explicit = preset.copy();
		explicit.island().generationMode = IslandGenerationMode.LEGACY;
		explicit.island().mushroomIslandChance = IslandSettings.DEFAULT_MUSHROOM_ISLAND_CHANCE;
		assertEquals(IslandGenerationMode.ENHANCED, preset.island().generationMode);
		for (Preset arm : List.of(preset, explicit)) {
			assertEquals(expected[0], FluvialInputFingerprint.legacyFrom(arm, IslandGenerationMode.LEGACY).value());
			assertEquals(expected[1], IslandDomainFingerprint.legacyFrom(arm, IslandGenerationMode.LEGACY).value());
		}
		// The save codec now omits ENHANCED where the previous codec omitted LEGACY.
		assertEquals(expected[2], PresetFingerprints.whole(preset));
		assertEquals(expected[2], PresetFingerprints.forAdmission(preset));
		assertNotEquals(expected[2], PresetFingerprints.whole(explicit));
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

	/** Gives a built-in preset, never Vanilla-ish, the surface values it had when the hashes of whole presets were printed. */
	static Preset withPinnedSurface(Preset preset) {
		preset.miscellaneous().naturalSnowDecorator = preset.miscellaneous().smoothLayerDecorator = true;
		var erosion = preset.surface().erosion();
		erosion.rockSteepness = 0.65F;
		erosion.dirtSteepness = 0.475F;
		erosion.screeSteepness = 0.4F;
		return preset;
	}
}
