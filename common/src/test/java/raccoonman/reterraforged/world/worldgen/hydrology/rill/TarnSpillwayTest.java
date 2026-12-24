package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongPredicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.TarnSpillway.Course;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.TarnSpillway.Point;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class TarnSpillwayTest {
	private static final Site WALL = new Site(130, Site.NO_WATER, -1, -1, true);
	private static final Point DONOR = new Point(-2, 0);
	private static final Point SPILL = new Point(1, 0);
	private static final Point RECEIVER = new Point(5, 0);

	@Test
	void productionEntryUsesTheFractionalSolvedDropAndTheTerrainClassEvenBelowTheLegacyAltitudeGate() {
		var grid = new Lattice(10, 7, 3);
		float[] ground = new float[grid.size], driver = new float[grid.size];
		byte[] kind = new byte[grid.size], owned = new byte[grid.size];
		Arrays.fill(ground, 100);
		Arrays.fill(driver, Drivers.MOUNTAIN);
		Arrays.fill(kind, HydrologyInput.LAND);
		Arrays.fill(owned, (byte) 1);
		var network = new ChannelNetwork.Parameters();
		var input = new HydrologyInput(-11, -9, 3, 10, 7, 91, ground, kind, owned, driver, driver,
			ErosionParameters.builder().build(), network, new ReadParameters(), SolveControl.NONE);
		var state = new ErosionState(grid, ground, owned, driver, driver, 91);
		var routing = new FlowRouting(grid);
		Arrays.fill(routing.receiver, -1);
		Arrays.fill(routing.direction, (byte) -1);
		int donor = 33, outlet = 34, sink = 35;
		int upper = state.addLake(100.25f, outlet), lower = state.addLake(100.10f, -1);
		state.lakeId.set(donor, upper);
		state.lakeId.set(sink, lower);
		state.flags[donor] |= NodeFlags.LAKE;
		state.flags[sink] |= NodeFlags.LAKE;
		state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
		routing.receiver[donor] = outlet;
		routing.receiver[outlet] = sink;
		routing.direction[donor] = routing.direction[outlet] = 0;
		try (var rows = new RowParallel(1, null)) { routing.buildStack(state, rows); }
		var solved = new HydrologySolver.Detailed();
		solved.state = state;
		solved.solve = new ErosionSolver.Result();
		solved.solve.state = state;
		solved.solve.routing = routing;
		solved.network = ChannelNetwork.extract(state, routing, network, -11, -9);
		RillPlanner.Survey terrain = (x, z) -> {
			if (z != 0) return WALL;
			if (x >= -2 && x <= 0) return new Site(97, 100, 0, -1, true);
			if (x >= 1 && x <= 3) return dry(100);
			if (x >= 4 && x <= 6) return new Site(97, 100, 1, -1, true);
			return WALL;
		};
		var result = RillPlanner.plan(input, solved, terrain);
		assertEquals(1, result.lakeConnections().size());
		var link = result.lakeConnections().getFirst();
		assertEquals(6.0, link.routedBlocks());
		assertEquals(1, link.witness().toLake());
		assertEquals(100, link.witness().endWaterY());
		assertEquals(100, link.witness().startWaterY());
		assertNotNull(link.geometry());
		assertFalse(result.plan().isEmpty());
		Arrays.fill(driver, 1.0f);
		assertTrue(RillPlanner.plan(input, solved, terrain).plan().isEmpty());
	}

	@Test
	void naturalLevelAndOneStepWaterFacesNeverPublishAnAuthoredColumn() {
		for (int drop : new int[] {0, 1}) {
			var valley = new HashMap<Point, Site>();
			for (int x = -2; x <= 0; x++) valley.put(new Point(x, 0), new Site(99, 100, 0, -1, true));
			for (int x = 1; x <= 5; x++) valley.put(new Point(x, 0), new Site(99 - drop, 100 - drop, 1, -1, true));
			var path = fit(valley, key -> false);
			assertNotNull(path, "The intact one-step mouth must remain a one-edge unauthored record");
			assertTrue(path.columns().isEmpty());
			assertEquals(1, path.horizontalEdges());
			assertEquals(drop, path.maximumDrop());
		}
	}

	@Test
	void anUndisturbedOneDeepUpperAndLowerShoreCanFeedAShortCreek() {
		var blocks = new HashMap<Point, Site>();
		for (int x = -2; x <= 0; x++) blocks.put(new Point(x, 0), new Site(99, 100, 0, -1, true));
		for (int x = 2; x <= 5; x++) blocks.put(new Point(x, 0), new Site(99, 100, 1, -1, true));
		blocks.put(SPILL, dry(100));
		var path = fit(blocks, key -> false);
		assertNotNull(path);
		assertEquals(2, path.horizontalEdges());
		assertEquals(java.util.List.of(new RillPlan.Column(1, 0, 99, 100, RillPlan.Role.TARN_CREEK)), path.columns());
	}

	@Test
	void aMissingCoarsePointerRequiresTheConnectedLakeInTheImmediateSpillSector() {
		Map<Point, Site> blocks = shallowSpill();
		var path = fallback(blocks, false);
		assertNotNull(path, "A connected supported donor reaches the indexed spill despite the missing coarse pointer");
		assertEquals(SPILL, path.lip());
		assertEquals(1, path.columns().size());

		// Same lake ID at the spill, but separated from the actual donor component by a dry high bank.
		blocks.put(new Point(-1, 0), WALL);
		blocks.put(new Point(-3, 0), new Site(99, 100, 0, -1, true));
		assertNull(fallback(blocks, false));
	}

	@Test
	void aDryRoundedDonorUsesOnlySupportedWaterInItsOwnSamplingCell() {
		Map<Point, Site> blocks = shallowSpill();
		blocks.put(DONOR, dry(101));
		var path = fallback(blocks, true);
		assertNotNull(path);
		assertEquals(new Point(0, 0), path.source());

		blocks.put(DONOR, new Site(99, 100, 8, -1, true));
		assertNull(fallback(blocks, true), "An unrelated wet body at the rounded donor cannot supply this lake");
		blocks.put(DONOR, dry(101));
		blocks.put(new Point(-1, 0), WALL);
		assertNull(fallback(blocks, true), "An isolated surface cell has no original supporting lake body");
	}

	@Test
	void aFallbackKeepsAnExistingNaturalFaceAlongTheConnectedShore() {
		Map<Point, Site> blocks = shallowSpill();
		for (int z = 1; z <= 3; z++) {
			blocks.put(new Point(0, z), new Site(99, 100, 0, -1, true));
			blocks.put(new Point(2, z), new Site(99, 100, 1, -1, true));
		}
		blocks.put(new Point(1, 3), new Site(99, 100, 1, -1, true));
		var path = fallback(blocks, false);
		assertNotNull(path);
		assertTrue(path.columns().isEmpty());
		assertEquals(1, path.horizontalEdges());
		assertEquals(new Point(0, 3), path.source());
		blocks.put(SPILL, WALL);
		assertNull(fallback(blocks, false), "A separate natural face cannot prove a blocked indexed spill");
	}

	private static Map<Point, Site> shallowSpill() {
		Map<Point, Site> blocks = new HashMap<>();
		for (int x = -2; x <= 0; x++) blocks.put(new Point(x, 0), new Site(99, 100, 0, -1, true));
		for (int x = 2; x <= 5; x++) blocks.put(new Point(x, 0), new Site(99, 100, 1, -1, true));
		blocks.put(SPILL, dry(100));
		return blocks;
	}

	private static TarnSpillway.Path fallback(Map<Point, Site> blocks, boolean directPointer) {
		var course = new Course(0, 1, -1, 0.25, DONOR, SPILL, RECEIVER, 8, (x, z) -> true, directPointer, 2);
		return new TarnSpillway(course, (x, z) -> blocks.getOrDefault(new Point(x, z), WALL), key -> false, () -> true).fit();
	}

	@Test
	void alternateWetFacesStayInTheOutgoingSpillSector() {
		var course = new Course(0, 1, -1, 12, DONOR, SPILL, RECEIVER, 8, (x, z) -> true);
		assertTrue(course.facesSpill(new Point(0, 1), 1));
		assertFalse(course.facesSpill(new Point(-3, 0), 0));
		assertFalse(course.facesSpill(new Point(0, 1), 2));
	}

	@Test
	void naturalTwelveBlockCliffHasAFedLipAndAnOpenTwoDeepPlungeWithLevelRunout() {
		Map<Point, Site> valley = valley(88);
		var path = fit(valley, key -> false);
		assertNotNull(path);
		assertEquals(new Point(0, 0), path.source());
		assertEquals(new Point(5, 0), path.receiver());
		assertEquals(5, path.horizontalEdges());
		assertEquals(12, path.maximumDrop());
		assertEquals(2, path.maximumCut());
		assertEquals(new RillPlan.Column(1, 0, 99, 100, RillPlan.Role.TARN_CREEK), path.columns().get(0));
		assertEquals(new RillPlan.Column(2, 0, 86, 88, RillPlan.Role.PLUNGE), path.columns().get(1));
		assertEquals(new RillPlan.Column(3, 0, 87, 88, RillPlan.Role.TARN_CREEK), path.columns().get(2));
		assertEquals(new RillPlan.Column(4, 0, 87, 88, RillPlan.Role.TARN_CREEK), path.columns().get(3));
		assertEquals(new Point(-1, 0), path.sourceSupport());
		assertEquals(new Point(6, 0), path.receiverSupport());
		assertEquals(path, fit(valley, key -> false));
		assertNull(fit(valley(87), key -> false), "A thirteen-block cliff exceeds the twelve-block natural fall limit");
	}

	@Test
	void aLowOpenPoolSideAnUnfedLipOrAnImmediateSecondDropEachRejectTheFall() {
		var openSide = valley(88);
		openSide.put(new Point(2, 1), new Site(88, Site.NO_WATER, -1, -1, false));
		assertNull(fit(openSide, key -> false));

		var wrongLip = valley(88);
		wrongLip.put(new Point(1, 1), new Site(100, Site.NO_WATER, -1, -1, false));
		assertNull(fit(wrongLip, key -> false));

		var noOutlet = valley(88);
		noOutlet.put(new Point(2, 0), dry(90));
		for (int x = 2; x <= 3; x++) {
			for (int z : new int[] { -1, 1 }) noOutlet.put(new Point(x, z), new Site(90, Site.NO_WATER, -1, -1, false));
		}
		assertNull(fit(noOutlet, key -> false), "The plunge pool requires a level wetted outlet before a second drop");
	}

	@Test
	void bankedNaturalStepsCanDescendToAPlungeButTwelveBlocksAppliesToTheWholeUninterruptedFall() {
		var path = stepped(88);
		assertNotNull(path);
		assertEquals(RillPlan.Role.PLUNGE, path.columns().stream().filter(c -> c.x() == 4).findFirst().orElseThrow().role());
		assertNotEquals(RillPlan.Role.PLUNGE, path.columns().stream().filter(c -> c.x() == 2).findFirst().orElseThrow().role());
		assertNull(stepped(87), "A series of natural rock steps must also land within twelve vertical blocks");
	}

	private static TarnSpillway.Path stepped(int lower) {
		var blocks = new HashMap<Point, Site>();
		for (int x = -2; x <= 0; x++) blocks.put(new Point(x, 0), new Site(97, 100, 0, -1, true));
		int[] grade = {100, 96, 92, lower, lower, lower};
		for (int i = 0; i < grade.length; i++) blocks.put(new Point(i + 1, 0), dry(grade[i]));
		for (int x = 4; x <= 6; x++) {
			for (int z : new int[] { -1, 1 }) blocks.put(new Point(x, z), new Site(lower + 1, Site.NO_WATER, -1, -1, false));
		}
		for (int x = 7; x <= 9; x++) blocks.put(new Point(x, 0), new Site(lower - 4, lower, 1, -1, true));
		var course = new Course(0, 1, -1, 100 - lower, DONOR, SPILL, new Point(7, 0), 8, (x, z) -> x >= -2 && x <= 7 && Math.abs(z) <= 2);
		return new TarnSpillway(course, (x, z) -> blocks.getOrDefault(new Point(x, z), WALL), key -> false, () -> true).fit();
	}

	@Test
	void aSmallLowShelfIsWettedToItsNaturalRimAndAnOpenShelfIsRejected() {
		var contained = valley(88);
		contained.put(new Point(2, 1), dry(88));
		var path = fit(contained, key -> false);
		assertNotNull(path);
		assertTrue(path.columns().contains(new RillPlan.Column(2, 1, 87, 88, RillPlan.Role.TARN_CREEK)));
		assertEquals(5, path.horizontalEdges());
		contained.put(new Point(2, 2), dry(88));
		assertNull(fit(contained, key -> false));
	}

	@Test
	void onlyOneColumnOfAHighNotchMayBeCutAndTheIndexedCoreRemainsTheSourceAndReceiver() {
		var notch = valley(88);
		notch.put(SPILL, dry(103));
		assertEquals(4, fit(notch, key -> false).maximumCut());
		notch.put(new Point(2, 0), dry(103));
		assertNull(fit(notch, key -> false));

		var isolated = valley(88);
		isolated.put(new Point(-1, 0), WALL);
		assertNull(fit(isolated, key -> false));

		var wrongReceiver = valley(88);
		for (int x = 5; x <= 7; x++) wrongReceiver.put(new Point(x, 0), new Site(84, 88, 3, -1, true));
		assertNull(fit(wrongReceiver, key -> false));
		assertNull(fit(valley(88), key -> key == new Point(3, 1).key()));
	}

	@Test
	void adjacentShoreFacesShareAFailedCorridorProjectionWithoutASurvey() {
		var rejected = new Point(12, -7);
		var projections = new HashMap<Point, Integer>();
		var course = new Course(0, 1, -1, 10, new Point(0, 0), new Point(4, 0), new Point(4, 4), 10, (x, z) -> {
			projections.merge(new Point(x, z), 1, Integer::sum);
			int dx = Math.max(0, Math.max(-x, x - 4));
			int dz = Math.max(0, Math.max(-z, z - 4));
			return dx * dx + dz * dz <= 100;
		});
		var fitter = new TarnSpillway(course, (x, z) -> {
			Point p = new Point(x, z);
			assertNotEquals(rejected, p);
			if (p.equals(course.receiver())) return new Site(87, 90, 1, -1, true);
			if (x >= 0 && z <= 0 && p.distanceSquared(course.spill()) <= 100) return new Site(97, 100, 0, -1, true);
			return WALL;
		}, key -> false, () -> true);
		assertNull(fitter.fit());
		// Both (11,-7) and (12,-6) reach this coordinate beyond the flood.
		assertEquals(1, projections.get(rejected).intValue());
		assertTrue(projections.values().stream().allMatch(count -> count == 1));
	}

	@Test
	void exhaustedDomainAndRouteOnlyReuseRealSurveyRows() {
		var course = new Course(0, 1, -1, 12, DONOR, SPILL, new Point(100, 0), 32, (x, z) -> true);
		var donor = new Site(97, 100, 0, -1, true);
		int[] calls = {0};
		RillPlanner.Survey survey = (x, z) -> {
			calls[0]++;
			return x == DONOR.x() && z == DONOR.z() ? donor : null;
		};
		long[] grant = {0};
		var last = new TarnSpillway(course, survey, key -> false, () -> true, 640_000 - 639_999, bytes -> grant[0] = bytes);
		assertEquals(donor, last.at(DONOR));
		long oneRow = last.bytes();
		assertFalse(last.domainExhausted());
		assertNull(last.fit());
		assertTrue(last.domainExhausted());
		assertEquals(donor, last.at(DONOR));
		assertEquals(1, calls[0]);
		assertEquals(oneRow, last.bytes(), "the 797 unsurveyed receiver candidates add no rows");
		assertEquals(oneRow, grant[0]);

		calls[0] = 0;
		var local = new TarnSpillway(course, survey, key -> false, () -> true, 640_000);
		assertEquals(donor, local.at(DONOR));
		for (int x = 1; x < 15_000; x++) {
			var point = new Point(x, 5);
			assertFalse(local.at(point).eligible());
			assertFalse(local.at(point).eligible());
		}
		assertFalse(local.at(new Point(15_000, 5)).eligible());
		assertEquals(donor, local.at(DONOR));
		assertEquals(15_000, calls[0]);
		assertFalse(local.domainExhausted());
	}

	@Test
	void canonicalSpillTrace() throws Exception {
		var sites = valley(88);
		var course = new Course(0, 1, -1, 12, DONOR, SPILL, RECEIVER, 8, (x, z) -> x >= -2 && x <= 5 && Math.abs(z) <= 2);
		var digest = java.security.MessageDigest.getInstance("SHA-256");
		var point = java.nio.ByteBuffer.allocate(8);
		int[] calls = new int[2];
		long[] capacity = new long[1];
		var fitter = new TarnSpillway(course, (x, z) -> {
			digest.update(point.clear().putInt(x).putInt(z).array());
			calls[0]++;
			return sites.getOrDefault(new Point(x, z), WALL);
		}, key -> false, () -> {
			digest.update((byte) 1);
			calls[1]++;
			return true;
		}, bytes -> capacity[0] = bytes);
		var path = fitter.fit();
		assertNotNull(path);
		assertEquals(fitter.bytes(), capacity[0]);
		assertEquals(32, calls[0]);
		assertEquals(21, calls[1]);
		digest.update(path.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
		assertEquals("75885c4ae81d24295efd34c6c4e71a661a5c9389f9b5c567b9bece6280f9d25a",
			java.util.HexFormat.of().formatHex(digest.digest()));
	}

	@Test
	void equalCostShoresUseSignedZBeforeDiscoveryOrder() {
		// The flood reaches +2 first. The two four-column routes have identical costs and estimates.
		var course = new Course(0, 1, -1, 0.25, DONOR, SPILL, RECEIVER, 8,
			(x, z) -> x >= 1 && x <= 4 && Math.abs(z) == 2);
		var path = new TarnSpillway(course, (x, z) -> {
			if (x == 5 && Math.abs(z) <= 2) return new Site(97, 100, 1, -1, true);
			if (x == -2 && Math.abs(z) <= 2 || x >= -1 && x <= 0 && Math.abs(z) == 2) return new Site(97, 100, 0, -1, true);
			return course.corridor().includes(x, z) ? dry(100) : WALL;
		}, key -> false, () -> true).fit();
		assertNotNull(path);
		assertEquals(new Point(0, -2), path.source());
		assertEquals(new Point(5, -2), path.receiver());
	}

	private static TarnSpillway.Path fit(Map<Point, Site> sites, LongPredicate occupied) {
		var course = new Course(0, 1, -1, 12, DONOR, SPILL, RECEIVER, 8, (x, z) -> x >= -2 && x <= 5 && Math.abs(z) <= 2);
		return new TarnSpillway(course, (x, z) -> sites.getOrDefault(new Point(x, z), WALL), occupied, () -> true).fit();
	}

	@Test
	void aLocalThreeDeepLedgeCanOpenButTheSameShelfCannotBecomeALongTrench() {
		assertNotNull(bench(5));
		assertNull(bench(6), "Six consecutive three-block cuts excavate a broad bank");
	}

	private static TarnSpillway.Path bench(int width) {
		var blocks = new HashMap<Point, Site>();
		for (int x = -2; x <= 0; x++) blocks.put(new Point(x, 0), new Site(97, 100, 0, -1, true));
		for (int x = 1; x <= width; x++) blocks.put(new Point(x, 0), dry(102));
		Point receiver = new Point(width + 1, 0);
		for (int x = receiver.x(); x <= receiver.x() + 2; x++) blocks.put(new Point(x, 0), new Site(97, 100, 1, -1, true));
		var course = new Course(0, 1, -1, 0.2, DONOR, SPILL, receiver, 8, (x, z) -> x >= -2 && x <= receiver.x() && Math.abs(z) <= 2);
		return new TarnSpillway(course, (x, z) -> blocks.getOrDefault(new Point(x, z), WALL), key -> false, () -> true).fit();
	}

	private static Map<Point, Site> valley(int lower) {
		var valley = new HashMap<Point, Site>();
		for (int x = -2; x <= 0; x++) valley.put(new Point(x, 0), new Site(97, 100, 0, -1, true));
		valley.put(SPILL, dry(100));
		for (int x = 2; x <= 4; x++) {
			valley.put(new Point(x, 0), dry(lower));
			for (int side : new int[] { -1, 1 }) {
				valley.put(new Point(x, side), new Site(lower + 1, Site.NO_WATER, -1, -1, false));
			}
		}
		for (int x = 5; x <= 7; x++) valley.put(new Point(x, 0), new Site(lower - 4, lower, 1, -1, true));
		return valley;
	}

	private static Site dry(int y) { return new Site(y, Site.NO_WATER, -1, -1, true); }
}
