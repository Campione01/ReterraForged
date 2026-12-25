package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact.Metrics;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact.Step;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact.Summary;

class EvolutionSummaryArtifactTest {
	private static final EvolutionSummaryArtifact CODEC = EvolutionSummaryArtifact.INSTANCE;
	private static final Metrics METRICS = new Metrics(100, 73, 3, 1.25);
	private static final Summary SAMPLE = new Summary(8, Optional.of(METRICS), 2,
		List.of(new Step(1, 0.5, 0, 2), new Step(2, 0.25, 12, 1)));

	@Test
	void roundTripsTheV1PayloadAndLeavesTheNextFrameUnread() throws Exception {
		byte[] expected = ByteBuffer.allocate(77)
			.putInt(0x52544556).putInt(1).putInt(8).putInt(2).put((byte) 1)
			.putInt(100).putInt(73).putInt(3).putDouble(1.25)
			.putInt(1).putDouble(0.5).putInt(0).putInt(2)
			.putInt(2).putDouble(0.25).putInt(12).putInt(1).array();
		assertArrayEquals(expected, CODEC.serialize(SAMPLE));
		assertEquals(SAMPLE, CODEC.deserialize(expected));
		byte[] combined = Arrays.copyOf(expected, expected.length + 1);
		combined[expected.length] = 0x52;
		var stream = new ByteArrayInputStream(combined);
		assertEquals(SAMPLE, CODEC.readFrom(stream, expected.length));
		assertEquals(0x52, stream.read());
	}

	@Test
	void projectsOnlyKnownDiagnosticsAndKeepsAnImmutableSnapshot() {
		var timing = new HashMap<>(timing());
		timing.put("stagesSeconds", Map.of("internal phase", 0.25));
		var first = new HashMap<>(row(1, 0.5, 0, 2));
		first.put("internal state", new byte[8]);
		var report = new ArrayList<>(List.of(first, row(2, 0.25, 12, 1)));
		var source = Map.<String, Object>of("8_timing", timing, "16_stepReport", report, "other diagnostics", new Object());
		Summary captured = EvolutionSummaryArtifact.captureStatistics(8, source);
		timing.put("activeNodes", 0);
		first.put("captures", 50);
		report.clear();
		assertEquals(SAMPLE, captured);
		assertThrows(UnsupportedOperationException.class, () -> captured.steps().set(0, SAMPLE.steps().get(1)));

		var rows = new ArrayList<>(SAMPLE.steps());
		var constructed = new Summary(8, Optional.of(METRICS), 2, rows);
		rows.clear();
		assertEquals(SAMPLE, constructed);
	}

	@Test
	void preservesTheNoRowsCaseWithOrWithoutMetrics() throws Exception {
		var earlyResult = new Summary(8, Optional.empty(), 0, List.of());
		var fastResult = new Summary(8, Optional.of(METRICS), 0, List.of());
		assertEquals(earlyResult, EvolutionSummaryArtifact.captureStatistics(8, Map.of("empty", "nothing drains")));
		assertEquals(fastResult, EvolutionSummaryArtifact.captureStatistics(8, Map.of("8_timing", timing())));
		assertEquals(fastResult, EvolutionSummaryArtifact.captureStatistics(8, Map.of("8_timing", timing(), "16_stepReport", List.of())));
		assertEquals(earlyResult, CODEC.deserialize(CODEC.serialize(earlyResult)));
		assertEquals(fastResult, CODEC.deserialize(CODEC.serialize(fastResult)));
	}

