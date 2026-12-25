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

import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;

/** Bounded diagnostics captured from an existing solve for the optional preview cache. */
public final class EvolutionSummaryArtifact implements ArtifactSerializer<EvolutionSummaryArtifact.Summary> {
	public static final EvolutionSummaryArtifact INSTANCE = new EvolutionSummaryArtifact();
	public static final int SEMANTIC_VERSION = 1;
	private static final int MAXIMUM_STEPS = 4096;
	private static final int MAGIC = 0x52544556; // RTEV
	private static final int HEADER_BYTES = 4 * Integer.BYTES + Byte.BYTES;
	private static final int METRICS_BYTES = 3 * Integer.BYTES + Double.BYTES;
	private static final int STEP_BYTES = 3 * Integer.BYTES + Double.BYTES;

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

	public record Step(int step, double largestChange, int receiversChanged, int captures) {
		public Step {
			if (step < 1 || !Double.isFinite(largestChange) || largestChange < 0.0
				|| receiversChanged < 0 || captures < 0 || (step == 1 && receiversChanged != 0)) {
				throw new IllegalArgumentException("Invalid evolution step");
			}
		}
	}

	/** The first {@code min(reportedSteps, 4096)} rows in report order, plus the original report size. */
	public record Summary(int excludedNodes, Optional<Metrics> metrics, int reportedSteps, List<Step> steps) {
		public Summary {
			Metrics measured = Objects.requireNonNull(metrics).orElse(null);
			if (excludedNodes < 0 || reportedSteps < 0 || steps.size() != Math.min(reportedSteps, MAXIMUM_STEPS)
				|| (measured == null ? reportedSteps != 0 : excludedNodes > measured.nodes())) {
				throw new IllegalArgumentException("Invalid evolution summary counters");
			}
			steps = List.copyOf(steps);
			for (int index = 0; index < steps.size(); index++) {
				Step row = steps.get(index);
				if (row.step() != index + 1 || row.receiversChanged() > measured.nodes()) {
					throw new IllegalArgumentException("Invalid evolution step sequence or receiver count");
				}
			}
		}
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
		int reportedSteps = report.size();
		int count = Math.min(reportedSteps, MAXIMUM_STEPS);
		var rows = new ArrayList<Step>(count);
		var source = report.iterator();
		for (int index = 0; index < count; index++) {
			Map<?, ?> row = requireMap(source.next());
			rows.add(new Step(integer(row, "step"), decimal(row, "largestChange"),
				integer(row, "receiversChanged"), integer(row, "captures")));
		}
		return new Summary(excludedNodes, metrics, reportedSteps, rows);
	}

	@Override
	public int maximumPayloadBytes() {
		return HEADER_BYTES + METRICS_BYTES + MAXIMUM_STEPS * STEP_BYTES;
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
		for (Step row : summary.steps()) {
			output.writeInt(row.step());
			output.writeDouble(row.largestChange());
			output.writeInt(row.receiversChanged());
			output.writeInt(row.captures());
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
				|| payloadLength != HEADER_BYTES + metricsFlag * METRICS_BYTES + count * STEP_BYTES) {
				throw new ArtifactRejectedException("Invalid evolution summary shape");
			}
			Optional<Metrics> metrics = metricsFlag == 0 ? Optional.empty() : Optional.of(new Metrics(
				input.readInt(), input.readInt(), input.readInt(), input.readDouble()));
			var rows = new ArrayList<Step>(count);
			for (int index = 0; index < count; index++) {
				rows.add(new Step(input.readInt(), input.readDouble(), input.readInt(), input.readInt()));
			}
			return new Summary(excludedNodes, metrics, reportedSteps, rows);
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
