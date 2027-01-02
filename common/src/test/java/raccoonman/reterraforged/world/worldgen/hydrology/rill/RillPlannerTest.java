package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Survey;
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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;

class RillPlannerTest {
	private static final int WIDTH = 16;
	private static final int HEIGHT = 11;
	private static final int SPACING = 8;
	private static final int ROW = 5;
	private static final int Z = ROW * SPACING;
	private static final int HEAD = 8 * SPACING;
	private static final double SEA = 62;
	private static final int[] DX = { 1, 0, -1, 0 };
	private static final int[] DZ = { 0, 1, 0, -1 };

	@Test
	void aDeferredBankStillDecidesTheRouteAndCostsOneSurvey() {
		Fixture fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		Survey ground = sourceSurvey(Z, 0);
		var expected = RillPlanner.plan(fixture.input, solved, ground);
		var screened = new Survey() {
			int reads;

			@Override public boolean mayHaveRiver(int x, int z) {
				return x >= HEAD && Math.abs(z - Z) <= 1;
			}

			@Override public Site at(int x, int z) {
				this.reads++;
				return ground.at(x, z);
			}
		};
		var actual = RillPlanner.plan(fixture.input, solved, screened);
		assertEquals(1, actual.metrics().fittedSources());
		assertEquals(expected.metrics(), actual.metrics());
		assertEquals(expected.witnesses(), actual.witnesses());
		assertEquals(expected.plan().columns(), actual.plan().columns());
		assertTrue(screened.reads < actual.metrics().surveyedColumns());
	}

	@Test
	void compositionBoundsCoverPlannerGrantsAndHistoricalLakeIds() {
		var fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		int nodes = fixture.state.flags.length;
		long coarse = RillPlanner.coarseBytes(nodes, SPACING);
		long prior = RillPlanner.aprioriPlanningBytes(nodes, SPACING, false);
		long source = RillPlanner.actualPlanningBytes(nodes, SPACING, solved.network.streams.size(), fixture.state.lakeCount, false);
		var grants = new java.util.ArrayList<Long>();
		var result = RillPlanner.planForPreparation(fixture.input, fixture.state, fixture.routing, solved.network,
			sourceSurvey(Z, 0), grants::add);
		assertEquals(coarse, grants.getFirst().longValue());
		assertEquals(coarse + result.plan().bytes(), grants.getLast().longValue());
		assertTrue(!result.plan().isEmpty() && grants.stream().allMatch(bytes -> bytes <= source));
		assertTrue(source < prior);
		assertEquals(coarse, RillPlanner.actualPlanningBytes(nodes, SPACING, 0, 0, false));
		assertEquals(RillPlanner.aprioriPlanningBytes(nodes, SPACING, true),
			RillPlanner.actualPlanningBytes(nodes, SPACING, 0, nodes + 17, true));
		assertEquals(128_605_584L, RillPlanner.aprioriPlanningBytes(640_000, SPACING, true)
			- RillPlanner.aprioriPlanningBytes(640_000, SPACING, false));
		assertEquals(12_493_584L, RillPlanner.Frontier.peakBytes(), "503 pages plus both best tables");
		assertEquals(49_414_272L, TarnSpillway.queueBytes(16), "955 shared pages, grades, shores and best resize");
		assertEquals(49_393_920L, TarnSpillway.queueBytes(SPACING));
		assertThrows(IllegalArgumentException.class, () -> RillPlanner.aprioriPlanningBytes(-1, SPACING, false));
		assertThrows(IllegalArgumentException.class, () -> RillPlanner.aprioriPlanningBytes(nodes, Double.NaN, false));
		assertThrows(IllegalArgumentException.class, () -> RillPlanner.actualPlanningBytes(nodes, SPACING, nodes + 1, 0, false));
		assertThrows(ArithmeticException.class, () -> RillPlanner.aprioriPlanningBytes(1 << 28, Double.MIN_VALUE, false));
	}

	@Test
	void ordinarySearchFundsTheWholeRouteBeforeSamplingAndReleasesOnFailure() {
		var fixture = new Fixture(16, SolveControl.NONE);
		fixture.source(ROW);
		var network = fixture.solve(1, null).network;
		var head = network.streams.getFirst();
		head.x[0] = 128;
		head.z[0] = 80;
		head.water[0] = 80;
		long coarse = RillPlanner.coarseBytes(fixture.state.flags.length, 16);
		long route = coarse + RillPlanner.ordinarySearchBytes(false);
		var grants = new ArrayList<Long>();
		var result = RillPlanner.planForPreparation(fixture.input, fixture.state, fixture.routing, network, (x, z) -> {
			assertEquals(route, grants.getLast().longValue());
			return dry(100, true);
		}, grants::add);
		assertEquals(441, result.metrics().surveyedColumns());
		assertEquals(List.of(coarse, route, coarse), grants);
		assertTrue(route >= coarse + 4 * RillPlanner.arrayBytes(8L * 512) + 441 * 64L);

		grants.clear();
		var refusal = new IllegalStateException("unfunded search");
		var cleanup = new CancellationException("releasing the grant");
		assertSame(refusal, assertThrows(IllegalStateException.class, () ->
			RillPlanner.planForPreparation(fixture.input, fixture.state, fixture.routing, network, (x, z) -> {
				throw new AssertionError("surveyed before grant");
			}, bytes -> {
				grants.add(bytes);
				if (bytes > coarse) throw refusal;
				if (bytes == 0) throw cleanup;
			})));
		assertEquals(List.of(coarse, route, 0L), grants);
		assertSame(cleanup, refusal.getSuppressed()[0]);

		grants.clear();
		var stopped = new CancellationException("survey stopped");
		assertSame(stopped, assertThrows(CancellationException.class, () ->
			RillPlanner.planForPreparation(fixture.input, fixture.state, fixture.routing, network,
				(x, z) -> { throw stopped; }, grants::add)));
		assertEquals(List.of(coarse, route, 0L), grants);
	}

	@Test
	void builderPeakIncludesTheLastPartialTrim() {
		long[] peak = {0};
		int capacity = RillPlan.MAXIMUM_PLANNED_COLUMNS;
		int columns = capacity - 1;
		// The directory is gone during the trim, but both coordinate arrays and the full value array coexist.
		// Creek steps use a seventeenth bit, so the builder now needs an int per step.
		long coordinates = RillPlanner.arrayBytes((long) capacity * Long.BYTES);
		long trimmed = RillPlanner.arrayBytes((long) columns * Long.BYTES);
		long values = RillPlanner.arrayBytes((long) capacity * (RiverPieces.CREEKS.on() ? Integer.BYTES : Short.BYTES));
		try (var builder = new RillPlan.Builder(bytes -> peak[0] = Math.max(peak[0], bytes))) {
			for (int z = 0; z < columns; z++) builder.put(z, new RillPlan.Column(0, z, 80, 81));
			var plan = builder.finish();
			assertEquals(coordinates + trimmed + values, peak[0]);
			assertEquals(peak[0], RillPlan.actualBuilderBytes(columns));
			assertEquals(peak[0], RillPlan.aprioriBuilderBytes());
			assertTrue(RillPlan.actualBuilderBytes(columns + 1) < peak[0]);
			assertEquals(plan.bytes() + 112, RillPlan.actualResultBytes(columns));
		}
		assertEquals(0L, RillPlan.actualBuilderBytes(0));
		assertEquals(0L, RillPlan.actualResultBytes(0));
		// The immutable plan always stores ints and retains the plan and list shells.
		assertEquals(48L + 64L + coordinates + RillPlanner.arrayBytes((long) capacity * Integer.BYTES), RillPlan.aprioriResultBytes());
		assertThrows(IllegalArgumentException.class, () -> RillPlan.actualBuilderBytes(capacity + 1));
	}

