package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.LongConsumer;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Fit the last turns to the bed once the confluences are drawn. {@link CourseBanks} then asks the finished line where it bends.
 * A refused approach retains its receiving station, not a chain of fixed lattice links leading to it. */
final class CourseRound {
    private final int river, end, tail;
    private final CourseRules rules;
    private final Ground ground;
    private final CourseNeighbours bands;
    private final CourseJoins joined;
    private final BitSet fixed;
    private final double[][] line, trial;
    private final double[] arc, dx, dz, share;
    private final BitSet moved = new BitSet();
    private int clearSegment = -1;

    static void finish(List<RiverCourses.River> original, Drawn[] drawn, CourseJoins joined, BitSet kept,
                                    CourseRules rules, Ground ground, RowParallel workers, LongConsumer scratch, SolveControl control) {
        int count = original.size();
        long room = CourseBanks.bytes(original, drawn) + AdaptiveLeaves.arrayBytes(4L * count);
        int[] spacing = new int[count];
        for (int k = 0; k < count; k++) {
            int first = kept.get(k) ? joined.index(k)[original.get(k).tail()] : Integer.MAX_VALUE;
            long bytes = joined.spacingBytes(k, first);
            spacing[k] = bytes == 0 ? -1 : first;
            room += bytes;
        }
        scratch.accept(room);
        for (int k = 0; k < count; k++) if (spacing[k] >= 0) joined.space(k, spacing[k]);
        var lines = new ArrayList<RiverCourses.River>(count);
        long[] work = new long[count];
        for (int k = 0; k < count; k++) {
            var source = original.get(k);
            int[] index = joined.index(k);
            int mouth = index[source.mouth()];
            int tail = kept.get(k) ? index[source.tail()] : -1;
            double[][] rows = joined.rows(k);
            BitSet fixed = new BitSet(rows[X].length);
            fixed.set(0);
            fixed.set(mouth, rows[X].length);
            for (int i = source.held().nextSetBit(0); i >= 0; i = source.held().nextSetBit(i + 1)) {
                fixed.set(index[i]);
            }
            if (joined.bend(k) >= 0) fixed.set(joined.bend(k), mouth + 1);
            lines.add(new RiverCourses.River(rows, mouth, fixed, source.seed(), source.receiver(), joined.join(k), tail, false));
            work[k] = 18 * AdaptiveLeaves.arrayBytes(8L * rows[X].length) + 1024;
        }
        for (var branch : lines) {
            if (branch.receiver() < 0) continue;
            var receiver = lines.get(branch.receiver());
            receiver.held().set(branch.join());
        }
        Arrays.sort(work);
        long bytes = CourseBanks.bytes(lines, drawn) + AdaptiveLeaves.arrayBytes(128L * count)
            + 5 * AdaptiveLeaves.arrayBytes(4L * count) + AdaptiveLeaves.arrayBytes(8L * count) + 256;
        for (int i = 1; i <= Math.min(workers.threads(), count); i++) bytes += work[count - i];
        long granted = bytes + RiverWork.bytes(count) + CourseChords.SCRATCH;
        var bands = new CourseNeighbours(lines, rules, true, index -> scratch.accept(granted + index));
        joined.remember(lines, bands);
        int[] raw = new int[count];
        // A receiver fits between the original approaches. Its donors then see its final banks and level.
        Arrays.fill(raw, -1);
        RiverWork.longest(workers, workers.threads(), count, i -> lines.get(i).receiver() < 0 ? lines.get(i).mouth() : 0, (lane, k) -> {
            if (lines.get(k).receiver() < 0) raw[k] = apply(k, lines.get(k), rules, ground, bands, joined, original.get(k).rows());
        });
        int[] order = joined.receiversFirst();
        for (int from = 0; from < count;) {
            if (lines.get(order[from]).receiver() < 0) {
                from++;
                continue;
            }
            control.check();
            // Take the ready prefix. Every parent is final and no child in it can be
            // moving under a receiver that is testing its original contact.
            int first = from++;
            while (from < count) {
                int parent = lines.get(order[from]).receiver();
                if (parent < 0 || raw[parent] < 0) break;
                from++;
            }
            RiverWork.longest(workers, workers.threads(), from - first, i -> lines.get(order[first + i]).mouth(), (lane, i) -> {
                int k = order[first + i];
                raw[k] = apply(k, lines.get(k), rules, ground, bands, joined, original.get(k).rows());
            });
        }
        joined.rounding = " rawCorners=" + Arrays.stream(raw).sum() + " rawRivers=" + Arrays.stream(raw).filter(n -> n > 0).count();
        if (RiverPieces.BENDS.on() && RiverPieces.TYPES.on()) {
            joined.rounding += CourseAngles.finish(original, joined, order, kept, control);
        }
        joined.checkContacts();
    }

