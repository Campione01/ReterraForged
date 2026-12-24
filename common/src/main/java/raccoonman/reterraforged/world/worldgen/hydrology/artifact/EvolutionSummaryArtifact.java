package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/** Bounded diagnostics captured from an existing solve for the optional preview cache. */
public final class EvolutionSummaryArtifact implements ArtifactSerializer<EvolutionSummaryArtifact.Summary> {
	public static final EvolutionSummaryArtifact INSTANCE = new EvolutionSummaryArtifact();
	public static final int SEMANTIC_VERSION = 3;
	private static final int MAXIMUM_STEPS = 4096;
	private static final int MAGIC = 0x52544556; // RTEV
	private static final int HEADER_BYTES = 4 * Integer.BYTES + 2 * Byte.BYTES;
	private static final int METRICS_BYTES = 3 * Integer.BYTES + Double.BYTES;
	private static final int STEP_BYTES = 3 * Integer.BYTES + Double.BYTES;

	private static final int RUN_BYTES = 2 * Integer.BYTES + Double.BYTES + Byte.BYTES;
	private static final int OBSERVATION_BYTES = 3 * Integer.BYTES + Byte.BYTES;
	private static final int EVENTS_BYTES = 4 * Integer.BYTES;

	private EvolutionSummaryArtifact() { }

	/** The originating erosion run's lattice counters and accumulated stage wall time. */
	public record Metrics(int nodes, int activeNodes, int threads, double totalSeconds) {
		public Metrics {
			if (nodes < 1 || activeNodes < 0 || activeNodes > nodes || threads < 1
				|| !Double.isFinite(totalSeconds) || totalSeconds < 0.0) {
				throw new IllegalArgumentException("Invalid evolution metrics");
			}
		}
	}

	public record Run(int landscapeAge, int solverSeed, String stopReason, double climatePulse, OptionalInt configuredEvolutionSeed) {
		public Run(int landscapeAge, int solverSeed, String stopReason, double climatePulse) {
			this(landscapeAge, solverSeed, stopReason, climatePulse, OptionalInt.empty());
		}

		public Run {
			Objects.requireNonNull(configuredEvolutionSeed);
			if (landscapeAge < 1 || !Round6Contracts.FIXED_AGE_COMPLETE.equals(stopReason) || climatePulse != 0.0) {
				throw new IllegalArgumentException("Invalid fixed-age evolution receipt");
			}
		}
	}

	public record Events(int budget, int committed, int captureAttempts, int cutoffAttempts) {
		public Events {
			if (committed < 0 || committed > budget || captureAttempts < 0 || cutoffAttempts < 0) {
				throw new IllegalArgumentException("Invalid epoch event counts");
			}
		}
	}

	public record Observation(int changedBasins, int changedDivides, int stabilityEpochs, Optional<Events> events) {
		public Observation {
			Objects.requireNonNull(events);
			if (changedBasins < 0 || changedDivides < 0 || stabilityEpochs < 0) {
				throw new IllegalArgumentException("Invalid epoch observation");
			}
		}
	}

	public record Step(int step, double largestChange, int receiversChanged, int captures, Optional<Observation> observation) {
		public Step(int step, double largestChange, int receiversChanged, int captures) {
			this(step, largestChange, receiversChanged, captures, Optional.empty());
		}

		public Step {
			if (step < 1 || !Double.isFinite(largestChange) || largestChange < 0.0
				|| receiversChanged < 0 || captures < 0 || observation == null) {
				throw new IllegalArgumentException("Invalid evolution step");
			}
		}
	}

	/** The first {@code min(reportedSteps, 4096)} rows in report order, plus the original report size. */
	public record Summary(int excludedNodes, Optional<Metrics> metrics, int reportedSteps, List<Step> steps, Optional<Run> run) {
		public Summary(int excludedNodes, Optional<Metrics> metrics, int reportedSteps, List<Step> steps) {
			this(excludedNodes, metrics, reportedSteps, steps, Optional.empty());
		}

		public Summary {
			Metrics measured = Objects.requireNonNull(metrics).orElse(null);
			if (excludedNodes < 0 || reportedSteps < 0 || steps.size() != Math.min(reportedSteps, MAXIMUM_STEPS)
				|| (run.isPresent() && run.get().landscapeAge() != reportedSteps)
				|| (measured == null ? reportedSteps != 0 : excludedNodes > measured.nodes())) {
				throw new IllegalArgumentException("Invalid evolution summary counters");
			}
			steps = List.copyOf(steps);
			for (int index = 0; index < steps.size(); index++) {
				Step row = steps.get(index);
				if (row.step() != index + 1 || row.receiversChanged() > measured.nodes()
					|| row.observation().isPresent() != run.isPresent()) {
					throw new IllegalArgumentException("Invalid evolution step sequence or receiver count");
				}
			}
		}
	}

