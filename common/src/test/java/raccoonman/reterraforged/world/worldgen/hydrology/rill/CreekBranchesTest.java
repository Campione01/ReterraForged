package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.Arrays;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Role;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.*;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CreekBranchesTest {
	private static final int SIDE = 221, CENTER = 110, NODE = CENTER * SIDE + CENTER, BLOCK = CENTER * 8;
	private static final String SWITCH = "rtf.fluvial." + RiverPieces.CREEKS.key();
	private String old;
	private HydrologyInput input;
	private ErosionState state;
	private FlowRouting flow;
	private ChannelNetwork network;

	@BeforeEach void valley() {
		this.old = System.setProperty(SWITCH, "true");
		var lattice = new Lattice(SIDE, SIDE, 8);
		var heights = new float[lattice.size];
		var rock = new float[lattice.size];
		var rain = new float[lattice.size];
		var owned = new byte[lattice.size];
		Arrays.fill(heights, 81);
		Arrays.fill(owned, (byte) 1);
		Arrays.fill(rock, Drivers.MOUNTAIN);
		Arrays.fill(rain, 1);
		var network = new ChannelNetwork.Parameters().set("naturalCourses", "1");
		this.input = new HydrologyInput(0, 0, 8, SIDE, SIDE, 62, heights, owned, owned, rock, rain,
			ErosionParameters.builder().build(), network, new ReadParameters(), SolveControl.NONE);
		this.state = new ErosionState(lattice, heights, owned, rock, rain, 62);
		this.flow = new FlowRouting(lattice);
		Arrays.fill(this.flow.receiver, -1);
		Arrays.fill(this.flow.direction, (byte) -1);
		for (int i = NODE; i < NODE + CENTER; i++) {
			this.flow.receiver[i] = i + 1;
			this.flow.direction[i] = 0;
			this.flow.area[i] = 450_000;
		}
		for (int side : new int[] {-1, 1}) for (int q = 1; q <= 38; q++) {
			int i = NODE + side * SIDE * q;
			this.flow.receiver[i] = i - side * SIDE;
			this.flow.direction[i] = side > 0 ? (byte) 2 : (byte) 6;
			this.flow.area[i] = 40_000 - q * 900;
			this.state.z[i] += q;
		}
		try (var rows = new RowParallel(1)) { this.flow.buildStack(this.state, rows); }
		this.network = ChannelNetwork.extract(this.state, this.flow, network, 0, 0);
	}

	@AfterEach void restore() {
		if (this.old == null) System.clearProperty(SWITCH);
		else System.setProperty(SWITCH, this.old);
	}

	private Site ground(int x, int z) {
		if (x == BLOCK && z == BLOCK) return new Site(78, 80, -1, 0, true);
		return new Site(81 + Math.abs(z - BLOCK) / 5, Site.NO_WATER, -1, -1, true);
	}

	private CreekBranches.Counts fit(RillPlan.Builder columns, int land, RillPlanner.Survey survey) {
		return new CreekBranches(this.input, this.state, this.flow, this.network, survey, columns, 5_000)
			.run(land, 0, new int[this.network.streams.size()], new long[Math.ceilDiv(this.flow.area.length, 64)]);
	}

	@Test void twoHollowsDescendIntoOneHeadAndContinueAsDryCuts() {
		try (var columns = new RillPlan.Builder(bytes -> {})) {
			var counts = this.fit(columns, SIDE * SIDE, this::ground);
			assertEquals(2, counts.branches, counts.refused.toString());
			assertEquals(2, counts.gullies);
			assertTrue(columns.size() <= CreekBranches.limit(SIDE * SIDE, 8));
			var plan = columns.finish();
			assertTrue(plan.usesSteps());
			// Walk the actual rounded path, including widened cells, from the shared downstream contact.
			var seen = new java.util.HashSet<Column>();
			var queue = new java.util.ArrayDeque<Column>();
			queue.add(new Column(BLOCK, BLOCK, 78, 80));
			for (var c : plan.columns()) {
				int ground = ground(c.x(), c.z()).groundY();
				if (c.isWet()) {
					assertTrue(c.waterY() >= 80 && ground >= c.waterY());
				} else {
					assertEquals(Role.DRY_GULLY, c.role());
					assertEquals(Site.NO_WATER, c.waterY());
					assertTrue(ground - c.bedY() >= 1 && ground - c.bedY() <= 2);
				}
			}
			while (!queue.isEmpty()) {
				var below = queue.remove();
				for (int d = 0; d < 8; d += 2) {
					var c = plan.at(below.x() + Lattice.DX[d], below.z() + Lattice.DZ[d]);
					if (c == null || seen.contains(c)) continue;
					if (c.isWet()) {
						if (!below.isWet() || c.waterY() < below.waterY() || c.waterY() - below.waterY() > 2
								|| c.bedY() >= below.waterY()) continue;
					} else if (c.bedY() < (below.isWet() ? below.waterY() : below.bedY())) continue;
					seen.add(c);
					queue.add(c);
				}
			}
			assertEquals(plan.columns().size(), seen.size());
			for (int side : new int[] {-1, 1}) {
				int wet = 0, dry = 0, away = 0;
				for (var c : seen) if (side * (c.z() - BLOCK) > 0) {
					if (c.isWet()) {
						wet++;
						away = Math.max(away, Math.abs(c.z() - BLOCK));
					} else dry++;
				}
				assertTrue(wet >= 40 && away <= 180 && dry > 0);
			}
			assertTrue(seen.stream().anyMatch(c -> c.x() != BLOCK));
			assertTrue(counts.drawn > 0 && counts.compass < counts.drawn);
		}
	}

	@Test void aSecondHeadCannotTakeTheFirstHeadsHollow() {
		try (var columns = new RillPlan.Builder(bytes -> {})) {
			var first = this.fit(columns, SIDE * SIDE, this::ground);
			int occupied = columns.size();
			assertEquals(2, first.branches);
			var other = new ChannelNetwork.Stream();
			other.reaches = this.network.streams.getFirst().reaches;
			other.nodes = new int[] {NODE - SIDE};
			other.x = new double[] {BLOCK};
			other.z = new double[] {BLOCK - 8};
			this.network.streams.add(other);
			var second = this.fit(columns, SIDE * SIDE, this::ground);
			assertEquals(0, second.branches);
			assertTrue(second.refused.containsKey(CreekBranches.Refusal.OCCUPIED));
			assertEquals(occupied, columns.size());
		}
	}

	@Test void landBudgetAndForeignWaterRefuseBeforePublishing() {
		assertEquals(200, CreekBranches.limit(10_000, 10));
		try (var columns = new RillPlan.Builder(bytes -> {})) {
			var limited = this.fit(columns, 3000, (x, z) -> fail("out of budget before the first survey"));
			assertTrue(limited.refused.containsKey(CreekBranches.Refusal.BUDGET));
			for (int foreign : new int[] {1, 2, 3}) {
				var result = this.fit(columns, SIDE * SIDE, (x, z) -> Math.abs(z - BLOCK) != 12 ? this.ground(x, z)
					: new Site(80, 82, foreign == 1 ? 1 : -1, foreign == 2 ? 1 : -1, foreign != 3));
				assertEquals(0, result.branches);
				assertEquals(0, columns.size());
			}
		}
	}

	@Test void springsNeedARealBreakOfSlopeAndShareOneSlotAcrossAllBranchesOfEightHeads() {
		var starts = ChannelStarts.forCreeks(this.input, this.state);
		assertFalse(CreekSprings.site(starts, this.state, NODE, NODE + 1));
		this.state.z[NODE - 1] += 4;
		assertTrue(CreekSprings.site(starts, this.state, NODE, NODE + 1));
		this.state.z[NODE + 1] -= 4;
		assertFalse(CreekSprings.site(starts, this.state, NODE, NODE + 1));
		var springs = new CreekSprings();
		int placed = 0;
		for (int i = 0; i < 23; i++) {
			if (springs.available(i, 23)) {
				springs.placed(i);
				placed++;
				assertFalse(springs.available(i, 23));
			}
		}
		assertEquals(2, placed);
	}

	@Test void aStepBuilderKeepsTheRoleOnAnOverwrite() {
		try (var columns = new RillPlan.Builder(bytes -> {})) {
			columns.put(1, new Column(0, 1, 86, 87, Role.SPRING));
			columns.put(1, new Column(0, 1, 84, 84, Role.DRY_GULLY));
			columns.put(2, new Column(0, 2, 84, 85, Role.WET_MEADOW));
			var plan = columns.finish();
			assertEquals(Role.DRY_GULLY, plan.at(0, 1).role());
			assertFalse(plan.at(0, 1).isWet());
			assertTrue(plan.at(0, 2).isWet());
		}
	}
}
