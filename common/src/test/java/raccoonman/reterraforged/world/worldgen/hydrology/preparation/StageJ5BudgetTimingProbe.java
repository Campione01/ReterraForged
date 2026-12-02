package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;

/** Manual 330-row Stage J5 cohort. The launcher owns JVM affinity, heap and the external release gate. */
public final class StageJ5BudgetTimingProbe {
	private static final Gson GSON = new Gson();
	private static final int EXPECTED_ROWS = 330;
	private static final int HEAP_INTERVAL_MS = 25;
	private static final long MINIMUM_FREE_BYTES = 3L << 30;
	private static final String COMPLETE = "J5_BUDGET_TIMING_COMPLETE";
	private static final List<String> COLUMNS = StageJ5CanonicalCensusProbe.withGeodesicColumns(List.of("caseId", "preset", "seed", "x", "z", "oldCoarseNodes", "budget", "workers",
		"outcome", "outcomePhase", "refusalKind", "refusalScope", "refusalDetailsJson", "cancelledStage",
		"descriptorId", "descriptorContentHash", "landmassKind", "identitySpacing", "identityNodes", "coarseNodes", "coarseNodeDelta", "coarseNodeCountChanged",
		"unownedComponentStatus", "unownedComponentJson", "stageTimingsStatus",
		"initialSpacing", "initialNodeCount", "initialEstimateContainsRequestedPoint", "spacing", "nodeCount", "finalContainsRequestedPoint",
		"growthSteps", "samplingAttempts", "landNodes", "ownedNodes",
		"inputContentHash", "storedFormHash", "resolveWallMillis", "apiResolveMillis", "planWallMillis", "sampleMillis", "coverageMillis",
		"sampleExcludingCoverageMillis", "isletDiscoveryMillis", "apiPrepareGeodesicMillis", "solveMillis", "finishMillis",
		"resolveApiGeodesicJson", "geometryArtifactCount", "geometryArtifactsJson",
		"computeWallMillis", "apiComputeMillis", "totalWallMillis", "initialHeapBytes", "capHeapBytes", "observedPeakHeapBytes", "heapSampleIntervalMs"));

	private StageJ5BudgetTimingProbe() {
	}