	@Test
	void cheaperReplacementLeavesTheOldHeapRowStale() {
		var cell = new RillPlanner.Cell(1, -2, new Site(75, 77, -1, 1, true), null, 0);
		var queue = new RillPlanner.Frontier(i -> cell, true);
		var seed = new RillPlanner.StateKey(0x1fffffffeL, 77, 75, 77, 2, -1, 0, false);
		queue.offer(cell, null, seed, 0, 3, 5);
		queue.offer(cell, null, seed, 0, 2, 4);
		assertEquals(2.0, queue.remove().cost());
		assertEquals(1, queue.size);
		assertNull(queue.remove());
	}

	@Test
	void packedBuilderRetainsOverwritesAcrossGrowth() {
		var grants = new java.util.ArrayList<Long>();
		var expected = new java.util.TreeMap<Integer, RillPlan.Column>();
		try (var builder = new RillPlan.Builder(grants::add)) {
			for (int z = 75; z >= -75; z--) {
				var value = new RillPlan.Column(-9, z, -2032, -2031);
				long key = (-9L << 32) | Integer.toUnsignedLong(z);
				builder.put(key, value);
				expected.put(z, value);
				assertTrue(builder.containsKey(key));
			}
			var changed = new RillPlan.Column(-9, -3, 2026, 2031, RillPlan.Role.TARN_CREEK);
			builder.put((-9L << 32) | Integer.toUnsignedLong(-3), changed);
			expected.put(-3, changed);
			var plan = builder.finish();
			assertEquals(java.util.List.copyOf(expected.values()), plan.columns());
			assertEquals(changed, plan.at(-9, -3));
			assertEquals(plan.bytes(), grants.getLast());
		}
	}

	@Test
	void legacySingleLaneSpringPreservesProbesChecksColumnsAndFirstFailure() {
		// 4762d9fa RillPlanner, lines 131-167, 457-458, 730-788, 844-867, 901-914.
		// One wet seed and exactly one feasible height per step remove all heap ties.
		// The original x-major radius-eight disk is followed by the first pop check.
		var expected = new ArrayList<String>();
		expected.add("check");
		expected.add("check");
		for (int x = 56; x <= 72; x++) {
			for (int z = 32; z <= 48; z++) {
				if ((x - 64) * (x - 64) + (z - 40) * (z - 40) <= 64) expected.add(x + "," + z);
			}
		}
		int firstPop = expected.size();
		expected.add("check");
		// The disk already contains every probe until x=56. The westward path
		// first reads +z, the next center, then the opposite bank at each step.
		for (int x = 56; x >= 52; x--) {
			expected.add(x + ",41");
			expected.add((x - 1) + ",40");
			expected.add(x + ",39");
		}
		var events = new ArrayList<String>();
		int[] checks = {0};
		var fixture = new Fixture(SPACING, new SolveControl() {
			@Override public boolean cancelled() {
				events.add("check");
				return ++checks[0] == 3;
			}
			@Override public void progress(String stage, double fraction) {}
		});
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		var head = solved.network.streams.getFirst();
		head.x[0] = 64;
		head.z[0] = 40;
		head.water[0] = 80;
		var fault = new IllegalStateException("survey failed");
		String[] failedProbe = {null};
		Survey lane = (x, z) -> {
			String probe = x + "," + z;
			events.add(probe);
			if (probe.equals(failedProbe[0])) throw fault;
			if (z != 40 || x < 52 || x > 64) return dry(100, false);
			if (x == 64) return new Site(79, 80, -1, 0, true);
			return dry(x >= 62 ? 80 : x == 61 ? 86 : 84, true);
		};
		checks[0] = 3;
		var result = RillPlanner.plan(fixture.input, solved, lane);
		assertEquals(expected, events);
		var columns = new ArrayList<RillPlan.Column>();
		for (int x = 52; x <= 63; x++) {
			int water = x < 62 ? 84 : 80;
			columns.add(new RillPlan.Column(x, 40, water - 1, water, RillPlan.Role.CREEK));
		}
		assertEquals(columns, result.plan().columns());
		assertEquals(new RillPlanner.Witness(52, 40, 84, 64, 40, 79, 80, -1, -1, 0, 4), result.witnesses().source());
		assertEquals(new RillPlanner.Metrics(1, 1, 0, 0, 0, 0, 0, 0, 8064.0, 212, 13, 14, 3, false), result.metrics());

		// Fail on opposite sides of the legacy first-pop cancellation boundary.
		events.clear();
		checks[0] = 0;
		failedProbe[0] = "56,41";
		assertThrows(CancellationException.class, () -> RillPlanner.plan(fixture.input, solved, lane));
		assertEquals(expected.subList(0, firstPop + 1), events);
		events.clear();
		checks[0] = 0;
		failedProbe[0] = "72,40";
		assertSame(fault, assertThrows(IllegalStateException.class, () -> RillPlanner.plan(fixture.input, solved, lane)));
		assertEquals(expected.subList(0, firstPop), events);
	}

