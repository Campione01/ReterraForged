package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;

final class SpawnPreparationLog implements Consumer<FluvialPreparationProgress> {
	private static final long INTERVAL_MILLIS = 30_000L;
	private final Consumer<String> log;
	private long lastMillis;
	private int percent;

	SpawnPreparationLog() {
		this(LogManager.getLogger("ReTerraForged")::info);
	}

	SpawnPreparationLog(Consumer<String> log) {
		this.log = log;
	}

	@Override
	public void accept(FluvialPreparationProgress progress) {
		long elapsed = progress.elapsedMillis();
		if (elapsed - this.lastMillis < INTERVAL_MILLIS || progress.totalProgress() == 1.0) return;
		this.lastMillis = elapsed;
		this.percent = Math.max(this.percent, (int) (progress.totalProgress() * 100));
		this.log.accept("Preparing the REALISTIC spawn island: " + this.percent + " % after " + elapsed / 1000 + " seconds");
	}
}
