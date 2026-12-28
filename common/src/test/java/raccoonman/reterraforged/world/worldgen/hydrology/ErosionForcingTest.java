package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;

/** Production solves with forcing B additive 0.85; forcing A is the class defaults and has an identity of its own. */
class ErosionForcingTest {
	@Test
	void productionIsBAdditive085AndTheClassDefaultsStayA() {
		assertSame(ErosionForcing.B_ADDITIVE_085, ErosionForcing.PRODUCTION);
		ErosionParameters production = ErosionForcing.PRODUCTION.apply(ErosionParameters.builder()).build();
		assertEquals(0.85, production.upliftFactor);
		assertEquals(20, production.upliftSteps);
		assertEquals(true, production.upliftAdditive);
		ErosionParameters defaults = ErosionParameters.builder().build();
		assertEquals(1.0, defaults.upliftFactor);
		assertEquals(0, defaults.upliftSteps);
		assertEquals(false, defaults.upliftAdditive);
		assertEquals(defaults.asMap(), ErosionForcing.A.apply(ErosionParameters.builder()).build().asMap(), "forcing A is the class defaults");
	}

	// The review's M1 and m-d: the forcing and everything that carries it to a solve or names it in an identity hold no state
	// of the process; every static field of these classes and their nested classes is a final constant of an immutable type.
	@Test
	void theForcingIsNoStateOfTheProcess() throws ClassNotFoundException {
		Class<?> backends = Class.forName("raccoonman.reterraforged.world.worldgen.hydrology.preparation.SolveBackends");
		List<Class<?>> classes = List.of(ErosionForcing.class, backends, FluvialPreparationRequest.class, LandmassPreparation.class,
			FluvialInputFingerprint.class, CanonicalSettingsFingerprint.class, ErosionParameters.class, ChannelNetwork.Parameters.class, ReadParameters.class,
			PublicSettings.class);
		List<String> mutable = new ArrayList<>();
		int checked = 0;
		for (Class<?> type : classes) {
			for (Class<?> c : withNested(type)) {
				for (Field field : c.getDeclaredFields()) {
					if (!Modifier.isStatic(field.getModifiers())) {
						if (c.isEnum() && !Modifier.isFinal(field.getModifiers())) mutable.add(c.getName() + "." + field.getName() + " (an enum constant's field)");
						continue;
					}
					checked++;
					Class<?> t = field.getType();
					boolean constant = t.isPrimitive() || t == String.class || t.isEnum() || t == c && c.isRecord()
						|| field.isSynthetic() && field.getName().equals("$VALUES") && c.isEnum();
					if (!Modifier.isFinal(field.getModifiers()) || !constant) mutable.add(c.getName() + "." + field.getName() + " (" + t.getTypeName() + ")");
				}
			}
		}
		assertTrue(checked > 50, "the classes hold their constants: " + checked);
		assertTrue(mutable.isEmpty(), "state that code could switch for the whole process: " + mutable);
	}


	@Test
	void onlyNormalizedNonProductionSettingsChangeEitherFingerprint() {
		var settings = FluvialErosionSettings.makeDefault();
		var defaults = ErosionOverrides.of(Map.of("sediment", " TRUE ", "alluviumMax", "3.00", "captureBudget", "05", "stepReport", "False"));
		var noSediment = ErosionOverrides.of(Map.of("sediment", "false"));
		var noCaptures = ErosionOverrides.of(Map.of("captureBudget", "0"));
		var input = new LinkedHashMap<String, String>();
		input.put("sediment", "FALSE");
		input.put("alluviumMax", "3");
		input.put("captureBudget", "00");
		var both = ErosionOverrides.of(input);
		input.clear();
		assertEquals(List.of("captureBudget", "sediment"), new ArrayList<>(both.values().keySet()));
		assertEquals(Map.of("captureBudget", "0", "sediment", "false"), both.values());
		for (var forcing : ErosionForcing.values()) {
			assertEquals(CanonicalSettingsFingerprint.of(settings, forcing), CanonicalSettingsFingerprint.of(settings, forcing, defaults));
			assertEquals(FluvialInputFingerprint.settings(settings, forcing), FluvialInputFingerprint.settings(settings, forcing, defaults));
			Set<ArtifactFingerprint> canonical = new HashSet<>(), legacy = new HashSet<>();
			for (var options : List.of(defaults, noSediment, noCaptures, both)) {
				canonical.add(CanonicalSettingsFingerprint.of(settings, forcing, options));
				legacy.add(FluvialInputFingerprint.settings(settings, forcing, options));
			}
			assertEquals(4, canonical.size(), "the world identities distinguish 5b and 5e controls");
			assertEquals(4, legacy.size(), "the legacy identities distinguish 5b and 5e controls");
		}
	}

