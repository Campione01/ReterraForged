package raccoonman.reterraforged.server.hydrology;

import net.minecraft.commands.CommandSourceStack;
import raccoonman.reterraforged.server.ExplorationHooks;

/** The same authority for Brigadier and the play connection. */
public final class HydrologyPermissions {
	private HydrologyPermissions() {
	}

	public static boolean canControl(CommandSourceStack source) {
		return ExplorationHooks.hydrologyCanControl(source);
	}

	static boolean canControlIntegrated(boolean owner, boolean local, boolean listed, boolean levelTwo) {
		return ExplorationHooks.canControlIntegrated(owner, local, listed, levelTwo);
	}
}
