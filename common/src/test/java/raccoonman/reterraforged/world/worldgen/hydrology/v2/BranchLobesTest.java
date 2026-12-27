package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

import static org.junit.jupiter.api.Assertions.*;

class BranchLobesTest {
    private static List<Stream> arms;
    private static Stream main;
    private static String report;

    @BeforeAll static void drawWetland() {
        var net = CourseBranchesTest.swamp(28.4);
        main = net.streams.getFirst();
        Arrays.fill(main.z, 384);
        var floor = new CourseBranches.Plain(0, 0, 8, 161, 97, 63, i -> 82, (x, z) -> 1.3f, y -> (int) Math.floor(y));
        report = CourseBranches.lay(net, floor, new ReadParameters(), SolveControl.NONE);
        arms = net.streams.subList(1, net.streams.size());
        assertFalse(arms.isEmpty(), report);
    }

    @Test void oppositeArmsShareAtMostHalfTheStationsAndDifferByAQuarter() {
        int pairs = 0;
        for (int i = 0; i < arms.size(); i++) {
            Stream a = arms.get(i);
            int span = a.joinStation - a.forkStation;
            assertFalse(CourseBranches.staggered(a, a.forkStation, a.joinStation));
            assertTrue(CourseBranches.staggered(a, a.joinStation - span / 2, a.joinStation + 1));
            assertFalse(CourseBranches.distinct(a.length, a.length * 0.8));
            for (int j = i + 1; j < arms.size(); j++) {
                Stream b = arms.get(j);
                int common = Math.min(a.joinStation, b.joinStation) - Math.max(a.forkStation, b.forkStation);
                if (common <= 0) continue;
                pairs++;
                assertTrue(2 * common <= span, report);
                assertTrue((a.z[a.mouthVertex / 2] - 384) * (b.z[b.mouthVertex / 2] - 384) < 0);
                assertTrue(b.length <= 0.75 * a.length || b.length >= 1.25 * a.length, report);
            }
        }
        assertTrue(pairs > 0, report);
    }

    @Test void eachTwelveWidthWindowLeavesItsCircleOrKeepsTheOriginalArm() {
        int unchanged = 0;
        for (Stream arm : arms) {
            int side = arm.z[arm.mouthVertex / 2] > 384 ? 1 : -1;
            assertTrue(BranchShape.contact(main, arm.forkStation, arm, 0, 1, side));
            assertTrue(BranchShape.contact(main, arm.joinStation, arm, arm.mouthVertex, -1, side));
            assertTrue(BranchShape.bends(arm));
            assertFalse(BranchShape.straight(arm));
            double[] widths = new double[arm.x.length];
            for (int i = 1; i < widths.length; i++) {
                double ds = Math.hypot(arm.x[i] - arm.x[i - 1], arm.z[i] - arm.z[i - 1]);
                widths[i] = widths[i - 1] + ds / (0.5 * (arm.width[i] + arm.width[i - 1]));
            }
            double last = widths[arm.mouthVertex] - 12;
            assertTrue(last > 0);
            boolean circular = false;
            for (int i = 0; i <= Math.ceil(8 * last); i++) {
                if (!offArc(arm, widths, Math.min(i / 8.0, last))) circular = true;
            }
            for (double at : widths) {
                if (at <= last && !offArc(arm, widths, at)) circular = true;
                if (at >= 12 && !offArc(arm, widths, at - 12)) circular = true;
            }
            if (circular) unchanged++;
        }
        assertTrue(report.contains(" retained=" + unchanged + " "), report);
        assertFalse(report.contains(" givenLobes=0 "), report);
    }

    // Evaluate the radial error directly from the intersection of the perpendicular bisectors.
    private static boolean offArc(Stream s, double[] measure, double from) {
        double x = ChannelNetwork.valueAt(s.x, measure, from), z = ChannelNetwork.valueAt(s.z, measure, from);
        double dx = ChannelNetwork.valueAt(s.x, measure, from + 12) - x;
        double dz = ChannelNetwork.valueAt(s.z, measure, from + 12) - z;
        double mx = ChannelNetwork.valueAt(s.x, measure, from + 6) - x;
        double mz = ChannelNetwork.valueAt(s.z, measure, from + 6) - z;
        double cross = dx * mz - dz * mx;
        double t = (mx * (mx - dx) + mz * (mz - dz)) / (2 * cross);
        double cx = x + dx / 2 - dz * t, cz = z + dz / 2 + dx * t;
        double r = Math.hypot(cx - x, cz - z);
        for (int i = 0; i < measure.length; i++) {
            if (measure[i] <= from || measure[i] >= from + 12) continue;
            double error = cross == 0 ? ShoreCurve.distance(s.x[i], s.z[i], x, z, x + dx, z + dz)
                : Math.abs(Math.hypot(cx - s.x[i], cz - s.z[i]) - r);
            if (error >= s.width[i] / 2) return true;
        }
        return false;
    }
}