	@Test
	void canonicalSpringSearch() throws Exception {
		var fixture = new Fixture();
		fixture.source(ROW);
		var result = RillPlanner.plan(fixture.input, fixture.solve(1, null), sourceSurvey(Z, 0));
		var digest = java.security.MessageDigest.getInstance("SHA-256");
		try (var stream = new java.io.DataOutputStream(new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest))) {
			for (var c : result.plan().columns()) {
				stream.writeInt(c.x());
				stream.writeInt(c.z());
				stream.writeInt(c.bedY());
				stream.writeInt(c.waterY());
				stream.writeByte(c.role().ordinal());
			}
			stream.writeUTF(result.metrics().toString());
			stream.writeUTF(result.witnesses().toString());
		}
		assertEquals("fcb4aca21c3835f7bed486e8297b8c7221da48a89ecb19cbb0767372e00a6fb2",
			java.util.HexFormat.of().formatHex(digest.digest()));
		assertEquals(457, result.metrics().surveyedColumns());
		assertEquals(14865, result.metrics().searchStates());
	}

	@Test
	void reliefAboveTheActualHeadQualifiesAOneWideSpringBelowTheOldElevationGate() {
		Fixture fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		Survey survey = sourceSurvey(Z, 0);
		var result = RillPlanner.plan(fixture.input, solved, survey);
		assertEquals(1, result.metrics().eligibleSources());
		assertEquals(1, result.metrics().fittedSources());
		var witness = result.witnesses().source();
		assertNotNull(witness);
		assertTrue(witness.startWaterY() < SEA + 72);
		assertTrue(witness.startWaterY() - witness.endWaterY() >= 4);
		assertEquals(80, witness.endWaterY());
		assertEquals(0, witness.toStream());
		assertTrue(witness.maximumDrop() >= 1 && witness.maximumDrop() <= 4);
		assertEquals(1, adjacentColumns(result.plan(), witness.startX(), witness.startZ()));
		assertAllColumnsContained(result, survey);

		// Raising only the channel's water removes the relative relief.
		var channel = solved.network.streams.getFirst();
		channel.water[0] = 120;
		var raisedHead = RillPlanner.plan(fixture.input, solved, survey);
		assertEquals(0, raisedHead.metrics().eligibleSources());
		assertTrue(raisedHead.plan().isEmpty());
	}

	@Test
	void withNaturalCoursesASpringLiesFourWidthsAboveTheHeadOfItsRiver() {
		Fixture fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		Survey survey = sourceSurvey(Z, 0);
		double[] width = solved.network.streams.getFirst().width;
		assertSame(fixture.parameters, solved.network.params);
		fixture.parameters.naturalCourses = false;
		var ordinary = RillPlanner.plan(fixture.input, solved, survey);
		int before = HEAD - ordinary.witnesses().source().startX();
		assertTrue(before < 4 * 9 - 2);
		for (int blocks : new int[]{2, 6, 9}) {
			width[0] = blocks;
			fixture.parameters.naturalCourses = false;
			assertEquals(ordinary.plan().columns(), RillPlanner.plan(fixture.input, solved, survey).plan().columns());
			fixture.parameters.naturalCourses = true;
			var natural = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(1, natural.metrics().fittedSources());
			// The spring may lie two blocks nearer along the guide than its rill is long.
			assertTrue(HEAD - natural.witnesses().source().startX() >= 4 * blocks - 2);
			assertAllColumnsContained(natural, survey);
			if (4 * blocks <= 12) assertEquals(ordinary.plan().columns(), natural.plan().columns());
		}
		// No spring is that far away.
		width[0] = 40;
		assertTrue(RillPlanner.plan(fixture.input, solved, survey).plan().isEmpty());
	}

	@Test
	void reservationVetoStopsTheRouteAndTheSearchCanBypassALocalReservation() {
		Fixture fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		Survey survey = sourceSurvey(Z, 0);
		Survey barrier = (x, z) -> x == 52 ? reserved(survey.at(x, z)) : survey.at(x, z);
		var stopped = RillPlanner.plan(fixture.input, solved, barrier);
		assertEquals(1, stopped.metrics().eligibleSources());
		assertEquals(0, stopped.metrics().fittedSources());
		assertTrue(stopped.plan().isEmpty());

		Survey local = (x, z) -> x == 52 && z == Z ? reserved(survey.at(x, z)) : survey.at(x, z);
		var fitted = RillPlanner.plan(fixture.input, solved, local);
		assertEquals(1, fitted.metrics().fittedSources());
		assertNull(fitted.plan().at(52, Z));
		assertTrue(fitted.plan().columns().stream().anyMatch(column -> column.x() == 52));
		assertAllColumnsContained(fitted, local);

		Survey narrowBarrier = (x, z) -> x == 52 && Math.abs(z - Z) <= 4 ? reserved(survey.at(x, z)) : survey.at(x, z);
		var broader = RillPlanner.plan(fixture.input, solved, narrowBarrier);
		assertEquals(1, broader.metrics().fittedSources());
		assertTrue(broader.plan().columns().stream().anyMatch(column -> column.x() == 52 && Math.abs(column.z() - Z) >= 5));
		assertAllColumnsContained(broader, narrowBarrier);
	}

	@Test
	void theGrooveChoosesAShallowChannelEdgeOrRampsToTheSurveyedBed() {
		Fixture fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		Survey survey = sourceSurvey(Z, 0);
		Survey oneDeepEdge = (x, z) -> withChannelBed(survey.at(x, z), x == HEAD ? 79 : 78);
		var shallow = RillPlanner.plan(fixture.input, solved, oneDeepEdge);
		assertEquals(1, shallow.metrics().fittedSources());
		assertEquals(79, shallow.witnesses().source().endBedY());
		assertEquals(79, channelLip(shallow).bedY());

		Survey threeDeep = (x, z) -> withChannelBed(survey.at(x, z), 77);
		var ramped = RillPlanner.plan(fixture.input, solved, threeDeep);
		assertEquals(1, ramped.metrics().fittedSources());
		assertEquals(77, ramped.witnesses().source().endBedY());
		assertEquals(80, ramped.witnesses().source().endWaterY());
		RillPlan.Column lip = channelLip(ramped);
		assertEquals(77, lip.bedY());
		assertEquals(80, lip.waterY());
		assertEquals(78, onlyAdjacent(ramped.plan(), lip.x(), lip.z()).bedY());
		assertAllColumnsContained(ramped, threeDeep);

		Survey tooDeep = (x, z) -> withChannelBed(survey.at(x, z), 76);
		var stopped = RillPlanner.plan(fixture.input, solved, tooDeep);
		assertEquals(1, stopped.metrics().eligibleSources());
		assertEquals(0, stopped.metrics().fittedSources());
		assertTrue(stopped.plan().isEmpty());
	}

	@Test
	void aContainedThreeBlockBenchCanCarryAHeadwaterWithEnoughRelief() {
		Fixture fixture = new Fixture();
		fixture.source(ROW);
		var solved = fixture.solve(1, null);
		Survey survey = sourceSurvey(Z, 0);
		// The two banks keep the water at 80 through a flat, three-column bench that the route must cross.
		Survey bench = (x, z) -> {
			if (x >= HEAD - 4 && x <= HEAD - 2) return z == Z ? dry(82, true) : dry(81, false);
			Site site = survey.at(x, z);
			return Math.abs(z - Z) <= 1 ? site : reserved(site);
		};
		var result = RillPlanner.plan(fixture.input, solved, bench);
		assertEquals(1, result.metrics().eligibleSources());
		assertEquals(1, result.metrics().fittedSources(), "The contained bench should fit with a three-block cut");
		assertEquals(3, result.metrics().maximumCut());
		var middle = result.plan().at(HEAD - 3, Z);
		assertEquals(79, middle.bedY());
		assertEquals(80, middle.waterY());
		var witness = result.witnesses().source();
		assertTrue(witness.startWaterY() - witness.endWaterY() >= 4);
		assertAllColumnsContained(result, bench);
	}

	@Test
	void indexedSpillJoinsSurveyedLowerLakeWithSupportedDropsAndPreservesBothPlanes() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(false);
		var result = RillPlanner.plan(fixture.input, solved, survey);
		assertEquals(1, result.metrics().candidateChains());
		assertEquals(1, result.metrics().fittedChains());
		assertEquals(11, result.plan().columns().size());
		assertEquals(2, result.witnesses().chain().maximumDrop());
		assertEquals(0, result.witnesses().chain().fromLake());
		assertEquals(1, result.witnesses().chain().toLake());
		assertEquals(42, result.witnesses().chain().startX());
		assertEquals(Z, result.witnesses().chain().startZ());
		assertEquals(100, result.witnesses().chain().startWaterY());
		assertEquals(100, result.plan().at(43, Z).waterY());
		assertEquals(94, result.witnesses().chain().endWaterY());
		assertNull(result.plan().at(42, Z));
		assertNull(result.plan().at(54, Z));
		assertAllColumnsContained(result, survey);

		fixture.state.lakeOutlet[0] = -1;
		assertEquals(0, RillPlanner.plan(fixture.input, solved, survey).metrics().candidateChains());
	}

	@Test
	void anIsolatedWetColumnOnTheSpillLineCannotSupplyTheRill() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(false);
		Survey isolated = (x, z) -> {
			if (z == Z && x == 43) return dry(103, true);
			if (z == Z && x == 47) return new Site(97, 100, 0, -1, true);
			if (z == Z && x == 48) return dry(100, true);
			return survey.at(x, z);
		};
		var stopped = RillPlanner.plan(fixture.input, solved, isolated);
		assertEquals(1, stopped.metrics().candidateChains());
		assertTrue(stopped.plan().isEmpty());

		Survey connected = (x, z) -> z == Z && x >= 43 && x <= 46
			? new Site(97, 100, 0, -1, true) : isolated.at(x, z);
		var fitted = RillPlanner.plan(fixture.input, solved, connected);
		assertEquals(1, fitted.metrics().fittedChains());
		assertEquals(47, fitted.witnesses().chain().startX());
		assertEquals(100, fitted.plan().at(48, Z).waterY());
		assertAllColumnsContained(fitted, connected);
	}

	@Test
	void aSpillStartsOnTheSurveyedPlaneAndRejectsAFourBlockCut() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(false);
		Survey higherPlane = (x, z) -> {
			Site site = survey.at(x, z);
			if (site.lake() == 0) return new Site(98, 101, 0, -1, true);
			if (z == Z && x == 43) return dry(103, true);
			if (z == Z && x == 44) return dry(99, true);
			return site;
		};
		var fitted = RillPlanner.plan(fixture.input, solved, higherPlane);
		assertEquals(1, fitted.metrics().fittedChains());
		assertEquals(101, fitted.witnesses().chain().startWaterY());
		assertEquals(101, fitted.plan().at(43, Z).waterY());
		assertEquals(100, fitted.plan().at(43, Z).bedY());
		assertEquals(3, fitted.metrics().maximumCut());
		assertAllColumnsContained(fitted, higherPlane);

		Survey deepLip = (x, z) -> z == Z && x == 43 ? dry(104, true) : higherPlane.at(x, z);
		assertTrue(RillPlanner.plan(fixture.input, solved, deepLip).plan().isEmpty());
	}

	@Test
	void aOneColumnRimCanUseAFourBlockNotchAtTheLakePlane() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey baseline = lakeSurvey(false);
		Survey notch = (x, z) -> {
			if (x == 43 && z == Z) return dry(103, true);
			if (x == 43 && Math.abs(z - Z) == 1) return dry(104, false);
			return baseline.at(x, z);
		};
		var result = RillPlanner.plan(fixture.input, solved, notch);
		assertEquals(1, result.metrics().fittedChains(), "a narrow four-block lip joins its original lake plane");
		assertEquals(new RillPlan.Column(43, Z, 99, 100), result.plan().at(43, Z));
		assertEquals(4, result.metrics().maximumCut());
		assertEquals(1, result.plan().columns().stream()
			.filter(column -> notch.at(column.x(), column.z()).groundY() - column.bedY() == 4).count());
		assertAllColumnsContained(result, notch, 4);

		Survey broad = (x, z) -> x == 44 && z == Z ? dry(102, true) : notch.at(x, z);
		var rejected = RillPlanner.plan(fixture.input, solved, broad);
		assertTrue(rejected.plan().isEmpty(), "a raised exit makes the rim too broad for a four-block notch");
	}

	@Test
	void aCloserCliffDoesNotHideACuttableLipOnTheSameSpill() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		Survey baseline = lakeSurvey(false);
		Survey survey = (x, z) -> {
			if ((z == Z + 2 && x >= 40 && x <= 47) || (z == Z + 1 && x == 40)) {
				return new Site(97, 100, 0, -1, true);
			}
			return z == Z + 2 && x == 48 ? dry(104, true) : baseline.at(x, z);
		};
		var result = RillPlanner.plan(fixture.input, fixture.solve(1, null), survey);
		assertEquals(1, result.metrics().fittedChains(), "a closer uncuttable face must not hide the usable spill lip");
		assertEquals(100, result.plan().at(43, Z).waterY());
		assertNull(result.plan().at(48, Z + 2));
		assertAllColumnsContained(result, survey);
	}

	@Test
	void aFallCanLandInsideTheLinkBeforeJoiningTheLowerLakePlane() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		Survey baseline = lakeSurvey(false);
		Survey survey = (x, z) -> x == 52 && z == Z ? dry(97, true) : baseline.at(x, z);
		var result = RillPlanner.plan(fixture.input, fixture.solve(1, null), survey);
		assertEquals(1, result.metrics().fittedChains(), "a contained landing before the lower lake can take a drop");
		assertTrue(result.plan().at(52, Z).waterY() > 94);
		assertEquals(94, result.plan().at(53, Z).waterY());
		assertNull(result.plan().at(54, Z));
		assertAllColumnsContained(result, survey);

		Levels levels = new Levels(256, 63);
		WaterPlan before = FluvialWaterPlanner.plan(levels, (x, z) -> waterCell(levels, survey, RillPlan.EMPTY, x, z), 48, Z & ~15);
		WaterPlan after = FluvialWaterPlanner.plan(levels, (x, z) -> waterCell(levels, survey, result.plan(), x, z), 48, Z & ~15);
		int landing = WaterPlan.column(53 & 15, Z & 15);
		int lake = WaterPlan.column(54 & 15, Z & 15);
		assertTrue(after.waterTop(landing) >= 94);
		assertEquals(94, after.waterTop(lake));
		assertArrayEquals(before.profile(lake), after.profile(lake), "the drop does not raise or change the receiving lake");
	}

	@Test
	void aLakeLinkCanTakeAnAdjoiningFaceOfItsActualSpill() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		Survey baseline = lakeSurvey(false);
		Survey offsetMouth = (x, z) -> {
			if (z == Z + 3) return baseline.at(x, Z);
			if (z == Z && x >= 36 && x <= 42 || x == 40 && (z == Z + 1 || z == Z + 2)) {
				return new Site(97, 100, 0, -1, true);
			}
			return baseline.at(x, Z + 1);
		};
		var result = RillPlanner.plan(fixture.input, fixture.solve(1, null), offsetMouth);
		assertEquals(1, result.metrics().fittedChains(), "an adjoining banked face can carry the lake link");
		assertEquals(100, result.plan().at(43, Z + 3).waterY());
		assertEquals(94, result.plan().at(53, Z + 3).waterY());
		assertAllColumnsContained(result, offsetMouth);
	}

	private static Cell waterCell(Levels levels, Survey survey, RillPlan plan, int x, int z) {
		Site site = survey.at(x, z);
		Cell cell = new Cell();
		cell.height = levels.scale(site.groundY());
		var rill = plan.at(x, z);
		if (rill != null) {
			FluvialMarks.rill(cell, rill, levels.scale(rill.waterY()));
		} else if (site.lake() >= 0) {
			FluvialMarks.lake(cell, false, levels.scale(site.waterY()));
		}
		return cell;
	}

	@Test
	void aCliffBelowTheSpillCannotBeBypassedByLoweringTheFirstRillColumn() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		Survey survey = lakeSurvey(false);
		Survey cliff = (x, z) -> z == Z && x >= 44 && x <= 51 ? dry(95, true) : survey.at(x, z);
		var stopped = RillPlanner.plan(fixture.input, fixture.solve(1, null), cliff);
		assertEquals(1, stopped.metrics().candidateChains());
		assertEquals(0, stopped.metrics().fittedChains(), "The first rill column must match the surveyed lake surface");
		assertTrue(stopped.plan().isEmpty());
	}

	@Test
	void aDryBankAtTheSpillPlaneDoesNotContainTheRill() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(false);
		Survey levelBank = (x, z) -> x == 43 && z == Z + 1 ? dry(100, false) : survey.at(x, z);
		var stopped = RillPlanner.plan(fixture.input, solved, levelBank);
		assertEquals(1, stopped.metrics().candidateChains());
		assertEquals(0, stopped.metrics().fittedChains(), "A dry bank must extend above the incoming water plane");
		assertTrue(stopped.plan().isEmpty());
	}

	@Test
	void aLowFallBankOrAnUnsurveyedWetEndpointVetoesTheWholeLakeConnector() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(false);
		Survey lowBank = (x, z) -> x == 50 && z == Z + 1 ? dry(95, false) : survey.at(x, z);
		var stopped = RillPlanner.plan(fixture.input, solved, lowBank);
		assertEquals(1, stopped.metrics().candidateChains());
		assertEquals(0, stopped.metrics().fittedChains());
		assertTrue(stopped.plan().isEmpty());

		Survey wrongLake = (x, z) -> x >= 54 ? new Site(93, 94, 2, -1, z == Z) : survey.at(x, z);
		var noJoin = RillPlanner.plan(fixture.input, solved, wrongLake);
		assertEquals(1, noJoin.metrics().candidateChains());
		assertEquals(0, noJoin.metrics().fittedChains());
		assertTrue(noJoin.plan().isEmpty());
	}

	@Test
	void aLakeConnectorCanFitAThreeBlockCutAcrossFlatAndSteepTerrain() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(false);
		Survey flatRidge = (x, z) -> x == 48 && z == Z ? dry(100, true) : survey.at(x, z);
		var flat = RillPlanner.plan(fixture.input, solved, flatRidge);
		assertEquals(1, flat.metrics().fittedChains());
		assertEquals(3, flat.metrics().maximumCut());
		assertEquals(97, flat.plan().at(48, Z).bedY());
		assertAllColumnsContained(flat, flatRidge);

		Survey steepRidge = (x, z) -> z == Z && x == 47 ? dry(100, true)
			: z == Z && x == 48 ? dry(102, true) : z != Z && x == 48 ? dry(102, false) : survey.at(x, z);
		var result = RillPlanner.plan(fixture.input, solved, steepRidge);
		assertEquals(1, result.metrics().fittedChains());
		assertEquals(3, result.metrics().maximumCut());
		assertEquals(99, result.plan().at(48, Z).bedY());
		assertAllColumnsContained(result, steepRidge);
	}

	@Test
	void itWidensAtHalfTheRainWeightedChannelAreaWhenTheSecondColumnFits() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		Survey survey = lakeSurvey(false);
		Survey roomForTwo = (x, z) -> x == 48 && z == Z + 1 ? dry(99, true) : survey.at(x, z);
		for (int x = 5; x <= 7; x++) fixture.routing.area[node(x, ROW)] = 199;
		var narrow = RillPlanner.plan(fixture.input, fixture.solve(1, null), roomForTwo);
		assertEquals(1, narrow.metrics().fittedChains());
		assertNull(narrow.plan().at(48, Z + 1));
		for (int x = 5; x <= 7; x++) fixture.routing.area[node(x, ROW)] = 200;
		var wide = RillPlanner.plan(fixture.input, fixture.solve(1, null), roomForTwo);
		assertEquals(1, wide.metrics().fittedChains());
		assertEquals(98, wide.plan().at(48, Z + 1).waterY());
		assertAllColumnsContained(wide, roomForTwo);
		Survey levelBank = (x, z) -> x == 48 && z == Z + 2 ? dry(98, false) : roomForTwo.at(x, z);
		var contained = RillPlanner.plan(fixture.input, fixture.solve(1, null), levelBank);
		assertEquals(1, contained.metrics().fittedChains());
		assertNull(contained.plan().at(48, Z + 1));
		assertAllColumnsContained(contained, levelBank);
	}

	@Test
	void aFlatFeederKeepsItsShallowBedBeforeTheFall() {
		Fixture fixture = new Fixture();
		fixture.lakes(false);
		Survey survey = lakeSurvey(false);
		Survey bench = (x, z) -> {
			if (x == 45 && z == Z) return dry(100, true);
			return x == 46 && z == Z ? dry(102, true) : survey.at(x, z);
		};
		var result = RillPlanner.plan(fixture.input, fixture.solve(1, null), bench);
		assertEquals(1, result.metrics().fittedChains());
		assertEquals(100, result.plan().at(45, Z).waterY());
		assertEquals(99, result.plan().at(45, Z).bedY());
		assertAllColumnsContained(result, bench);
	}

	@Test
	void anInvisibleOutletFitsToTheActualStreamAndTheVisibleOutletIsPreserved() {
		Fixture fixture = new Fixture();
		fixture.lakes(true);
		var solved = fixture.solve(1, null);
		Survey survey = lakeSurvey(true);
		var missing = RillPlanner.plan(fixture.input, solved, survey);
		assertEquals(1, missing.metrics().requiredOutlets());
		assertEquals(1, missing.metrics().fittedOutlets());
		assertEquals(0, missing.witnesses().outlet().toStream());

		Survey separated = (x, z) -> {
			if (z == Z && x >= 36 && x <= 47) return new Site(97, 100, 0, -1, true);
			if (z == Z && x >= 48 && x <= 53) return new Site(91, 94, -1, 0, true);
			return survey.at(x, z);
		};
		var gap = RillPlanner.plan(fixture.input, solved, separated);
		assertEquals(0, gap.metrics().visibleOutlets());
		assertEquals(1, gap.metrics().requiredOutlets());
		assertTrue(gap.plan().isEmpty());

		Survey visible = (x, z) -> z == Z && x == 47 ? new Site(93, 100, 0, -1, true) : separated.at(x, z);
		var alreadyWet = RillPlanner.plan(fixture.input, solved, visible);
		assertEquals(1, alreadyWet.metrics().visibleOutlets());
		assertEquals(0, alreadyWet.metrics().requiredOutlets());
		assertTrue(alreadyWet.plan().isEmpty());
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void anOverflowFindsTheDrawnSegmentSixWidthsFromItsLatticeNode() {
		Fixture fixture = new Fixture();
		var solved = overflowFixture(fixture);
		var river = solved.network.streams.getFirst();
		double moved = 9 * SPACING - 6 * river.width[0];
		river.x = new double[] { moved, moved };
		Survey survey = overflowSurvey(100, 0, (int) moved);
		String key = "rtf.fluvial." + RiverPieces.BENDS.key();
		String before = System.setProperty(key, "false");
		try {
			// A lake overflow follows the surveyed receiving bank even when the bends pass did not draw it.
			var withoutBends = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(1, withoutBends.metrics().requiredOutlets());
			assertEquals(1, withoutBends.metrics().fittedOutlets());
			System.setProperty(key, "true");
			var result = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(withoutBends, result);
			assertEquals(1, result.metrics().requiredOutlets());
			assertEquals(1, result.metrics().fittedOutlets());
			assertEquals(0, result.witnesses().outlet().toStream());
			assertEquals((int) moved, result.witnesses().outlet().endX());
			assertNull(result.plan().at((int) moved, Z));
			assertAllColumnsContained(result, survey);
		} finally {
			if (before == null) System.clearProperty(key);
			else System.setProperty(key, before);
		}
	}

	@Test
	void aLakeAndATarnCanEndOnTheirRiversForkButNotOnAnotherJoin() {
		Fixture fixture = new Fixture();
		var solved = overflowFixture(fixture);
		var arm = new ChannelNetwork.Stream();
		arm.nodes = new int[0];
		arm.receivingStream = 0;
		arm.joinStation = 1;
		arm.x = new double[] { 72, 54, 54, 72 };
		arm.z = new double[] { Z - 24, Z - 18, Z + 18, Z + 24 };
		arm.width = new double[] { 3, 3, 3, 3 };
		solved.network.streams.add(arm);
		Survey straight = overflowSurvey(100, 1, 54);
		Survey survey = (x, z) -> x == 53 && z == Z + 1 ? straight.at(54, z) : straight.at(x, z);
		arm.forkStation = 0;
		var result = RillPlanner.plan(fixture.input, solved, survey);
		assertEquals(1, result.metrics().fittedOutlets());
		assertEquals(1, result.witnesses().outlet().toStream());
		assertAllColumnsContained(result, survey);
		Survey foreign = (x, z) -> x == 53 && z == Z + 1 ? new Site(98, 100, -1, 2, true) : straight.at(x, z);
		assertEquals(0, RillPlanner.plan(fixture.input, solved, foreign).metrics().fittedOutlets());

		// Below the ordinary freeboard limit only the highland spillway can fit a path.
		fixture.input.erodibility[node(5, ROW)] = Drivers.MOUNTAIN;
		fixture.state.lakeLevel[0] = 72;
		Survey highland = overflowSurvey(72, 1, 54);
		var tarn = RillPlanner.plan(fixture.input, solved, highland);
		assertEquals(1, tarn.metrics().fittedOutlets());
		assertEquals(1, tarn.witnesses().outlet().toStream());
		assertEquals(1, tarn.lakeConnections().getFirst().geometry().receiverPool().stream());
		assertAllColumnsContained(tarn, highland);

		arm.forkStation = -1;
		assertEquals(1, RillPlanner.plan(fixture.input, solved, overflowSurvey(72, 0, 72)).metrics().fittedOutlets());
		assertEquals(0, RillPlanner.plan(fixture.input, solved, overflowSurvey(72, 1, 72)).metrics().fittedOutlets());
		arm.forkStation = 0;
		arm.receivingStream = -1;
		assertEquals(0, RillPlanner.plan(fixture.input, solved, overflowSurvey(72, 1, 72)).metrics().fittedOutlets());
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void onlyTheReceivingRiversDryBankCanCarryTheTarnSpill() {
		var fixture = new Fixture();
		fixture.lakes(true);
		fixture.input.erodibility[node(5, ROW)] = Drivers.MOUNTAIN;
		fixture.state.lakeLevel[0] = 72;
		var solved = fixture.solve(1, null);
		Survey water = overflowSurvey(72, 0, 54);
		withPiece(RiverPieces.CREEKS, () -> {
			Survey ownBank = (x, z) -> x == 53 && z == Z ? new Site(72, Site.NO_WATER, -1, 0, true) : water.at(x, z);
			var result = RillPlanner.plan(fixture.input, solved, ownBank);
			assertEquals(1, result.metrics().requiredOutlets());
			assertEquals(1, result.metrics().fittedOutlets());
			assertEquals(RillPlan.Role.TARN_CREEK, result.plan().at(53, Z).role());
			assertEquals(54, result.witnesses().outlet().endX());
			assertAllColumnsContained(result, ownBank);
			Survey foreign = (x, z) -> x == 53 && z == Z ? new Site(72, Site.NO_WATER, -1, 1, true) : water.at(x, z);
			var blocked = RillPlanner.plan(fixture.input, solved, foreign);
			assertEquals(1, blocked.metrics().requiredOutlets());
			assertEquals(0, blocked.metrics().fittedOutlets());
			assertTrue(blocked.plan().isEmpty());
		});
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void aNodeFreeJoinWitnessesOnlyItsOwnLakeEvenWhenItCoversTheDonor() {
		var fixture = new Fixture();
		fixture.lakes(true);
		var solved = fixture.solve(1, null);
		var join = new ChannelNetwork.Stream();
		var reach = new ChannelNetwork.Reach();
		reach.fromLake = 0;
		reach.stream = solved.network.streams.size();
		join.reaches = new int[] { solved.network.reaches.size() };
		join.nodes = reach.nodes = new int[0];
		join.receivingStream = 0;
		join.joinStation = 0;
		join.x = new double[] { 40, 48, 56 };
		join.z = new double[] { Z, Z, Z };
		join.width = new double[] { 2, 2, 2 };
		solved.network.reaches.add(reach);
		solved.network.streams.add(join);
		Survey survey = (x, z) -> {
			if (z != Z || x < 36 || x > 56) return dry(105, false);
			return x < 40 ? new Site(97, 100, 0, -1, true) : new Site(98, 100, -1, reach.stream, true);
		};
		withPiece(RiverPieces.STARTS, () -> {
			var connected = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(1, connected.metrics().visibleOutlets());
			assertEquals(0, connected.metrics().requiredOutlets());
			var contact = connected.lakeConnections().getFirst();
			assertTrue(contact.alreadyWet());
			assertEquals(39, contact.witness().startX());
			assertEquals(40, contact.witness().endX());
			assertEquals(reach.stream, contact.witness().toStream());
			assertTrue(connected.plan().isEmpty());
			reach.fromLake = 1;
			var other = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(0, other.metrics().visibleOutlets());
			assertEquals(1, other.metrics().requiredOutlets());
			assertTrue(other.lakeConnections().isEmpty());
		});
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void aWetContactFoundOnlyOnRetryIsCountedOnceAndAClosedLakeNeedsNone() {
		var fixture = new Fixture();
		fixture.lakes(true);
		var solved = fixture.solve(1, null);
		Survey survey = (x, z) -> {
			if (x == 40 && z >= Z && z <= Z + 3 || z == Z + 3 && x > 40 && x < 48) return new Site(97, 100, 0, -1, true);
			if (z == Z + 3 && x >= 48 && x <= 56) return new Site(98, 100, -1, 0, true);
			return dry(105, false);
		};
		withPiece(RiverPieces.STARTS, () -> {
			var result = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(1, result.metrics().visibleOutlets());
			assertEquals(0, result.metrics().requiredOutlets());
			assertEquals(0, result.metrics().fittedOutlets());
			assertEquals(1, result.lakeConnections().size());
			assertTrue(result.lakeConnections().getFirst().alreadyWet());
			assertTrue(result.plan().isEmpty());
			fixture.state.lakeOutlet[0] = -1;
			var closed = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(0, closed.metrics().visibleOutlets());
			assertEquals(0, closed.metrics().requiredOutlets());
			assertTrue(closed.lakeConnections().isEmpty());
		});
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void aRoundedDryDonorNeedsConnectedLakeWaterAtTheIndexedOutlet() {
		var fixture = new Fixture();
		fixture.lakes(true);
		var solved = fixture.solve(1, null);
		Survey survey = (x, z) -> {
			if (z != Z || x < 40 || x > 56) return dry(104, false);
			if (x == 40) return dry(101, true);
			if (x <= 47) return new Site(98, 100, 0, -1, true);
			if (x >= 54) return new Site(98, 100, -1, 0, true);
			return dry(100, true);
		};
		withPiece(RiverPieces.STARTS, () -> {
			var result = RillPlanner.plan(fixture.input, solved, survey);
			assertEquals(1, result.metrics().fittedOutlets());
			assertEquals(47, result.witnesses().outlet().startX());
			assertEquals(54, result.witnesses().outlet().endX());
			assertAllColumnsContained(result, survey);
			var isolated = RillPlanner.plan(fixture.input, solved, (x, z) -> x == 45 ? dry(104, false) : survey.at(x, z));
			assertEquals(1, isolated.metrics().requiredOutlets());
			assertEquals(0, isolated.metrics().fittedOutlets());
			assertTrue(isolated.plan().isEmpty());
		});
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void waterCanLeaveThroughAChannelWithLevelBanksButNotAcrossALowerShelf() {
		var fixture = new Fixture();
		fixture.lakes(true);
		var solved = fixture.solve(1, null);
		Survey water = overflowSurvey(100, 0, 54);
		withPiece(RiverPieces.CREEKS, () -> {
			Survey level = (x, z) -> x == 49 && Math.abs(z - Z) == 1 ? dry(100, true) : water.at(x, z);
			var result = RillPlanner.plan(fixture.input, solved, level);
			assertEquals(1, result.metrics().fittedOutlets());
			assertEquals(100, result.plan().at(49, Z).waterY());
			assertNull(result.plan().at(49, Z - 1));
			Survey low = (x, z) -> x == 49 && Math.abs(z - Z) == 1 ? dry(99, false) : water.at(x, z);
			assertEquals(0, RillPlanner.plan(fixture.input, solved, low).metrics().fittedOutlets());
		});
	}

	private static void withPiece(RiverPieces piece, Runnable check) {
		String key = "rtf.fluvial." + piece.key();
		String before = System.setProperty(key, "true");
		try {
			check.run();
		} finally {
			if (before == null) System.clearProperty(key);
			else System.setProperty(key, before);
		}
	}

	private static HydrologySolver.Detailed overflowFixture(Fixture fixture) {
		fixture.lakes(true);
		fixture.routing.area[node(7, ROW)] = fixture.routing.area[node(8, ROW)] = 0;
		var solved = fixture.solve(1, null);
		var river = solved.network.streams.getFirst();
		assertEquals(node(9, ROW), river.nodes[0]);
		river.x = new double[] { 72, 72 };
		river.z = new double[] { Z - 24, Z + 24 };
		river.width = new double[] { 3, 3 };
		return solved;
	}

	private static Survey overflowSurvey(int level, int stream, int bank) {
		return (x, z) -> {
			if (z == Z && x >= 40 && x <= 42) return new Site(level - 2, level, 0, -1, true);
			if (Math.abs(z - Z) <= 1 && x >= bank && x <= bank + 1) return new Site(level - 2, level, -1, stream, true);
			if (z == Z && x >= 43 && x < bank) return dry(level, true);
			return dry(level + 3, false);
		};
	}

	@Test
	void aShallowOutletMeetsDeeperReceivingWaterAtItsSurveyedLevel() {
		Fixture fixture = new Fixture();
		fixture.lakes(true);
		Survey baseline = lakeSurvey(true);
		Survey deepWater = (x, z) -> withChannelBed(baseline.at(x, z), 86);
		var result = RillPlanner.plan(fixture.input, fixture.solve(1, null), deepWater);
		assertEquals(1, result.metrics().fittedOutlets(), "the outlet shares the receiver's surface without cutting its deep bed");
		var receiver = result.witnesses().outlet();
		assertEquals(86, receiver.endBedY());
		assertEquals(94, receiver.endWaterY());
		assertNull(result.plan().at(receiver.endX(), receiver.endZ()));
		assertEquals(new RillPlan.Column(53, Z, 93, 94), result.plan().at(53, Z));
		assertAllColumnsContained(result, deepWater);
	}

	@Test
	void workerCompletionOrderLeavesTheSameColumnsMetricsAndWitness() {
		Fixture fixture = new Fixture();
		fixture.source(3);
		fixture.source(7);
		var reference = fixture.solve(1, null);
		var reverse = new ReverseBatches();
		var reversed = fixture.solve(4, reverse);
		assertTrue(reverse.multiTaskBatches.get() > 0);
		Survey north = sourceSurvey(3 * SPACING, 0), south = sourceSurvey(7 * SPACING, 1);
		Survey survey = (x, z) -> (z < Z ? north : south).at(x, z);
		var a = RillPlanner.plan(fixture.input, reference, survey);
		var b = RillPlanner.plan(fixture.input, reversed, survey);
		assertEquals(2, a.metrics().eligibleSources());
		assertEquals(2, a.metrics().fittedSources());
		assertEquals(a, b);
	}

	private static int adjacentColumns(RillPlan plan, int x, int z) {
		int count = 0;
		for (int k = 0; k < 4; k++) if (plan.at(x + DX[k], z + DZ[k]) != null) count++;
		return count;
	}

	private static RillPlan.Column channelLip(RillPlanner.Result result) {
		var end = result.witnesses().source();
		assertNull(result.plan().at(end.endX(), end.endZ()));
		return onlyAdjacent(result.plan(), end.endX(), end.endZ());
	}

	private static RillPlan.Column onlyAdjacent(RillPlan plan, int x, int z) {
		assertEquals(1, adjacentColumns(plan, x, z));
		for (int k = 0; k < 4; k++) {
			var column = plan.at(x + DX[k], z + DZ[k]);
			if (column != null) return column;
		}
		throw new AssertionError("Missing adjacent rill column");
	}

	private static void assertAllColumnsContained(RillPlanner.Result result, Survey survey) {
		assertAllColumnsContained(result, survey, 3);
	}

	private static void assertAllColumnsContained(RillPlanner.Result result, Survey survey, int maximumCut) {
		RillPlan plan = result.plan();
		int volume = 0;
		for (var column : plan.columns()) {
			Site baseline = survey.at(column.x(), column.z());
			assertTrue(baseline.eligible());
			assertEquals(Site.NO_WATER, baseline.waterY());
			int cut = baseline.groundY() - column.bedY();
			assertTrue(cut >= 1 && cut <= maximumCut);
			volume += cut;
			int peak = column.waterY();
			for (int k = 0; k < 4; k++) {
				int x = column.x() + DX[k], z = column.z() + DZ[k];
				var neighbor = plan.at(x, z);
				int top = neighbor == null ? survey.at(x, z).waterY() : neighbor.waterY();
				if (top == Site.NO_WATER) continue;
				assertTrue(Math.abs(column.waterY() - top) <= 4);
				peak = Math.max(peak, top);
			}
			for (int k = 0; k < 4; k++) {
				int x = column.x() + DX[k], z = column.z() + DZ[k];
				Site side = survey.at(x, z);
				if (plan.at(x, z) == null && side.waterY() == Site.NO_WATER) {
					assertTrue(side.groundY() > peak, () -> "Open bank beside " + column + " at " + x + "," + z);
				}
			}
		}
		assertEquals(volume, result.metrics().cutBlocks());
		var seen = new HashSet<RillPlan.Column>();
		var frontier = new ArrayDeque<RillPlan.Column>();
		frontier.add(plan.columns().getFirst());
		while (!frontier.isEmpty()) {
			var next = frontier.removeFirst();
			if (!seen.add(next)) continue;
			for (int k = 0; k < 4; k++) {
				var neighbor = plan.at(next.x() + DX[k], next.z() + DZ[k]);
				if (neighbor != null && !seen.contains(neighbor)) frontier.addLast(neighbor);
			}
		}
		assertEquals(Set.copyOf(plan.columns()), seen);
	}

	private static Survey sourceSurvey(int centerZ, int stream) {
		return (x, z) -> {
			boolean eligible = x >= SPACING && x < 112 && Math.abs(z - centerZ) <= 6;
			if (x >= HEAD && Math.abs(z - centerZ) <= 1) return new Site(78, 80, -1, stream, eligible);
			int ground = 80 + Math.clamp(Math.floorDiv(HEAD - 1 - x, 5), 0, 11);
			// The receiving reach and the columns below each drop have a higher bank.
			boolean bank = z != centerZ && (ground == 80 || (HEAD - x) % 5 == 0);
			return dry(ground + (bank ? 1 : 0), eligible);
		};
	}

	private static Survey lakeSurvey(boolean outlet) {
		return (x, z) -> {
			boolean center = z == Z;
			if (center && x >= 36 && x <= 42) return new Site(97, 100, 0, -1, true);
			if (center && x >= 54 && x <= 63) return new Site(91, 94, outlet ? -1 : 1, outlet ? 0 : -1, true);
			int grade = x <= 46 ? 100 : x <= 49 ? 98 : x <= 51 ? 96 : 94;
			return dry(grade + (center ? 0 : 3), center && x >= 43 && x <= 53);
		};
	}

	private static Site dry(int y, boolean eligible) {
		return new Site(y, Site.NO_WATER, -1, -1, eligible);
	}

	private static Site reserved(Site baseline) {
		return new Site(baseline.groundY(), baseline.waterY(), baseline.lake(), baseline.stream(), false);
	}

	private static Site withChannelBed(Site baseline, int bed) {
		return baseline.stream() < 0 ? baseline : new Site(bed, baseline.waterY(), baseline.lake(), baseline.stream(), baseline.eligible());
	}

	private static int node(int x, int z) {
		return z * WIDTH + x;
	}

	private static final class Fixture {
		final HydrologyInput input;
		final ErosionState state;
		final FlowRouting routing;
		final ChannelNetwork.Parameters parameters = new ChannelNetwork.Parameters().set("areaChannel", "400");

		Fixture() {
			this(SPACING, SolveControl.NONE);
		}

		Fixture(int spacing, SolveControl control) {
			Lattice lattice = new Lattice(WIDTH, HEIGHT, spacing);
			float[] height = new float[lattice.size], driver = new float[lattice.size];
			byte[] kind = new byte[lattice.size], owned = new byte[lattice.size];
			Arrays.fill(height, 82);
			Arrays.fill(driver, 1);
			Arrays.fill(kind, HydrologyInput.LAND);
			Arrays.fill(owned, (byte) 1);
			this.parameters.wiggle = 0;
			this.input = new HydrologyInput(0, 0, spacing, WIDTH, HEIGHT, SEA, height, kind, owned, driver, driver,
				ErosionParameters.builder().build(), this.parameters, new ReadParameters(), control);
			this.state = new ErosionState(lattice, height, owned, driver, driver, SEA);
			this.routing = new FlowRouting(lattice);
			Arrays.fill(this.routing.receiver, -1);
			Arrays.fill(this.routing.direction, (byte) -1);
		}

		void source(int row) {
			for (int x = 1; x < WIDTH - 1; x++) {
				int node = node(x, row);
				this.state.z[node] = 81 + (8 - x) * 2;
				this.routing.area[node] = x < 8 ? 180 + x * 20 : 400 + x * 20;
				this.east(x, row);
			}
			this.state.makeFixedOutlet(node(WIDTH - 1, row), (float) SEA);
		}

		void lakes(boolean outlet) {
			int upper = this.state.addLake(100, node(6, ROW));
			this.state.lakeId.set(node(5, ROW), upper);
			this.state.flags[node(5, ROW)] |= NodeFlags.LAKE;
			this.state.flags[node(6, ROW)] |= NodeFlags.LAKE_OUTLET;
			this.east(5, ROW);
			this.east(6, ROW);
			if (outlet) {
				for (int x = 7; x < WIDTH - 1; x++) {
					this.state.z[node(x, ROW)] = 95 - (x - 7) * 2;
					this.routing.area[node(x, ROW)] = 410;
					this.east(x, ROW);
				}
				this.state.makeFixedOutlet(node(WIDTH - 1, ROW), (float) SEA);
			} else {
				int lower = this.state.addLake(94, -1);
				this.state.lakeId.set(node(7, ROW), lower);
				this.state.flags[node(7, ROW)] |= NodeFlags.LAKE;
			}
		}

		void east(int x, int z) {
			int from = node(x, z);
			this.routing.receiver[from] = from + 1;
			this.routing.direction[from] = 0;
		}

		HydrologySolver.Detailed solve(int workers, RowParallel.BatchFactory factory) {
			try (var rows = new RowParallel(workers, factory)) {
				this.routing.buildStack(this.state, rows);
			}
			var detailed = new HydrologySolver.Detailed();
			detailed.state = this.state;
			detailed.solve = new ErosionSolver.Result();
			detailed.solve.state = this.state;
			detailed.solve.routing = this.routing;
			detailed.network = ChannelNetwork.extract(this.state, this.routing, this.parameters, 0, 0);
			return detailed;
		}
	}

	/** Deliberately completes each batch from its last indexed task to the first. */
	private static final class ReverseBatches implements RowParallel.BatchFactory {
		final AtomicInteger multiTaskBatches = new AtomicInteger();

		@Override
		public Thread newThread(Runnable runnable) {
			return new Thread(runnable);
		}

		@Override
		public RowParallel.BatchExecutor batches(int threads, SolveControl control) {
			return new RowParallel.BatchExecutor() {
				@Override
				public void forRows(int rows, RowParallel.RowTask task) {
					this.forTasks(rows, row -> task.run(row, row + 1));
				}

				@Override
				public void forTasks(int count, IntConsumer task) {
					if (count > 1) multiTaskBatches.incrementAndGet();
					for (int index = count - 1; index >= 0; index--) task.accept(index);
				}

				@Override
				public void forLanes(int lanes, int count, RowParallel.LaneTask task) {
					this.forTasks(count, index -> task.run(0, index));
				}

				@Override
				public void close() {
				}
			};
		}
	}
}