	@Test
	void boundsCaptureAndEncodingToTheFirst4096Rows() throws Exception {
		var report = new AbstractList<Object>() {
			@Override public int size() { return Integer.MAX_VALUE; }

			@Override public Object get(int index) {
				if (index >= 4096) throw new AssertionError("Read beyond the bounded history prefix");
				return row(index + 1, 0.5, 0, 0);
			}
		};
		Summary summary = EvolutionSummaryArtifact.captureStatistics(8, Map.of("8_timing", timing(), "16_stepReport", report));
		assertEquals(Integer.MAX_VALUE, summary.reportedSteps());
		assertEquals(4096, summary.steps().size());
		assertEquals(new Step(4096, 0.5, 0, 0), summary.steps().getLast());
		byte[] payload = CODEC.serialize(summary);
		assertEquals(81_957, CODEC.maximumPayloadBytes());
		assertEquals(CODEC.maximumPayloadBytes(), payload.length);
		assertEquals(summary, CODEC.deserialize(payload));
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(Arrays.copyOf(payload, payload.length + 1)));
	}

	@Test
	void rejectsMalformedPayloadsAndUnsupportedVersions() throws Exception {
		byte[] valid = CODEC.serialize(SAMPLE);
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(Arrays.copyOf(valid, 16)));
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(Arrays.copyOf(valid, valid.length - 1)));
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(Arrays.copyOf(valid, valid.length + 1)));
		assertThrows(ArtifactRejectedException.class, () -> CODEC.readFrom(new ByteArrayInputStream(Arrays.copyOf(valid, valid.length - 1)), valid.length));
		rejectInt(valid, 0, 0); // Magic.
		byte[] future = valid.clone();
		ByteBuffer.wrap(future).putInt(4, 2);
		assertEquals(2, assertThrows(UnsupportedArtifactVersionException.class, () -> CODEC.deserialize(future)).foundVersion());
		rejectInt(valid, 8, -1); // Excluded nodes.
		rejectInt(valid, 8, 101);
		rejectInt(valid, 12, -1); // Reported rows.
		rejectInt(valid, 12, Integer.MAX_VALUE);
		byte[] badFlag = valid.clone();
		badFlag[16] = 2;
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(badFlag));
		byte[] rowsWithoutMetrics = ByteBuffer.allocate(37)
			.putInt(0x52544556).putInt(1).putInt(0).putInt(1).put((byte) 0)
			.putInt(1).putDouble(0.5).putInt(0).putInt(0).array();
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(rowsWithoutMetrics));
		rejectInt(valid, 17, 0); // Total nodes.
		rejectInt(valid, 21, 101); // Active nodes.
		rejectInt(valid, 25, 0); // Threads.
		rejectDouble(valid, 29, Double.NaN); // Total seconds.
		rejectDouble(valid, 29, -1.0);
		rejectDouble(valid, 41, Double.POSITIVE_INFINITY); // Largest change.
		rejectDouble(valid, 41, -0.25);
		rejectInt(valid, 49, 1); // First receiver count.
		rejectInt(valid, 53, -1); // Captures.
		rejectInt(valid, 57, 1); // Second step number.
		rejectInt(valid, 69, -1); // Second receiver count.
		rejectInt(valid, 69, 101);
	}

	@Test
	void rejectsMalformedProducerDiagnostics() {
		assertThrows(IllegalArgumentException.class, () -> EvolutionSummaryArtifact.captureStatistics(0,
			Map.of("8_timing", Map.of("nodes", 100L, "activeNodes", 73, "threads", 3, "totalSeconds", 1.25))));
		assertThrows(IllegalArgumentException.class, () -> EvolutionSummaryArtifact.captureStatistics(0,
			Map.of("16_stepReport", Map.of(), "8_timing", timing())));
		assertThrows(IllegalArgumentException.class, () -> EvolutionSummaryArtifact.captureStatistics(0,
			Map.of("16_stepReport", List.of(Map.of("step", 1)), "8_timing", timing())));
		assertThrows(IllegalArgumentException.class, () -> EvolutionSummaryArtifact.captureStatistics(0,
			Map.of("16_stepReport", List.of(row(1, 0.0, 0, 0)))));
	}

	private static Map<String, Object> timing() {
		return Map.of("nodes", 100, "activeNodes", 73, "threads", 3, "totalSeconds", 1.25);
	}

	private static Map<String, Object> row(int step, double change, int receivers, int captures) {
		return Map.of("step", step, "largestChange", change, "receiversChanged", receivers, "captures", captures);
	}

	private static void rejectInt(byte[] valid, int offset, int value) {
		byte[] invalid = valid.clone();
		ByteBuffer.wrap(invalid).putInt(offset, value);
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(invalid));
	}

	private static void rejectDouble(byte[] valid, int offset, double value) {
		byte[] invalid = valid.clone();
		ByteBuffer.wrap(invalid).putDouble(offset, value);
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(invalid));
	}
}