	public static void main(String[] args) throws IOException {
		if (args.length != 4) {
			throw new IllegalArgumentException("StageJ5BudgetTimingProbe <selection.json> <owner-preset.json> <fresh-output.csv> <QUIET.lock>");
		}
		QuietGuard quiet = QuietGuard.start(Path.of(args[3]));
		List<Case> selection = readSelection(readJson(Path.of(args[0])));
		if (selection.size() != EXPECTED_ROWS) throw new IllegalArgumentException("Expected " + EXPECTED_ROWS + " cases, got " + selection.size());
		Path output = Path.of(args[2]).toAbsolutePath().normalize();
		Path parent = output.getParent();
		if (parent == null || Files.getFileStore(parent).getUsableSpace() < MINIMUM_FREE_BYTES) {
			throw new IOException("Timing output needs a parent directory with at least 3 GiB free: " + output);
		}
		JsonElement ownerJson = readJson(Path.of(args[1]));
		quiet.verify();

		try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			writer.write("# Shared host: other lanes may run on the same CPUs; interpret only ratios within this matrix. "
				+ "Wall times exclude preset/noise setup; stage timings are present only for computed rows. coverageMillis is INSIDE sampleMillis; "
				+ "isletDiscoveryMillis is a separate prepare cost already INSIDE apiComputeMillis, not added again. "
				+ "Fresh cache per matrix row, shared by that row's resolve and compute. " + StageJ5CanonicalCensusProbe.geodesicCostSemantics() + " "
				+ "Count equality does not prove the coarse mask is unchanged. Use only with the run's " + COMPLETE + " marker.");
			writer.newLine();
			writer.write(csv(COLUMNS));
			writer.newLine();
			writer.flush();
			TestContexts.bootstrapMinecraft();
			Preset ownerPreset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, ownerJson).getOrThrow();
			int ordinal = 0;
			for (Case input : selection) {
				quiet.verify();
				if (Files.getFileStore(parent).getUsableSpace() < MINIMUM_FREE_BYTES) throw new IOException("Timing stopped below the 3 GiB disk floor");
				Map<String, Object> row = run(input, ownerPreset);
				quiet.verify();
				writer.write(csv(COLUMNS.stream().map(row::get).toList()));
				writer.newLine();
				writer.flush();
				System.out.printf("J5_BUDGET_TIMING_ROW %d/%d %s %s%n", ++ordinal, selection.size(), input.caseId(), row.get("outcome"));
			}
		}
		quiet.verify();
		System.out.printf("%s rows=%d output=%s%n", COMPLETE, selection.size(), output);
	}

	private static Map<String, Object> run(Case input, Preset ownerPreset) {
		var row = new LinkedHashMap<String, Object>();
		row.put("caseId", input.caseId());
		row.put("preset", input.preset());
		row.put("seed", input.seed());
		row.put("x", input.x());
		row.put("z", input.z());
		row.put("oldCoarseNodes", input.oldCoarseNodes());
		row.put("budget", input.budget());
		row.put("workers", input.workers());
		row.put("stageTimingsStatus", "NOT_RUN");
		StageJ5CanonicalCensusProbe.initializeGeodesicColumns(row);

		Preset preset = input.preset().equals("owner") ? ownerPreset.copy() : TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), input.seed());
		var work = PreparationWork.fixed(input.workers(), Thread.NORM_PRIORITY - 1, () -> false);
		var heap = new HeapMonitor();
		try (heap) {
			long start = System.nanoTime();
			measure(input, preparation, work, row);
			row.put("totalWallMillis", millis(start));
			heap.sample();
		}
		row.put("observedPeakHeapBytes", heap.peak.get());
		row.put("heapSampleIntervalMs", HEAP_INTERVAL_MS);
		return row;
	}

	// Only scalar values leave this frame; the computed lattice and stored arrays are not retained across rows.
	private static void measure(Case input, LandmassPreparation preparation, PreparationWork work, Map<String, Object> row) {
		var point = new BlockPos(input.x(), 0, input.z());
		var resolveBefore = preparation.topology().stats();
		long start = System.nanoTime();
		LandmassPreparation.Resolution resolution;
		boolean resolvedNormally = false;
		try {
			resolution = preparation.resolve(point, work);
			resolvedNormally = true;
		} finally {
			StageJ5CanonicalCensusProbe.recordGeodesicColumns(row, "resolve", StageJ5CanonicalCensusProbe.geodesicObservation(
				resolveBefore, preparation.topology().stats(), System.nanoTime() - start,
				resolvedNormally ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
		}
		row.put("resolveWallMillis", millis(start));
		row.put("outcomePhase", "resolve");
		if (!(resolution instanceof LandmassPreparation.Resolved resolved)) {
			switch (resolution) {
				case LandmassPreparation.NotLand ignored -> row.put("outcome", "NOT_LAND");
				case LandmassPreparation.UnownedLand unowned -> recordUnowned(row, unowned);
				case LandmassPreparation.Refused refused -> recordRefused(row, refused);
				case LandmassPreparation.Cancelled cancelled -> recordCancelled(row, cancelled);
				default -> throw new AssertionError("Unhandled resolution: " + resolution);
			}
			return;
		}
		var descriptor = resolved.descriptor();
		LandmassKind kind = descriptor.canonicalKind().orElseThrow();
		int identityNodes = descriptor.coarseLandMask().length;
		int coarse = kind == LandmassKind.COARSE ? identityNodes : 0;
		row.put("descriptorId", descriptor.id().value());
		row.put("descriptorContentHash", HexFormat.of().toHexDigits(descriptor.contentHash()));
		row.put("landmassKind", kind.name());
		row.put("identitySpacing", descriptor.coarseSpacing());
		row.put("identityNodes", identityNodes);
		row.put("coarseNodes", coarse);
		row.put("coarseNodeDelta", coarse - input.oldCoarseNodes());
		row.put("coarseNodeCountChanged", coarse != input.oldCoarseNodes());
		row.put("apiResolveMillis", resolved.elapsedMillis());
		row.put("resolveApiGeodesicJson", GSON.toJson(resolved.geodesic()));

		start = System.nanoTime();
		var planning = preparation.plan(descriptor, new LandmassPreparation.Budget(input.budget()));
		row.put("planWallMillis", millis(start));
		row.put("outcomePhase", "plan");
		if (planning instanceof LandmassPreparation.Refused refused) {
			recordRefused(row, refused);
			return;
		}
		var plan = (LandmassPreparation.Plan) planning;
		row.put("initialSpacing", plan.initialLattice().spacing());
		row.put("initialNodeCount", plan.initialLattice().nodes());
		row.put("initialEstimateContainsRequestedPoint", plan.initialEstimateContainsBlock(input.x(), input.z()));
		row.put("initialHeapBytes", plan.initialHeapBytes());
		row.put("capHeapBytes", plan.requiredHeapBytes());

		var prepareBefore = preparation.topology().stats();
		start = System.nanoTime();
		LandmassPreparation.Computation computation;
		boolean computedNormally = false;
		try {
			computation = preparation.compute(plan, work);
			computedNormally = true;
		} finally {
			StageJ5CanonicalCensusProbe.recordGeodesicColumns(row, "prepare", StageJ5CanonicalCensusProbe.geodesicObservation(
				prepareBefore, preparation.topology().stats(), System.nanoTime() - start,
				computedNormally ? "MEASURED_CALL_DELTA" : "PARTIAL_EXCEPTION"));
		}
		row.put("computeWallMillis", millis(start));
		row.put("outcomePhase", "compute");
		row.put("stageTimingsStatus", "UNAVAILABLE_FOR_NONCOMPUTED_RESULT");
		switch (computation) {
			case LandmassPreparation.Computed computed -> {
				row.put("outcome", "COMPUTED");
				row.put("spacing", computed.lattice().spacing());
				row.put("nodeCount", computed.lattice().nodes());
				row.put("finalContainsRequestedPoint", computed.coversBlock(input.x(), input.z()));
				row.put("growthSteps", computed.growthSteps());
				row.put("samplingAttempts", computed.samplingAttempts());
				row.put("landNodes", computed.landNodes());
				row.put("ownedNodes", computed.ownership().nodes());
				row.put("inputContentHash", computed.inputContentHash().value());
				row.put("storedFormHash", computed.storedFormHash().value());
				recordTimings(row, computed.timings());
				row.put("geometryArtifactCount", computed.geometryArtifacts().size());
				row.put("geometryArtifactsJson", GSON.toJson(StageJ5CanonicalCensusProbe.geometryArtifacts(computed)));
			}
			case LandmassPreparation.Refused refused -> recordRefused(row, refused);
			case LandmassPreparation.Cancelled cancelled -> recordCancelled(row, cancelled);
		}
	}

	static void recordUnowned(Map<String, Object> row, LandmassPreparation.UnownedLand unowned) {
		row.put("outcome", "UNOWNED_LAND");
		row.put("unownedComponentStatus", unowned.closed() == null ? "SUB16_NO_REPRESENTED_COMPONENT" : "COMPLETE_CLOSED_16_COMPONENT");
		if (unowned.closed() != null) {
			var closed = unowned.closed();
			row.put("unownedComponentJson", GSON.toJson(Map.of("canonicalX", closed.canonicalAnchorX(), "canonicalZ", closed.canonicalAnchorZ(),
				"bounds", closed.bounds(), "nodeCount", closed.nodeCount(), "areaBlocksSquared", closed.areaBlocksSquared(), "disposition", closed.disposition().name())));
		}
	}

	static void recordTimings(Map<String, Object> row, LandmassPreparation.Timings timings) {
		if (timings.coverageMillis() < 0 || timings.coverageMillis() > timings.sampleMillis()
			|| timings.isletDiscoveryMillis() < 0 || timings.isletDiscoveryMillis() > timings.totalMillis()
			|| timings.geodesicMillis() < 0 || timings.geodesicMillis() > timings.totalMillis()) {
			throw new IllegalStateException("Invalid nested coverage or prepare timing");
		}
		row.put("stageTimingsStatus", "MEASURED");
		row.put("sampleMillis", timings.sampleMillis());
		row.put("coverageMillis", timings.coverageMillis());
		row.put("sampleExcludingCoverageMillis", timings.sampleMillis() - timings.coverageMillis());
		row.put("isletDiscoveryMillis", timings.isletDiscoveryMillis());
		row.put("apiPrepareGeodesicMillis", timings.geodesicMillis());
		row.put("solveMillis", timings.solveMillis());
		row.put("finishMillis", timings.finishMillis());
		row.put("apiComputeMillis", timings.totalMillis());
	}

	private static void recordRefused(Map<String, Object> row, LandmassPreparation.Refused refused) {
		row.put("outcome", "REFUSED");
		row.put("refusalKind", refused.kind().name());
		row.put("refusalScope", refused.scope().name());
		row.put("refusalDetailsJson", GSON.toJson(refused));
	}

	private static void recordCancelled(Map<String, Object> row, LandmassPreparation.Cancelled cancelled) {
		row.put("outcome", "CANCELLED");
		row.put("cancelledStage", cancelled.stage().name());
	}

	private static String millis(long start) {
		return String.format(Locale.ROOT, "%.3f", (System.nanoTime() - start) / 1_000_000.0);
	}

	private static JsonElement readJson(Path file) throws IOException {
		try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			return JsonParser.parseReader(reader);
		}
	}

	static List<Case> readSelection(JsonElement json) {
		if (!json.isJsonArray()) throw new IllegalArgumentException("Expected a selection JSON array");
		var cases = new ArrayList<Case>();
		var caseIds = new HashSet<String>();
		for (JsonElement entry : json.getAsJsonArray()) {
			try {
				if (!entry.isJsonObject()) throw new IllegalArgumentException("Expected an object");
				var object = entry.getAsJsonObject();
				var row = new Case(field(object, "caseId", false).getAsString(), field(object, "preset", false).getAsString(),
					field(object, "seed", true).getAsBigDecimal().longValueExact(), integer(object, "x"), integer(object, "z"),
					integer(object, "oldCoarseNodes"), integer(object, "budget"), integer(object, "workers"));
				if (!caseIds.add(row.caseId())) throw new IllegalArgumentException("Duplicate caseId: " + row.caseId());
				cases.add(row);
			} catch (IllegalArgumentException | ArithmeticException invalid) {
				throw new IllegalArgumentException("Invalid selection row " + (cases.size() + 1) + ": " + invalid.getMessage(), invalid);
			}
		}
		return List.copyOf(cases);
	}

	private static int integer(JsonObject object, String key) {
		return field(object, key, true).getAsBigDecimal().intValueExact();
	}

	private static JsonPrimitive field(JsonObject object, String key, boolean number) {
		if (!(object.get(key) instanceof JsonPrimitive value) || !(number ? value.isNumber() : value.isString())) {
			throw new IllegalArgumentException("Expected " + (number ? "numeric " : "string ") + key);
		}
		return value;
	}

	record Case(String caseId, String preset, long seed, int x, int z, int oldCoarseNodes, int budget, int workers) {
		Case {
			if (caseId.isBlank()) throw new IllegalArgumentException("Empty caseId");
			if (!preset.equals("default") && !preset.equals("owner")) throw new IllegalArgumentException("Unknown preset: " + preset);
			if (oldCoarseNodes < 1 || budget < 1) throw new IllegalArgumentException("Coarse nodes and budget must be positive");
			if (workers != 4 && workers != 8 && workers != 16) throw new IllegalArgumentException("Workers must be 4, 8 or 16");
		}
	}

	static String csv(List<?> cells) {
		return cells.stream().map(value -> value == null ? "" : value.toString()).map(value -> {
			if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) return value;
			return '"' + value.replace("\"", "\"\"") + '"';
		}).collect(Collectors.joining(","));
	}

	static final class QuietGuard {
		private final Path path;
		private final QuietSnapshot initial;

		private QuietGuard(Path path) throws IOException {
			this.path = path;
			this.initial = QuietSnapshot.read(path);
		}

		static QuietGuard start(Path path) throws IOException {
			return new QuietGuard(path);
		}

		void verify() throws IOException {
			var current = QuietSnapshot.read(this.path);
			if (!this.initial.modified().equals(current.modified()) || !Objects.equals(this.initial.key(), current.key())
				|| !Arrays.equals(this.initial.content(), current.content())) {
				throw new IOException("QUIET.lock changed; discard this timing cohort: " + this.path);
			}
		}
	}

	private record QuietSnapshot(FileTime modified, Object key, byte[] content) {
		private static QuietSnapshot read(Path path) throws IOException {
			var before = Files.readAttributes(path, BasicFileAttributes.class);
			byte[] bytes = Files.readAllBytes(path);
			var after = Files.readAttributes(path, BasicFileAttributes.class);
			if (!before.lastModifiedTime().equals(after.lastModifiedTime()) || !Objects.equals(before.fileKey(), after.fileKey())) {
				throw new IOException("QUIET.lock changed while being read; do not use these timings: " + path);
			}
			if (!"RELEASED".equals(new String(bytes, StandardCharsets.UTF_8).lines().findFirst().orElse(""))) {
				throw new IOException("QUIET.lock does not start with exactly RELEASED; do not use these timings: " + path);
			}
			return new QuietSnapshot(after.lastModifiedTime(), after.fileKey(), bytes);
		}
	}

	/** Observed JVM used heap; allocations between samples can be missed. */
	private static final class HeapMonitor implements AutoCloseable {
		private final MemoryMXBean metrics = ManagementFactory.getMemoryMXBean();
		private final AtomicLong peak = new AtomicLong();
		private final Thread worker = new Thread(this::poll, "RTF-J5-Budget-Heap");

		HeapMonitor() {
			this.sample();
			this.worker.setDaemon(true);
			this.worker.setPriority(Thread.NORM_PRIORITY - 1);
			this.worker.start();
		}

		void sample() {
			this.peak.accumulateAndGet(this.metrics.getHeapMemoryUsage().getUsed(), Math::max);
		}

		private void poll() {
			try {
				while (!Thread.currentThread().isInterrupted()) {
					Thread.sleep(HEAP_INTERVAL_MS);
					this.sample();
				}
			} catch (InterruptedException stopped) {
				Thread.currentThread().interrupt();
			}
		}

		@Override
		public void close() {
			this.worker.interrupt();
			boolean interrupted = false;
			while (this.worker.isAlive()) {
				try {
					this.worker.join();
				} catch (InterruptedException signal) {
					interrupted = true;
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
	}
}
