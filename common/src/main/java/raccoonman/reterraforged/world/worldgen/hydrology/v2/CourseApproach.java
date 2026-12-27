package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/** Where a receiver must leave a tributary enough of its approach to follow it. */
final class CourseApproach {
    static final double MAX_BLOCKS = 200;
    final List<RiverCourses.River> tributaries = new ArrayList<>();

    static double length(double width) {
        return Math.min(MAX_BLOCKS, (width < 8 ? 4 : width < 24 ? 5 : 6) * width);
    }

    static double angle(double direct, double rain) {
        double wet = ChannelNetwork.clamp01((rain - Drivers.CLIFF_RAIN_DRY) / (Drivers.CLIFF_RAIN_HUMID - Drivers.CLIFF_RAIN_DRY));
        double preferred = CourseRules.JOIN_LEAST_DEGREES + wet * (CourseRules.JOIN_MOST_DEGREES - CourseRules.JOIN_LEAST_DEGREES);
        return 0.6 * Math.clamp(direct, CourseRules.JOIN_LEAST_DEGREES, CourseRules.JOIN_MOST_DEGREES) + 0.4 * preferred;
    }

    static CourseApproach[] receivers(List<RiverCourses.River> rivers) {
        var joins = new CourseApproach[rivers.size()];
        Arrays.setAll(joins, k -> new CourseApproach());
        for (var river : rivers) if (river.receiver() >= 0) joins[river.receiver()].tributaries.add(river);
        return joins;
    }

    void limit(CourseLand land, int[] index, double[] arc, double[] widths) {
        for (var branch : tributaries) {
            int pin = index[branch.join()];
            if (pin >= arc.length) continue;
            land.mouths.set(pin);
            double w = widths[pin], half = 0.5 * length(w);
            int a = ChannelNetwork.atOrAfter(arc, arc[pin] - CourseRules.JOIN_UPSTREAM_WIDTHS * w);
            int b = ChannelNetwork.atOrBefore(arc, arc[pin] + CourseRules.JOIN_DOWNSTREAM_WIDTHS * w);
            for (int q = a; q <= b; q++) land.join[q] = Math.min(land.join[q], half);
        }
    }

    private static int tailStart(RiverCourses.River branch) {
        return branch.tail() >= 0 ? branch.tail() : Math.max(0, branch.mouth() - 1);
    }

    void deflect(CourseLand land, int[] index, double[] arc, double[] offset) {
        var valley = land.rules.valley;
        if (tributaries.isEmpty() && valley.fans().isEmpty()) return;
        tributaries.sort(Comparator.comparingInt(RiverCourses.River::join)
            .thenComparingDouble(r -> r.rows()[CourseLine.X][tailStart(r)])
            .thenComparingDouble(r -> r.rows()[CourseLine.Z][tailStart(r)])
            .thenComparingDouble(r -> r.rows()[CourseLine.WIDTH][r.mouth()]));
        double[] request = new double[arc.length];
        var touched = new BitSet(arc.length);
        for (var branch : tributaries) {
            int pin = index[branch.join()];
            if (pin >= arc.length || land.pinned(pin)) continue;
            double w = land.width(pin);
            double[][] rows = branch.rows();
            double ratio = rows[CourseLine.WIDTH][branch.mouth()] / w;
            if (ratio < 0.35) continue;
            double strength = ChannelNetwork.clamp01((ratio - 0.35) / 0.65);
            double amount = (w < 8 ? 1 : w < 24 ? 5 : 15) * (1 + 2 * strength);
            int from = tailStart(branch);
            double side = Math.signum(land.across(pin, rows[0][from], rows[1][from]));
            int a = ChannelNetwork.atOrAfter(arc, arc[pin] - 4 * w);
            int b = ChannelNetwork.atOrBefore(arc, arc[pin] + 2 * w);
            for (int q = a; q <= b; q++) {
                double share = Planform.smooth(1 - Math.abs(arc[q] - arc[pin] + w) / (3 * w));
                request[q] -= side * amount * share;
                touched.set(q);
            }
        }
        for (var fan : valley.fans()) {
            int columns = valley.lattice().width;
            double x = valley.originX() + (fan.node() % columns) * valley.lattice().spacing;
            double z = valley.originZ() + (fan.node() / columns) * valley.lattice().spacing;
            for (int q = 0; q < arc.length; q++) {
                double dx = land.axis[0][q] - x, dz = land.axis[1][q] - z;
                double along = dx * fan.directionX() + dz * fan.directionZ();
                if (along <= 0 || along > 1.5 * fan.radius()) continue;
                double side = land.across(q, x, z);
                double reach = fan.radius() + land.width(q);
                double share = Planform.smooth((reach - Math.hypot(dx, dz)) / (0.5 * reach));
                double shift = Math.min(2.5 * land.width(q), Math.max(0, reach - Math.abs(side))) * share;
                request[q] -= Math.signum(side) * shift;
                touched.set(q);
            }
        }
        for (int q = touched.nextSetBit(0); q >= 0; q = touched.nextSetBit(q + 1)) {
            offset[q] = land.fit(q, offset[q] + request[q]);
        }
    }
}