	public static Optional<Summary> read(HydrologyArtifactStore store, ArtifactKey raster) {
		return store.read(HydrologyArtifactFingerprints.evolutionSummary(raster), INSTANCE);
	}

	public static Summary capture(HydrologyResult result) {
		return captureStatistics(result.excludedNodes, result.statistics);
	}

	static Summary captureStatistics(int excludedNodes, Map<String, Object> statistics) {
		Optional<Metrics> metrics = Optional.empty();
		if (statistics.containsKey("8_timing")) {
			Map<?, ?> timing = requireMap(statistics.get("8_timing"));
			metrics = Optional.of(new Metrics(integer(timing, "nodes"), integer(timing, "activeNodes"),
				integer(timing, "threads"), decimal(timing, "totalSeconds")));
		}
		if (!(statistics.getOrDefault("16_stepReport", List.of()) instanceof List<?> report)) {
			throw new IllegalArgumentException("Invalid evolution step report");
		}
		Optional<Run> run = Optional.empty();
		if (statistics.containsKey("epochFlow")) {
			if (!(statistics.get("stopReason") instanceof String reason)) throw new IllegalArgumentException("Missing stop reason");
			OptionalInt configured = statistics.containsKey("configuredEvolutionSeed")
				? OptionalInt.of(integer(statistics, "configuredEvolutionSeed")) : OptionalInt.empty();
			run = Optional.of(new Run(integer(statistics, "landscapeAge"), integer(statistics, "solverSeed"),
				reason, decimal(statistics, "climatePulse"), configured));
		}
		int reportedSteps = report.size();
		int count = Math.min(reportedSteps, MAXIMUM_STEPS);
		var rows = new ArrayList<Step>(count);
		var source = report.iterator();
		for (int index = 0; index < count; index++) {
			Map<?, ?> row = requireMap(source.next());
			rows.add(new Step(integer(row, "step"), decimal(row, "largestChange"),
				integer(row, "receiversChanged"), integer(row, "captures"), run.isPresent() ? Optional.of(observation(row)) : Optional.empty()));
		}
		return new Summary(excludedNodes, metrics, reportedSteps, rows, run);
	}

	private static Observation observation(Map<?, ?> row) {
		Optional<Events> events = row.containsKey("eventBudget")
			? Optional.of(new Events(integer(row, "eventBudget"), integer(row, "committedEvents"),
				integer(row, "captureAttempts"), integer(row, "cutoffAttempts"))) : Optional.empty();
		return new Observation(integer(row, "changedBasins"), integer(row, "changedDivides"),
			integer(row, "stabilityEpochs"), events);
	}

	@Override
	public int maximumPayloadBytes() {
		return HEADER_BYTES + METRICS_BYTES + RUN_BYTES + Integer.BYTES + MAXIMUM_STEPS * (STEP_BYTES + OBSERVATION_BYTES + EVENTS_BYTES);
	}

	@Override
	public byte[] serialize(Summary summary) throws IOException {
		var output = new ByteArrayOutputStream();
		this.writeTo(summary, output);
		return output.toByteArray();
	}

	@Override
	public Summary deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public void writeTo(Summary summary, OutputStream stream) throws IOException {
		var output = new DataOutputStream(stream);
		output.writeInt(MAGIC);
		output.writeInt(SEMANTIC_VERSION);
		output.writeInt(summary.excludedNodes());
		output.writeInt(summary.reportedSteps());
		Metrics metrics = summary.metrics().orElse(null);
		output.writeBoolean(metrics != null);
		if (metrics != null) {
			output.writeInt(metrics.nodes());
			output.writeInt(metrics.activeNodes());
			output.writeInt(metrics.threads());
			output.writeDouble(metrics.totalSeconds());
		}
		// Stop code 0 denotes a non-epoch report, 1 is FIXED_AGE_COMPLETE.
		Run run = summary.run().orElse(null);
		output.writeByte(run == null ? 0 : 1);
		if (run != null) {
			output.writeInt(run.landscapeAge());
			output.writeInt(run.solverSeed());
			output.writeDouble(run.climatePulse());
			output.writeBoolean(run.configuredEvolutionSeed().isPresent());
			if (run.configuredEvolutionSeed().isPresent()) output.writeInt(run.configuredEvolutionSeed().getAsInt());
		}
		for (Step row : summary.steps()) {
			output.writeInt(row.step());
			output.writeDouble(row.largestChange());
			output.writeInt(row.receiversChanged());
			output.writeInt(row.captures());
			if (run == null) continue;
			Observation observation = row.observation().orElseThrow();
			output.writeInt(observation.changedBasins());
			output.writeInt(observation.changedDivides());
			output.writeInt(observation.stabilityEpochs());
			Events events = observation.events().orElse(null);
			output.writeBoolean(events != null);
			if (events != null) {
				output.writeInt(events.budget());
				output.writeInt(events.committed());
				output.writeInt(events.captureAttempts());
				output.writeInt(events.cutoffAttempts());
			}
		}
	}

