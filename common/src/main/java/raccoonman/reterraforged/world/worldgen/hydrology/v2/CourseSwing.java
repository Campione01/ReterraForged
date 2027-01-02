package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** A reach that lacks a migrating bend still has an approach, unequal bends and occasional straight runs. */
final class CourseSwing {
    private final CourseLand land;
    private final Ground ground;
    private final CourseMotion.Banks banks;
    private final double[][] start, line;
    private final int[] valley;
    private final BitSet fixed;
    private final double[] arc, width, water;
    private final int last;

    CourseSwing(CourseLand land, Ground ground, CourseMotion.Banks banks, double[][] rows, int[] valley, BitSet fixed, double[] arc) {
        this.land = land;
        this.ground = ground;
        this.banks = banks;
        start = rows;
        this.valley = valley;
        this.fixed = fixed;
        this.arc = arc;
        width = rows[BASE_WIDTH];
        water = rows[WATER];
        last = width.length - 1;
        line = rows.clone();
        line[X] = rows[X].clone();
        line[Z] = rows[Z].clone();
    }

    /** The two stations used for curvature move along with the river. A change of width can move either one back. */
    static void curvatureStations(double[] arc, double[] width, int[] before, int[] after) {
        int last = arc.length - 1, a = 0, b = 0;
        for (int i = 0; i <= last; i++) {
            double reach = Math.max(1.5, 0.5 * width[i]), left = arc[i] - reach, right = arc[i] + reach;
            while (a > 0 && arc[a] > left) a--;
            while (a < last && arc[a + 1] <= left) a++;
            while (b < last && arc[b] < right) b++;
            while (b > 0 && arc[b - 1] >= right) b--;
            before[i] = Math.min(Math.max(0, i - 1), a);
            after[i] = Math.max(Math.min(last, i + 1), b);
        }
    }

    /** The same smoothing between two held endpoints, before there are banks to survey in Quick. */
    static double[][] smoothAxis(double[][] nodes, double[] width, CourseRules rules) {
        double[] arc = ChannelNetwork.arc(nodes);
        var bell = new CourseFilters.Bell(nodes, arc);
        double[][] axis = {nodes[X].clone(), nodes[Z].clone()};
        int end = width.length - 1;
        for (int i = 1; i < end; i++) {
            bell.average(i, rules.smoothing(width[i]), 1);
            axis[X][i] = bell.meanX;
            axis[Z][i] = bell.meanZ;
            for (int pin = 0; pin <= end; pin += end) {
                double reach = Math.min(CourseRules.SMOOTHING_ONSET * rules.smoothing(width[pin]), arc[end]);
                if (Math.abs(arc[i] - arc[pin]) >= reach) continue;
                double pull = 1 - Planform.smooth(Math.abs(arc[i] - arc[pin]) / reach);
                bell.average(pin, rules.smoothing(width[pin]), 1);
                axis[X][i] += pull * (nodes[X][pin] - bell.meanX);
                axis[Z][i] += pull * (nodes[Z][pin] - bell.meanZ);
            }
        }
        return axis;
    }

    void shape(int seed, boolean shore) {
        if (fixed.nextClearBit(1) >= last) return;
        double phase = FlowRouting.ditherHash(seed, 41), along = 0;
        double[] radius = new double[last + 1];
        for (int i = 1; i < last; i++) {
            double w = width[i], step = (arc[i] - arc[i - 1]) / w;
            along += step;
            double place = along / 24;
            double wave = 8 + 6 * ValueNoise.at(seed, place, 42);
            phase += step / wave;
            if (fixed.get(i)) continue;
            double slope = ChannelNetwork.slopeOver(water, arc, i, 11 * w);
            // On a steep bed the ordinary course already follows the hill. Carry the
            // additional swing through a broad turn, even where the floor is wide.
            double steep = Planform.smooth((slope - 0.005) / 0.005);
            radius[i] = (2.5 + 2.5 * steep) * Math.max(w, line[WIDTH][i]);
            double power = ValueNoise.at(seed, place * 1.3, 43);
            double amplitude = w * EpochPlanformCorridor.lerp(1.5 - 0.9 * power * power * power, 0.3 + 0.3 * power, steep);
            double omega = Math.min(inverse(ChannelNetwork.SG_AMP, amplitude / (wave * w), true),
                inverse(ChannelNetwork.SG_RADIUS, radius[i] / (wave * w), false));
            double bend = wave * w * ChannelNetwork.sgAt(ChannelNetwork.SG_AMP, omega) * ChannelNetwork.sgShape(omega, phase);
            double run = Math.floor(along / 62), centre = 16 + 30 * ValueNoise.at(seed, run, 44);
            double length = 3 + 3 * ValueNoise.at(seed, run, 45);
            double fade = Planform.smooth((Math.abs(along - 62 * run - centre) - 0.5 * length) / 2);
            target(i, w, bend * fade, shore);
        }
        smooth(1.8);
        if (shore) mouth();
        constrain(radius, shore);
    }

