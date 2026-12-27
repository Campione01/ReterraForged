package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.*;

/** The connected low ground across the old channel, before either side is filled. */
final class GorgeFloor {
    static final double BROAD_WIDTHS = 3, RISE_BLOCKS = 4;

    private GorgeFloor() {}

    static double widths(Ground land, Incision quick, int node, double nx, double nz, double width) {
        if (!land.dry(node)) return 0;
        double step = land.grid().spacing;
        double x = node % land.grid().width * step, z = node / land.grid().width * step;
        float grade = land.height()[node];
        // Quick has projected only the channel. The uncut plateau above ordinary planation is not a valley floor.
        double floor = grade;
        if (quick != null) {
            // A conditioned spill path can already be a trench through a low plain. Its bottom is
            // the routing datum, not the elevation of the uncut floodplain at the crossing.
            double entering = Math.max(land.original()[node], quick.entering(node));
            boolean graded = entering - grade < quick.planation().gradedDrop;
            floor = Math.min(entering, LateralPlanation.cutCeiling(grade, quick.planation(), graded, true));
        }
        double top = floor + RISE_BLOCKS;
        return (side(land, quick, x, z, nx, nz, width, top) + side(land, quick, x, z, -nx, -nz, width, top)) / width;
    }

    private static double side(Ground land, Incision quick, double x, double z, double nx, double nz, double width, double top) {
        double bank = HALF_WIDTH * width, end = CourseRules.BANK_REACH_WIDTHS * width;
        double spacing = land.grid().spacing, step = 0.5 * spacing;
        double previous = land.sample(x + nx * bank, z + nz * bank, land.height(), quick);
        if (!(previous <= top)) return bank;
        // A level shelf may end on either grid line between two half-step probes.
        double dx = spacing / Math.abs(nx), dz = spacing / Math.abs(nz);
        double crossX = (Math.floor(bank / dx) + 1) * dx;
        double crossZ = (Math.floor(bank / dz) + 1) * dz;
        for (double d = bank, probe = bank + step; d < end;) {
            double next = Math.min(Math.min(end, probe), Math.min(crossX, crossZ));
            double y = land.sample(x + nx * next, z + nz * next, land.height(), quick);
            if (Double.isNaN(y)) return d;
            if (y > top) return d + (next - d) * (top - previous) / (y - previous);
            if (next == crossX) crossX += dx;
            if (next == crossZ) crossZ += dz;
            if (next == probe) probe += step;
            previous = y;
            d = next;
        }
        return end;
    }

    // A single side valley need not be a plain. Average one bend, using each station's share of the old line.
    static void select(Reason[] reason, double[] arc, double[] width, double[] spans, double[] reach) {
        for (int i = 0; i < reason.length;) {
            if (reason[i] != null && reason[i] != Reason.RELIEF) { i++; continue; }
            int first = i++;
            while (i < reason.length && (reason[i] == null || reason[i] == Reason.RELIEF)) i++;
            for (int j = first; j < i; j++) {
                double half = 0.25 * TWO_BENDS_WIDTHS * width[j];
                double from = Math.max(arc[first], arc[j] - half), to = Math.min(arc[i - 1], arc[j] + half);
                double excess = 0;
                for (int q = Math.max(first, ChannelNetwork.atOrBefore(arc, from)); q < i; q++) {
                    double low = Math.max(from, RiverKinds.border(arc, q));
                    if (low >= to) break;
                    double high = Math.min(to, RiverKinds.border(arc, q + 1));
                    if (high > low) excess += (high - low) * (spans[q] - BROAD_WIDTHS);
                }
                reach[j] = to == from ? spans[j] : BROAD_WIDTHS + excess / (to - from);
                if (reach[j] >= BROAD_WIDTHS) reason[j] = Reason.BROAD;
            }
        }
        GorgeBands.select(reason, arc, width);
    }
}