	@Override
	public Summary readFrom(InputStream stream, int payloadLength) throws IOException {
		if (payloadLength < HEADER_BYTES || payloadLength > this.maximumPayloadBytes()) {
			throw new ArtifactRejectedException("Invalid evolution summary length");
		}
		var input = new DataInputStream(stream);
		try {
			if (input.readInt() != MAGIC) throw new ArtifactRejectedException("Invalid evolution summary magic");
			int version = input.readInt();
			if (version != SEMANTIC_VERSION) throw new UnsupportedArtifactVersionException("Evolution summary", "payload", version, SEMANTIC_VERSION);
			int excludedNodes = input.readInt();
			int reportedSteps = input.readInt();
			int metricsFlag = input.readUnsignedByte();
			int count = Math.min(reportedSteps, MAXIMUM_STEPS);
			if (reportedSteps < 0 || metricsFlag > 1 || (metricsFlag == 0 && reportedSteps != 0)
				|| payloadLength < HEADER_BYTES + metricsFlag * METRICS_BYTES + count * STEP_BYTES) {
				throw new ArtifactRejectedException("Invalid evolution summary shape");
			}
			Optional<Metrics> metrics = metricsFlag == 0 ? Optional.empty() : Optional.of(new Metrics(
				input.readInt(), input.readInt(), input.readInt(), input.readDouble()));
			int stop = input.readUnsignedByte();
			int remaining = payloadLength - HEADER_BYTES - metricsFlag * METRICS_BYTES - count * STEP_BYTES;
			if (stop > 1 || (stop == 1 && remaining < RUN_BYTES + count * OBSERVATION_BYTES)) {
				throw new ArtifactRejectedException("Invalid evolution stop or length");
			}
			Optional<Run> run = Optional.empty();
			if (stop == 1) {
				remaining -= RUN_BYTES + count * OBSERVATION_BYTES;
				int age = input.readInt(), solverSeed = input.readInt();
				double pulse = input.readDouble();
				int present = input.readUnsignedByte();
				if (present > 1 || remaining < present * Integer.BYTES) throw new ArtifactRejectedException("Invalid configured seed");
				remaining -= present * Integer.BYTES;
				OptionalInt configured = present == 0 ? OptionalInt.empty() : OptionalInt.of(input.readInt());
				run = Optional.of(new Run(age, solverSeed, Round6Contracts.FIXED_AGE_COMPLETE, pulse, configured));
			}
			var rows = new ArrayList<Step>(count);
			for (int index = 0; index < count; index++) {
				int step = input.readInt();
				double change = input.readDouble();
				int receivers = input.readInt(), captures = input.readInt();
				Optional<Observation> observation = Optional.empty();
				if (stop == 1) {
					int basins = input.readInt(), divides = input.readInt(), stability = input.readInt();
					int flag = input.readUnsignedByte();
					if (flag > 1 || remaining < flag * EVENTS_BYTES) throw new ArtifactRejectedException("Invalid event history");
					remaining -= flag * EVENTS_BYTES;
					Optional<Events> events = flag == 0 ? Optional.empty() : Optional.of(new Events(
						input.readInt(), input.readInt(), input.readInt(), input.readInt()));
					observation = Optional.of(new Observation(basins, divides, stability, events));
				}
				rows.add(new Step(step, change, receivers, captures, observation));
			}
			if (remaining != 0) throw new ArtifactRejectedException("Unexpected evolution summary bytes");
			return new Summary(excludedNodes, metrics, reportedSteps, rows, run);
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Truncated evolution summary", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Invalid evolution summary values", invalid);
		}
	}

	private static Map<?, ?> requireMap(Object value) {
		if (value instanceof Map<?, ?> map) return map;
		throw new IllegalArgumentException("Invalid evolution diagnostic entry");
	}

	private static int integer(Map<?, ?> map, String name) {
		if (map.get(name) instanceof Integer value) return value;
		throw new IllegalArgumentException("Invalid evolution integer " + name);
	}

	private static double decimal(Map<?, ?> map, String name) {
		if (map.get(name) instanceof Double value) return value;
		throw new IllegalArgumentException("Invalid evolution decimal " + name);
	}
}
