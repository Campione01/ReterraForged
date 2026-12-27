package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** One local change of grade per moved reach. The inputs remain the reference until the caller takes the whole result. */
public final class GorgeCourses {
    // Two bends occupy one mean wavelength of ChannelNetwork.Parameters on the unfurled axis.
    static final double MIN_WIDTH = 16, MAX_RAW_SLOPE = 0.015, MIN_RELIEF = 8, TWO_BENDS_WIDTHS = 11;
    static final double END_WIDTHS = 3, HALF_WIDTH = 0.5, WALL_FROM_BANK_WIDTHS = 1.5;
    private static final double INNER = 0.8, OUTER = 1.5;
    private static final double DEFAULT_CLIFF = ErosionParameters.builder().build().cliffSlope;
    public static final byte FILLED = 1, CUT = 2, FLOOR = 3;

    /** Existing D8 forest and routing heights, in blocks. Inside a lake only its common level orders the links. */
    public record Ground(Lattice grid, float[] height, byte[] flags, int[] receiver, SparseIds lakeId, float[] lakeLevel,
                         float[] original) {
        public Ground(Lattice grid, float[] height, byte[] flags, int[] receiver, SparseIds lakeId, float[] lakeLevel) {
            this(grid, height, flags, receiver, lakeId, lakeLevel, height);
        }

        float level(int node) {
            return (flags[node] & NodeFlags.LAKE) == 0 ? height[node] : lakeLevel[lakeId.get(node)];
        }

        boolean dry(int node) {
            return node >= 0 && (flags[node] & NodeFlags.FIXED) == 0 && !grid.onBorder(node);
        }

        int nearest(double x, double z) {
            long col = Math.round(x / grid.spacing), row = Math.round(z / grid.spacing);
            return col < 0 || col >= grid.width || row < 0 || row >= grid.height ? -1 : (int) (row * grid.width + col);
        }

        // The final sample is on the limit itself, even between two lattice nodes.
        double wall(double x, double z, double dx, double dz, double width) {
            double high = Double.NEGATIVE_INFINITY;
            double end = (HALF_WIDTH + WALL_FROM_BANK_WIDTHS) * width;
            int steps = (int) Math.ceil(WALL_FROM_BANK_WIDTHS * width / grid.spacing);
            for (int i = 0; i <= steps; i++) {
                double d = end - (steps - i) * WALL_FROM_BANK_WIDTHS * width / steps;
                double y = sample(x + dx * d, z + dz * d, original, null);
                if (Double.isNaN(y)) break;
                high = Math.max(high, y);
            }
            return high;
        }

        double sample(double x, double z, float[] ground, Incision quick) {
            double u = x / grid.spacing, v = z / grid.spacing;
            if (u < 1 || v < 1 || u >= grid.width - 1 || v >= grid.height - 1) return Double.NaN;
            int a = (int) v * grid.width + (int) u, b = a + grid.width;
            double fx = u - (int) u, fz = v - (int) v;
            if (!dry(a) || fx > 0 && !dry(a + 1) || fz > 0 && !dry(b) || fx * fz > 0 && !dry(b + 1)) return Double.NaN;
            if (quick == null) return mix(mix(ground[a], ground[a + 1], fx), mix(ground[b], ground[b + 1], fx), fz);
            return mix(mix(quick.entering(a), quick.entering(a + 1), fx), mix(quick.entering(b), quick.entering(b + 1), fx), fz);
        }
    }

    /** The last fixed dry node of a tributary (the sill for a lake), and its old join station. */
    public record Inlet(int node, int station) {}

    /**
     * Paired stations downstream, coordinates in blocks relative to lattice origin, distinct stable river IDs.
     * Routing heights are the ground carrying the flow, water is the separate network surface below it.
     * Raw grade is the slope along the original terrain before erosion. Left and right are FloorShape room in blocks
     * from the axis, ramp is its rock-dependent side slope. Inlets are given in upstream order.
     */
    public record Course(int id, double[] oldX, double[] oldZ, double[] x, double[] z, double[] width,
                         double[] rawSlope, double[] water, double[] routing, double[] left, double[] right,
                         double[] ramp, Inlet[] inlets, int[] oldNodes) {
        public Course(int id, double[] oldX, double[] oldZ, double[] x, double[] z, double[] width,
                      double[] rawSlope, double[] water, double[] routing, double[] left, double[] right,
                      double[] ramp, Inlet[] inlets) {
            this(id, oldX, oldZ, x, z, width, rawSlope, water, routing, left, right, ramp, inlets, null);
        }
    }

    public enum Reason { WIDTH, SLOPE, RELIEF, SHORT, STILL, RISE, NECK, LAKE, EDGE, INLET, DRAINAGE, OVERLAP, BROAD }

    static double endShare(double fromHead, double toTail, double headWidth, double tailWidth) {
        return Planform.smooth(Math.min(fromHead / headWidth, toTail / tailWidth) / END_WIDTHS);
    }

    static int steps(double dx, double dz, double spacing) {
        return Math.max(1, (int) Math.ceil(2 * Math.hypot(dx, dz) / spacing));
    }

    public record Refusal(int river, int first, int last, Reason reason) {}
    /** Inclusive station indices and the actual tied-in line, with consecutive distinct D8 centres in flow order. */
    public record Move(int river, int first, int last, double[] x, double[] z, int[] centres) {}
    public record Join(int river, int from, int mouth) {}
    /** Raster probes include rejected projections. Bytes count primitive column capacity, excluding borrowed inputs. */
    public record Work(long probes, long nodes, long pops, long prepared, int sorts, long peakBytes, long retainedBytes) {}
    /** Parallel sparse columns. Kind names the last operation: a cut into the restored roof can still be
     * higher than the old bed. Floor entries include the tied-in links at unchanged height. */
    public record Result(int[] node, float[] height, byte[] kind, int[] receiver, Move[] moves, Join[] joins,
                         Refusal[] refused, Work work) {
        void commitSupport(EpochWriteMask writes) {
            if (writes != null) for (int i : node) writes.admitDrainage(i);
        }
    }

