package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

// The estimate starts again only for what changes its forecast, and a spawn moved within its island is the same estimate.
class FluvialEstimateKeyTest {
	private static final long SEED = 42L;
	private static final String TERRAIN = "terrain-a";
	private static final FluvialEstimateKey.SameIsland NO_RESULT = (seed, input, fromX, fromZ, toX, toZ) -> false;

	private static FluvialDraft draft(long seed, String terrain, String settings, int islands, FluvialWorldPolicy policy, boolean rills, int budget) {
		return new FluvialDraft(seed, terrain, settings, 0, 0, false, islands, policy, false, rills, budget);
	}

	private static FluvialDraft selected(int x, int z) {
		return new FluvialDraft(SEED, TERRAIN, "settings", x, z, true, 1, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, false, 0);
	}

	private static FluvialEstimateKey key(FluvialDraft draft, Consumer<FluvialErosionSettings> edit, SpawnType spawn) {
		var settings = FluvialErosionSettings.makeDefault();
		edit.accept(settings);
		return FluvialEstimateKey.of(draft, settings, spawn, null, NO_RESULT);
	}

	private static FluvialEstimateKey key(FluvialDraft draft) {
		return key(draft, settings -> {}, SpawnType.CONTINENT_CENTER);
	}

	@Test
	void settingsTheForecastDoesNotReadKeepTheKey() {
		var base = key(draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0));
		assertEquals(base, key(draft(SEED, TERRAIN, "other erosion strength", 4, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0),
			settings -> settings.erosionStrength = settings.erosionStrength + 0.25D, SpawnType.CONTINENT_CENTER), "erosion strength");
		assertEquals(base, key(draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, true, 0)), "rills");
	}

	@Test
	void theTimeLimitOfASealedWorldWithSeveralIslandsChangesTheKey() {
		var unlimited = key(draft(SEED, TERRAIN, "settings", 3, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0));
		var thirty = key(draft(SEED, TERRAIN, "settings", 3, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 30));
		assertNotEquals(unlimited, thirty, "a new limit makes the shown forecast stale");
		assertEquals(30, thirty.budgetSeconds());
		assertEquals(thirty, key(draft(SEED, TERRAIN, "other settings", 3, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, true, 30)),
			"the same limit keeps the key");
	}

	@Test
	void theTimeLimitDoesNotChangeAForecastItCannotShorten() {
		var single = key(draft(SEED, TERRAIN, "settings", 1, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0));
		assertEquals(single, key(draft(SEED, TERRAIN, "settings", 1, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 1800)), "one island");
		var exploration = key(draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, 0));
		assertEquals(exploration, key(draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, 1800)),
			"an exploration world prepares its spawn island alone");
		assertEquals(0, exploration.budgetSeconds());
	}

	@Test
	void everyInputOfTheForecastChangesTheKey() {
		var draft = draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0);
		var base = key(draft);
		List<FluvialEstimateKey> changed = new ArrayList<>();
		changed.add(key(draft(SEED + 1, TERRAIN, "settings", 4, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0)));
		changed.add(key(draft(SEED, "terrain-b", "settings", 4, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0)));
		changed.add(key(draft(SEED, TERRAIN, "settings", 5, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, 0)));
		changed.add(key(draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, 0)));
		changed.add(key(draft, settings -> settings.quality = settings.quality == FluvialQuality.DRAFT ? FluvialQuality.DETAILED : FluvialQuality.DRAFT,
			SpawnType.CONTINENT_CENTER));
		changed.add(key(draft, settings -> settings.landscapeAge = settings.landscapeAge + FluvialErosionSettings.LANDSCAPE_AGE_STEP,
			SpawnType.CONTINENT_CENTER));
		changed.add(key(draft, settings -> settings.runoffProfile = settings.runoffProfile == FluvialRunoffProfile.LEGACY
			? FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1 : FluvialRunoffProfile.LEGACY, SpawnType.CONTINENT_CENTER));
		changed.add(key(draft, settings -> {}, SpawnType.ISLANDS));
		for (FluvialEstimateKey other : changed) {
			assertNotEquals(base, other, other.toString());
		}
	}

	@Test
	void anExplorationWorldEstimatesItsSpawnIslandWhateverTheNumberOfIslands() {
		var four = key(draft(SEED, TERRAIN, "settings", 4, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, 0));
		var nine = key(draft(SEED, TERRAIN, "settings", 9, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, 0));
		assertEquals(four, nine);
		assertEquals(1, four.islands());
	}

	@Test
	void aSpawnMovedWithinTheResultsIslandKeepsTheKey() {
		var settings = FluvialErosionSettings.makeDefault();
		var first = FluvialEstimateKey.of(selected(100, 200), settings, SpawnType.USER_SELECTED, null, NO_RESULT);
		FluvialEstimateKey.SameIsland island = (seed, input, fromX, fromZ, toX, toZ) -> seed == SEED && input.equals(TERRAIN)
			&& fromX < 1_000 && toX < 1_000;
		assertSame(first, FluvialEstimateKey.of(selected(300, -50), settings, SpawnType.USER_SELECTED, first, island),
			"another point of the same island");
		var elsewhere = FluvialEstimateKey.of(selected(5_000, 200), settings, SpawnType.USER_SELECTED, first, island);
		assertNotEquals(first, elsewhere, "a point on another island");
		assertEquals(5_000, elsewhere.anchorX());
		assertNotEquals(first, FluvialEstimateKey.of(selected(300, -50), settings, SpawnType.USER_SELECTED, first, NO_RESULT),
			"without a result the point stands for its island");
	}

	@Test
	void anIslandCheckNeverHidesAnotherChange() {
		var settings = FluvialErosionSettings.makeDefault();
		var first = FluvialEstimateKey.of(selected(100, 200), settings, SpawnType.USER_SELECTED, null, NO_RESULT);
		FluvialEstimateKey.SameIsland always = (seed, input, fromX, fromZ, toX, toZ) -> true;
		var older = FluvialErosionSettings.makeDefault();
		older.landscapeAge = older.landscapeAge + FluvialErosionSettings.LANDSCAPE_AGE_STEP;
		var aged = FluvialEstimateKey.of(selected(300, -50), older, SpawnType.USER_SELECTED, first, always);
		assertNotEquals(first, aged, "the age changed with the move");
		assertEquals(300, aged.anchorX());
	}
}
