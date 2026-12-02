package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import org.jetbrains.annotations.Nullable;

/**
 * The process-wide {@link FluvialOverlaySource}: the world loader ({@link WorldFluvialRepositoryLoader#standard()}) unless a test
 * installed another. Nothing installs anything at mod start; the loader class is created on the first REALISTIC bind (holder idiom),
 * so with REALISTIC off no class of this seam is loaded.
 */
public final class FluvialOverlaySources {
	/** A source that has nothing to deliver. Only tests install it: the process default is the world loader, so players never see this reason. */
	public static final FluvialOverlaySource NOT_INSTALLED = request -> {
		throw new FluvialOverlayUnavailableException(FluvialOverlayUnavailableException.Reason.NOT_INSTALLED,
			"this build has no loader for precomputed REALISTIC landscapes");
	};
	private static volatile FluvialOverlaySource installed;

	private static final class Default {
		static final FluvialOverlaySource LOADER = WorldFluvialRepositoryLoader.standard();
	}

	private FluvialOverlaySources() {
	}

	/** The source a REALISTIC Overworld asks: the one a test installed, otherwise the world loader. */
	public static FluvialOverlaySource current() {
		FluvialOverlaySource source = installed;
		return source != null ? source : Default.LOADER;
	}

	/**
	 * For tests: installs a source and returns the one it replaces, null when the default was in effect; installing null puts the
	 * default back.
	 */
	@Nullable
	public static synchronized FluvialOverlaySource install(@Nullable FluvialOverlaySource source) {
		FluvialOverlaySource previous = installed;
		installed = source;
		return previous;
	}
}