    // The projected trunk heights go away before placement. All other nodes still have their entering height.
    record Incision(ErosionState state, ErosionParameters erosion, long[] before, ErosionParameters planation) {
        Incision(ErosionState state, ErosionParameters erosion, long[] before) {
            this(state, erosion, before, erosion);
        }

        float entering(int node) {
            int k = Arrays.binarySearch(before, (long) node << 32);
            if (k < 0) k = -k - 1;
            return k < before.length && before[k] >>> 32 == node ? Float.intBitsToFloat((int) before[k]) : state.z[node];
        }

        float bounded(int node, float target) {
            return StreamPowerIncision.bounded(state, erosion, node, target, Math.max(entering(node), target));
        }
    }

    private final Ground land;
    private final double cliff;
    private final Incision quick;
    private final EpochWriteMask writes;
    private final Lattice grid;
    private final Patch patch = new Patch();
    private final List<Move> moves = new ArrayList<>();
    private final List<Join> joins = new ArrayList<>();
    private final List<Refusal> refused = new ArrayList<>();
    private long probes, nodes, pops, prepared, peak, kept;
    private int sorts;

    private GorgeCourses(Ground land, double cliff, Incision quick, EpochWriteMask writes) {
        this.land = land;
        this.cliff = cliff;
        this.quick = quick;
        this.writes = writes;
        grid = land.grid;
    }

    /** Reads the existing lattice and worker pool. Course order and row partitioning do not decide ownership. */
    public static Result plan(Ground land, Course[] courses, RowParallel rows) {
        return plan(land, courses, rows, ignored -> {}, DEFAULT_CLIFF, null, null);
    }

    static Result plan(Ground land, Course[] courses, RowParallel rows, java.util.function.IntConsumer capacity,
                       double cliff, Incision quick, EpochWriteMask writes) {
        var plan = new GorgeCourses(land, cliff, quick, writes);
        plan.patch.capacity = capacity;
        if (courses.length > 1) {
            courses = courses.clone();
            Arrays.sort(courses, Comparator.comparingInt(Course::id));
            plan.sorts++;
        }
        for (Course course : courses) plan.new Reach(course).draw(rows);
        return plan.result();
    }

    private Result result() {
        int count = 0;
        for (int k = 0; k < patch.size; k++) if (patch.publish(k, land)) count++;
        int[] node = new int[count], receiver = new int[count];
        float[] height = new float[count];
        byte[] kind = new byte[count];
        for (int k = 0, at = 0; k < patch.size; k++) {
            if (!patch.publish(k, land)) continue;
            node[at] = patch.node[k];
            receiver[at] = patch.to[k];
            height[at] = patch.y[k];
            kind[at++] = patch.kind[k];
        }
        kept += SolverColumns.bytes(node) + SolverColumns.bytes(receiver) + SolverColumns.bytes(height) + SolverColumns.bytes(kind);
        peak = Math.max(peak, patch.bytes() + kept);
        return new Result(node, height, kind, receiver, moves.toArray(Move[]::new), joins.toArray(Join[]::new),
            refused.toArray(Refusal[]::new), new Work(probes, nodes, pops, prepared, sorts, peak, kept));
    }

    private final class Reach {
        final Course c;
        final int n;
        final double[] along, left, right, leftEdge, rightEdge, leftRise, rightRise, x, z, arc, grade;
        final double[] face;
        final Reason[] reason;
        final int[] looks;
        int first, last, start, failed, count;
        int outlet;
        int[] spine = new int[0];
        Reason problem;

        Reach(Course course) {
            c = course;
            n = c.x.length;
            along = new double[n];
            left = new double[n];
            right = new double[n];
            leftEdge = new double[n];
            rightEdge = new double[n];
            leftRise = new double[n];
            rightRise = new double[n];
            grade = new double[n];
            face = new double[n];
            x = new double[n];
            z = new double[n];
            arc = new double[n];
            reason = new Reason[n];
            looks = new int[n];
            for (int i = 1; i < n; i++) {
                along[i] = along[i - 1] + Math.hypot(c.oldX[i] - c.oldX[i - 1], c.oldZ[i] - c.oldZ[i - 1]);
            }
        }

        void draw(RowParallel rows) {
            rows.forRows(n, (lo, hi) -> {
                for (int i = lo; i < hi; i++) measure(i);
            });
            for (int value : looks) probes += value;
            if (c.oldNodes == null) GorgeFloor.select(reason, along, c.width, grade, arc);
            joinRim(left, leftEdge, leftRise);
            joinRim(right, rightEdge, rightRise);
            for (Inlet in : c.inlets) bridge(in);
            for (int lo = 0, hi; lo < n; lo = hi + 1) {
                hi = lo;
                while (hi + 1 < n && reason[hi + 1] == reason[lo]) hi++;
                if (reason[lo] != null) refuse(lo, hi, reason[lo]);
                else drawRange(lo, hi);
            }
            account(0);
        }

        private void measure(int i) {
            if (c.width[i] < MIN_WIDTH) reason[i] = Reason.WIDTH;
            else if (Math.abs(c.rawSlope[i]) > MAX_RAW_SLOPE) reason[i] = Reason.SLOPE;
            else if (i > 0 && c.water[i] > c.water[i - 1]) reason[i] = Reason.RISE;
            else {
                int a = Math.max(0, i - 1), b = Math.min(n - 1, i + 1);
                double dx = c.oldX[b] - c.oldX[a], dz = c.oldZ[b] - c.oldZ[a];
                double length = Math.hypot(dx, dz);
                if (c.oldNodes == null) grade[i] = GorgeFloor.widths(land, quick, anchor(i), dz / length, -dx / length, c.width[i]);
                if (c.oldNodes == null && Math.min(land.wall(c.oldX[i], c.oldZ[i], dz / length, -dx / length, c.width[i]),
                        land.wall(c.oldX[i], c.oldZ[i], -dz / length, dx / length, c.width[i])) - c.water[i] < MIN_RELIEF) {
                    reason[i] = Reason.RELIEF;
                }
                rim(i, dz / length, -dx / length, c.left[i], left, leftEdge, leftRise);
                rim(i, -dz / length, dx / length, c.right[i], right, rightEdge, rightRise);
            }
        }

