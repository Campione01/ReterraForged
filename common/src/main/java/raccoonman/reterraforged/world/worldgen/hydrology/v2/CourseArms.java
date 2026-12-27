package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** The course upstream as already settled, the swing downstream, and one proposed window between them. */
final class CourseArms {
    record Conflict(int at, int other, boolean crossing) {}
    private record Part(double[][] rows, double[] arc, double start, int end) {}

    private final CourseRules rules;
    private final PlanformGeometry.Grid grid;
    private final ArrayList<Part> parts = new ArrayList<>();
    final ArrayList<CourseMotion.Window> accepted = new ArrayList<>();
    private final BitSet replaced = new BitSet();
    private final double[] original, walked;
    private final double widest;
    private int through;

    CourseArms(CourseRules rules, double[][] start, double[] arc) {
        this.rules = rules;
        original = arc;
        walked = arc.clone();
        double most = 0;
        for (double w : start[WIDTH]) most = Math.max(most, rules.halfWidth(w));
        widest = most;
        grid = new PlanformGeometry.Grid(2 * widest + CourseRules.MAX_GAP_BLOCKS, arc.length);
        parts.add(new Part(start, arc, 0, arc.length - 1));
        for (int q = 0; q + 1 < arc.length; q++) add(start, 0, q);
    }

    private void add(double[][] rows, int part, int i) {
        grid.addSegment(rows[X][i], rows[Z][i], rows[X][i + 1], rows[Z][i + 1], part, i);
    }

    /** Accepted windows replace their own segments only. A refused window leaves no entries. */
    Conflict place(CourseMotion.Window window, double[] arc) {
        var refusal = place(window.a(), window.b(), window.rows(), arc);
        if (refusal == null) accepted.add(window);
        return refusal;
    }

    Conflict place(int a, int b, double[][] rows, double[] arc) {
        while (through < a) {
            walked[through + 1] = walked[through] + (original[through + 1] - original[through]);
            through++;
        }
        int mark = grid.count, slot = parts.size();
        var trial = new Part(rows, arc, walked[a], b);
        parts.add(trial);
        double after = walked[a] + arc[arc.length - 1];
        for (int i = 0; i + 1 < arc.length; i++) {
            var conflict = conflict(trial, i, a, b, after);
            if (conflict != null) {
                while (grid.count > mark) {
                    int e = --grid.count;
                    grid.head[PlanformGeometry.Grid.hash(grid.cx[e], grid.cz[e]) & grid.mask] = grid.next[e];
                }
                parts.removeLast();
                return conflict;
            }
            add(rows, slot, i);
        }
        replaced.set(a, b);
        through = b;
        walked[b] = after;
        return null;
    }

    private Conflict conflict(Part trial, int i, int a, int b, double after) {
        double[][] p = trial.rows;
        double ax = p[X][i], az = p[Z][i], bx = p[X][i + 1], bz = p[Z][i + 1];
        double half = rules.halfWidth(Math.max(p[WIDTH][i], p[WIDTH][i + 1]));
        double reach = half + widest + CourseRules.MAX_GAP_BLOCKS;
        int x0 = grid.cellOf(Math.min(ax, bx) - reach), x1 = grid.cellOf(Math.max(ax, bx) + reach);
        int z0 = grid.cellOf(Math.min(az, bz) - reach), z1 = grid.cellOf(Math.max(az, bz) + reach);
        double here = trial.start + trial.arc[i];
        for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            for (int e = grid.first(x, z); e >= 0; e = grid.next[e]) {
                if (grid.cx[e] != x || grid.cz[e] != z) continue;
                int k = grid.line[e], j = grid.index[e];
                if (k == 0 && (j >= a && j < b || replaced.get(j))) continue;
                Part part = parts.get(k);
                double[][] r = part.rows;
                double cx = r[X][j], cz = r[Z][j], dx = r[X][j + 1], dz = r[Z][j + 1];
                if (Math.min(cx, dx) > Math.max(ax, bx) + reach || Math.max(cx, dx) < Math.min(ax, bx) - reach
                    || Math.min(cz, dz) > Math.max(az, bz) + reach || Math.max(cz, dz) < Math.min(az, bz) - reach) continue;
                int other = part == trial ? j : -1;
                boolean previous = part == trial ? j + 1 == i
                    : i == 0 && (k == 0 ? j + 1 == a : part.end == a && j + 2 == part.arc.length);
                boolean following = k == 0 && j == b && i + 2 == trial.arc.length;
                if (previous && ax == dx && az == dz || following && bx == cx && bz == cz) {
                    // A shared endpoint is legal, a return over the same segment is not.
                    if ((bx - ax) * (dz - cz) == (bz - az) * (dx - cx)
                        && (bx - ax) * (dx - cx) + (bz - az) * (dz - cz) < 0) return new Conflict(i, other, true);
                    continue;
                }
                if (PlanformGeometry.segmentsMeet(ax, az, bx, bz, cx, cz, dx, dz)) return new Conflict(i, other, true);
                double there = k != 0 ? part.start + part.arc[j] : j < a ? walked[j] : after + (original[j] - original[b]);
                double far = rules.farArm(Math.min(p[BASE_WIDTH][i], r[BASE_WIDTH][j]));
                if (Math.abs(here - there) + Math.max(trial.arc[i + 1] - trial.arc[i], part.arc[j + 1] - part.arc[j]) < far) continue;
                if (close(p, i, here, r, j, there, far)
                    || close(p, i + 1, trial.start + trial.arc[i + 1], r, j, there, far)
                    || close(r, j, there, p, i, here, far)
                    || close(r, j + 1, there + (part.arc[j + 1] - part.arc[j]), p, i, here, far)) {
                    return new Conflict(i, other, false);
                }
            }
        }
        return null;
    }

    private boolean close(double[][] p, int i, double here, double[][] r, int j, double there, double far) {
        double dx = r[X][j + 1] - r[X][j], dz = r[Z][j + 1] - r[Z][j], squared = dx * dx + dz * dz;
        double x = p[X][i] - r[X][j], z = p[Z][i] - r[Z][j];
        double t = squared == 0 ? 0 : ChannelNetwork.clamp01((x * dx + z * dz) / squared);
        if (Math.abs(here - (there + t * Math.sqrt(squared))) < far) return false;
        double water = r[WATER][j] + t * (r[WATER][j + 1] - r[WATER][j]);
        double width = r[WIDTH][j] + t * (r[WIDTH][j + 1] - r[WIDTH][j]);
        double margin = rules.halfWidth(p[WIDTH][i]) + rules.halfWidth(width) + CourseRules.gap(p[WATER][i] - water);
        x -= t * dx;
        z -= t * dz;
        return x * x + z * z < margin * margin;
    }
}