	private static List<Class<?>> withNested(Class<?> type) {
		List<Class<?>> all = new ArrayList<>(List.of(type));
		for (Class<?> nested : type.getDeclaredClasses()) all.addAll(withNested(nested));
		return all;
	}

	@Test
	void productionIdentityIncludesRound6SettingsAndAControlForcingHasItsOwn() {
		FluvialErosionSettings settings = FluvialErosionSettings.makeDefault();
		// Producer 28 ends at deltas, 29 at plants, 30 at pool lips. The order is part of the seal.
		String rules = "round6=30/100/100/100/100\n\nrunoffProfile=climate-redistributed-v1"
			+ "\nstrata={\"hardRate\":0.55,\"weakRetreat\":true,\"sideCut\":\"SECTION\",\"naturalCourses\":true,\"naturalReceivers\":true,\"riverDeltas\":true";
		assertEquals(identity(settings, rules + "}"), CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION));
		String pieces = ",\"widths\":true,\"dryPath\":true,\"floors\":true,\"fans\":true,\"starts\":true,\"types\":true,\"bends\":true"
			+ ",\"levees\":true,\"creeks\":true,\"lakes\":true,\"mouths\":true,\"surface\":true,\"gorges\":true,\"sides\":true,\"plants\":true";
		assertEquals(identity(settings, rules + pieces + "}"), CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION));
		var pools = identity(settings, rules + pieces + ",\"poolLips\":true}");
		assertEquals(pools, CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION));
		var plan = identity(settings, rules + pieces + ",\"poolLips\":true,\"middleBars\":true,\"bayGrass\":true,\"longArms\":true,\"shortRims\":true}");
		assertEquals(plan, CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION));
		var finer = identity(settings, rules + pieces + ",\"poolLips\":true,\"middleBars\":true,\"bayGrass\":true,\"longArms\":true,\"shortRims\":true"
			+ ",\"guidedJoins\":true,\"headHollows\":true,\"riffleFronts\":true,\"looseBanks\":true,\"lakeRidges\":true,\"variedBars\":true}");
		assertEquals(finer, CanonicalSettingsFingerprint.of(settings));
		assertNotEquals(plan, finer);
		assertNotEquals(pools, plan);
		assertEquals(CanonicalSettingsFingerprint.of(settings), CanonicalSettingsFingerprint.of(settings, ErosionForcing.PRODUCTION));
		assertNotEquals(CanonicalSettingsFingerprint.of(settings), CanonicalSettingsFingerprint.of(settings, ErosionForcing.A));
		assertEquals(FluvialInputFingerprint.settings(settings), FluvialInputFingerprint.settings(settings, ErosionForcing.PRODUCTION));
		assertNotEquals(FluvialInputFingerprint.settings(settings), FluvialInputFingerprint.settings(settings, ErosionForcing.A));
	}

	private static ArtifactFingerprint identity(FluvialErosionSettings settings, String suffix) {
		byte[] settingsSuffix = suffix.getBytes(StandardCharsets.UTF_8);
		var bytes = ByteBuffer.allocate(40 + settingsSuffix.length);
		bytes.putInt(0x52544653).putInt(CanonicalSettingsFingerprint.VERSION).putInt(FluvialInputFingerprint.PUBLIC_PARAMETERS_VERSION);
		bytes.putDouble(settings.erosionStrength).putDouble(settings.valleyWidth).putDouble(settings.lakeAmount).putInt(settings.evolutionSeed);
		return ArtifactFingerprint.hash(bytes.put(settingsSuffix).array());
	}
}