        // Stop where a wall breaks onto the plateau. The next sample distinguishes the shoulder from a step on the wall.
        private void rim(int i, double dx, double dz, double floor, double[] level, double[] edge, double[] rise) {
            double reach = Math.max(CourseRules.BANK_REACH_WIDTHS * c.width[i], floor + 2 * c.width[i]);
            level[i] = Double.NEGATIVE_INFINITY;
            for (double d = Math.max(grid.spacing, Math.floor(floor / grid.spacing) * grid.spacing);
                    d <= reach + grid.spacing; d += grid.spacing) {
                int node = land.nearest(c.oldX[i] + dx * d, c.oldZ[i] + dz * d);
                looks[i]++;
                if (!land.dry(node)) break;
                double y = land.original[node];
                if (level[i] >= c.water[i] + MIN_RELIEF && y <= level[i] + 1) {
                    rise[i] = Math.max(0, y - level[i]);
                    break;
                }
                if (y > level[i]) {
                    level[i] = y;
                    edge[i] = d;
                }
            }
        }

        // A short opening in one bank keeps the other bank's surveyed height.
        private void joinRim(double[] rim, double[] edge, double[] rise) {
            for (int a = 0; a < n;) {
                if (reason[a] != null || rim[a] >= c.water[a] + MIN_RELIEF) { a++; continue; }
                int b = a + 1;
                while (b < n && reason[b] == null && rim[b] < c.water[b] + MIN_RELIEF) b++;
                int before = a > 0 && reason[a - 1] == null ? a - 1 : b;
                int after = b < n && reason[b] == null ? b : before;
                if (before == b && after == b && (b == n || reason[b] != null)) {
                    Arrays.fill(reason, a, b, Reason.RELIEF);
                } else for (int j = a; j < b; j++) {
                    double t = before == after ? 0 : (along[j] - along[before]) / (along[after] - along[before]);
                    rim[j] = mix(rim[before], rim[after], t);
                    edge[j] = mix(edge[before], edge[after], t);
                    rise[j] = mix(rise[before], rise[after], t);
                }
                a = b;
            }
        }

        // At a side valley the transect runs down its bed. Continue that rim between the two undissected shoulders.
        private void bridge(Inlet in) {
            int i = in.station, a = i, b = i;
            if (reason[i] != null) return;
            while (a > 0 && along[i] - along[a] < c.width[i]) a--;
            while (b + 1 < n && along[b] - along[i] < c.width[i]) b++;
            if (a == b || reason[a] != null || reason[b] != null) return;
            double dx = in.node % grid.width * grid.spacing - c.oldX[i];
            double dz = in.node / grid.width * grid.spacing - c.oldZ[i];
            boolean l = dx * (c.oldZ[b] - c.oldZ[a]) > dz * (c.oldX[b] - c.oldX[a]);
            double[] rim = l ? left : right, edge = l ? leftEdge : rightEdge;
            double[] rise = l ? leftRise : rightRise;
            if (rim[a] - c.water[a] < MIN_RELIEF || rim[b] - c.water[b] < MIN_RELIEF) return;
            for (int j = a + 1; j < b; j++) {
                double t = (along[j] - along[a]) / (along[b] - along[a]);
                if (rim[j] < mix(rim[a], rim[b], t)) {
                    rim[j] = mix(rim[a], rim[b], t);
                    edge[j] = mix(edge[a], edge[b], t);
                    rise[j] = mix(rise[a], rise[b], t);
                }
            }
        }

        private void refuse(int lo, int hi, Reason why) {
            refused.add(new Refusal(c.id, lo, hi, why));
        }

        private double offset(int i) {
            int a = Math.max(0, i - 1), b = Math.min(n - 1, i + 1);
            return (c.x[i] - c.oldX[i]) * (c.oldZ[b] - c.oldZ[a])
                - (c.z[i] - c.oldZ[i]) * (c.oldX[b] - c.oldX[a]);
        }

        // A failed lobe ends at the crossings of the old axis. Its neighbours keep their eligibility.
        private void drawRange(int lo, int hi) {
            if (hi <= lo + 1) {
                refuse(lo, hi, Reason.STILL);
                return;
            }
            first = lo;
            last = hi;
            start = patch.size;
            int mouths = joins.size();
            count = 0;
            problem = null;
            // A tied-in first centre is compulsory. An owned one rules out this lobe before preparing its suffix.
            if (start > 0 && patch.find(anchor(lo)) >= 0) fail(lo, Reason.OVERLAP);
            else prepare();
            if (problem == null) {
                // The public array path supplies a finished line. Its faces can steepen just as on a generated bend.
                if (c.oldNodes != null) fitBends();
                else necks(null);
            }
            if (problem == null) shape(true);
            if (problem == null && c.oldNodes != null) restoreLinks();
            if (problem == null) shape(false);
            if (problem == null) channel();
            if (problem == null && quick != null) gradeChannel();
            for (Inlet in : c.inlets) {
                if (problem == null && in.station > lo && in.station < hi) tributary(in);
            }
            if (problem == null) drain();
            nodes += patch.size - start;
            account(0);
            if (problem == null) {
                int[] line = Arrays.copyOf(spine, count);
                double[] xx = Arrays.copyOfRange(x, lo, hi + 1), zz = Arrays.copyOfRange(z, lo, hi + 1);
                moves.add(new Move(c.id, lo, hi, xx, zz, line));
                kept += SolverColumns.bytes(line) + SolverColumns.bytes(xx) + SolverColumns.bytes(zz);
                account(0);
                return;
            }
            patch.discard(start);
            joins.subList(mouths, joins.size()).clear();
            if (problem == Reason.STILL) {
                refuse(lo, hi, problem);
                return;
            }
            int mid = Math.clamp(failed, lo + 1, hi - 1);
            if (offset(mid) == 0 && mid + 1 < hi) mid++;
            int a = mid, b = mid;
            while (a > lo && offset(a) * offset(mid) > 0) a--;
            while (b < hi && offset(b) * offset(mid) > 0) b++;
            if (a == b) { a--; b++; }
            Reason why = problem;
            if (a > lo) drawRange(lo, a);
            refuse(a, b, why);
            if (b < hi) drawRange(b, hi);
        }