    /** The sine-generated curve tables interpolate linearly between neighbouring samples. */
    static double inverse(double[] table, double target, boolean increasing) {
        int lo = 0, hi = table.length - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if ((table[mid] < target) == increasing) lo = mid;
            else hi = mid;
        }
        double t = ChannelNetwork.clamp01((target - table[lo]) / (table[hi] - table[lo]));
        return (lo + 1 + t) * ChannelNetwork.SG_OMEGA_MAX / ChannelNetwork.SG_OMEGAS;
    }

    private void target(int i, double w, double bend, boolean shore) {
        int a = i - 1, b = i + 1;
        while (a > 0 && arc[a] > arc[i] - 1.65 * w) a--;
        while (b < last && arc[b] < arc[i] + 1.65 * w) b++;
        double dx = start[X][b] - start[X][a], dz = start[Z][b] - start[Z][a];
        double norm = Math.sqrt(dx * dx + dz * dz);
        if (!(norm > 0)) return;
        double nx = -dz / norm, nz = dx / norm;
        double sx = 0, sz = 0, mass = 0;
        double reach = Math.min(3 * w, Math.min(arc[i], arc[last] - arc[i]));
        if (!(reach > 0)) return;
        int first = i;
        while (first > 0 && arc[first - 1] >= arc[i] - reach) first--;
        for (int j = first; j <= last && arc[j] < arc[i] + reach; j++) {
            double t = (arc[j] - arc[i]) / reach;
            double kernel = 1 - t * t;
            double weight = kernel * kernel * kernel * (arc[Math.min(last, j + 1)] - arc[Math.max(0, j - 1)]);
            sx += weight * (start[X][j] - start[X][i]);
            sz += weight * (start[Z][j] - start[Z][i]);
            mass += weight;
        }
        if (!(mass > 0)) return;
        int q = valley[i];
        double roomL = land.freeLeft[q], roomR = land.freeRight[q];
        double x = start[X][i], z = start[Z][i];
        double dxBank = nx * 1.5 * w, dzBank = nz * 1.5 * w;
        double fall = ground.height(x - dxBank, z - dzBank) - ground.height(x + dxBank, z + dzBank);
        double drift = Math.clamp(0.12 * fall, -0.4 * w, 0.4 * w);
        double move = (sx * nx + sz * nz) / mass + bend + drift;
        if ((move < 0 ? land.leftWall : land.rightWall).get(q)) {
            double bank = Math.copySign(land.rules.halfWidth(line[WIDTH][i]) + CourseRules.BANK_BLOCKS, move);
            double high = ground.height(x + nx * (bank + move), z + nz * (bank + move));
            double cut = high - (water[i] + land.rules.network.freeboard);
            if (cut > 0) {
                double low = ground.height(x - nx * (bank + move), z - nz * (bank + move));
                double relief = Math.max(0, Math.min(cut, high - low));
                move -= Math.copySign(Math.min(0.15 * w, 0.25 * relief), move);
            }
        }
        double across = land.across(q, x, z);
        double free = move < 0 ? roomL + across : roomR - across;
        double distance = Math.max(0.44 * w, free);
        if (Math.abs(move) > 0.75 * distance) {
            double excess = Math.abs(move) - 0.75 * distance;
            move = Math.copySign(distance * (0.75 + 0.25 * excess / (excess + 0.25 * distance)), move);
        }
        int prev = fixed.previousSetBit(i), next = fixed.nextSetBit(i);
        double approach = Math.min(arc[i] - arc[prev], arc[next] - arc[i]);
        move *= Planform.smooth(approach / (3 * w));
        if (shore) move *= Planform.smooth((arc[last] - arc[i] - 4 * width[last]) / (2 * w));
        line[X][i] += nx * move;
        line[Z][i] += nz * move;
    }

    private void mouth() {
        double reach = 4 * width[last];
        int a = Math.max(fixed.previousSetBit(last - 1), ChannelNetwork.atOrBefore(arc, arc[last] - reach));
        double span = arc[last] - arc[a];
        if (!(span > 0)) return;
        for (int i = a + 1; i < last; i++) {
            double t = (arc[i] - arc[a]) / span;
            line[X][i] = line[X][a] + t * (line[X][last] - line[X][a]);
            line[Z][i] = line[Z][a] + t * (line[Z][last] - line[Z][a]);
        }
    }

    private void smooth(double span) {
        double[] x = line[X].clone(), z = line[Z].clone();
        double[] along = ChannelNetwork.arc(line);
        for (int i = 1; i < last; i++) {
            if (fixed.get(i)) continue;
            double reach = Math.min(span * width[i], Math.min(along[i], along[last] - along[i]));
            if (!(reach > 0)) continue;
            double dx = 0, dz = 0, mass = 0;
            int a = i;
            while (a > 0 && along[a - 1] >= along[i] - reach) a--;
            for (int j = a; j <= last && along[j] < along[i] + reach; j++) {
                double t = (along[j] - along[i]) / reach;
                double bell = 1 - t * t;
                double weight = bell * bell * bell * (along[Math.min(last, j + 1)] - along[Math.max(0, j - 1)]);
                dx += weight * (x[j] - x[i]);
                dz += weight * (z[j] - z[i]);
                mass += weight;
            }
            if (mass > 0) {
                double approach = Math.min(along[i] - along[fixed.previousSetBit(i)], along[fixed.nextSetBit(i)] - along[i]);
                double gain = Planform.smooth(approach / reach) / mass;
                line[X][i] += dx * gain;
                line[Z][i] += dz * gain;
            }
        }
    }

    private void limit(double[] fit, int i, double fraction, double span) {
        double reach = span * width[i];
        int a = ChannelNetwork.atOrAfter(arc, arc[i] - reach);
        for (int j = a; j <= last && arc[j] < arc[i] + reach; j++) {
            double t = Math.abs(arc[j] - arc[i]) / reach;
            fit[j] = Math.min(fit[j], fraction + (1 - fraction) * Planform.smooth(t));
        }
    }

    private void constrain(double[] radius, boolean shore) {
        var fit = new double[last + 1];
        fitBanks(fit);
        smooth(2.25);
        round(radius);
        if (shore) mouth();
        correct(fit);
        place(fit);
    }

    private void fitBanks(double[] share) {
        java.util.Arrays.fill(share, 1);
        for (int i = 1; i < last; i++) {
            if (fixed.get(i)) continue;
            double x = line[X][i], z = line[Z][i];
            double portion = 1;
            for (; portion > 0; portion -= 0.25) {
                line[X][i] = start[X][i] + (x - start[X][i]) * portion;
                line[Z][i] = start[Z][i] + (z - start[Z][i]) * portion;
                if (banks.check(valley[i], line, i) == null) break;
            }
            line[X][i] = x;
            line[Z][i] = z;
            if (portion < 1) limit(share, i, portion, 2.75);
        }
        for (int i = 1; i < last; i++) {
            line[X][i] = start[X][i] + (line[X][i] - start[X][i]) * share[i];
            line[Z][i] = start[Z][i] + (line[Z][i] - start[Z][i]) * share[i];
        }
    }

    private void correct(double[] fit) {
        // A bank correction carries the whole bend sideways. Scaling just one offset turns it into a corner.
        BitSet touched = new BitSet(last + 1);
        for (int i = 1; i < last; i++) {
            if (fixed.get(i) || banks.check(valley[i], line, i) == null) continue;
            double dx = start[X][i] - line[X][i], dz = start[Z][i] - line[Z][i];
            translate(i, dx, dz, 5 * width[i], arc);
            touched.set(Math.max(1, ChannelNetwork.atOrAfter(arc, arc[i] - 5 * width[i]) - 1), i + 1);
        }
        java.util.Arrays.fill(fit, 1);
        for (int i = 1; i < last; i++) {
            if (fixed.get(i)) fit[i] = 0;
            else if (touched.get(i) && banks.check(valley[i], line, i) != null) limit(fit, i, 0, 3.5);
        }
        double[] x = line[X].clone(), z = line[Z].clone();
        for (boolean folded = true; folded;) {
            for (int i = 1; i < last; i++) {
                line[X][i] = fit[i] == 1 ? x[i] : start[X][i] + (x[i] - start[X][i]) * fit[i];
                line[Z][i] = fit[i] == 1 ? z[i] : start[Z][i] + (z[i] - start[Z][i]) * fit[i];
            }
            folded = false;
            // Each round gives one more station back for good.
            for (int i = 1; i < last; i++) {
                if (!(fit[i] > 0) || !CourseShoulders.folds(line[X], line[Z], start[X], start[Z], i, arc, width[i])) continue;
                limit(fit, i, 0, 3.5);
                folded = true;
            }
        }
    }

    private void place(double[] fit) {
        CourseArms arms = new CourseArms(land.rules, start, arc);
        for (int i = 1; i < last;) {
            if (fit[i] == 0) {
                i++;
                continue;
            }
            int a = i - 1;
            while (i < last && fit[i] > 0) i++;
            int b = i;
            boolean clear = true;
            for (int j = Math.max(1, a); j <= Math.min(last - 1, b); j++) {
                if (fit[j - 1] == 1 && fit[j] == 1 && fit[j + 1] == 1) continue;
                if (banks.check(valley[j], line, j) != null) {
                    clear = false;
                    break;
                }
            }
            if (!clear) continue;
            double[][] rows = new double[line.length][];
            for (int r = 0; r < rows.length; r++) rows[r] = java.util.Arrays.copyOfRange(line[r], a, b + 1);
            if (arms.place(a, b, rows, ChannelNetwork.arc(rows)) != null) continue;
            System.arraycopy(rows[X], 1, start[X], a + 1, b - a - 1);
            System.arraycopy(rows[Z], 1, start[Z], a + 1, b - a - 1);
        }
    }

    /** Move the shoulders with an over-tight crown, alternating downstream and upstream. A held station keeps its place and its
     * direction, so it cuts a shoulder short: the crown moves as much less as the rest of the shoulder can carry. */
    private void round(double[] radius) {
        double[] x = line[X], z = line[Z], beforeX = x.clone(), beforeZ = z.clone();
        for (int pass = 0; pass < 4; pass++) {
            double[] s = ChannelNetwork.arc(line);
            for (int j = 1; j < last; j++) {
                int i = pass % 2 == 0 ? j : last - j;
                if (fixed.get(i)) continue;
                double w = Math.max(width[i], line[WIDTH][i]);
                double span = (pass < 2 ? 1.25 : 0.7) * w;
                int a = i - 1, b = i + 1;
                while (a > 0 && s[a] > s[i] - span) a--;
                while (b < last && s[b] < s[i] + span) b++;
                double k = Math.abs(ChannelNetwork.menger(x, z, a, i, b));
                double r = Math.max(radius[i], 3.1 * w);
                if (k * r <= 1) continue;
                double dx = x[b] - x[a], dz = z[b] - z[a];
                double h = (dx * (z[i] - z[a]) - dz * (x[i] - x[a])) / (dx * dx + dz * dz);
                double reach = span * 1.8;
                double room = Math.min(s[i] - s[fixed.previousSetBit(i)], s[fixed.nextSetBit(i)] - s[i]);
                double shift = h * (1 - 1 / (k * r)) * Planform.smooth(room / reach);
                translate(i, dz * shift, -dx * shift, reach, s);
            }
        }
        // The crowns of all passes add up. Beside a held station their sum may turn the line no faster than half of a bend of the
        // radius that they make room for.
        for (int i = 1; i < last; i++) {
            if (fixed.get(i)) continue;
            double dx = x[i] - beforeX[i], dz = z[i] - beforeZ[i], move = Math.sqrt(dx * dx + dz * dz);
            if (move == 0) continue;
            double room = Math.min(arc[i] - arc[fixed.previousSetBit(i)], arc[fixed.nextSetBit(i)] - arc[i]);
            double most = room * room / (4 * Math.max(radius[i], 3.1 * Math.max(width[i], line[WIDTH][i])));
            double share = most / Math.sqrt(move * move + most * most);
            x[i] = beforeX[i] + share * dx;
            z[i] = beforeZ[i] + share * dz;
        }
    }

    private void translate(int i, double dx, double dz, double reach, double[] s) {
        int lo = fixed.previousSetBit(i), hi = fixed.nextSetBit(i);
        double up = Math.min(reach, s[i] - s[lo]), down = Math.min(reach, s[hi] - s[i]);
        for (int q = Math.max(lo + 1, ChannelNetwork.atOrAfter(s, s[i] - up)); q < hi && s[q] <= s[i] + down; q++) {
            double d = s[q] == s[i] ? 0 : (s[q] - s[i]) / (q < i ? up : down);
            double bell = 1 - d * d;
            double pull = bell * bell * bell;
            line[X][q] += dx * pull;
            line[Z][q] += dz * pull;
        }
    }
}
