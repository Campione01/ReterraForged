package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** Lateral displacements in valley coordinates, before the swinging line is checked against the real banks. */
final class CourseSteering {
    static final double STEEP = 0.035;
    private final CourseLand land;
    private final double[] arc;
    private final int seed;

    CourseSteering(CourseLand land, double[] arc, int seed) {
        this.land = land;
        this.arc = arc;
        this.seed = seed;
    }

    void shape(double[] offset) {
        int next = 0;
        for (int i = 1; i + 1 < arc.length; i++) {
            if (i < next || land.steep.get(i) || land.pinned(i)) continue;
            int side = offset[i] < 0 ? -1 : 1;
            BitSet walls = side < 0 ? land.leftWall : land.rightWall;
            if (!walls.get(i)) continue;
            double[] room = side < 0 ? land.freeLeft : land.freeRight;
            if (side * offset[i] < 0.4 * room[i] || room[i] <= 0) continue;
            int end = Math.min(arc.length - 1, walls.nextClearBit(i) - 1);
            double w = land.width(i), slide = slide(w, ValueNoise.at(seed, arc[i] / (12 * w), 23));
            if (arc[end] - arc[i] < slide) continue;
            double start = arc[i], turn = start + slide;
            int from = ChannelNetwork.atOrAfter(arc, start - 2 * w);
            next = ChannelNetwork.atOrAfter(arc, turn + 5 * w);
            for (int q = from; q < next; q++) {
                double leave = Planform.smooth((arc[q] - turn) / (2.5 * w));
                double against = room[q], away = Math.min(w, side > 0 ? land.freeLeft[q] : land.freeRight[q]);
                double target = side * (against - leave * (against + away));
                double share = Planform.smooth((arc[q] - start + 2 * w) / (2 * w))
                    * Planform.smooth((turn + 5 * w - arc[q]) / (2.5 * w));
                offset[q] = land.fit(q, offset[q] + share * (target - offset[q]));
            }
        }
        joints(offset);
    }

    static double slide(double w, double variation) {
        return w * (w < 8 ? 2 + variation : w < 24 ? 2 + 2 * variation : 3 + 2 * variation);
    }

    /** A local joint direction from the rock field, with unequal distances between the turns. */
    private void joints(double[] offset) {
        int q = land.steep.nextSetBit(0);
        while (q >= 0) {
            int end = land.steep.nextClearBit(q);
            double start = arc[q], previous = 0;
            double side = joint(q) < 0.5 ? -1 : 1;
            while (q < end) {
                double rock = joint(q), angle = 15 + 20 * rock;
                double run = (1.25 + ValueNoise.at(seed, start / 48, 31)) * Math.max(6, land.width(q));
                double amplitude = 0.5 * run * StrictMath.tan(Math.toRadians(0.5 * angle));
                if (land.freeLeft[q] + land.freeRight[q] <= 6) amplitude = Math.clamp(amplitude, 1, 3);
                double target = land.fit(q, side * amplitude);
                while (q < end && arc[q] <= start + run) {
                    double t = (arc[q] - start) / run;
                    double fade = Planform.smooth((arc[end - 1] - arc[q]) / run);
                    offset[q] = land.fit(q, fade * (previous + (target - previous) * Planform.smooth(t)));
                    q++;
                }
                start += run;
                previous = target;
                side = -side;
            }
            q = land.steep.nextSetBit(end);
        }
    }

    private double joint(int i) {
        double scale = 48 * Math.max(0.5, land.rock[i]);
        return ValueNoise.at(land.rules.network.seed + 71, land.axis[0][i] / scale, land.axis[1][i] / scale);
    }
}