        private void fail(int station, Reason why) {
            if (problem == null) {
                problem = why;
                failed = station;
                if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
                    System.err.println("RTF_GORGE_STOP river=" + c.id + " station=" + station + " reason=" + why);
                }
            }
        }

        private double taper(int i) {
            return endShare(along[i] - along[first], along[last] - along[i], c.width[first], c.width[last]);
        }

        private int anchor(int i) {
            return c.oldNodes == null ? land.nearest(c.oldX[i], c.oldZ[i]) : c.oldNodes[i];
        }

        // Smoothing can leave a corner of the hydraulic path outside the strip traced on the drawn line.
        private void restoreLinks() {
            for (int i = first + 1; i < last; i++) {
                int node = c.oldNodes[i];
                int k = patch.find(node);
                if (k >= start) continue;
                if (k >= 0) { fail(i, Reason.OVERLAP); return; }
                double top = Math.max(land.height[node], roof(i, 0, leftEdge[i], rightEdge[i]));
                k = patch.add(node, land.height[node], i);
                patch.base[k] = (float) top;
                patch.y[k] = (float) mix(land.height[node], top, taper(i));
                patch.kind[k] = FILLED;
            }
        }

        private void prepare() {
            prepared += last - first + 1;
            int head = anchor(first), tail = anchor(last);
            if (head < 0 || tail < 0) { fail(head < 0 ? first : last, Reason.EDGE); return; }
            outlet = land.receiver[tail];
            double entry = land.height[head] - c.routing[first], exit = land.height[tail] - c.routing[last];
            if (land.height[tail] > land.height[head]) { fail(last, Reason.RISE); return; }
            boolean moved = false;
            arc[first] = 0;
            for (int i = first; i <= last; i++) {
                face[i] = c.ramp[i];
                double t = taper(i);
                double offset = (along[i] - along[first]) / c.width[first] <= (along[last] - along[i]) / c.width[last]
                    ? entry : exit;
                double upper = i == first ? land.height[head] : grade[i - 1];
                grade[i] = Math.clamp(c.routing[i] + (1 - t) * offset, land.height[tail], upper);
                x[i] = mix(c.oldX[i], c.x[i], t);
                z[i] = mix(c.oldZ[i], c.z[i], t);
                if (c.oldNodes != null && t < 1) {
                    int pin = along[i] - along[first] < along[last] - along[i] ? first : last;
                    x[i] += (1 - t) * (anchor(pin) % grid.width * grid.spacing - c.oldX[pin]);
                    z[i] += (1 - t) * (anchor(pin) / grid.width * grid.spacing - c.oldZ[pin]);
                }
                moved |= x[i] != c.oldX[i] || z[i] != c.oldZ[i];
                if (i > first) arc[i] = arc[i - 1] + Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
            }
            if (!moved) fail(first, Reason.STILL);
        }

        private double reach(int i, boolean old) {
            if (old) return Math.max(leftEdge[i], rightEdge[i]);
            double relief = Math.max(left[i], right[i]) - grade[i];
            return Math.max(c.width[i] * 0.5, Math.max(c.left[i], c.right[i])) + relief / (INNER * c.ramp[i]);
        }

        // Positive across is left looking downstream, as in FloorShape.
        private double slope(int i, double across) {
            if (i == first || i == last) return face[i];
            double ax = x[i] - x[i - 1], az = z[i] - z[i - 1], bx = x[i + 1] - x[i], bz = z[i + 1] - z[i];
            double a = arc[i] - arc[i - 1], b = arc[i + 1] - arc[i];
            if (a * b == 0) return face[i];
            double bend = (bx * az - bz * ax) * Math.signum(across) * 2 * c.width[i] / (a * b * (a + b));
            return face[i] * mix(1, bend > 0 ? INNER : OUTER, Math.min(1, Math.abs(bend)));
        }

        private double floorWidth(int i, double t, double across) {
            double[] side = across > 0 ? c.left : c.right;
            return Math.max(mix(side[i], side[i + 1], t), mix(c.width[i], c.width[i + 1], t) * HALF_WIDTH);
        }

        private double shoulder(int i, double t, double across) {
            double floor = floorWidth(i, t, across);
            double depth = mix(Math.max(left[i], right[i]) - grade[i], Math.max(left[i + 1], right[i + 1]) - grade[i + 1], t);
            return floor + depth / mix(slope(i, across), slope(i + 1, across), t);
        }

        private void fitBends() {
            round();
            var retreat = new GorgeBends.Retreat(c, x, z, arc, first, last);
            account(2 * AdaptiveLeaves.arrayBytes(8L * (last - first + 1)));
            necks(retreat);
            if (retreat.pinched && problem == null) {
                retreat.apply();
                round();
                necks(null);
            }
        }

        private void round() {
            GorgeBends.round(x, z, c.width, first, last);
            for (int i = first + 1; i <= last; i++) {
                arc[i] = arc[i - 1] + Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
            }
        }

