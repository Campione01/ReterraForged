package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.jetbrains.annotations.Nullable;

/** An opt-in snapshot of the idle gate. The normal server path does not collect log observations. */
final class IdleGateLog {
	static final boolean ENABLED = Boolean.getBoolean("reterraforged.idleGateLog");
	private static final long INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);

	record Sample(ClientFrameTelemetry.FrameDiagnostics frame, int admittedWorkers, int workerCap,
		IdleGenerationGate.Reason reason) { }

	private final Consumer<Sample> sink;
	private boolean logged;
	private long lastLog;

	IdleGateLog(Consumer<Sample> sink) {
		this.sink = sink;
	}

	static @Nullable IdleGateLog create() {
		return ENABLED ? new IdleGateLog(sample -> {
			var frame = sample.frame();
			LogManager.getLogger("ReTerraForged").info(
				"REALISTIC idle gate baselineP95Us={} baselineP99Us={} currentP95Us={} currentP99Us={} admittedWorkers={} workerCap={} state={} reason={}",
				frame.baselineP95(), frame.baselineP99(), frame.currentP95(), frame.currentP99(),
				sample.admittedWorkers(), sample.workerCap(), frame.state(), sample.reason());
		}) : null;
	}

	static void log(@Nullable IdleGateLog log, long now, Supplier<Sample> reading) {
		if (log == null || log.logged && now - log.lastLog < INTERVAL_NANOS) return;
		log.logged = true;
		log.lastLog = now;
		log.sink.accept(reading.get());
	}
}
