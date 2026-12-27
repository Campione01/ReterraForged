package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.Objects;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/**
 * The identity of a computed REALISTIC result: its manifest and what it was computed for, including the number of islands it was
 * asked for and the world policy it was prepared by. Preview frames report the content hash.
 */
public record FluvialResultIdentity(String manifestKey, String contentHash, long seed, String inputFingerprint, String settingsFingerprint, int islands,
	FluvialWorldPolicy policy, boolean fastMode, boolean rillsEnabled, int timeBudgetSeconds, String filterFingerprint) {
	/** @deprecated An identity without a filter cannot match a draft from the editor. */
	@Deprecated
	public FluvialResultIdentity(String manifestKey, String contentHash, long seed, String inputFingerprint, String settingsFingerprint,
		int islands, FluvialWorldPolicy policy, boolean fastMode, boolean rillsEnabled, int timeBudgetSeconds) {
		this(manifestKey, contentHash, seed, inputFingerprint, settingsFingerprint, islands, policy, fastMode, rillsEnabled, timeBudgetSeconds, "");
	}

	public FluvialResultIdentity(String manifestKey, String contentHash, long seed, String inputFingerprint, String settingsFingerprint,
		int islands, FluvialWorldPolicy policy) {
		this(manifestKey, contentHash, seed, inputFingerprint, settingsFingerprint, islands, policy, false, false, 0);
	}

	public FluvialResultIdentity(String manifestKey, String contentHash, long seed, String inputFingerprint, String settingsFingerprint) {
		this(manifestKey, contentHash, seed, inputFingerprint, settingsFingerprint, 1);
	}

	public FluvialResultIdentity(String manifestKey, String contentHash, long seed, String inputFingerprint, String settingsFingerprint, int islands) {
		this(manifestKey, contentHash, seed, inputFingerprint, settingsFingerprint, islands, FluvialWorldPolicy.FOLLOWS_EXPLORATION);
	}

	public FluvialResultIdentity {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(filterFingerprint, "filterFingerprint");
		if (manifestKey == null || manifestKey.isBlank() || contentHash == null || contentHash.isBlank() || inputFingerprint == null || inputFingerprint.isBlank()
			|| settingsFingerprint == null || settingsFingerprint.isBlank() || contentHash.equals(FluvialPreviewCoordinator.NO_OVERLAY) || islands < 1 || timeBudgetSeconds < 0) {
			throw new IllegalArgumentException("Invalid fluvial result identity");
		}
	}
}