        private void necks(GorgeBends.Retreat retreat) {
            double widest = 0, broadest = 0;
            for (int i = first; i <= last; i++) {
                widest = Math.max(widest, c.width[i]);
                broadest = Math.max(broadest, reach(i, false));
            }
            double search = 2 * broadest + widest;
            for (int i = first; i < last; i++) {
                double dx = x[i + 1] - x[i], dz = z[i + 1] - z[i];
                for (int j = i + 2; j < last; j++) {
                    double px = x[j] - x[i], pz = z[j] - z[i];
                    double d2 = px * px + pz * pz;
                    if (d2 > search * search) {
                        // Arc is an upper bound on progress back towards this arm.
                        double skip = arc[j] + Math.sqrt(d2) - search - (arc[i + 1] - arc[i]);
                        if (arc[j + 1] < skip) {
                            int next = Arrays.binarySearch(arc, j + 1, last + 1, skip);
                            j = (next < 0 ? -1 - next : next) - 2;
                            continue;
                        }
                    }
                    double ex = x[j + 1] - x[j], ez = z[j + 1] - z[j];
                    double det = dx * ez - dz * ex;
                    if (det != 0) {
                        double t = (px * ez - pz * ex) / det, u = (px * dz - pz * dx) / det;
                        if (t >= 0 && t <= 1 && u >= 0 && u <= 1) { fail(j, Reason.NECK); return; }
                    }
                    if (close(i, i, j, retreat) || close(i, i + 1, j, retreat)
                            || close(j, j, i, retreat) || close(j, j + 1, i, retreat)) {
                        fail(j, Reason.NECK);
                        return;
                    }
                }
            }
        }

        private boolean close(int arm, int i, int j, GorgeBends.Retreat retreat) {
            double dx = x[j + 1] - x[j], dz = z[j + 1] - z[j];
            double px = x[i] - x[j], pz = z[i] - z[j], length = dx * dx + dz * dz;
            double t = length == 0 ? 0 : Math.clamp((px * dx + pz * dz) / length, 0, 1);
            double gap = Math.max(c.width[i], mix(c.width[j], c.width[j + 1], t));
            // A half turn at the minimum radius still belongs to this bend. Farther arms can run in either direction.
            double separation = Math.abs(arc[i] - mix(arc[j], arc[j + 1], t));
            if (separation < Math.PI * CourseRules.MIN_RADIUS_WIDTHS * gap) return false;
            double ax = px - dx * t, az = pz - dz * t;
            double ux = x[arm + 1] - x[arm], uz = z[arm + 1] - z[arm];
            double side = az * ux - ax * uz;
            double across = px * dz - pz * dx;
            double need = gap + shoulder(arm, i - arm, side) + shoulder(j, t, across);
            // Deep walls can cover more arc than a half turn. The ordinary far-arm limit always ends that overlap.
            if (separation < Math.min(CourseRules.FAR_ARM_WIDTHS * gap, need + grid.spacing)) return false;
            double distance = ax * ax + az * az;
            // Opposed banks can expose a cliff. Spend only talus width, never the two floors or the plateau.
            if (cliff > 0 && distance < need * need) {
                double fixed = gap + floorWidth(arm, i - arm, side) + floorWidth(j, t, across);
                double available = Math.sqrt(distance) - fixed;
                if (available > 0) {
                    double scale = (need - fixed) / Math.max(available * 0.5, available - 0.5 * grid.spacing);
                    steepen(i, scale);
                    steepen(j, scale);
                    steepen(j + 1, scale);
                    need = gap + shoulder(arm, i - arm, side) + shoulder(j, t, across);
                }
            }
            if (distance < need * need && retreat != null) {
                retreat.separate(i, j, t, ax, az, need + 0.5 * grid.spacing, gap);
                return false;
            }
            if (distance < need * need && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
                System.err.println("RTF_GORGE_NECK river=" + c.id + " arms=" + i + "," + j
                    + " gap=" + Math.sqrt(distance) + " required=" + need);
            }
            return distance < need * need;
        }

        private void steepen(int i, double scale) {
            double steep = Math.min(cliff / OUTER, face[i] * scale);
            double span = 1.5 * c.width[i];
            for (int q = i; q >= first && arc[i] - arc[q] < span; q--) raiseFace(q, steep, (arc[i] - arc[q]) / span);
            for (int q = i + 1; q <= last && arc[q] - arc[i] < span; q++) raiseFace(q, steep, (arc[q] - arc[i]) / span);
        }

        private void raiseFace(int i, double steep, double distance) {
            face[i] = Math.max(face[i], mix(steep, c.ramp[i], Planform.smooth(distance)));
        }

        // Match each outside grade for one lattice interval before joining the two inner edges.
        private double roof(int i, double t, double dl, double dr) {
            double l = mix(left[i], left[i + 1], t), r = mix(right[i], right[i + 1], t);
            double step = grid.spacing;
            l -= mix(leftRise[i], leftRise[i + 1], t) * Math.min(1, dl / step);
            r -= mix(rightRise[i], rightRise[i + 1], t) * Math.min(1, dr / step);
            if (dl <= step && dr <= step) return Math.min(l, r);
            if (dl <= step) return l;
            if (dr <= step) return r;
            double f = (dr - step) / (dl + dr - 2 * step);
            return mix(r, l, f * f * (3 - 2 * f));
        }