    static int apply(int k, RiverCourses.River river, CourseRules rules, Ground ground, CourseNeighbours bands, CourseJoins joined) {
        return apply(k, river, rules, ground, bands, joined, river.rows());
    }

    private static int apply(int k, RiverCourses.River river, CourseRules rules, Ground ground, CourseNeighbours bands,
                             CourseJoins joined, double[][] ordinary) {
        if (river.mouth() < 2) return 0;
        return new CourseRound(k, river, rules, ground, bands, joined).round(river.seed(), ordinary);
    }

    private CourseRound(int k, RiverCourses.River course, CourseRules rules, Ground ground, CourseNeighbours bands, CourseJoins joined) {
        river = k;
        end = course.mouth();
        tail = course.tail();
        fixed = course.held();
        this.rules = rules;
        this.ground = ground;
        this.bands = bands;
        this.joined = joined;
        line = course.rows();
        trial = line.clone();
        trial[X] = line[X].clone();
        trial[Z] = line[Z].clone();
        if (tail >= 0) {
            trial[WATER] = line[WATER].clone();
            trial[BED] = line[BED].clone();
        }
        arc = ChannelNetwork.arc(line);
        dx = new double[end + 1];
        dz = new double[end + 1];
        share = new double[end + 1];
    }

    private int round(int seed, double[][] ordinary) {
        CourseShoulders.plan(line, end, arc, seed, fixed, dx, dz);
        CourseCleft.betweenPins(line, fixed, end, arc, rules.node, dx, dz);
        double[] room = new double[end + 1];
        Arrays.fill(room, 1);
        for (int i = 1; i < end; i++) {
            double move = Math.hypot(dx[i], dz[i]);
            if (move == 0) continue;
            double w = line[WIDTH][i], half = rules.halfWidth(w);
            var point = new CourseNeighbours.Station(river, arc[i], rules.farArm(w), line[X][i], line[Z][i], line[WATER][i]);
            double space = bands.free(point, half + 2 * move) - half;
            // Two neighbours may both advance. Each gets at most its own half of the gap.
            room[i] = Math.clamp(space / (2 * move), 0, 1);
            room[i] = Math.min(room[i], CourseCleft.share(ordinary, line, i, dx[i], dz[i], rules, ground));
        }
        // The walls of a cleft begin at one station. The line gives way to them over a width, not from one station to the next.
        System.arraycopy(ChannelNetwork.envelope(room, Arrays.copyOf(arc, end + 1), line[WIDTH]), 0, share, 0, end + 1);
        for (int i = 1; i < end; i++) if (dx[i] != 0 || dz[i] != 0) place(i);
        fit();
        for (int r = X; r <= BED; r++) if (trial[r] != line[r]) System.arraycopy(trial[r], 0, line[r], 0, end + 1);
        int elbows = 0;
        for (int i = 1; i < end; i++) if (elbow(i)) elbows++;
        return elbows;
    }

    private boolean elbow(int i) {
        double ax = line[X][i] - line[X][i - 1], az = line[Z][i] - line[Z][i - 1];
        double bx = line[X][i + 1] - line[X][i], bz = line[Z][i + 1] - line[Z][i];
        double cross = Math.abs(ax * bz - az * bx), dot = ax * bx + az * bz;
        return cross > 0 && (Math.abs(dot) < 1e-8 * cross || Math.abs(cross - dot) < 1e-8 * cross);
    }

    private void place(int i) {
        clearSegment = -1;
        double x = line[X][i] + share[i] * dx[i], z = line[Z][i] + share[i] * dz[i];
        boolean changes = (float) x != (float) line[X][i] || (float) z != (float) line[Z][i];
        moved.set(i, changes);
        trial[X][i] = changes ? x : line[X][i];
        trial[Z][i] = changes ? z : line[Z][i];
    }

