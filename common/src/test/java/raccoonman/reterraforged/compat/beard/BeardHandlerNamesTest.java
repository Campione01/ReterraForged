package raccoonman.reterraforged.compat.beard;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.compat.beard.BeardReach.Source;

class BeardHandlerNamesTest {
	@ParameterizedTest
	@CsvSource({
		"LITHOSTITCHED, wrapOperation, overrideTerrainAdaptation, lithostitched$overrideTerrainAdaptation, lithostitche$overrideTerrainAdaptation",
		"GOLEM_DUNGEONS, wrapOperation, golemdungeons$add, golemdungeons$add, golemdungeon$golemdungeons$add",
		"IRONS_SPELLBOOKS, handler, irons_spellbooks$injectCustomTerrainAdaptation, irons_spellbooks$injectCustomTerrainAdaptation, ironsspellbo$irons_spellbooks$injectCustomTerrainAdaptation",
		"MOOGS_STRUCTURES, wrapMethod, moogs_structures_calculateDensity, moogs_structures$calculateDensity, moogsstructu$moogs_structures_calculateDensity",
		"YUNGSAPI, handler, yungsapi_calculateDensity, yungsapi$calculateDensity, yungsapi$calculateDensity",
		"ROADWEAVER, handler, roadweaver$addRoadDensity, roadweaver$addRoadDensity, roadweaver$addRoadDensity"
	})
	void onlyTheWholeHandlerMatches(Source source, String injector, String original, String decorated, String cleaned) {
		String front = injector + "$zza000$";
		String bridge = "$mixinextras$bridge$17";
		assertTrue(source.matches(front + original));
		assertTrue(source.matches(front + decorated));
		assertTrue(source.matches(front + cleaned));
		assertTrue(source.matches(front + decorated + bridge));
		assertFalse(source.matches(front + "anotherHandler"));
		assertFalse(source.matches(front + "extra$" + original));
		assertFalse(source.matches(front + "anotherHandler" + bridge));
	}
}
