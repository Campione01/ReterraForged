package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.sun.management.OperatingSystemMXBean;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StageTimer;

/**
 * Manual Stage K preparation profile, following FluvialTimingProfile's request and report path.
 * Run each preset/quality/worker combination in a fresh JVM, with the same arguments on baseline and candidate.
 * This class never forks a JVM, starts a client, changes process priority, or exports a world bundle.
 */
public final class FluvialStageKProfile {
	private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Method CORE_CPU_PROFILE = coreCpuProfileMethod();
	private static final int HEAP_POLL_MILLIS = 25;
	private static final long MINIMUM_FREE_BYTES = 3L << 30;
	private static final String USAGE = "FluvialStageKProfile <fresh-output-dir> <owner-preset.json|default> "
		+ "<DRAFT|BALANCED|DETAILED> <4|8|16> <repetitions:2+> [expected-stored-hashes-comma-separated]";
	private static final List<String> NOTES = List.of(
		"One invocation is one preset/quality/worker count. Launch a fresh JVM per combination; the harness does not spawn processes.",
		"Owner JSON uses seed 42; default uses seed 0. Named quality nodeBudget() is used unchanged, not a new point-budget API.",
		"Run 1 is the first preparation after Minecraft bootstrap and JFR setup, not JVM-startup or OS-cold-cache timing. Later runs are warm preparations with fresh stores, no forced GC, and no result/store reuse.",
		"prepare_total measures service.prepare only, including its coordinator/worker shutdown. Setup, JFR start/stop/parse, report writing and store deletion are outside that interval.",
		"Process CPU is the OS process counter delta, in nanosecond units with OS-dependent quantization. It includes terminated workers, GC, JIT, JFR and profiling overhead, not just owned worker CPU. Short intervals can report zero. This is not a live-thread sum.",
		"GC count/time deltas are collector MXBean counter differences; collection time has millisecond resolution. Concurrent collector work and collector counters are not equivalent to stop-the-world pause time. Negative counters are reported as unavailable.",
		"Heap peak is the maximum observed MemoryMXBean used-heap value at 25 ms polls and callback boundaries. Short peaks can be missed; heap occupancy is not allocated bytes.",
		"JFR ExecutionSample is statistical, not an exact CPU timer. ObjectAllocationSample weight sums are weighted allocation estimates, not exact allocated bytes or live heap. Events cover all JVM threads. No samples is not evidence of no work/allocation.",
		"JFR event attribution uses event start time and Instant callback bounds, aligned approximately to monotonic wall timing. Preparation and core intervals overlap; never add their totals together. An allocation sample weight may represent allocations before its timestamp.",
		"Callback windows run from the first fraction 0 to fraction 1; duplicate fraction 0 callbacks do not restart a window. Explicit gap windows retain work between callbacks. Core erosion ends before final routing/settling; that work is in its following gap.",
		"Core stored-form callback excludes HydrologyResult content hashing; its tail gap includes that hash. Preparation STORED_FORM and SERIALIZING are different windows. Core 8_timing subtimers are wall-only upstream measurements, not extra CPU intervals or additive to the outer scopes.",
		"Optional StageTimer profiling shadow adds measured process-CPU counter deltas for the existing core substage labels. Use the identical shadow first on the classpath for baseline and candidate; never package it in the mod. Counter deltas include GC, JIT, JFR and instrumentation, have OS quantization, and are not allocation-sample shares. Without the helper the CPU map is null, not zero.",
		"The test-only SolveControl wrapper reconstructs HydrologyInput without copying its arrays. Its repeated node-kind validation is timed as harness_input_validation and remains included in prepare_total and IslandReport.solveMillis.",
		"Read-only input topology counts and statistics copying happen after timed core solve, in harness_post_solve_inspection; this overhead remains included in prepare_total and IslandReport.solveMillis. Effective OUTSIDE includes input LAND converted to OUTSIDE on the lattice border.",
		"Area is summed final-lattice bounding-box area: (width-1)*(height-1)*spacing^2, not unique land area or union area across islands. Owned-node area is a separate nodes*spacing^2 proxy. Rates divide these by complete preparation wall time.",
		"No serial fraction or hardware speed guarantee is computed. Any later Amdahl fit or ideal-scaling lower bound is an inference dependent on its model, not a hardware guarantee.",
		"Hash expectations are optional full SHA-256 values supplied by the caller; there are no old-core golden pins. Every run reports actual stored-form hashes and manifest identity and must agree with the first run.",
		"The caller owns QUIET, serial execution, JVM heap, process priority, source/build identity and reference acceptance. Reported measurements alone do not establish those gates.");

