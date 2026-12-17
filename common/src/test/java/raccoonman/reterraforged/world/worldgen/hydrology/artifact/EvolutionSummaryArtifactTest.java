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
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact.Metrics;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact.Step;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.EvolutionSummaryArtifact.Summary;

class EvolutionSummaryArtifactTest {
	private static final EvolutionSummaryArtifact CODEC = EvolutionSummaryArtifact.INSTANCE;
	private static final Metrics METRICS = new Metrics(100, 73, 3, 1.25);
	private static final Summary SAMPLE = new Summary(8, Optional.of(METRICS), 2,
		List.of(new Step(1, 0.5, 0, 2), new Step(2, 0.25, 12, 1)));

	@Test
	void roundTripsTheV3PayloadAndLeavesTheNextFrameUnread() throws Exception {
		byte[] expected = ByteBuffer.allocate(78)
			.putInt(0x52544556).putInt(EvolutionSummaryArtifact.SEMANTIC_VERSION).putInt(8).putInt(2).put((byte) 1)
			.putInt(100).putInt(73).putInt(3).putDouble(1.25).put((byte) 0)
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
	void preservesOpeningChangesAndCommittedEpochObservations(@TempDir java.nio.file.Path dir) throws Exception {
		var first = new HashMap<>(row(1, 0.5, 7, 1));
		first.putAll(Map.of("changedBasins", 3, "changedDivides", 8, "stabilityEpochs", 0,
			"eventBudget", 9, "committedEvents", 1, "captureAttempts", 2, "cutoffAttempts", 3));
		var last = new HashMap<>(row(2, 0.0, 0, 0));
		last.putAll(Map.of("changedBasins", 0, "changedDivides", 0, "stabilityEpochs", 1));
		var stats = Map.<String, Object>of("8_timing", timing(), "16_stepReport", List.of(first, last),
			"epochFlow", Round6Contracts.VERSION, "landscapeAge", 2, "solverSeed", -47,
			"stopReason", Round6Contracts.FIXED_AGE_COMPLETE, "climatePulse", 0.0);
		var summary = EvolutionSummaryArtifact.captureStatistics(8, stats);
		var raster = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8("epoch"));
		var store = HydrologyArtifactStore.at(dir, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		store.write(HydrologyArtifactFingerprints.evolutionSummary(raster), summary, CODEC);
		var read = EvolutionSummaryArtifact.read(store, raster).orElseThrow();
		assertEquals(summary, read);
		assertEquals(new EvolutionSummaryArtifact.Run(2, -47, "FIXED_AGE_COMPLETE", 0.0), read.run().orElseThrow());
		assertEquals(7, read.steps().getFirst().receiversChanged());
		assertEquals(new EvolutionSummaryArtifact.Observation(3, 8, 0,
			Optional.of(new EvolutionSummaryArtifact.Events(9, 1, 2, 3))), read.steps().getFirst().observation().orElseThrow());
		assertEquals(new EvolutionSummaryArtifact.Observation(0, 0, 1, Optional.empty()), read.steps().getLast().observation().orElseThrow());
		first.remove("changedDivides");
		assertThrows(IllegalArgumentException.class, () -> EvolutionSummaryArtifact.captureStatistics(8, stats));
	}

	@Test
	void distinguishesConfiguredSeedFromMixedSeed() throws Exception {
		var step = new HashMap<>(row(1, 0.0, 0, 0));
		step.putAll(Map.of("changedBasins", 0, "changedDivides", 0, "stabilityEpochs", 1));
		var stats = Map.<String, Object>of("8_timing", timing(), "16_stepReport", List.of(step),
			"epochFlow", Round6Contracts.VERSION, "landscapeAge", 1, "solverSeed", 0, "configuredEvolutionSeed", 1,
			"stopReason", Round6Contracts.FIXED_AGE_COMPLETE, "climatePulse", 0.0);
		byte[] payload = CODEC.serialize(EvolutionSummaryArtifact.captureStatistics(0, stats));
		var run = CODEC.deserialize(payload).run().orElseThrow();
		assertEquals(0, run.solverSeed());
		assertEquals(1, run.configuredEvolutionSeed().orElseThrow());
		payload[54] = 2; // Configured seed presence flag.
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(payload));
	}

	@Test
	void dormantPulseHasItsOwnReceiptAndRemainsOff() {
		var p = ErosionParameters.builder().set("epochFlow", "true").build();
		assertEquals(0.0, p.asMap().get("climatePulse"));
		assertEquals(0.0, p.toBuilder().build().climatePulse);
		assertThrows(IllegalArgumentException.class, () -> p.toBuilder().set("climatePulse", "0.1").build());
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
		assertEquals(200_763, CODEC.maximumPayloadBytes());
		assertEquals(81_958, payload.length);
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
		int next = EvolutionSummaryArtifact.SEMANTIC_VERSION + 1;
		ByteBuffer.wrap(future).putInt(4, next);
		assertEquals(next, assertThrows(UnsupportedArtifactVersionException.class, () -> CODEC.deserialize(future)).foundVersion());
		rejectInt(valid, 8, -1); // Excluded nodes.
		rejectInt(valid, 8, 101);
		rejectInt(valid, 12, -1); // Reported rows.
		rejectInt(valid, 12, Integer.MAX_VALUE);
		byte[] badFlag = valid.clone();
		badFlag[16] = 2;
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(badFlag));
		byte[] rowsWithoutMetrics = ByteBuffer.allocate(38)
			.putInt(0x52544556).putInt(EvolutionSummaryArtifact.SEMANTIC_VERSION).putInt(0).putInt(1).put((byte) 0).put((byte) 0)
			.putInt(1).putDouble(0.5).putInt(0).putInt(0).array();
		assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(rowsWithoutMetrics));
		rejectInt(valid, 17, 0); // Total nodes.
		rejectInt(valid, 21, 101); // Active nodes.
		rejectInt(valid, 25, 0); // Threads.
		rejectDouble(valid, 29, Double.NaN); // Total seconds.
		rejectDouble(valid, 29, -1.0);
		rejectDouble(valid, 42, Double.POSITIVE_INFINITY); // Largest change.
		rejectDouble(valid, 42, -0.25);
		rejectInt(valid, 50, 101); // First receiver count.
		rejectInt(valid, 54, -1); // Captures.
		rejectInt(valid, 58, 1); // Second step number.
		rejectInt(valid, 70, -1); // Second receiver count.
		rejectInt(valid, 70, 101);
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