        private void shape(boolean old) {
            double[] xx = old ? c.oldX : x, zz = old ? c.oldZ : z;
            double step = grid.spacing;
            if (!old) Arrays.fill(patch.distance, start, patch.size, Double.POSITIVE_INFINITY);
            for (int i = first; i < last && problem == null; i++) {
                int j = i + 1;
                double dx = xx[j] - xx[i], dz = zz[j] - zz[i], len2 = dx * dx + dz * dz;
                if (len2 == 0) continue;
                double radius = Math.max(reach(i, old), reach(j, old));
                int x0 = Math.max(0, (int) Math.ceil((Math.min(xx[i], xx[j]) - radius) / step));
                int x1 = Math.min(grid.width - 1, (int) Math.floor((Math.max(xx[i], xx[j]) + radius) / step));
                int z0 = Math.max(0, (int) Math.ceil((Math.min(zz[i], zz[j]) - radius) / step));
                int z1 = Math.min(grid.height - 1, (int) Math.floor((Math.max(zz[i], zz[j]) + radius) / step));
                double fade0 = taper(i), fade1 = taper(j);
                for (int row = z0; row <= z1; row++) {
                    double b = row * step - zz[i];
                    for (int col = x0; col <= x1; col++) {
                        double a = col * step - xx[i];
                        double t = Math.clamp((dx * a + dz * b) / len2, 0.0, 1.0);
                        probes++;
                        if (t == 0 && (i == first || a * (xx[i] - xx[i - 1]) + b * (zz[i] - zz[i - 1]) < 0)) continue;
                        double u = a - t * dx, v = b - t * dz, d2 = u * u + v * v;
                        if (t == 1 && (j == last || u * (xx[j + 1] - xx[j]) + v * (zz[j + 1] - zz[j]) > 0)) continue;
                        if (d2 > radius * radius) continue;
                        int node = row * grid.width + col;
                        if (node == outlet) continue;
                        int k = patch.find(node);
                        if (k >= start && d2 >= patch.distance[k]) continue;
                        double fade = mix(fade0, fade1, t);
                        if (fade == 0) continue;
                        double across = a * dz - b * dx, d = Math.sqrt(d2);
                        double before = land.height[node], target;
                        boolean floor = false;
                        if (old) {
                            double l = mix(leftEdge[i], leftEdge[j], t), r = mix(rightEdge[i], rightEdge[j], t);
                            if (d >= (across > 0 ? l : r)) continue;
                            double offset = Math.copySign(d, across);
                            target = Math.max(before, roof(i, t, l - offset, r + offset));
                        } else {
                            double base = k < start ? before : patch.base[k];
                            double room = across > 0 ? mix(c.left[i], c.left[j], t) : mix(c.right[i], c.right[j], t);
                            double half = mix(c.width[i], c.width[j], t) * 0.5;
                            room = Math.max(room, half);
                            double wall = mix(slope(i, across), slope(j, across), t);
                            double bed = mix(grade[i], grade[j], t);
                            double depth = mix(Math.max(left[i], right[i]), Math.max(left[j], right[j]), t) - bed;
                            double bank = Math.min(1, Math.max(0, d - room) * wall / depth);
                            if (bank >= 1) continue;
                            floor = d <= room;
                            target = mix(bed, Math.max(bed, base), bank);
                        }
                        double y = mix(before, target, fade);
                        if ((float) y == before && !floor && k < start) continue;
                        if (!land.dry(node) || (land.flags[node] & NodeFlags.LAKE_OUTLET) != 0) {
                            fail(i, node >= 0 && (land.flags[node] & (NodeFlags.LAKE | NodeFlags.LAKE_OUTLET)) != 0
                                ? Reason.LAKE : Reason.EDGE);
                            return;
                        }
                        if (k >= 0 && k < start) { fail(i, Reason.OVERLAP); return; }
                        if (k < 0) k = patch.add(node, (float) before, i);
                        if (old) patch.base[k] = (float) target;
                        patch.distance[k] = d2;
                        patch.station[k] = i;
                        patch.y[k] = (float) y;
                        patch.kind[k] = floor ? FLOOR : old ? FILLED : CUT;
                    }
                }
            }
        }

        private void channel() {
            int capacity = 1 + last - first + (int) Math.ceil(2 * arc[last] / grid.spacing);
            if (spine.length < capacity) spine = new int[capacity];
            int previous = -1;
            for (int i = first; i < last; i++) {
                int steps = steps(x[i + 1] - x[i], z[i + 1] - z[i], grid.spacing);
                for (int j = i == first ? 0 : 1; j <= steps; j++) {
                    double t = (double) j / steps;
                    int node = land.nearest(mix(x[i], x[i + 1], t), mix(z[i], z[i + 1], t));
                    if (!land.dry(node) || (land.flags[node] & NodeFlags.LAKE_OUTLET) != 0) {
                        fail(i, node >= 0 && (land.flags[node] & (NodeFlags.LAKE | NodeFlags.LAKE_OUTLET)) != 0
                            ? Reason.LAKE : Reason.EDGE);
                        return;
                    }
                    if (previous >= 0 && patch.node[previous] == node) continue;
                    int k = patch.find(node);
                    if (k >= 0 && k < start) { fail(i, Reason.OVERLAP); return; }
                    if (k < 0) k = patch.add(node, land.height[node], i);
                    if (patch.to[k] >= 0) { fail(i, Reason.NECK); return; }
                    spine[count++] = node;
                    patch.station[k] = i;
                    double dx = x[i + 1] - x[i], dz = z[i + 1] - z[i];
                    double px = node % grid.width * grid.spacing - x[i], pz = node / grid.width * grid.spacing - z[i];
                    double f = dx == 0 && dz == 0 ? 0 : Math.clamp((px * dx + pz * dz) / (dx * dx + dz * dz), 0, 1);
                    patch.y[k] = count == 1 ? land.height[node] : (float) mix(grade[i], grade[i + 1], f);
                    patch.kind[k] = FLOOR;
                    if (previous >= 0) patch.to[previous] = node;
                    previous = k;
                }
            }
            if (count < 2) { fail(first, Reason.STILL); return; }
            int end = spine[count - 1];
            patch.y[previous] = land.height[end];
            patch.to[previous] = land.receiver[end];
            if (patch.to[previous] < 0 || patch.find(patch.to[previous]) >= start) fail(last, Reason.DRAINAGE);
        }

        private int step(int from, int to, int j, int steps) {
            int x0 = from % grid.width, z0 = from / grid.width;
            return (z0 + (int) Math.round((to / grid.width - z0) * ((double) j / steps))) * grid.width
                + x0 + (int) Math.round((to % grid.width - x0) * ((double) j / steps));
        }

