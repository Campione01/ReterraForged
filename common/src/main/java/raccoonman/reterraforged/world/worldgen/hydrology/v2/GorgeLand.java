package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Line;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** One bedrock window between the ends found by the plateau survey. A neck stops motion before it can cut off. */
final class GorgeLand extends CourseLand {
    private static final double MIN_WAVE = 8, MAX_WAVE = 14;
    private static final double MIN_SWING = 1, MAX_SWING = 1.5;
    private static final double MIN_ROOM = 4, MAX_ROOM = 6;
    private final double[] along, widthsAlong, outerX, outerZ;
    private final double[][] old;
    private final int seed, end;
    private boolean stopped;
    private int age;

    GorgeLand(CourseRules rules, double[][] axis, double[] widths, int id) {
        this(rules, axis, directionOfValley(axis, widths), widths, id);
    }

    private GorgeLand(CourseRules rules, double[][] old, double[][] axis, double[] widths, int id) {
        super(rules, axis, ChannelNetwork.normals(axis), widths, new BitSet(), null, 0, 0);
        this.old = old;
        end = widths.length - 1;
        seed = rules.network.seed * 7919 + id;
        along = ChannelNetwork.arc(axis);
        widthsAlong = new double[end + 1];
        outerX = new double[end + 1];
        outerZ = new double[end + 1];
        for (int q = 1; q <= end; q++) {
            widthsAlong[q] = widthsAlong[q - 1] + 2 * (along[q] - along[q - 1]) / (widths[q] + widths[q - 1]);
        }
        // In the rock slot the current acts directly on the facing wall. The grade pass owns the two end blends.
        parameters.lagWidths = 1;
        parameters.joinWidths = 0;
    }

    // Measure space for opposing limbs along the valley, without counting detours of the old channel.
    // Reflections keep both ends in place. The old valley itself remains the axis of the fill.
    private static double[][] directionOfValley(double[][] old, double[] width) {
        int last = width.length - 1;
        double[][] guide = {old[X].clone(), old[Z].clone()};
        double[] distance = ChannelNetwork.arc(old);
        for (int i = 1; i < last; i++) {
            double reach = 0.7 * GorgeCourses.TWO_BENDS_WIDTHS * width[i];
            double sx = 0, sz = 0, sum = 0;
            int a = ChannelNetwork.atOrAfter(distance, distance[i] - reach);
            int b = ChannelNetwork.atOrBefore(distance, distance[i] + reach);
            for (int j = a; j <= b; j++) {
                double length = 0.5 * (distance[Math.min(last, j + 1)] - distance[Math.max(0, j - 1)]);
                double middle = 1 - Planform.smooth(Math.abs(distance[j] - distance[i]) / reach);
                double head = 1 - Planform.smooth((distance[j] + distance[i]) / reach);
                double tail = 1 - Planform.smooth((2 * distance[last] - distance[j] - distance[i]) / reach);
                sx += length * ((middle - head - tail) * old[X][j] + 2 * (head * old[X][0] + tail * old[X][last]));
                sz += length * ((middle - head - tail) * old[Z][j] + 2 * (head * old[Z][0] + tail * old[Z][last]));
                sum += length * (middle + head + tail);
            }
            guide[X][i] = sx / sum;
            guide[Z][i] = sz / sum;
        }
        return guide;
    }

    double free(int q, int sign) {
        return Math.max(0, limit(q, sign) + sign * across(q, old[X][q], old[Z][q]));
    }

    private double wavelength(int q) {
        double noise = noise(q, 43);
        return MIN_WAVE + (MAX_WAVE - MIN_WAVE) * noise * (2 - noise);
    }

    private double noise(int q, int salt) {
        return ValueNoise.along(seed + salt, widthsAlong[q] / GorgeCourses.TWO_BENDS_WIDTHS);
    }

    double limit(int q, int sign) {
        return width(q) * (MIN_ROOM + (MAX_ROOM - MIN_ROOM) * noise(q, sign * 13));
    }

    @Override public boolean pinned(int i) { return i == 0 || i == end; }

    @Override double activity(int q, double slope) {
        return pinned(q) ? 0 : Math.min(1, rock[q]);
    }

    @Override public boolean neck(Line line, int i, int j) { return false; }
    void stop(Line line) { stopped = true; }
    boolean stopped(Line line) { return stopped; }

    // Each sweep can retreat only a fraction of a width into the rock. The pressure reverses
    // along the valley at the crossings, giving the two limbs of a return bend room to separate.
    @Override public void passes(Line line) {
        if (stopped) return;
        age += parameters.searchEvery;
        double opening = Planform.smooth((double) age / parameters.iterations);
        for (int i = 1; i + 1 < line.m; i++) {
            double t = line.t[i], w = line.wv[i];
            double px = Planform.lerp(outerX, t), pz = Planform.lerp(outerZ, t);
            double dx = px - line.x[i], dz = pz - line.z[i];
            double rate = parameters.rate * (0.5 + 0.5 * activity(line.v[i], 0)) * opening;
            double limit = w * parameters.maxStepWidths * parameters.searchEvery;
            double step = Math.min(rate, limit / Math.max(limit, Math.hypot(dx, dz)));
            line.x[i] += dx * step;
            line.z[i] += dz * step;
        }
    }

