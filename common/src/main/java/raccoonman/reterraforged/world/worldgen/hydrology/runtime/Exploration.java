package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Objects;
import java.util.function.Supplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;

/**
 * How a world explores its landmasses: where they are kept, at which quality they are computed, and how much of the machine a
 * computation may take.
 * <p>
 * The quality is the player's: {@code settings} is read whenever a computation starts, so a change affects every landmass not
 * yet computed and no other. It either names a quality or follows {@code presetQuality}, the quality of the world's preset.
 * The settings also hold the pause and the two background worker limits; a limit of 0 there leaves the choice to this record.
 *
 * @param settings the player's settings as they are now; called from any thread, must not block
 * @param concurrency landmasses computed at one time
 * @param waitingWorkers workers of a computation someone waits for
 * @param busyWorkers workers of a background computation while the game is busy, unless the settings say
 * @param idleWorkers workers of a background computation while the game is idle, unless the settings say
 */
public record Exploration(LandmassKeeper keeper, Supplier<LandmassWorldSettings> settings, FluvialQuality presetQuality, int concurrency, int waitingWorkers,
	int busyWorkers, int idleWorkers) {
	public Exploration {
		Objects.requireNonNull(keeper, "keeper");
		Objects.requireNonNull(settings, "settings");
		Objects.requireNonNull(presetQuality, "presetQuality");
		if (concurrency < 1 || waitingWorkers < 1 || busyWorkers < 1 || idleWorkers < 1) {
			throw new IllegalArgumentException("At least one landmass is computed at a time, by at least one worker");
		}
	}

	/**
	 * Nothing outlives the session, the settings are the defaults, the quality BALANCED. The workers: twelve for a computation
	 * someone waits for, four for background work while the game is busy and eight while it is idle, each within what the
	 * machine has.
	 */
	public static Exploration inMemory(int concurrency) {
		int processors = Runtime.getRuntime().availableProcessors();
		return new Exploration(LandmassKeeper.inMemory(), LandmassWorldSettings::defaults, FluvialQuality.BALANCED, concurrency, Math.clamp(processors - 4, 1, 12),
			Math.clamp(processors / 4, 1, 4), Math.clamp(processors / 2, 1, 8));
	}

	/**
	 * The world's store keeps the landmasses and holds the player's settings; one landmass is computed at a time.
	 *
	 * @param presetQuality the quality of the world's preset, which the exploration quality follows unless the player chose one
	 * @param cacheTiles decoded raster tiles each opened landmass may hold
	 */
	public static Exploration stored(LandmassStore store, FluvialQuality presetQuality, int cacheTiles) {
		Exploration defaults = inMemory(1);
		return new Exploration(new StoredLandmassKeeper(store, cacheTiles), store::settings, presetQuality, 1, defaults.waitingWorkers, defaults.busyWorkers,
			defaults.idleWorkers);
	}

	public Exploration withKeeper(LandmassKeeper keeper) {
		return new Exploration(keeper, this.settings, this.presetQuality, this.concurrency, this.waitingWorkers, this.busyWorkers, this.idleWorkers);
	}

	public Exploration withSettings(Supplier<LandmassWorldSettings> settings) {
		return new Exploration(this.keeper, settings, this.presetQuality, this.concurrency, this.waitingWorkers, this.busyWorkers, this.idleWorkers);
	}

	public Exploration withPresetQuality(FluvialQuality presetQuality) {
		return new Exploration(this.keeper, this.settings, presetQuality, this.concurrency, this.waitingWorkers, this.busyWorkers, this.idleWorkers);
	}

	public Exploration withConcurrency(int concurrency) {
		return new Exploration(this.keeper, this.settings, this.presetQuality, concurrency, this.waitingWorkers, this.busyWorkers, this.idleWorkers);
	}

	public Exploration withWorkers(int waitingWorkers, int busyWorkers, int idleWorkers) {
		return new Exploration(this.keeper, this.settings, this.presetQuality, this.concurrency, waitingWorkers, busyWorkers, idleWorkers);
	}

	/** The node budget a computation starting now gets. */
	public int nodeBudget() {
		return this.settings.get().nodeBudget(this.presetQuality);
	}

	int busyWorkersNow() {
		int chosen = this.settings.get().busyWorkers();
		return chosen > 0 ? chosen : this.busyWorkers;
	}

	int idleWorkersNow() {
		int chosen = this.settings.get().idleWorkers();
		return chosen > 0 ? chosen : this.idleWorkers;
	}
}