        private void gradeChannel() {
            // Leave a representable fall from the head, even where several D8 steps share a projection.
            float ceiling = land.height[spine[0]];
            for (int i = 1; i < count - 1; i++) {
                int k = patch.find(spine[i]);
                ceiling = patch.y[k] = Math.min(patch.y[k], Math.nextDown(ceiling));
            }
            int out = patch.find(outlet), barrier = last;
            float downstream = out < 0 ? land.level(outlet) : patch.y[out];
            for (int i = count - 1; i >= 0; i--) {
                int node = spine[i], k = patch.find(node);
                float target = patch.y[k], floor = quick.bounded(node, target);
                if (floor > downstream && floor > target) barrier = patch.station[k];
                downstream = floor > downstream ? floor : Math.nextUp(downstream);
                if ((i == 0 || i == count - 1) && downstream != target) { fail(barrier, Reason.RISE); return; }
                patch.y[k] = downstream;
            }
        }

        // Count representable steps on either side of the single hydraulic level zero.
        private long rank(float level) {
            int bits = Float.floatToRawIntBits(level);
            return bits < 0 ? Integer.MIN_VALUE - bits : bits;
        }

        private void tributary(Inlet in) {
            int from = in.node, mouth = -1, target = -1, steps = 0, end = 0;
            double best = Double.POSITIVE_INFINITY, length = 0;
            float top = land.height[from];
            int lo = in.station, hi = lo;
            while (lo > first && offset(lo) * offset(in.station) > 0) lo--;
            while (hi < last && offset(hi) * offset(in.station) > 0) hi++;
            if (lo == hi) { lo = first; hi = last; }
            candidates: for (int j = 0; j < count; j++) {
                int node = spine[j], k = patch.find(node);
                if (patch.station[k] < lo || patch.station[k] > hi || patch.y[k] >= top) continue;
                int dx = Math.abs(node % grid.width - from % grid.width), dz = Math.abs(node / grid.width - from / grid.width);
                double d2 = (double) dx * dx + (double) dz * dz;
                int links = Math.max(dx, dz);
                if (d2 >= best || links == 0 || rank(top) - rank(patch.y[k]) < links) continue;
                int at = from, i = 0;
                double run = 0;
                for (; i < links; i++) {
                    int a = patch.find(at);
                    if (a >= start && patch.to[a] >= 0) break;
                    if (!land.dry(at) || (i > 0 && (land.flags[at] & NodeFlags.LAKE_OUTLET) != 0)
                            || (a >= 0 && a < start)) continue candidates;
                    int next = step(from, node, i + 1, links);
                    run += link(at, next);
                    at = next;
                }
                if (i == 0 || rank(top) - rank(patch.y[patch.find(at)]) < i) continue;
                mouth = at;
                target = node;
                steps = links;
                end = i;
                length = run;
                best = d2;
            }
            if (mouth < 0) { fail(in.station, Reason.INLET); return; }
            float bottom = patch.y[patch.find(mouth)], minimum = bottom, ceiling = top;
            for (int i = 0; i < end; i++) minimum = Math.nextUp(minimum);
            double distance = 0;
            for (int i = 0, node = from; i < end; i++) {
                int next = i + 1 == end ? mouth : step(from, target, i + 1, steps);
                int k = patch.find(node);
                if (k < 0) k = patch.add(node, land.height[node], in.station);
                patch.y[k] = Math.clamp((float) mix(top, bottom, distance / length), minimum, ceiling);
                if (quick != null && quick.bounded(node, patch.y[k]) > patch.y[k]) { fail(in.station, Reason.INLET); return; }
                ceiling = Math.nextDown(patch.y[k]);
                minimum = Math.nextDown(minimum);
                patch.kind[k] = FLOOR;
                patch.to[k] = next;
                banks(k, in.station);
                if (problem != null) return;
                distance += link(node, next);
                node = next;
            }
            joins.add(new Join(c.id, from, mouth));
        }

        private void banks(int bed, int station) {
            double rise = c.ramp[station] * grid.spacing;
            double depth = Math.max(left[station], right[station]) - patch.y[bed];
            int reach = (int) Math.ceil(depth / rise);
            int col = patch.node[bed] % grid.width, row = patch.node[bed] / grid.width;
            for (int dz = -reach; dz <= reach; dz++) {
                for (int dx = -reach; dx <= reach; dx++) {
                    probes++;
                    if (col + dx <= 0 || row + dz <= 0 || col + dx >= grid.width - 1 || row + dz >= grid.height - 1) continue;
                    double wall = rise * Math.sqrt(dx * dx + dz * dz);
                    if (wall >= depth) continue;
                    int node = patch.node[bed] + dz * grid.width + dx;
                    if ((land.flags[node] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) != 0) continue;
                    int k = patch.find(node);
                    if (k >= 0 && patch.to[k] >= 0) continue;
                    float y = (float) (patch.y[bed] + wall);
                    if (y >= (k < 0 ? land.height[node] : patch.y[k])) continue;
                    if (k < 0) k = patch.add(node, land.height[node], station);
                    patch.y[k] = y;
                    if (patch.kind[k] != FLOOR) patch.kind[k] = CUT;
                }
            }
        }

        private double link(int a, int b) {
            return a % grid.width == b % grid.width || a / grid.width == b / grid.width ? grid.spacing : grid.distance[1];
        }

