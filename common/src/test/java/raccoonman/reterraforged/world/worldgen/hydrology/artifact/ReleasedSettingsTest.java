package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;

class ReleasedSettingsTest {
	/** Kept with the world's policy or with each landmass, as in 0.0.9. */
	private static final Set<String> KEPT_ELSEWHERE = Set.of("worldPolicy", "quality", "maximumComputedIslands", "fastMode");

	/** A setting added later is named in the identity of 0.0.9 too, but only where it is not at the value that release had. */
	@Test
	void aWorldOfTheReleaseNoticesEveryChangedSetting() throws Exception {
		for (Field field : FluvialErosionSettings.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers())) continue;
			var changed = FluvialErosionSettings.makeDefault();
			field.set(changed, other(field, field.get(changed)));
			assertEquals(!KEPT_ELSEWHERE.contains(field.getName()), !released(changed).equals(released(FluvialErosionSettings.makeDefault())), field.getName());
		}
	}

	/** Taken from the classes of 0.0.9, with every setting off its default. */
	@Test
	void theIdentityOfTheReleaseHoldsEverySettingInItsPlace() {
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
		assertEquals("d97d83d6220e8f04c453167d707f0a8eff9d3b655c08b6a9039441a56ec85f5e", released(settings).value());
	}

	private static ArtifactFingerprint released(FluvialErosionSettings settings) {
		return CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION);
	}

	private static Object other(Field field, Object value) {
		return switch (value) {
			case Double number -> number + 0.25;
			case Integer number -> number + 1;
			case Boolean on -> !on;
			case Enum<?> named -> {
				var all = named.getDeclaringClass().getEnumConstants();
				yield all[(named.ordinal() + 1) % all.length];
			}
			default -> throw new IllegalArgumentException("Give this test another value for " + field.getName());
		};
	}
}