    /** Every refusal halves the displacement of the offending station and eases its shoulders with it.
     * Stop when the result passes or the change has disappeared at stored precision. */
    private void fit() {
        BitSet check = new BitSet(end + 1);
        check.set(0, end + 1);
        boolean recertify = tail >= 0;
        int cursor = 0;
        while (true) {
            if (check.isEmpty()) {
                int bad = joined == null ? -1 : joined.conflict(river, trial, moved);
                if (bad < 0) return;
                cursor = end;
                for (int j = bad; j <= bad + 1; j++) {
                    if (!moved.get(j)) continue;
                    recertify |= ease(j, 0.5 * share[j], check);
                    cursor = Math.min(cursor, check.nextSetBit(0));
                }
            }
            if (recertify) {
                recertify = false;
                System.arraycopy(line[WATER], tail, trial[WATER], tail, end + 1 - tail);
                System.arraycopy(line[BED], tail, trial[BED], tail, end + 1 - tail);
                boolean displaced = moved.nextSetBit(tail) >= 0;
                if (!joined.contact(river, tail, trial, displaced)) {
                    if (!displaced) throw new IllegalStateException("Receiver moved past the kept end of river " + river);
                    halveTail(check);
                    recertify = true;
                    continue;
                }
                check.set(Math.max(0, tail - 1), end + 1);
                cursor = Math.min(cursor, check.nextSetBit(0));
            }
            int i = check.nextSetBit(cursor);
            cursor = i + 1;
            check.clear(i);
            int a = Math.max(0, i - 1), b = Math.min(end, i + 1);
            int first = moved.nextSetBit(a);
            boolean graded = line[WATER][i] != trial[WATER][i];
            if (!graded && (first < 0 || first > b)) continue;
            if (clear(i, a, b)) continue;
            if (first < 0 || first > b) {
                // A change of level without a change of position came from the contact downstream.
                halveTail(check);
                check.set(tail, end + 1);
                cursor = Math.min(tail, check.nextSetBit(0));
                recertify = true;
                continue;
            }
            int centre = moved.get(i) ? i : first;
            recertify |= ease(centre, 0.5 * share[centre], check);
            cursor = check.nextSetBit(0);
        }
    }

    /** Leaves a station this share of its move and eases both shoulders with it. Each wall sets an upper bound on the share next
     * to it. Overlapping shoulders obey the tighter bound without multiplying the losses of successive stations.
     * Returns whether a station of the kept tail moved. */
    private boolean ease(int centre, double left, BitSet check) {
        double reach = 1.5 * line[WIDTH][centre];
        int lo = Math.max(1, ChannelNetwork.atOrAfter(arc, arc[centre] - reach));
        int hi = Math.min(end - 1, ChannelNetwork.atOrBefore(arc, arc[centre] + reach));
        boolean contact = false;
        for (int j = lo; j <= hi; j++) {
            if (!moved.get(j)) continue;
            double limit = left + (1 - left) * Planform.smooth(Math.abs(arc[j] - arc[centre]) / reach);
            if (share[j] <= limit) continue;
            share[j] = limit;
            place(j);
            contact |= tail >= 0 && j >= tail;
        }
        check.set(lo - 1, hi + 2);
        return contact;
    }

    /** The whole kept tail gives back half of its move, and the free reach above it eases over to that. */
    private void halveTail(BitSet check) {
        int first = moved.nextSetBit(tail);
        for (int j = first; j >= 0; j = moved.nextSetBit(j + 1)) {
            share[j] *= 0.5;
            place(j);
        }
        if (moved.get(first)) ease(first, share[first], check);
    }

