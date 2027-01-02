package raccoonman.reterraforged.world.worldgen.hydrology.current;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** The channel negotiated with each client determines which bits it can read. */
public final class CurrentOptions {
	public static final int DRIFT = 1, TRACES = 2, STEPS = 4, LEGACY = DRIFT | TRACES | STEPS;
	public static final int SWIMMERS = 8, QUIET = 16, ALL = LEGACY | SWIMMERS | QUIET;

	private CurrentOptions() {}

	public static int server(@Nullable Preset preset, boolean boats, boolean traces, boolean steps) {
		if (preset == null || !CurrentHooks.hasCurrents(preset)) return 0;
		int options = (boats ? DRIFT : 0) | (traces ? TRACES : 0) | (steps ? STEPS : 0);
		if (preset.flowPushesSwimmers()) options |= SWIMMERS;
		if (traces && preset.quietFlowParticles()) options |= QUIET;
		return options;
	}

	public static int client(int options, boolean legacy, boolean extended) {
		if (extended && (options & ~LEGACY) != 0) return options;
		return legacy ? options & LEGACY : 0;
	}
}
