package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * Loads the precomputed REALISTIC landscape of a level as an overlay. One source is installed per process
 * ({@link FluvialOverlaySources}); the Overworld of a persistent REALISTIC world asks it once per initialization.
 */
@FunctionalInterface
public interface FluvialOverlaySource {
	/**
	 * @return the level's overlay, never null
	 * @throws FluvialOverlayUnavailableException when the landscape is not installed, missing, corrupt or bound to another world
	 */
	FluvialOverlay load(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException;

	/**
	 * The overlay a level generates with, and what the level owns with it: the level closes the session when it closes. The world
	 * loader opens a landscape that follows exploration here; the default is {@link #load}, with nothing to close.
	 *
	 * @throws FluvialOverlayUnavailableException as {@link #load}
	 */
	default Loaded open(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
		return new Loaded(this.load(request), null);
	}

	/** An overlay, and the session its level closes when it closes, or null when there is none. */
	record Loaded(FluvialOverlay overlay, @Nullable AutoCloseable session) {
	}
}