    private boolean clear(int i, int a, int b) {
        if (trial[WATER][a] < trial[WATER][i] || trial[WATER][i] < trial[WATER][b]) return false;
        if (a < i && i < b && CourseShoulders.folds(trial[X], trial[Z], line[X], line[Z], i, arc, line[WIDTH][i])) return false;
        for (int q = a; q < b; q++) {
            // Adjacent stations share an edge. Any placement can change the result, even
            // when it moves the opposing edge, so reuse it only on the unchanged trial.
            if (q == clearSegment) continue;
            double ux = trial[X][q + 1] - trial[X][q], uz = trial[Z][q + 1] - trial[Z][q];
            double vx = line[X][q + 1] - line[X][q], vz = line[Z][q + 1] - line[Z][q];
            if (ux * vx + uz * vz <= 0 || crosses(q)) return false;
            clearSegment = q;
        }
        if (trial[WATER][i] != line[WATER][i]) {
            double half = rules.halfWidth(line[WIDTH][i]);
            double reach = half + 2 * Math.hypot(trial[X][i] - line[X][i], trial[Z][i] - line[Z][i]);
            var station = new CourseNeighbours.Station(river, arc[i], rules.farArm(line[WIDTH][i]),
                line[X][i], line[Z][i], trial[WATER][i]);
            if (bands.free(station, reach) < reach) return false;
        }
        double tx = trial[X][b] - trial[X][a], tz = trial[Z][b] - trial[Z][a];
        double sx = line[X][b] - line[X][a], sz = line[Z][b] - line[Z][a];
        double len = Math.hypot(tx, tz), old = Math.hypot(sx, sz);
        if (len == 0 || old == 0) return false;
        double bank = rules.halfWidth(line[WIDTH][i]) + CourseRules.BANK_BLOCKS;
        int samples = (int) Math.ceil(bank / rules.node);
        for (int k = -samples; k <= samples; k++) {
            double v = k * bank / samples;
            double px = trial[X][i] - tz * v / len, pz = trial[Z][i] + tx * v / len;
            double x = line[X][i] - sz * v / old, z = line[Z][i] + sx * v / old;
            Refusal refusal = ground.refusal(px, pz);
            if (refusal != null && refusal != ground.refusal(x, z)) return false;
            if (Math.abs(k) != samples) continue;
            double top = trial[WATER][i] + rules.network.freeboard;
            double was = line[WATER][i] + rules.network.freeboard;
            boolean terrace = ground.terrace(px, pz, top);
            double above = ground.height(px, pz) - top;
            if (!terrace && above <= rules.cut(line[WIDTH][i]) && -above <= CourseRules.FREE_BANK_BLOCKS) continue;
            if (fits(x, z, was, above, terrace) || shoulder(i, k > 0 ? 1 : -1, above, terrace)) continue;
            return false;
        }
        return true;
    }

    private boolean fits(double x, double z, double was, double above, boolean terrace) {
        if (terrace && !ground.terrace(x, z, was)) return false;
        double prior = ground.height(x, z) - was;
        return above >= 0 ? above <= prior + CourseRules.BANK_SLACK_BLOCKS : above >= prior - CourseRules.BANK_SLACK_BLOCKS;
    }

    /** As in the stored bank survey, measure cut and fill relative to the local water. A new normal
     * at an elbow can meet the same high bank one or two widths up the shoulder. Never borrow from
     * the other bank, or from beyond a pin. */
    private boolean shoulder(int i, int side, double above, boolean terrace) {
        double reach = 2 * line[WIDTH][i];
        for (int step = -1; step <= 1; step += 2) {
            for (int q = i + step; q > 0 && q < end && Math.abs(arc[q] - arc[i]) <= reach; q += step) {
                double tx = line[X][q + 1] - line[X][q - 1], tz = line[Z][q + 1] - line[Z][q - 1];
                double len = Math.hypot(tx, tz);
                if (len > 0) {
                    double r = side * (rules.halfWidth(line[WIDTH][q]) + CourseRules.BANK_BLOCKS) / len;
                    if (fits(line[X][q] - tz * r, line[Z][q] + tx * r, line[WATER][q] + rules.network.freeboard,
                            above, terrace)) return true;
                }
                if (fixed.get(q)) break;
            }
        }
        return false;
    }

    /** Far arms are in the band index. A fold within that exclusion still cannot touch its own line. */
    private boolean crosses(int i) {
        double far = rules.farArm(line[WIDTH][i]);
        int lo = Math.max(0, ChannelNetwork.atOrBefore(arc, arc[i] - far));
        double[] x = trial[X], z = trial[Z];
        double left = Math.min(x[i], x[i + 1]), right = Math.max(x[i], x[i + 1]);
        double top = Math.min(z[i], z[i + 1]), bottom = Math.max(z[i], z[i + 1]);
        for (int j = lo; j < end && arc[j] <= arc[i + 1] + far; j++) {
            if (Math.abs(i - j) <= 1) continue;
            if (x[j] < left && x[j + 1] < left || x[j] > right && x[j + 1] > right
                || z[j] < top && z[j + 1] < top || z[j] > bottom && z[j + 1] > bottom) continue;
            if (PlanformGeometry.segmentsMeet(x[i], z[i], x[i + 1], z[i + 1], x[j], z[j], x[j + 1], z[j + 1])) return true;
        }
        return false;
    }
}