        // Each dry node has a ceiling: its own plateau and every donor outside the edit. Order the least
        // spills from the fixed grades outwards, then cut back through a spill where the ceiling forbids a fill.
        private void drain() {
            int size = patch.size - start;
            int[] order = new int[size];
            var queue = new NodeHeap(count);
            for (int k = start; k < patch.size; k++) {
                int node = patch.node[k];
                // This suffix includes the restored valley, both walls and the complete inlet approaches.
                if (writes != null && !writes.land().get(node)) { fail(patch.station[k], Reason.EDGE); return; }
                boolean fixed = patch.to[k] >= 0;
                float cap = patch.kind[k] == FILLED ? patch.y[k] : Math.max(patch.base[k], patch.y[k]);
                for (int delta : grid.offset) {
                    int near = node + delta;
                    int a = patch.find(near);
                    if (a >= start) continue;
                    if (a >= 0 && patch.to[a] == node) cap = Math.min(cap, patch.y[a]);
                    if (a < 0 && land.receiver[near] == node) {
                        float donor = land.level(near);
                        // A strict incoming fall can spend its last float step, a level link has no step to spend.
                        if (!fixed && patch.y[k] > land.height[node] && donor > land.height[node]
                                && !NodeFlags.fixed(land.flags[near])) {
                            donor = Math.nextDown(donor);
                        }
                        cap = Math.min(cap, donor);
                    }
                }
                if (fixed && patch.y[k] > cap) { fail(patch.station[k], Reason.INLET); return; }
                patch.y[k] = Math.min(patch.y[k], cap);
                patch.base[k] = cap;
                if (!fixed) {
                    int out = land.receiver[node];
                    if (out >= 0 && patch.find(out) < 0 && land.level(out) < patch.y[k]) patch.to[k] = out;
                }
                if (patch.to[k] >= 0) queue.push(patch.y[k], k);
                patch.distance[k] = fixed ? 1 : 0;
            }
            int used = 0;
            while (!queue.isEmpty()) {
                float level = queue.firstKey();
                int k = queue.pop();
                order[used++] = k;
                for (int delta : grid.offset) {
                    int a = patch.find(patch.node[k] + delta);
                    if (a < start || patch.to[a] >= 0) continue;
                    patch.to[a] = patch.node[k];
                    float spill = Math.max(level, patch.y[a]);
                    patch.y[a] = Math.min(patch.base[a], spill);
                    queue.push(spill, a);
                }
            }
            pops += used;
            account(SolverColumns.bytes(order) + queue.heldBytes(HeapRegions.NONE));
            for (int j = used - 1; j >= 0; j--) {
                int k = order[j], a = patch.find(patch.to[k]);
                if (a >= start && patch.y[a] > patch.y[k] && patch.distance[a] == 0) patch.y[a] = patch.y[k];
            }
            for (int k = start; k < patch.size; k++) {
                int node = patch.node[k], out = patch.to[k], a = patch.find(out);
                float y = patch.y[k];
                if (out < 0 || (a < 0 ? land.level(out) : patch.y[a]) > y) {
                    fail(patch.station[k], Reason.DRAINAGE);
                    return;
                }
                if (patch.kind[k] == FILLED && (y < patch.base[k] || y <= land.height[node])) patch.kind[k] = CUT;
                if (y >= land.height[node]) continue;
                for (int delta : grid.offset) {
                    int near = node + delta;
                    if ((land.flags[near] & NodeFlags.LAKE) != 0 && y < land.level(near)) {
                        fail(patch.station[k], Reason.LAKE);
                        return;
                    }
                }
            }
        }

        private void account(long flood) {
            long stations = SolverColumns.bytes(along) + SolverColumns.bytes(left) + SolverColumns.bytes(right)
                + SolverColumns.bytes(leftEdge) + SolverColumns.bytes(rightEdge) + SolverColumns.bytes(x)
                + SolverColumns.bytes(z) + SolverColumns.bytes(arc) + SolverColumns.bytes(looks)
                + SolverColumns.bytes(grade) + SolverColumns.bytes(leftRise) + SolverColumns.bytes(rightRise)
                + SolverColumns.bytes(face);
            peak = Math.max(peak, kept + stations + patch.bytes() + SolverColumns.bytes(spine) + flood);
        }
    }

    private static double mix(double a, double b, double t) {
        return a + (b - a) * t;
    }

    // A compact index only for the two valley footprints and their joins. Failed bends own a suffix.
    private static final class Patch {
        java.util.function.IntConsumer capacity;
        private int size;
        private int[] slots = new int[0], node = new int[0], station = new int[0], to = new int[0];
        private float[] y = new float[0], base = new float[0];
        private byte[] kind = new byte[0];
        private double[] distance = new double[0];

        private int slot(int key) {
            int h = key * 0x9e3779b9, mask = slots.length - 1;
            int i = (h ^ (h >>> 16)) & mask;
            while (slots[i] != 0 && node[slots[i] - 1] != key) i = (i + 1) & mask;
            return i;
        }

        int find(int key) {
            return size == 0 ? -1 : slots[slot(key)] - 1;
        }

        void discard(int keep) {
            // Probing depends only on earlier insertions, also after a resize in insertion order.
            while (size > keep) slots[slot(node[--size])] = 0;
        }

        int add(int key, float before, int i) {
            if (size == node.length) {
                int length = Math.max(128, size * 2);
                capacity.accept(length);
                node = Arrays.copyOf(node, length);
                station = Arrays.copyOf(station, length);
                to = Arrays.copyOf(to, length);
                base = Arrays.copyOf(base, length);
                y = Arrays.copyOf(y, length);
                kind = Arrays.copyOf(kind, length);
                distance = Arrays.copyOf(distance, length);
                slots = new int[2 * length];
                for (int k = 0; k < size; k++) slots[slot(node[k])] = k + 1;
            }
            int k = size++;
            node[k] = key;
            slots[slot(key)] = k + 1;
            y[k] = base[k] = before;
            station[k] = i;
            to[k] = -1;
            distance[k] = Double.POSITIVE_INFINITY;
            kind[k] = 0;
            return k;
        }

        boolean publish(int k, Ground land) {
            return kind[k] == FLOOR || y[k] != land.height[node[k]] || to[k] != land.receiver[node[k]];
        }

        long bytes() {
            return SolverColumns.bytes(slots) + SolverColumns.bytes(node) + SolverColumns.bytes(station)
                + SolverColumns.bytes(to) + SolverColumns.bytes(y) + SolverColumns.bytes(base)
                + SolverColumns.bytes(kind) + SolverColumns.bytes(distance);
        }
    }
}
