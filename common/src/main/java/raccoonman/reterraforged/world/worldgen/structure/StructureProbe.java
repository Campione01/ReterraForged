package raccoonman.reterraforged.world.worldgen.structure;

/**
 * Compatibility entry points for addons compiled against the former probe scope.
 * Structure queries now use the same tile-backed path as other base-column queries.
 */
@Deprecated
public final class StructureProbe {
	private StructureProbe() {
	}

	public static void enter() {
	}

	public static void exit() {
	}

	public static boolean bypass(Object randomState, int cellCountXZ, int minBlockX, int minBlockZ) {
		return false;
	}
}
