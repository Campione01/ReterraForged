package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor.pack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.StageJ5IdentityCorpusProbe.Point;

class StageJ5IdentityCorpusProbeTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void schemaPreservesFullSeedsAndRejectsDuplicateOrInexactCases() {
		String row = "{\"caseId\":\"owner/a\",\"preset\":\"owner\",\"seed\":-9223372036854775808,\"x\":-17,\"z\":25}";
		assertEquals(List.of(new StageJ5IdentityCorpusProbe.Case("owner/a", "owner", Long.MIN_VALUE, -17, 25)),
			StageJ5IdentityCorpusProbe.readSelection(JsonParser.parseString("[" + row + "]")));
		assertThrows(IllegalArgumentException.class, () -> StageJ5IdentityCorpusProbe.readSelection(JsonParser.parseString("[" + row + "," + row + "]")));
		assertThrows(ArithmeticException.class, () -> StageJ5IdentityCorpusProbe.readSelection(JsonParser.parseString("[" + row.replace("-17", "-17.5") + "]")));
		assertThrows(IllegalArgumentException.class, () -> StageJ5IdentityCorpusProbe.readSelection(JsonParser.parseString("[" + row.replace("\"owner\"", "\"unknown\"") + "]")));
		assertEquals(StageJ5IdentityCorpusProbe.Mode.BUDGET_PARITY, StageJ5IdentityCorpusProbe.Mode.parse("budget-parity"));
		assertThrows(IllegalArgumentException.class, () -> StageJ5IdentityCorpusProbe.Mode.parse("timing"));
		assertEquals("row,\"a,b\",\"a\"\"b\",\"first\r\nsecond\",", StageJ5IdentityCorpusProbe.csv(Arrays.asList("row", "a,b", "a\"b", "first\r\nsecond", null)));
	}

	@Test
	void graphChecksAllEightNeighborCandidatesAndCallsTheActualFineConnectionRule() throws ReflectiveOperationException {
		var checked = new HashSet<String>();
		var rectangle = StageJ5IdentityCorpusProbe.graph(new long[] {pack(0, 0), pack(0, 1), pack(1, 0), pack(1, 1)}, (a, b) -> {
			int dx = Math.abs(HydrologyDomainDescriptor.unpackX(a) - HydrologyDomainDescriptor.unpackX(b));
			int dz = Math.abs(HydrologyDomainDescriptor.unpackZ(a) - HydrologyDomainDescriptor.unpackZ(b));
			assertEquals(1, Math.max(dx, dz));
			assertTrue(checked.add(Math.min(a, b) + ":" + Math.max(a, b)), "each undirected candidate is checked exactly once");
			return true;
		});
		assertEquals(6, rectangle.edges().size());
		assertEquals(6, checked.size());
		TerrainSurfaceSampler wide = bridge(16);
		var descriptor = resolve(wide);
		assertArrayEquals(new long[] {pack(0, 0), pack(1, 0)}, descriptor.coarseLandMask());
		assertTrue(StageJ5IdentityCorpusProbe.exactConnections(descriptor, wide).connected(pack(0, 0), pack(1, 0)));
		assertFalse(StageJ5IdentityCorpusProbe.exactConnections(descriptor, bridge(8)).connected(pack(0, 0), pack(1, 0)),
			"test-only reflection must use the real 16-block predicate, not coarse adjacency alone");
	}

	@Test
	void diagonalCoarseCandidatesRequireActualFourNeighborFineConnectivity() throws ReflectiveOperationException {
		TerrainSurfaceSampler connected = diagonal(true), diagonalSamplesOnly = diagonal(false);
		var descriptor = resolve(connected);
		assertArrayEquals(new long[] {pack(0, 0), pack(1, 1)}, descriptor.coarseLandMask());
		var confirmed = StageJ5IdentityCorpusProbe.exactConnections(descriptor, connected);
		assertTrue(confirmed.connected(pack(0, 0), pack(1, 1)));
		assertTrue(confirmed.connected(pack(1, 1), pack(0, 0)));
		assertEquals(1, StageJ5IdentityCorpusProbe.graph(descriptor.coarseLandMask(), confirmed).edges().size());

		var refused = StageJ5IdentityCorpusProbe.exactConnections(descriptor, diagonalSamplesOnly);
		assertFalse(refused.connected(pack(0, 0), pack(1, 1)), "a diagonal chain of LAND samples is not a four-neighbor fine path");
		assertFalse(refused.connected(pack(1, 1), pack(0, 0)));
		var disconnected = StageJ5IdentityCorpusProbe.graph(descriptor.coarseLandMask(), refused);
		assertEquals(0, disconnected.edges().size(), "coarse adjacency must not bypass the production connection oracle");
		assertThrows(IllegalStateException.class, () -> StageJ5IdentityCorpusProbe.necks(disconnected));
		var left = resolve(diagonalSamplesOnly);
		var right = new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42, FINGERPRINT, 256, 256, diagonalSamplesOnly)).orElseThrow();
		assertNotEquals(left.id(), right.id());
	}

	@Test
	void aFineOnlyDescriptorIsExplicitlyIneligibleForThisCoarseCorpus() {
		TerrainSurfaceSampler terrain = (x, z, sample) -> sample.set(1, x == 16 && z >= 0 && z <= 1562 * 16 ? 1 : 0, 0.25F, 0.5F, 0, 0);
		var fine = new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42, FINGERPRINT, 16, 0, terrain)).orElseThrow();
		assertEquals(LandmassKind.FINE_ONLY, fine.canonicalKind().orElseThrow());
		assertEquals(LandmassKind.FINE_ONLY.identityVersion(), fine.algorithmVersion());
		assertTrue(assertThrows(IllegalArgumentException.class, () -> StageJ5IdentityCorpusProbe.requireCoarseDescriptor(fine)).getMessage().contains("COARSE_ONLY"));
		assertThrows(IllegalArgumentException.class, () -> StageJ5IdentityCorpusProbe.exactConnections(fine, terrain));
		var placeholder = StageJ5IdentityCorpusProbe.graph(new long[] {pack(1, 0)}, (a, b) -> true);
		assertThrows(IllegalArgumentException.class, () -> StageJ5IdentityCorpusProbe.select(fine, placeholder, terrain, new Point(16, 0), List.of()));
	}

	@Test
	void articulationEvidenceNamesBothSeparatedSidesAndBalancedCounts() {
		var graph = StageJ5IdentityCorpusProbe.graph(dumbbell(1), (a, b) -> true);
		var evidence = StageJ5IdentityCorpusProbe.necks(graph);
		assertEquals("FOUND", evidence.status());
		assertTrue(evidence.articulationCount() >= 3);
		assertEquals("ARTICULATION_VERTEX_CUT", evidence.selected().kind());
		assertEquals(new Point(0, 0), evidence.selected().cutPoint());
		assertEquals(10, evidence.selected().sideASize());
		assertEquals(10, evidence.selected().sideBSize());
		assertTrue(evidence.selected().sideAPoint().x() * evidence.selected().sideBPoint().x() < 0);
		assertEquals(1, evidence.selected().width());
	}

	@Test
	void twoNodeWideWaistIsMeasuredButAUniformRectangleDoesNotBecomeANeck() {
		var waist = StageJ5IdentityCorpusProbe.necks(StageJ5IdentityCorpusProbe.graph(dumbbell(2), (a, b) -> true));
		assertEquals(0, waist.articulationCount());
		assertEquals("BALANCED_AXIS_WAIST", waist.selected().kind());
		assertEquals(4, waist.selected().width(), "two cardinal and two checked diagonal edges cross the two-node-wide waist");
		assertTrue(waist.selected().criterion().contains(">=10%"));
		var square = new ArrayList<Long>();
		for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) square.add(pack(x, z));
		var none = StageJ5IdentityCorpusProbe.necks(StageJ5IdentityCorpusProbe.graph(longs(square), (a, b) -> true));
		assertEquals("NONE_FOUND", none.status());
		assertNull(none.selected());
		assertTrue(none.criterion().contains("not absence of every physical neck"));
	}

	@Test
	void oneSiteMicroIslandStillGetsTwentyDistinctValidatedFineStarts() {
		TerrainSurfaceSampler terrain = (x, z, sample) -> sample.set(1, Math.abs(x) <= 2 && Math.abs(z) <= 2 ? 1 : 0, 0.25F, 0.5F, 0, 0);
		var descriptor = resolve(terrain);
		var graph = StageJ5IdentityCorpusProbe.graph(descriptor.coarseLandMask(), (a, b) -> true);
		var selected = StageJ5IdentityCorpusProbe.select(descriptor, graph, terrain, new Point(0, 0),
			List.of(new PreparationLattice(-768, -768, 8, 193, 193, true)));
		assertEquals(20, selected.starts().size());
		assertEquals(20, new HashSet<>(selected.starts().stream().map(StageJ5IdentityCorpusProbe.Start::point).toList()).size());
		assertEquals(19, selected.starts().stream().filter(StageJ5IdentityCorpusProbe.Start::fine).count());
		assertEquals("NONE_FOUND", selected.neck().status());
		assertTrue(selected.starts().stream().allMatch(start -> Math.abs(start.point().x()) <= 2 && Math.abs(start.point().z()) <= 2));
		assertTrue(selected.starts().stream().allMatch(start -> start.assignedCoarseX() == 0 && start.assignedCoarseZ() == 0));
	}

	@Test
	void selectedNeckSidesAndBetweenCoarseFinePointsPassRealTerrainAndGeodesicOwnership() throws ReflectiveOperationException {
		long[] mask = dumbbell(1);
		TerrainSurfaceSampler terrain = (x, z, sample) -> {
			boolean land = Arrays.stream(mask).anyMatch(node -> Math.abs((long) x - HydrologyDomainDescriptor.unpackX(node) * 256L) <= 128
				&& Math.abs((long) z - HydrologyDomainDescriptor.unpackZ(node) * 256L) <= 128);
			sample.set(1, land ? 1 : 0, 0.25F, 0.5F, 0, 0);
		};
		var descriptor = resolve(terrain);
		var graph = StageJ5IdentityCorpusProbe.graph(descriptor.coarseLandMask(), StageJ5IdentityCorpusProbe.exactConnections(descriptor, terrain));
		var selected = StageJ5IdentityCorpusProbe.select(descriptor, graph, terrain, new Point(0, 0), List.of());
		var points = selected.starts().stream().map(StageJ5IdentityCorpusProbe.Start::point).toList();
		assertTrue(points.contains(selected.neck().selected().sideAPoint()));
		assertTrue(points.contains(selected.neck().selected().sideBPoint()));
		assertTrue(selected.starts().stream().filter(StageJ5IdentityCorpusProbe.Start::betweenCoarse).count() >= 2);
		assertTrue(selected.starts().stream().filter(StageJ5IdentityCorpusProbe.Start::betweenCoarse).allMatch(StageJ5IdentityCorpusProbe.Start::fine),
			"diagonal edge-window offsets can hit coarse centres; those cannot satisfy the fine-start requirement");
		var ownership = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, terrain));
		var sample = new TerrainSurfaceSampler.Sample();
		for (var start : selected.starts()) {
			terrain.sample(start.point().x(), start.point().z(), sample);
			assertTrue(sample.land());
			long owner = assertInstanceOf(CanonicalLandmassResolver.CoarseOwned.class,
				ownership.classifyKnownLand(start.point().x(), start.point().z())).coarseSite();
			assertTrue(Arrays.binarySearch(descriptor.coarseLandMask(), owner) >= 0);
			assertEquals(HydrologyDomainDescriptor.unpackX(owner), start.assignedCoarseX());
			assertEquals(HydrologyDomainDescriptor.unpackZ(owner), start.assignedCoarseZ());
			assertTrue(descriptor.samplingBounds().contains(start.point().x(), start.point().z()));
		}
	}

	@Test
	void selectorUsesGeodesicLandSourceNotACloserDisconnectedCoarseSite() {
		TerrainSurfaceSampler terrain = (x, z, sample) -> {
			boolean land = z == 0 && (x >= 0 && x <= 176 || x == 256);
			sample.set(1, land ? 1 : 0, .25F, .5F, 0, 0);
		};
		var descriptor = resolve(terrain);
		assertEquals(6, descriptor.algorithmVersion());
		assertEquals(pack(1, 0), new NearestCoarseLand(256, terrain, () -> false).nearest(144, 0, pack(0, 0)));
		var graph = StageJ5IdentityCorpusProbe.graph(descriptor.coarseLandMask(), (a, b) -> true);
		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		var selected = StageJ5IdentityCorpusProbe.select(descriptor, graph, terrain, new Point(144, 0), List.of(), cache);
		assertEquals(20, selected.starts().size());
		var requested = selected.starts().stream().filter(start -> start.point().equals(new Point(144, 0))).findFirst().orElseThrow();
		assertEquals(0, requested.assignedCoarseX());
		long builds = cache.geodesicStats().buildCount();
		StageJ5IdentityCorpusProbe.select(descriptor, graph, terrain, new Point(144, 0), List.of(), cache);
		assertEquals(builds, cache.geodesicStats().buildCount(), "a second selection must reuse complete geodesic fields");
	}

	@Test
	void duplicatedQualityRowsDoNotCountOneResolveTwice() {
		var zero = new CanonicalLandmassResolver.SharedCache.Stats(0, 0, 0, 0, 0, 0);
		var after = new CanonicalLandmassResolver.SharedCache.Stats(1, 10, 2_000_000, 3_000_000, 1, 9_000_000);
		var observation = StageJ5CanonicalCensusProbe.geodesicObservation(zero, after, 12_000_000, "MEASURED_CALL_DELTA");
		Map<String, Object> draft = new LinkedHashMap<>();
		draft.put("resolveObservationId", "one-start");
		StageJ5CanonicalCensusProbe.recordGeodesicColumns(draft, "resolve", observation);
		Map<String, Object> balanced = new LinkedHashMap<>(draft);
		var totals = StageJ5IdentityCorpusProbe.geodesicTotals(Map.of(), List.of(draft, balanced));
		assertEquals(1L, totals.get("regionsBuilt"));
		assertEquals(10L, totals.get("landTests"));
		assertEquals(5.0, totals.get("engineMillis"));
		assertEquals(9_000_000L, totals.get("ownershipInclusiveNanos"));
		assertEquals(1, totals.get("distinctStartResolveObservations"));
		assertEquals("NOT_RUN", StageJ5IdentityCorpusProbe.geodesicTotals(Map.of(), List.of()).get("status"));
	}

	@Test
	void fullDescriptorComparisonDoesNotTrustEqualIdsOrContentHashes() {
		var baseline = resolve((x, z, sample) -> sample.set(1, x == 0 && z == 0 ? 1 : 0, 0.25F, 0.5F, 0, 0));
		var changed = new HydrologyDomainDescriptor(baseline.id(), baseline.seed(), baseline.presetFingerprint(), baseline.algorithmVersion(),
			baseline.canonicalAnchorX(), baseline.canonicalAnchorZ(), baseline.landBounds(), baseline.samplingBounds(), baseline.coarseSpacing(),
			baseline.refinementSpacing(), baseline.oceanGuardCells(), new long[] {pack(1, 0)}, new long[] {pack(2, 0)}, new long[] {pack(3, 0)}, baseline.contentHash());
		assertEquals(List.of("coarseLandMask", "coastline", "outletBoundary"), StageJ5IdentityCorpusProbe.descriptorDifferences(baseline, changed));
		assertEquals(List.of(), StageJ5IdentityCorpusProbe.descriptorDifferences(baseline, baseline));
		assertThrows(IllegalStateException.class,
			() -> StageJ5IdentityCorpusProbe.necks(StageJ5IdentityCorpusProbe.graph(new long[] {pack(0, 0), pack(2, 0)}, (a, b) -> true)));
	}

	private static TerrainSurfaceSampler bridge(int zLine) {
		return (x, z, sample) -> {
			boolean squares = (Math.abs(x) <= 32 || Math.abs(x - 256) <= 32) && Math.abs(z) <= 32;
			boolean connector = x >= 32 && x <= 224 && z == zLine;
			sample.set(1, squares || connector ? 1 : 0, 0.25F, 0.5F, 0, 0);
		};
	}
	private static TerrainSurfaceSampler diagonal(boolean fourNeighborConnected) {
		return (x, z, sample) -> {
			boolean land = x >= 0 && x <= 256 && z >= 0 && z <= 256 && (fourNeighborConnected ? Math.abs(x - z) <= 16 : x == z);
			sample.set(1, land ? 1 : 0, 0.25F, 0.5F, 0, 0);
		};
	}
	private static long[] dumbbell(int width) {
		var nodes = new ArrayList<Long>();
		int radius = width == 1 ? 1 : 2;
		for (int x = -4; x <= 4; x++) {
			if (Math.abs(x) >= 2) for (int z = -radius; z <= radius; z++) nodes.add(pack(x, z));
			else for (int z = 0; z < width; z++) nodes.add(pack(x, z));
		}
		return longs(nodes);
	}
	private static long[] longs(List<Long> values) { return values.stream().mapToLong(Long::longValue).toArray(); }
	private static HydrologyDomainDescriptor resolve(TerrainSurfaceSampler terrain) {
		return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, terrain)).orElseThrow();
	}
}