    // The along-valley direction is that of the whole bend. A single kink in the old channel
    // must not turn both banks around it and fold the new channel over itself.
    private void outerBank(int i, double angle, double wave, double side) {
        if (pinned(i)) {
            outerX[i] = axis[X][i];
            outerZ[i] = axis[Z][i];
            return;
        }
        double tx = normal[Z][i], tz = -normal[X][i];
        double nose = 1.25 + 0.4 * noise(i, 67);
        double back = -nose * wave * StrictMath.sin(2 * angle) / (4 * Math.PI);
        double across = side * (side > 0 ? freeRight[i] : freeLeft[i]);
        double x = axis[X][i] + tx * back - tz * across, z = axis[Z][i] + tz * back + tx * across;
        double offset = across(i, x, z), change = fit(i, offset) - offset;
        outerX[i] = x + normal[X][i] * change;
        outerZ[i] = z + normal[Z][i] * change;
    }

    double[][] start(double[] water) {
        double[][] start = new double[PARAM + 1][end + 1];
        double[] phase = new double[end + 1];
        for (int i = 1; i <= end; i++) {
            double wave = wavelength(i);
            phase[i] = phase[i - 1] + (widthsAlong[i] - widthsAlong[i - 1]) / wave;
        }
        // End on an inflection so that a partial swing cannot leave a lump at the tie-in.
        double shortest = widthsAlong[end] / MAX_WAVE, longest = widthsAlong[end] / MIN_WAVE;
        double target = 0.5 * Math.clamp(Math.rint(2 * phase[end]), Math.ceil(2 * shortest), Math.floor(2 * longest));
        double edge = target > phase[end] ? MIN_WAVE : MAX_WAVE;
        double correction = target == phase[end] ? 0 : (target - phase[end]) / (widthsAlong[end] / edge - phase[end]);
        double sign = FlowRouting.ditherHash(seed, 0) < 0.5 ? -1 : 1;
        for (int i = 0; i <= end; i++) {
            double w = width(i);
            double amplitude = w * (MIN_SWING + (MAX_SWING - MIN_SWING) * noise(i, 97));
            double angle = 2 * Math.PI * (phase[i] + correction * (widthsAlong[i] / edge - phase[i]));
            double side = sign * StrictMath.sin(angle);
            double offset = fit(i, amplitude * side);
            double wave = wavelength(i);
            outerBank(i, angle, w / ((1 - correction) / wave + correction / edge), side);
            start[X][i] = axis[X][i] + normal[X][i] * offset;
            start[Z][i] = axis[Z][i] + normal[Z][i] * offset;
            start[WIDTH][i] = start[BASE_WIDTH][i] = w;
            start[WATER][i] = start[BED][i] = water[i];
            start[PARAM][i] = i;
        }
        return start;
    }

    // The survey already delimited this window. The alluvial activity envelope would split it again at hard rock.
    int move(int id, double[] water, double[] x, double[] z, PlanformGeometry.MeshBuffer buffer) {
        if (widthsAlong[end] < GorgeCourses.TWO_BENDS_WIDTHS) return 0;
        double[][] start = start(water);
        var stream = new PlanformStream(this, id, seed, start, buffer);
        stream.arc = ChannelNetwork.arc(start);
        stream.w0 = start[WIDTH];
        stream.act = new double[end + 1];
        for (int i = 0; i <= end; i++) {
            stream.widest = Math.max(stream.widest, width(i));
            stream.act[i] = activity(i, 0);
        }
        stream.fixed = new PlanformGeometry.Grid(stream.pairHold(stream.widest, stream.widest), 2);
        stream.fixed.add(start[X][0], start[Z][0], -1, 0);
        stream.fixed.add(start[X][end], start[Z][end], -1, end);
        var line = stream.mesh(0, end, width(end / 2));
        stream.lines.add(line);
        stream.evolve();
        double[][] moved = CourseMotion.rounded(line, start, axis, List.of()).rows();
        double[] arc = ChannelNetwork.arc(moved);
        // Corresponding fractions of arc keep a returning arm from collapsing into one long station chord.
        for (int i = 0; i <= end; i++) {
            double at = along[i] / along[end] * arc[arc.length - 1];
            double px = ChannelNetwork.valueAt(moved[X], arc, at);
            double pz = ChannelNetwork.valueAt(moved[Z], arc, at);
            double material = ChannelNetwork.valueAt(moved[PARAM], arc, at);
            int q = Math.clamp(Math.round(material), 0, end);
            double side = across(q, px, pz);
            double adjust = fit(q, side) - side;
            x[i] = px + normal[X][q] * adjust;
            z[i] = pz + normal[Z][q] * adjust;
        }
        return 1;
    }
}
