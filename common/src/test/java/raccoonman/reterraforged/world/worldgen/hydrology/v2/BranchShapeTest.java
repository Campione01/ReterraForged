package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

import static org.junit.jupiter.api.Assertions.*;

class BranchShapeTest {
    @Test void everyArmFollowsTheCurrentAtBothContactsAndTurnsGraduallyBetweenThem() {
        var net = CourseBranchesTest.swamp(20);
        var floor = new CourseBranches.Plain(0, 0, 8, 161, 97, 63, i -> 82, (x, z) -> 1.3f, y -> (int) Math.floor(y));
        String result = CourseBranches.lay(net, floor, new ReadParameters(), SolveControl.NONE);
        assertTrue(net.streams.size() > 1, result);
        for (String name : new String[]{"FORK_ANGLE", "JOIN_ANGLE", "TIGHT_BEND", "STRAIGHT"}) {
            assertTrue(result.contains(name + "="), result);
        }
        var trunk = net.streams.getFirst();
        var parent = ChannelNetwork.arc(ChannelNetwork.profile(trunk));
        for (int k = 1; k < net.streams.size(); k++) {
            var arm = net.streams.get(k);
            var arc = ChannelNetwork.arc(ChannelNetwork.profile(arm));
            checkAngle(trunk, parent, arm.forkStation, arm, arc, 0, 1);
            checkAngle(trunk, parent, arm.joinStation, arm, arc, arm.mouthVertex, -1);
            for (int i = 1; i < arm.mouthVertex; i++) {
                double bend = Math.abs(ChannelNetwork.menger(arm.x, arm.z, i - 1, i, i + 1));
                assertTrue(3 * bend * arm.width[i] <= 1, "sharp turn on arm " + k + " at " + i);
            }
            for (int i = 0; i < arm.mouthVertex; i++) {
                double span = 0;
                for (int j = i + 1; j <= arm.mouthVertex; j++) {
                    span += (arc[j] - arc[j - 1]) / (0.5 * (arm.width[j] + arm.width[j - 1]));
                    if (span <= 8) continue;
                    double deviation = 0;
                    for (int t = i + 1; t < j; t++) {
                        deviation = Math.max(deviation, ShoreCurve.distance(arm.x[t], arm.z[t],
                            arm.x[i], arm.z[i], arm.x[j], arm.z[j]));
                    }
                    assertTrue(deviation > 0.5, "straight on arm " + k + " from " + i + " to " + j);
                }
            }
        }
    }

    private static void checkAngle(Stream trunk, double[] parent, int pin, Stream arm, double[] arc, int end, int sign) {
        double span = 2 * sign * arm.width[end];
        double ax = ChannelNetwork.valueAt(trunk.x, parent, parent[pin] + span) - trunk.x[pin];
        double az = ChannelNetwork.valueAt(trunk.z, parent, parent[pin] + span) - trunk.z[pin];
        double bx = ChannelNetwork.valueAt(arm.x, arc, arc[end] + span) - arm.x[end];
        double bz = ChannelNetwork.valueAt(arm.z, arc, arc[end] + span) - arm.z[end];
        double angle = Math.toDegrees(Math.atan2(Math.abs(ax * bz - az * bx), ax * bx + az * bz));
        assertTrue(angle >= 25 && angle <= 55, "station " + pin + " angle " + angle);
    }

    @Test void aSquareOrReversedContactIsNotAFork() {
        Stream parent = line(new double[]{0, 30, 60}, new double[]{0, 0, 0});
        Stream square = line(new double[]{0, 0, 60, 60}, new double[]{0, 24, 24, 0});
        assertFalse(BranchShape.contact(parent, 0, square, 0, 1, 1));
        assertFalse(BranchShape.contact(parent, 2, square, 3, -1, 1));
        square.x[1] = -24;
        assertFalse(BranchShape.contact(parent, 0, square, 0, 1, 1));
    }

    @Test void aSharpElbowAndALongFlatChordFailForDifferentReasons() {
        Stream corner = line(new double[]{0, 10, 10}, new double[]{0, 0, 10});
        assertFalse(BranchShape.bends(corner));
        assertFalse(BranchShape.straight(corner));
        Stream reach = line(new double[]{0, 32, 64}, new double[]{0, 0, 0});
        assertTrue(BranchShape.bends(reach));
        assertFalse(BranchShape.straight(reach));
        reach.x[2] = 65;
        reach.z[1] = 0.25;
        assertTrue(BranchShape.straight(reach));
    }

    private static Stream line(double[] x, double[] z) {
        Stream s = new Stream();
        s.x = x;
        s.z = z;
        s.mouthVertex = x.length - 1;
        s.width = new double[x.length];
        java.util.Arrays.fill(s.width, 8);
        return s;
    }
}
