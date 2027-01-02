package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine;

class ReleasedSettingsTest {
	/** Kept with the world's policy or with each landmass, as in 0.0.9. */
	private static final Set<String> KEPT_ELSEWHERE = Set.of("worldPolicy", "quality", "maximumComputedIslands", "fastMode", "exploreInFull");
	private static final String FINER_RIVERS = "83e02897e5f68bc60f50840a1723c537bfe72a0dadf7874c8ed399ecddcabfb0";
	/** Per producer of a release its identity of {@link #everySettingOffItsDefault}, in the field order of that release. */
	private static final Map<Integer, String> IDENTITIES = Map.of(
		StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION, "d97d83d6220e8f04c453167d707f0a8eff9d3b655c08b6a9039441a56ec85f5e",
		StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION, "dd4902571f5305f42db4dc61511a97c2268ad932ab81bc57f6b178f30dd89e14",
		StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, "b4bda86325ca5ff3f9ad3fdef8e27c97164c857bee5e115653c329d9624db01d",
		StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, "b4bda86325ca5ff3f9ad3fdef8e27c97164c857bee5e115653c329d9624db01d",
		StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, "11dfd816e6d86c7dbf88be83b520c58bd19609f2c15027d3236d1c0fcbd2cc51",
		StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, "28c1b9d6b6951cae7101d853db3c11ac9af057e9e04437442f7221b4232534ba",
		StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, "d798326ee677ee6e7a97d40858936ec38ede948b4a2c9f853c1c61f6c0b07aa2",
		StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, FINER_RIVERS,
		StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, FINER_RIVERS,
		StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, FINER_RIVERS);

	/** A setting added later is named in the identity of a release too, but only where it is not at the value that release had. */
	@Test
	void aWorldOfAReleaseNoticesEveryChangedSetting() throws Exception {
		for (int release : IDENTITIES.keySet()) {
			for (Field field : FluvialErosionSettings.class.getDeclaredFields()) {
				if (Modifier.isStatic(field.getModifiers())) continue;
				var changed = FluvialErosionSettings.makeDefault();
				field.set(changed, other(field, field.get(changed)));
				assertEquals(!KEPT_ELSEWHERE.contains(field.getName()), !released(release, changed).equals(released(release, FluvialErosionSettings.makeDefault())),
					field.getName() + " in worlds of producer " + release);
			}
		}
	}

	@Test
	void theIdentityOfAReleaseHoldsEverySettingInItsPlace() {
		IDENTITIES.forEach((release, identity) -> assertEquals(identity, released(release, everySettingOffItsDefault()).value(), "producer " + release));
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void waterfallsKeepTheReleasedShapingBytesAndOnlyTheWriterFollowsLiveSwitches() {
		for (var settings : new FluvialErosionSettings[] { FluvialErosionSettings.makeDefault(), everySettingOffItsDefault() }) {
			for (var profile : FluvialRunoffProfile.values()) {
				settings.runoffProfile = profile;
				var previous = released(StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, settings);
				assertEquals(previous, released(StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, settings));
				try (var ignored = RiverLine.open()) {
					assertEquals(previous, released(StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, settings));
					assertEquals(previous, released(StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, settings));
					assertEquals(previous, released(StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, settings));
					var writer = released(StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, settings);
					assertNotEquals(previous, writer);
					assertEquals(CanonicalSettingsFingerprint.of(settings), writer);
				}
			}
		}
	}

	@Test
	void finerRiversAndLaterWritersStillRefuseInvalidShapingSettings() {
		var invalid = FluvialErosionSettings.makeDefault();
		invalid.erosionStrength = Math.nextUp(FluvialErosionSettings.STRENGTH_MAX);
		for (int producer : new int[] { StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION }) {
			assertThrows(IllegalArgumentException.class, () -> released(producer, invalid));
		}
	}

	@Test
	void poolEndsKeepTheShapingBytesOfTheReleasedWriter() {
		for (var settings : new FluvialErosionSettings[] { FluvialErosionSettings.makeDefault(), everySettingOffItsDefault() }) {
			for (var profile : FluvialRunoffProfile.values()) {
				settings.runoffProfile = profile;
				assertEquals(ReleasedSettingsFingerprint.ofPoolLips(settings), released(StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, settings));
			}
		}
	}

	@Test
	void compactFilesKeepTheShapingBytesOfRiverDeltas() {
		for (var settings : new FluvialErosionSettings[] { FluvialErosionSettings.makeDefault(), everySettingOffItsDefault() }) {
			for (var profile : FluvialRunoffProfile.values()) {
				settings.runoffProfile = profile;
				assertEquals(released(StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, settings),
					released(StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, settings));
			}
		}
	}

	private static FluvialErosionSettings everySettingOffItsDefault() {
		var settings = FluvialErosionSettings.makeDefault();
		settings.erosionStrength = 0.75;
		settings.valleyWidth = 1.25;
		settings.lakeAmount = 1.5;
		settings.evolutionSeed = 7;
		settings.landscapeAge = 60;
		settings.sedimentTicks = 110;
		settings.meanderTicks = 120;
		settings.historyTicks = 150;
		settings.densityTicks = 130;
		return settings;
	}

	private static ArtifactFingerprint released(int producer, FluvialErosionSettings settings) {
		return CanonicalSettingsFingerprint.ofWorld(settings, producer);
	}

	private static Object other(Field field, Object value) {
		return switch (value) {
			case Double number -> field.getName().equals("erosionStrength") ? number - 0.25 : number + 0.25;
			case Integer number -> number + (field.getName().equals("landscapeAge") ? FluvialErosionSettings.LANDSCAPE_AGE_STEP : 1);
			case Boolean on -> !on;
			case Enum<?> named -> {
				var all = named.getDeclaringClass().getEnumConstants();
				yield all[(named.ordinal() + 1) % all.length];
			}
			default -> throw new IllegalArgumentException("Give this test another value for " + field.getName());
		};
	}
}
