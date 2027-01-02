package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage.BlockBase;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class BrookGradeTest {
	private static void put(RillPlan.Builder plan, Column c) {
		plan.put((long) c.x() << 32 | Integer.toUnsignedLong(c.z()), c);
	}

	private static Site dry(int y) {
		return new Site(y, Site.NO_WATER, -1, -1, true);
	}

	private static HydrologyInput.WornGround ground(RillPlanner.Survey survey) {
		return new HydrologyInput.WornGround() {
			@Override public long laneBytes() { return 0; }
			@Override public Lane lane(Runnable check) { return (x, z) -> survey.at(x, z).groundY(); }
		};
	}

	@Test void bothTreadsDescendAcrossChunkEdgesAndOnlyTheDryHollowContinues() {
		try (var builder = new RillPlan.Builder(bytes -> {})) {
			// A spill precedes the ordinary sources. Its two ends are fixed.
			var spill = new Column(16, 10, 110, 111);
			put(builder, spill);
			for (int x = 9212; x <= 9284; x++) {
				int water = 113 - (x - 9212) / 6;
				int bed = 112 - (x + 1 - 9212) / 6;
				for (int z = -25; z <= -24; z++) put(builder, new Column(x, z, bed, water));
			}
			int branches = builder.size();
			put(builder, new Column(9391, -41, 103, 104));
			for (int z = -40; z <= 2; z++) put(builder, new Column(9391, z, 104, 104, RillPlan.Role.DRY_GULLY));
			RillPlanner.Survey survey = (x, z) -> {
				if (x > 9300) return dry(z < -34 && x != 9391 ? 107 : 105);
				if (x < 9200) return dry(100);
				if (x < 9220) return dry(111);
				if (x < 9228) return dry(109);
				if (x < 9236) return dry(107);
				return dry(106);
			};
			BrookGrade.fit(builder, 1, branches, branches, survey, SolveControl.NONE, null, ground(survey), null, 1);
			var plan = builder.finish();
			assertEquals(spill, plan.at(16, 10));
			assertEquals(111, plan.at(9214, -25).waterY());
			assertEquals(109, plan.at(9222, -25).waterY());
			assertEquals(107, plan.at(9230, -25).waterY());
			assertEquals(106, plan.at(9236, -25).waterY());
			assertEquals(101, plan.at(9284, -25).waterY());
			for (int x = 9212; x < 9284; x++) {
				var a = plan.at(x, -25);
				var b = plan.at(x + 1, -25);
				assertEquals(a.waterY(), plan.at(x, -24).waterY());
				assertTrue(a.waterY() >= b.waterY() && a.waterY() - b.waterY() <= 2);
				assertTrue(a.bedY() < b.waterY());
			}
			assertEquals(RillPlan.Role.DRY_GULLY, plan.at(9391, -35).role());
			assertNull(plan.at(9391, -34));
			assertNull(plan.at(9391, 2));
		}
	}

	@Test void aSustainedCutNeedsBothBanksAndTheFilteredSurveyStaysLocal() {
		try (var builder = new RillPlan.Builder(bytes -> {})) {
			for (int z : new int[] {-25, 28, 170}) {
				for (int x = 9212; x <= 9284; x++) {
					int top = 113 - (x - 9212) / 6;
					put(builder, new Column(x, z, top - 1, top));
				}
			}
			var base = new BlockBase(0, 0, (x, z) -> 114 - (x - 9212) / 6);
			RillPlanner.Survey raw = (x, z) -> dry((int) base.source().height(x, z) + (z > 170 ? 4 : 0));
			RillPlanner.Survey banks = (x, z) -> {
				assertTrue(z < 100, "the high side already rules out a dike");
				int top = 113 - (x - 9212) / 6;
				return dry(x <= 9253 && (z < 0 || x == 9224) ? top - 2 : top + 1);
			};
			BrookGrade.fit(builder, 0, builder.size(), builder.size(), raw, SolveControl.NONE, base, ground(banks), null, 1);
			var plan = builder.finish();
			assertEquals(111, plan.at(9214, -25).waterY());
			assertEquals(110, plan.at(9222, -25).waterY());
			assertEquals(101, plan.at(9284, -25).waterY());
			for (int x = 9212; x <= 9284; x++) {
				int top = 113 - (x - 9212) / 6;
				assertEquals(new Column(x, 28, top - 1, top), plan.at(x, 28));
				assertEquals(new Column(x, 170, top - 1, top), plan.at(x, 170));
			}
		}
	}

	@Test void shelfShallowReachCanStandTwoAboveBothBanksWithOnlyTwoStepsOfRelief() {
		// Shelf -77760 / 36480. A long shallow tread at 101, with the banks worn to 99.
		try (var builder = new RillPlan.Builder(bytes -> {})) {
			for (int x = -77824; x <= -77712; x++) {
				int top = x < -77808 ? 98 : x < -77762 ? 100 : x < -77745 ? 101 : 102;
				put(builder, new Column(x, 36480, top - 1, top));
			}
			var base = new BlockBase(0, 0, (x, z) -> builder.water(builder.index(x, z)) + 0.19f);
			RillPlanner.Survey raw = (x, z) -> dry(x < -77762 ? 100 : x < -77745 ? 101 : 102);
			RillPlanner.Survey banks = (x, z) -> dry(x >= -77761 && x <= -77741 ? 99 : 104);
			BrookGrade.fit(builder, 0, builder.size(), builder.size(), raw, SolveControl.NONE, base, ground(banks), null, 1);
			var plan = builder.finish();
			assertEquals(99, plan.at(-77760, 36480).waterY());
			assertEquals(98, plan.at(-77824, 36480).waterY());
		}
	}

	@Test void diagonalBanksFollowTheCourseAcrossChunkBorders() {
		// Quick 31256 / 16664 and 31260 / 16661. Either axis runs uphill
		// on one side. The opposite diagonal crosses the two low banks.
		for (int sign : new int[] {1, -1}) {
			try (var builder = new RillPlan.Builder(bytes -> {})) {
				var base = new BlockBase(0, 0, (x, z) ->
					165.5f + Math.floorDiv(3 * ((x - 31256) - (sign * z - 16664)) + 1, 7));
				for (int step = -36; step <= 36; step++) {
					int x = 31256 + Math.floorDiv(step + 1, 2);
					int z = sign * (16664 - Math.floorDiv(step, 2));
					int top = (int) base.source().height(x, z);
					put(builder, new Column(x, z, top - 2, top));
				}
				RillPlanner.Survey raw = (x, z) -> dry((int) base.source().height(x, z));
				RillPlanner.Survey banks = (x, z) -> dry(Math.max(149, raw.at(x, z).groundY() - 2));
				BrookGrade.fit(builder, 0, builder.size(), builder.size(), raw, SolveControl.NONE, base, ground(banks), null, 1);
				var plan = builder.finish();
				assertEquals(163, plan.at(31256, sign * 16664).waterY());
				assertEquals(166, plan.at(31260, sign * 16661).waterY());
				assertEquals(149, plan.at(31238, sign * 16682).waterY());
			}
		}
	}

	@Test void aLowPassBelowTheJoinMovesTheHeadWithoutLeavingAnIsolatedPool() {
		try (var builder = new RillPlan.Builder(bytes -> {})) {
			for (int x = 0; x < 16; x++) {
				int y = 101 + x / 3;
				put(builder, new Column(x, 0, y - 1, y));
			}
			RillPlanner.Survey survey = (x, z) -> {
				if (x == -1 && z == 0) return new Site(99, 101, -1, 0, true);
				return dry(x == 8 ? 99 : 110);
			};
			BrookGrade.fit(builder, 0, 0, 0, survey, SolveControl.NONE, null, ground(survey), null, 1);
			var plan = builder.finish();
			assertEquals(8, plan.columns().size());
			assertEquals(101, plan.at(0, 0).waterY());
			assertEquals(103, plan.at(7, 0).waterY());
			assertNull(plan.at(8, 0));
			assertNull(plan.at(15, 0));
		}
	}
}
