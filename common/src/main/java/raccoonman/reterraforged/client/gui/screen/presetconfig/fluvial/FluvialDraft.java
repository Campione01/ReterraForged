package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.Objects;

import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/**
 * What a REALISTIC result must have been computed for to be current (PIPELINE-SPEC 4.6): the 64-bit world seed, the input and
 * settings fingerprints, the active filter, the number of islands to compute, the world policy, and the spawn anchor, which only has to lie on island 0
 * of the result. The number of islands is not part of the settings fingerprint (a world's landmasses do not depend on it), but a
 * result computed for another number holds other islands. Nor is the policy, but Start prepares by it: an exploration world's
 * result holds the spawn island and defers its neighbours, a sealed world's holds every island, so a result of one policy is not
 * the other's.
 */
public record FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ,
	SpawnType spawnType, int islands, FluvialWorldPolicy policy, boolean fastMode, boolean rillsEnabled, int timeBudgetSeconds,
	String filterFingerprint, String estimateFingerprint) {
	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ,
		SpawnType spawnType, int islands, FluvialWorldPolicy policy, boolean fastMode, boolean rillsEnabled, int timeBudgetSeconds, String filterFingerprint) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, spawnType, islands, policy, fastMode, rillsEnabled,
			timeBudgetSeconds, filterFingerprint, inputFingerprint);
	}

	/** @deprecated A draft without a filter cannot match a result from the editor. */
	@Deprecated
	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ,
		SpawnType spawnType, int islands, FluvialWorldPolicy policy, boolean fastMode, boolean rillsEnabled, int timeBudgetSeconds) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, spawnType, islands, policy, fastMode, rillsEnabled, timeBudgetSeconds, "");
	}

	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ,
		boolean selectedSpawn, int islands, FluvialWorldPolicy policy, boolean fastMode, boolean rillsEnabled, int timeBudgetSeconds) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, selectedSpawn ? SpawnType.USER_SELECTED : SpawnType.WORLD_ORIGIN,
			islands, policy, fastMode, rillsEnabled, timeBudgetSeconds);
	}

	public boolean selectedSpawn() { return this.spawnType == SpawnType.USER_SELECTED; }

	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ,
		boolean selectedSpawn, int islands, FluvialWorldPolicy policy) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, selectedSpawn, islands, policy, false, false, 0);
	}

	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, false);
	}

	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ, boolean selectedSpawn) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, selectedSpawn, 1);
	}

	public FluvialDraft(long seed, String inputFingerprint, String settingsFingerprint, int anchorX, int anchorZ, boolean selectedSpawn, int islands) {
		this(seed, inputFingerprint, settingsFingerprint, anchorX, anchorZ, selectedSpawn, islands, FluvialWorldPolicy.FOLLOWS_EXPLORATION);
	}

	public FluvialDraft {
		Objects.requireNonNull(spawnType, "spawnType");
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(filterFingerprint, "filterFingerprint");
		if (inputFingerprint == null || inputFingerprint.isBlank() || settingsFingerprint == null || settingsFingerprint.isBlank()) {
			throw new IllegalArgumentException("A fluvial draft needs both fingerprints");
		}
		if (islands < 1) {
			throw new IllegalArgumentException("A fluvial draft computes at least one island");
		}
		if (timeBudgetSeconds < 0) throw new IllegalArgumentException("Negative preparation budget");
	}

	public FluvialDraft withTimeBudgetSeconds(int seconds) {
		if (seconds == this.timeBudgetSeconds) return this;
		return new FluvialDraft(this.seed, this.inputFingerprint, this.settingsFingerprint, this.anchorX, this.anchorZ,
			this.spawnType, this.islands, this.policy, this.fastMode, this.rillsEnabled, seconds, this.filterFingerprint, this.estimateFingerprint);
	}

	/** The memory check accounts for the filter's working set separately through placement. */
	public FluvialDraft forEstimate() {
		if (this.filterFingerprint.isEmpty()) return this;
		return new FluvialDraft(this.seed, this.estimateFingerprint, this.settingsFingerprint, this.anchorX, this.anchorZ,
			this.spawnType, this.islands, this.policy, this.fastMode, this.rillsEnabled, this.timeBudgetSeconds, "");
	}

	public boolean sameIdentity(FluvialResultIdentity identity) {
		return identity.seed() == this.seed && identity.inputFingerprint().equals(this.inputFingerprint) && identity.settingsFingerprint().equals(this.settingsFingerprint)
			&& identity.filterFingerprint().equals(this.filterFingerprint)
			&& identity.islands() == this.islands && identity.policy() == this.policy
			&& identity.fastMode() == this.fastMode && identity.rillsEnabled() == this.rillsEnabled
			&& identity.timeBudgetSeconds() == this.timeBudgetSeconds;
	}
}