	private FluvialStageKProfile() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length == 1 && args[0].equals("--help")) {
			System.out.println(USAGE);
			NOTES.forEach(System.out::println);
			return;
		}
		Options options = Options.parse(args);
		if (!FlightRecorder.isAvailable()) throw new IllegalStateException("The running JDK must include jdk.jfr");
		Meters meters = new Meters();
		TestContexts.bootstrapMinecraft();
		Preset preset = readPreset(options);
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = options.quality();
		if (preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType) != 1) {
			throw new IllegalArgumentException("Stage K reference inputs must select one island; the harness will not alter island settings");
		}
		Path output = freshOutput(options.output());
		writeJson(output.resolve("profile-metadata.json"), metadata(options, output));
		List<String> reference = null;
		String referenceManifest = null;
		for (int run = 1; run <= options.repetitions(); run++) {
			RunIdentity identity = profile(options, preset, output, run, meters);
			if (reference != null && (!reference.equals(identity.hashes()) || !referenceManifest.equals(identity.manifest()))) {
				throw new AssertionError("Cold/warm result identity mismatch; actual hashes retained in run report " + run);
			}
			if (!options.expectedHashes().isEmpty() && !options.expectedHashes().equals(identity.hashes())) {
				throw new AssertionError("Caller-supplied hash expectation mismatch; actual hashes retained in run report " + run);
			}
			reference = identity.hashes();
			referenceManifest = identity.manifest();
		}
		var complete = new JsonObject();
		complete.addProperty("status", "complete");
		complete.addProperty("repetitions", options.repetitions());
		complete.addProperty("coldWarmIdentityMatch", true);
		complete.addProperty("callerExpectationProvided", !options.expectedHashes().isEmpty());
		complete.add("actualStoredFormHashes", JSON.toJsonTree(reference));
		complete.addProperty("manifest", referenceManifest);
		writeJson(output.resolve("complete.json"), complete);
	}

	private static RunIdentity profile(Options options, Preset preset, Path output, int run, Meters meters) throws Exception {
		requireSpace(output);
		String label = String.format(Locale.ROOT, "run-%02d-%s", run, run == 1 ? "cold" : "warm");
		Path scratch = Files.createDirectory(output.resolve(label + "-store"));
		Path recordingPath = output.resolve(label + ".jfr");
		var report = new JsonObject();
		report.addProperty("run", run);
		report.addProperty("temperature", run == 1 ? "cold-first-preparation" : "warm-fresh-store");
		report.addProperty("quality", options.quality().name());
		report.addProperty("nodeBudget", options.quality().nodeBudget());
		report.addProperty("workers", options.workers());
		report.addProperty("seed", options.seed());
		var ranges = new ArrayList<Range>();
		var coreStats = new JsonArray();
		try {
			var request = new FluvialPreparationRequest(preset.copy(), TestContexts.noise(preset), options.seed());
			var store = new HydrologyArtifactStore(scratch, ArtifactLimits.PREVIEW,
				HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
			try (var heap = new HeapPoller(); var recording = recording(label, recordingPath)) {
				var stages = new Timeline("preparation_callback", ranges, meters, heap);
				var service = new FluvialPreparationService(store, options.workers(), FluvialStageKProfile::availableHeap,
					input -> solve(input, stages.island, ranges, coreStats, meters, heap));
				recording.start();
				heap.start();
				Snapshot start = meters.snapshot();
				stages.start(start);
				FluvialPreparationResult result;
				Snapshot end;
				try {
					result = service.prepare(request, () -> Thread.currentThread().isInterrupted(), event -> {
						stages.island = event.islandIndex();
						if (event.stage() != Stage.READY) stages.progress(event.stage().name(), event.stageProgress());
					});
				} finally {
					end = meters.snapshot();
					stages.finish(end);
					ranges.add(new Range("total", "prepare_total", 0, start, end));
					report.addProperty("sampledPeakHeapBytes", heap.sample());
					recording.stop();
				}
				List<String> hashes = summarizeResult(result, report, end.wallNanos() - start.wallNanos());
				report.addProperty("status", "prepared");
				report.addProperty("jfrFile", recordingPath.getFileName().toString());
				report.add("coreStatistics", coreStats);
				JfrSummary samples = summarizeRecording(recordingPath, ranges);
				report.add("jfr", samples.json());
				report.add("intervals", rangesJson(ranges, samples));
				report.addProperty("storeCleanupReceipt", label + "-cleanup.json");
				writeJson(output.resolve(label + ".json"), report);
				System.out.printf(Locale.ROOT, "STAGE_K run=%d quality=%s workers=%d wall_ms=%.3f cpu_ms=%.3f hashes=%s%n",
					run, options.quality(), options.workers(), (end.wallNanos() - start.wallNanos()) / 1e6,
					(end.cpuNanos() - start.cpuNanos()) / 1e6, String.join(",", hashes));
				return new RunIdentity(hashes, result.manifestKey().fingerprint().value());
			}
		} catch (Exception | Error failure) {
			report.addProperty("status", "failed");
			report.addProperty("failure", failure.toString());
			report.add("coreStatistics", coreStats);
			report.add("intervals", rangesJson(ranges, null));
			try {
				writeJson(output.resolve(label + "-failure.json"), report);
			} catch (IOException reportFailure) {
				failure.addSuppressed(reportFailure);
			}
			throw failure;
		} finally {
			discardStore(output, scratch);
			var cleanup = new JsonObject();
			cleanup.addProperty("store", scratch.toString());
			cleanup.addProperty("deletedAndAbsenceVerified", true);
			writeJson(output.resolve(label + "-cleanup.json"), cleanup);
		}
	}

	private static HydrologyResult solve(HydrologyInput input, int island, List<Range> ranges, JsonArray statistics,
		Meters meters, HeapPoller heap) {
		var stages = new Timeline("core_callback", ranges, meters, heap);
		stages.island = island;
		SolveControl control = new SolveControl() {
			@Override
			public boolean cancelled() {
				return input.control.cancelled();
			}

			@Override
			public void progress(String stage, double fraction) {
				stages.progress(stage, fraction);
				input.control.progress(stage, fraction);
			}
		};
		Snapshot wrapping = meters.snapshot();
		HydrologyInput wrapped = new HydrologyInput(input.originX, input.originZ, input.spacing, input.width, input.height,
			input.seaLevel, input.baseElevation, input.nodeKind, input.owned, input.erodibility, input.rain,
			input.erosion, input.network, input.read, control, input.threadFactory);
		Snapshot start = meters.snapshot();
		ranges.add(new Range("harness", "harness_input_validation", island, wrapping, start));
		stages.start(start);
		HydrologyResult result;
		try {
			result = HydrologySolver.solve(wrapped);
		} finally {
			Snapshot end = meters.snapshot();
			stages.finish(end);
			ranges.add(new Range("core_total", "solve_including_content_hash", island, start, end));
		}
		Snapshot inspection = meters.snapshot();
		var stats = new JsonObject();
		stats.addProperty("island", island);
		stats.addProperty("contentHash", result.contentHash);
		stats.addProperty("empty", result.empty);
		stats.add("statistics", JSON.toJsonTree(result.statistics));
		stats.add("coreSubstageProcessCpuSeconds", consumeCoreCpuProfile());
		stats.add("inputTopology", inputTopology(input));
		statistics.add(stats);
		ranges.add(new Range("harness", "harness_post_solve_inspection", island, inspection, meters.snapshot()));
		return result;
	}

	private static Method coreCpuProfileMethod() {
		try {
			return StageTimer.class.getMethod("consumeProfileCpuSeconds");
		} catch (NoSuchMethodException absent) {
			return null;
		}
	}

	static JsonElement consumeCoreCpuProfile() {
		if (CORE_CPU_PROFILE == null) return JsonNull.INSTANCE;
		try {
			return JSON.toJsonTree(CORE_CPU_PROFILE.invoke(null));
		} catch (ReflectiveOperationException failure) {
			throw new IllegalStateException("StageTimer profiling shadow CPU extraction failed", failure);
		}
	}

	static JsonObject inputTopology(HydrologyInput input) {
		long outside = 0, borderLand = 0, effectiveLand = 0, touchingLand = 0;
		for (int z = 0; z < input.height; z++) {
			for (int x = 0; x < input.width; x++) {
				byte kind = input.nodeKind[z * input.width + x];
				boolean border = x == 0 || z == 0 || x == input.width - 1 || z == input.height - 1;
				if (kind == HydrologyInput.OUTSIDE || (kind == HydrologyInput.LAND && border)) {
					outside++;
					if (kind == HydrologyInput.LAND) borderLand++;
				} else if (kind == HydrologyInput.LAND) {
					effectiveLand++;
					boolean touches = false;
					for (int dz = -1; dz <= 1 && !touches; dz++) {
						for (int dx = -1; dx <= 1 && !touches; dx++) {
							if (dx == 0 && dz == 0) continue;
							int xx = x + dx, zz = z + dz;
							byte neighbor = input.nodeKind[zz * input.width + xx];
							boolean neighborBorder = xx == 0 || zz == 0 || xx == input.width - 1 || zz == input.height - 1;
							touches = neighbor == HydrologyInput.OUTSIDE || (neighbor == HydrologyInput.LAND && neighborBorder);
						}
					}
					if (touches) touchingLand++;
				}
			}
		}
		var counts = new JsonObject();
		counts.addProperty("effectiveOutsideNodes", outside);
		counts.addProperty("borderLandConvertedToOutsideNodes", borderLand);
		counts.addProperty("effectiveLandNodes", effectiveLand);
		counts.addProperty("effectiveLand8AdjacentToOutsideNodes", touchingLand);
		counts.addProperty("noEffectiveLandOutside8Contact", touchingLand == 0);
		return counts;
	}

	private static Recording recording(String name, Path destination) throws IOException {
		var recording = new Recording();
		recording.setName("RTF-Stage-K-" + name);
		recording.setToDisk(true);
		recording.setDestination(destination);
		recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(20)).withStackTrace();
		recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(20)).withStackTrace();
		recording.enable("jdk.ObjectAllocationSample").with("throttle", "150/s").withStackTrace();
		recording.enable("jdk.GarbageCollection").withThreshold(Duration.ZERO);
		recording.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
		recording.enable("jdk.GCHeapSummary");
		return recording;
	}

	private static List<String> summarizeResult(FluvialPreparationResult result, JsonObject out, long nanos) {
		if (result.islands().size() != result.manifest().islandCount() || result.islands().isEmpty()) {
			throw new IllegalStateException("READY result and manifest island counts differ or are empty");
		}
		var hashes = new ArrayList<String>();
		var islands = new JsonArray();
		long nodes = 0, land = 0, owned = 0;
		double area = 0, ownedArea = 0;
		for (IslandReport report : result.islands()) {
			PreparationLattice lattice = report.lattice();
			hashes.add(report.storedFormHash().value());
			nodes += lattice.nodes();
			land += report.landNodes();
			owned += report.ownedNodes();
			area += (double) (lattice.width() - 1) * (lattice.height() - 1) * lattice.spacing() * lattice.spacing();
			ownedArea += (double) report.ownedNodes() * lattice.spacing() * lattice.spacing();
			islands.add(JSON.toJsonTree(report));
		}
		out.addProperty("consideredIslands", result.consideredIslandCount());
		out.addProperty("readyIslands", result.islands().size());
		out.addProperty("manifest", result.manifestKey().fingerprint().value());
		out.add("actualStoredFormHashes", JSON.toJsonTree(hashes));
		out.add("islands", islands);
		out.add("skippedCandidates", JSON.toJsonTree(result.skippedCandidates()));
		out.addProperty("latticeNodes", nodes);
		out.addProperty("landNodes", land);
		out.addProperty("ownedNodes", owned);
		out.addProperty("summedLatticeAreaBlocksSquared", area);
		out.addProperty("summedLatticeAreaBlocksSquaredPerSecond", area * 1e9 / nanos);
		out.addProperty("ownedNodeAreaProxyBlocksSquared", ownedArea);
		out.addProperty("ownedNodeAreaProxyBlocksSquaredPerSecond", ownedArea * 1e9 / nanos);
		out.addProperty("latticeNodesPerSecond", nodes * 1e9 / nanos);
		return List.copyOf(hashes);
	}

	private static JfrSummary summarizeRecording(Path path, List<Range> ranges) throws IOException {
		var summary = new JfrSummary(ranges.size());
		Range total = ranges.stream().filter(range -> range.scope().equals("total")).findFirst().orElseThrow();
		try (var recording = new RecordingFile(path)) {
			while (recording.hasMoreEvents()) {
				RecordedEvent event = recording.readEvent();
				String type = event.getEventType().getName();
				summary.recordedEvents.merge(type, 1L, Long::sum);
				if (!total.contains(event.getStartTime())) continue;
				boolean allocation = type.equals("jdk.ObjectAllocationSample");
				boolean execution = type.equals("jdk.ExecutionSample") || type.equals("jdk.NativeMethodSample");
				long weight = allocation ? event.getLong("weight") : 0;
				if (allocation) {
					summary.allocationSamples++;
					summary.allocationWeight += weight;
				}
				if (execution) {
					summary.executionSamples++;
					if (event.getStackTrace() != null && !event.getStackTrace().getFrames().isEmpty()) {
						RecordedFrame frame = event.getStackTrace().getFrames().getFirst();
						String method = frame.getMethod().getType().getName() + "." + frame.getMethod().getName();
						summary.executionTopFrames.merge(method, 1L, Long::sum);
					}
				}
				if (type.equals("jdk.GarbageCollection")) {
					summary.gcEvents++;
					summary.gcDurationNanos += event.getDuration().toNanos();
					summary.gcSumOfPausesNanos += event.getDuration("sumOfPauses").toNanos();
				}
				if (!allocation && !execution) continue;
				for (int i = 0; i < ranges.size(); i++) {
					if (!ranges.get(i).contains(event.getStartTime())) continue;
					if (allocation) {
						summary.intervalAllocationSamples[i]++;
						summary.intervalAllocationWeight[i] += weight;
					}
					if (execution) summary.intervalExecutionSamples[i]++;
				}
			}
		}
		return summary;
	}

	private static JsonArray rangesJson(List<Range> ranges, JfrSummary samples) {
		var json = new JsonArray();
		for (int i = 0; i < ranges.size(); i++) {
			Range range = ranges.get(i);
			var value = new JsonObject();
			value.addProperty("scope", range.scope());
			value.addProperty("stage", range.label());
			value.addProperty("island", range.island());
			value.addProperty("startUtc", range.start().utc().toString());
			value.addProperty("endUtc", range.end().utc().toString());
			long wall = range.end().wallNanos() - range.start().wallNanos();
			long cpu = range.end().cpuNanos() - range.start().cpuNanos();
			value.addProperty("wallNanos", wall);
			value.addProperty("processCpuNanos", cpu);
			if (wall > 0) value.addProperty("averageProcessCpuCores", (double) cpu / wall);
			var gc = new JsonArray();
			for (int j = 0; j < range.start().gc().size(); j++) {
				Gc before = range.start().gc().get(j), after = range.end().gc().get(j);
				var collector = new JsonObject();
				collector.addProperty("name", before.name());
				collector.addProperty("collectionCountDelta", counterDelta(before.count(), after.count()));
				collector.addProperty("collectionTimeMillisDelta", counterDelta(before.millis(), after.millis()));
				gc.add(collector);
			}
			value.add("gcMxBeanDeltas", gc);
			if (samples != null) {
				value.addProperty("jfrExecutionSamples", samples.intervalExecutionSamples[i]);
				value.addProperty("jfrAllocationSamples", samples.intervalAllocationSamples[i]);
				value.addProperty("jfrWeightedAllocationEstimateBytes", samples.intervalAllocationWeight[i]);
			}
			json.add(value);
		}
		return json;
	}

	private static Long counterDelta(long before, long after) {
		return before < 0 || after < before ? null : after - before;
	}

	private static Preset readPreset(Options options) throws IOException {
		if (options.ownerPreset() == null) return Presets.makeRTFDefault();
		try (var reader = Files.newBufferedReader(options.ownerPreset())) {
			return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
	}

	private static JsonObject metadata(Options options, Path output) throws Exception {
		var json = new JsonObject();
		json.addProperty("harness", FluvialStageKProfile.class.getName());
		json.addProperty("usage", USAGE);
		json.addProperty("output", output.toString());
		json.addProperty("preset", options.ownerPreset() == null ? "default" : options.ownerPreset().toString());
		if (options.ownerPreset() != null) {
			json.addProperty("presetFileSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
				.digest(Files.readAllBytes(options.ownerPreset()))));
		}
		json.addProperty("seed", options.seed());
		json.addProperty("quality", options.quality().name());
		json.addProperty("namedQualityNodeBudget", options.quality().nodeBudget());
		json.addProperty("workers", options.workers());
		json.addProperty("repetitions", options.repetitions());
		json.add("callerExpectedHashes", JSON.toJsonTree(options.expectedHashes()));
		json.addProperty("javaVersion", System.getProperty("java.version"));
		json.addProperty("vmName", System.getProperty("java.vm.name"));
		json.addProperty("availableProcessors", Runtime.getRuntime().availableProcessors());
		json.addProperty("maxHeapBytes", Runtime.getRuntime().maxMemory());
		json.addProperty("heapPollMillis", HEAP_POLL_MILLIS);
		json.addProperty("executionSamplePeriodMillis", 20);
		json.addProperty("allocationSampleThrottle", "150/s");
		json.addProperty("stageTimerCpuShadowAvailable", CORE_CPU_PROFILE != null);
		json.addProperty("stageTimerClassResource", StageTimer.class.getResource("StageTimer.class").toString());
		json.addProperty("stageTimerCpuScope", "whole-process counter deltas, not thread-only or sample-estimated CPU");
		json.add("interpretation", JSON.toJsonTree(NOTES));
		return json;
	}

	private static long availableHeap() {
		Runtime vm = Runtime.getRuntime();
		return vm.maxMemory() - (vm.totalMemory() - vm.freeMemory());
	}

	private static Path freshOutput(Path requested) throws IOException {
		Path path = requested.toAbsolutePath().normalize();
		if (path.getParent() == null) throw new IOException("Use a new task-owned output directory, not a drive root");
		Path parent = path.getParent().toRealPath();
		requireSpace(parent);
		return Files.createDirectory(parent.resolve(path.getFileName())).toRealPath();
	}

	private static void requireSpace(Path directory) throws IOException {
		if (Files.getFileStore(directory).getUsableSpace() <= MINIMUM_FREE_BYTES) {
			throw new IOException("Stage K requires more than 3 GiB free at " + directory);
		}
	}

	private static void writeJson(Path path, JsonElement value) throws IOException {
		try (var writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			JSON.toJson(value, writer);
		}
	}

	private static void discardStore(Path output, Path store) throws IOException {
		Path parent = output.toRealPath();
		Path exact = store.toAbsolutePath().normalize();
		if (!exact.getParent().equals(parent) || !exact.getFileName().toString().matches("run-[0-9]+-(cold|warm)-store")
			|| Files.isSymbolicLink(exact) || !exact.toRealPath().equals(exact)) {
			throw new IOException("Refusing cleanup outside the created per-run store: " + store);
		}
		// Validate the complete tree before deletion; walkFileTree does not follow symbolic links.
		Files.walkFileTree(exact, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
				check(path);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
				check(path);
				return FileVisitResult.CONTINUE;
			}

			private void check(Path path) throws IOException {
				if (Files.isSymbolicLink(path) || !path.toRealPath().startsWith(exact)) {
					throw new IOException("Refusing redirected store cleanup: " + path);
				}
			}
		});
		Files.walkFileTree(exact, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
				Files.delete(path);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
				if (failure != null) throw failure;
				Files.delete(path);
				return FileVisitResult.CONTINUE;
			}
		});
		if (Files.exists(exact, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Per-run store remains: " + exact);
	}

	record Options(Path output, Path ownerPreset, FluvialQuality quality, int workers, int repetitions,
		List<String> expectedHashes) {
		static Options parse(String[] args) {
			if (args.length < 5 || args.length > 6) throw new IllegalArgumentException(USAGE);
			FluvialQuality quality = FluvialQuality.valueOf(args[2].toUpperCase(Locale.ROOT));
			int workers = Integer.parseInt(args[3]), repetitions = Integer.parseInt(args[4]);
			if (!List.of(FluvialQuality.DRAFT, FluvialQuality.BALANCED, FluvialQuality.DETAILED).contains(quality)
				|| !List.of(4, 8, 16).contains(workers) || repetitions < 2) throw new IllegalArgumentException(USAGE);
			List<String> expected = args.length == 6 ? Arrays.asList(args[5].toLowerCase(Locale.ROOT).split(",", -1)) : List.of();
			if (expected.stream().anyMatch(hash -> !hash.matches("[0-9a-f]{64}"))) {
				throw new IllegalArgumentException("Expected hashes must be complete SHA-256 values, in island order");
			}
			Path owner = args[1].equals("default") ? null : Path.of(args[1]).toAbsolutePath().normalize();
			return new Options(Path.of(args[0]), owner, quality, workers, repetitions, List.copyOf(expected));
		}

		long seed() {
			return ownerPreset == null ? 0 : 42;
		}
	}

	private record RunIdentity(List<String> hashes, String manifest) {
	}

	private record Gc(String name, long count, long millis) {
	}

	private record Snapshot(long wallNanos, long cpuNanos, Instant utc, List<Gc> gc) {
	}

	private record Range(String scope, String label, int island, Snapshot start, Snapshot end) {
		boolean contains(Instant time) {
			return !time.isBefore(start.utc()) && time.isBefore(end.utc());
		}
	}

	private static final class Meters {
		private final OperatingSystemMXBean os;
		private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();

		private Meters() {
			if (!(ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean supported)
				|| supported.getProcessCpuTime() < 0) throw new IllegalStateException("Process CPU counter unavailable on this JVM");
			this.os = supported;
		}

		private Snapshot snapshot() {
			long wall = System.nanoTime(), cpu = this.os.getProcessCpuTime();
			if (cpu < 0) throw new IllegalStateException("Process CPU counter became unavailable");
			Instant utc = Instant.now();
			List<Gc> gc = this.collectors.stream().map(bean -> new Gc(bean.getName(), bean.getCollectionCount(), bean.getCollectionTime())).toList();
			return new Snapshot(wall, cpu, utc, gc);
		}
	}

	private static final class Timeline {
		private final String scope;
		private final List<Range> ranges;
		private final Meters meters;
		private final HeapPoller heap;
		private Snapshot boundary;
		private String active;
		private String previous = "start";
		private int activeIsland;
		private int island;

		private Timeline(String scope, List<Range> ranges, Meters meters, HeapPoller heap) {
			this.scope = scope;
			this.ranges = ranges;
			this.meters = meters;
			this.heap = heap;
		}

		private void start(Snapshot now) {
			this.boundary = now;
		}

		private void progress(String stage, double fraction) {
			if (fraction != 0.0 && fraction != 1.0) return;
			if (fraction == 0.0 && this.active != null && this.active.equals(stage) && this.activeIsland == this.island) return;
			if (fraction == 1.0 && this.active == null && this.previous.equals(stage)) return;
			Snapshot now = this.meters.snapshot();
			this.heap.sample();
			if (fraction == 0.0) {
				if (this.active != null) throw new IllegalStateException("Overlapping " + this.scope + " callbacks: " + this.active + ", " + stage);
				this.ranges.add(new Range(this.scope + "_gap", "after_" + this.previous + "_before_" + stage,
					this.island, this.boundary, now));
				this.active = stage;
				this.activeIsland = this.island;
			} else {
				if (!stage.equals(this.active)) throw new IllegalStateException("Unmatched " + this.scope + " callback end: " + stage);
				this.ranges.add(new Range(this.scope, stage, this.activeIsland, this.boundary, now));
				this.active = null;
				this.previous = stage;
			}
			this.boundary = now;
		}

		private void finish(Snapshot now) {
			String label = this.active == null ? "after_" + this.previous + "_before_return" : "incomplete_" + this.active;
			this.ranges.add(new Range(this.scope + "_gap", label, this.island, this.boundary, now));
			this.boundary = now;
			this.active = null;
		}
	}

	private static final class JfrSummary {
		private final Map<String, Long> recordedEvents = new LinkedHashMap<>();
		private final Map<String, Long> executionTopFrames = new LinkedHashMap<>();
		private final long[] intervalAllocationSamples;
		private final long[] intervalAllocationWeight;
		private final long[] intervalExecutionSamples;
		private long allocationSamples, allocationWeight, executionSamples, gcEvents, gcDurationNanos, gcSumOfPausesNanos;

		private JfrSummary(int intervals) {
			this.intervalAllocationSamples = new long[intervals];
			this.intervalAllocationWeight = new long[intervals];
			this.intervalExecutionSamples = new long[intervals];
		}

		private JsonObject json() {
			var json = new JsonObject();
			json.add("recordedEventCountsIncludingSetupTail", JSON.toJsonTree(this.recordedEvents));
			json.addProperty("prepareAllocationSamples", this.allocationSamples);
			json.addProperty("prepareWeightedAllocationEstimateBytes", this.allocationWeight);
			json.addProperty("prepareExecutionSamples", this.executionSamples);
			json.addProperty("prepareGcEventsStartingInInterval", this.gcEvents);
			json.addProperty("prepareGcEventDurationNanos", this.gcDurationNanos);
			json.addProperty("prepareGcEventSumOfPausesNanos", this.gcSumOfPausesNanos);
			var top = new JsonObject();
			this.executionTopFrames.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
				.limit(30).forEach(entry -> top.addProperty(entry.getKey(), entry.getValue()));
			json.add("prepareExecutionTopFrames", top);
			return json;
		}
	}

	private static final class HeapPoller implements AutoCloseable {
		private final MemoryMXBean heap = ManagementFactory.getMemoryMXBean();
		private final AtomicLong peak = new AtomicLong();
		private final Thread thread = new Thread(this::poll, "RTF-Stage-K-Heap");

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
