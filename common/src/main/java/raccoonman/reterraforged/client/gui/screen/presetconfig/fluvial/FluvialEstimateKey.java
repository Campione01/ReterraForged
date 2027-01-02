package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/**
 * What the full-mode estimate is computed from, so that only a change of it starts the estimate again: the seed, the terrain, the
 * quality, the landscape age, the runoff profile, the number of islands a sealed world computes, the time limit of a sealed world
 * that computes several, the policy, and the spawn island (the spawn rule, or the selected point). The other erosion settings and
 * rills do not change the forecast; the time limit does only where it can stop the islands after the first.
 */
public record FluvialEstimateKey(long seed, String inputFingerprint, @Nullable FluvialQuality quality, int landscapeAge,
	FluvialRunoffProfile runoffProfile, int islands, int budgetSeconds, FluvialWorldPolicy policy, SpawnType spawnType, int anchorX, int anchorZ) {

	/** Whether island 0 of a computed result for this seed and terrain holds both blocks. */
	@FunctionalInterface
	public interface SameIsland {
		boolean test(long seed, String inputFingerprint, int fromX, int fromZ, int toX, int toZ);
	}

	/**
	 * The key of a full-mode draft. A selected spawn that moved within island 0 of a result keeps {@code previous}, so the estimate
	 * is not run again for the same island; without such a result the point itself stands for its island.
	 */
	public static FluvialEstimateKey of(FluvialDraft draft, FluvialErosionSettings settings, SpawnType spawnType,
		@Nullable FluvialEstimateKey previous, SameIsland sameIsland) {
		// An exploration world's Start prepares the spawn island alone, whatever the number of islands.
		int islands = draft.policy() == FluvialWorldPolicy.FOLLOWS_EXPLORATION ? 1 : draft.islands();
		// A single island is never cut short, so only a sealed world with several islands depends on the time limit.
		int budgetSeconds = islands > 1 ? draft.timeBudgetSeconds() : 0;
		var key = new FluvialEstimateKey(draft.seed(), draft.estimateFingerprint(), settings.quality, settings.landscapeAge,
			settings.runoffProfile, islands, budgetSeconds, draft.policy(), spawnType, draft.anchorX(), draft.anchorZ());
		if (previous == null || key.equals(previous) || !draft.selectedSpawn()) {
			return key;
		}
		boolean moved = key.equals(new FluvialEstimateKey(previous.seed, previous.inputFingerprint, previous.quality, previous.landscapeAge,
			previous.runoffProfile, previous.islands, previous.budgetSeconds, previous.policy, previous.spawnType, key.anchorX, key.anchorZ));
		if (moved && sameIsland.test(key.seed, draft.inputFingerprint(), previous.anchorX, previous.anchorZ, key.anchorX, key.anchorZ)) {
			return previous;
		}
		return key;
	}
}
