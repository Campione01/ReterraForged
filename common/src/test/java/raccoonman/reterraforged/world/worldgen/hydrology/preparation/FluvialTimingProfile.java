package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

/** Manual one-request profiler. The caller controls the JVM, warm-up, machine load and scratch cleanup. */
public final class FluvialTimingProfile {
	private static final int WORKERS = 16;
	private static final int DRIVER_SPACING = 64;
	private static final int HEAP_POLL_MILLIS = 25;
	private static final long MINIMUM_FREE_BYTES = 3L << 30;
	private static final String HEADER = "preset,seed,quality,workers,planned_islands,ready_islands,lattice_nodes,land_nodes,excluded_nodes,"
		+ "owned_nodes,driver_samples,terrain_samples,samples_per_second_per_worker,anchor_ms,domain_ms,lattice_ms,sampling_ms,solve_ms,"
		+ "stored_form_callback_ms,write_ms,verify_ms,manifest_ms,publication_ms,total_ms,peak_heap_bytes,stored_form_hashes,manifest_key";

	private FluvialTimingProfile() {
	}

	public static void main(String[] args) throws IOException, InterruptedException {
		if ((args.length != 5 && args.length != 6) || !("default".equals(args[1]) || "owner".equals(args[1]))) {
			throw new IllegalArgumentException("Usage: FluvialTimingProfile <owner-preset.json> <default|owner> <seed> <quality> <fresh-scratch> [workers]");
		}
		int workers = args.length == 6 ? Integer.parseInt(args[5]) : 16;
		if (workers < 1 || workers > 128) throw new IllegalArgumentException("workers must be between 1 and 128");
		String presetName = args[1];
		long seed = Long.parseLong(args[2]);
		FluvialQuality quality = FluvialQuality.valueOf(args[3].toUpperCase(Locale.ROOT));
		TestContexts.bootstrapMinecraft();
		Preset preset = "default".equals(presetName) ? Presets.makeRTFDefault() : readOwnerPreset(Path.of(args[0]));
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = quality;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), seed);
		var service = new FluvialPreparationService(freshScratch(Path.of(args[4])), workers);
		var progress = new ProgressTimes();
		FluvialPreparationResult result;
		long totalNanos;
		long peakBytes;
		try (var heap = new HeapPoller()) {
			heap.start();
			long started = System.nanoTime();
			result = service.prepare(request, () -> false, progress::record);
			totalNanos = System.nanoTime() - started;
			peakBytes = heap.sample();
		}
		String measured = row(presetName, seed, quality, workers, result, progress, totalNanos, peakBytes);
		System.out.println("FLUVIAL_TIMING_HEADER " + HEADER);
		System.out.println("FLUVIAL_TIMING_ROW " + measured);
	}

	private static Preset readOwnerPreset(Path ownerFile) throws IOException {
		try (var reader = Files.newBufferedReader(ownerFile)) {
			return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
	}

	private static Path freshScratch(Path requested) throws IOException {
		Path path = requested.toAbsolutePath().normalize();
		if (path.getParent() == null) throw new IOException("Use a fresh scratch directory, not a drive root: " + path);
		Path parent = path.getParent().toRealPath();
		long free = Files.getFileStore(parent).getUsableSpace();
		if (free <= MINIMUM_FREE_BYTES) throw new IOException("Timing needs more than 3 GiB free at " + parent + "; available bytes: " + free);
		return Files.createDirectory(parent.resolve(path.getFileName()));
	}

	private static String row(String presetName, long seed, FluvialQuality quality, int workers, FluvialPreparationResult result,
		ProgressTimes progress, long totalNanos, long peakBytes) {
		int ready = result.islands().size();
		int planned = progress.plannedIslands;
		if (planned != ready || ready != result.manifest().islandCount() || ready < 1) {
			throw new IllegalStateException("Cannot count sampling for skipped islands: planned=" + planned + ", READY=" + ready);
		}
		long latticeNodes = 0L, landNodes = 0L, excludedNodes = 0L, ownedNodes = 0L, driverSamples = 0L;
		long sampleMillis = 0L, solveMillis = 0L, writeMillis = 0L, verifyMillis = 0L;
		for (IslandReport report : result.islands()) {
			PreparationLattice lattice = report.lattice();
			latticeNodes += lattice.nodes();
			landNodes += report.landNodes();
			excludedNodes += report.excludedNodes();
			ownedNodes += report.ownedNodes();
			driverSamples += driverSamples(lattice);
			sampleMillis += report.sampleMillis();
			solveMillis += report.solveMillis();
			writeMillis += report.writeMillis();
			verifyMillis += report.verifyMillis();
		}
		long terrainSamples = latticeNodes + driverSamples;
		if (sampleMillis <= 0) throw new IllegalStateException("Sampling was below the IslandReport millisecond resolution");
		String rate = String.format(Locale.ROOT, "%.3f", 1000.0 * terrainSamples / sampleMillis / workers);
		String hashes = result.islands().stream().map(report -> report.storedFormHash().value()).collect(Collectors.joining(";"));
		// STORED_FORM is a subset of solve; its ending callback comes before the frozen core hashes the result.
		return csv(presetName, seed, quality, workers, planned, ready, latticeNodes, landNodes, excludedNodes, ownedNodes,
			driverSamples, terrainSamples, rate, progress.millis(Stage.ANCHOR, 1), progress.millis(Stage.DOMAIN, 1),
			progress.millis(Stage.LATTICE, ready + 1), sampleMillis, solveMillis, progress.millis(Stage.STORED_FORM, ready),
			writeMillis, verifyMillis, progress.millis(Stage.MANIFEST, 1), millis(progress.publicationNanos), millis(totalNanos),
			peakBytes, hashes, result.manifestKey().fingerprint().value());
	}

	private static long driverSamples(PreparationLattice lattice) {
		long width = ((long) lattice.maxX() - lattice.originX()) / DRIVER_SPACING + 1;
		long height = ((long) lattice.maxZ() - lattice.originZ()) / DRIVER_SPACING + 1;
		return width * height;
	}

	private static String millis(long nanos) {
		return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0);
	}

	private static String csv(Object... values) {
		return Arrays.stream(values).map(Object::toString).collect(Collectors.joining(","));
	}

	private static final class ProgressTimes {
		private final EnumMap<Stage, Interval> intervals = new EnumMap<>(Stage.class);
		private long publicationNanos;
		private int plannedIslands;

		private ProgressTimes() {
			for (Stage stage : new Stage[] {Stage.ANCHOR, Stage.DOMAIN, Stage.LATTICE, Stage.STORED_FORM, Stage.MANIFEST}) {
				this.intervals.put(stage, new Interval());
			}
		}

		private void record(FluvialPreparationProgress event) {
			if (event.stage() == Stage.READY) {
				this.publicationNanos = System.nanoTime() - this.intervals.get(Stage.MANIFEST).ended;
				this.plannedIslands = event.islandCount();
				return;
			}
			if (event.stageProgress() != 0.0 && event.stageProgress() != 1.0) return;
			Interval interval = this.intervals.get(event.stage());
			if (interval == null) return;
			if (event.stageProgress() == 0.0) interval.begin(System.nanoTime());
			else interval.end(System.nanoTime());
		}

		private String millis(Stage stage, int expected) {
			Interval interval = this.intervals.get(stage);
			if (interval.open || interval.count != expected) {
				throw new IllegalStateException("Expected " + expected + " complete " + stage + " intervals, got " + interval.count);
			}
			return FluvialTimingProfile.millis(interval.nanos);
		}
	}

	private static final class Interval {
		private boolean open;
		private long started;
		private long ended;
		private long nanos;
		private int count;

		private void begin(long now) {
			if (this.open) throw new IllegalStateException("Progress interval started twice");
			this.open = true;
			this.started = now;
		}

		private void end(long now) {
			if (!this.open) throw new IllegalStateException("Progress interval ended without a start");
			this.open = false;
			this.ended = now;
			this.nanos += now - this.started;
			this.count++;
		}
	}

	/** Used-heap samples, not an allocation peak guarantee; allocations between polls can be missed. */
	private static final class HeapPoller implements AutoCloseable {
		private final MemoryMXBean heap = ManagementFactory.getMemoryMXBean();
		private final AtomicLong peak = new AtomicLong();
		private final Thread thread = new Thread(this::poll, "RTF-Fluvial-Timing-Heap");

		private void start() {
			this.thread.setDaemon(true);
			this.thread.setPriority(Thread.NORM_PRIORITY - 1);
			this.sample();
			this.thread.start();
		}

		private long sample() {
			return this.peak.accumulateAndGet(this.heap.getHeapMemoryUsage().getUsed(), Math::max);
		}

		private void poll() {
			try {
				while (true) {
					Thread.sleep(HEAP_POLL_MILLIS);
					this.sample();
				}
			} catch (InterruptedException stopped) {
				Thread.currentThread().interrupt();
			}
		}

		@Override
		public void close() throws InterruptedException {
			this.thread.interrupt();
			this.thread.join();
		}
	}
}
