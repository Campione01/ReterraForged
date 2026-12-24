package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Finds an owned terminal approach and restricts tributary width at its pinned receiver. */
final class TerminalApproach {
    private TerminalApproach() {}

    @FunctionalInterface
    interface LegalStep {
        boolean permits(int fromX, int fromZ, int toX, int toZ);
    }

    record Path(int[] x, int[] z) {
        int length() { return x.length - 1; }
        Path extend(java.util.List<Long> pixels) {
            if (pixels.size() <= 1) return this;
            int[] xs = Arrays.copyOf(x, x.length + pixels.size() - 1), zs = Arrays.copyOf(z, xs.length);
            for (int i = 1; i < pixels.size(); i++) {
                xs[length() + i] = BlockWindow.x(pixels.get(i));
                zs[length() + i] = BlockWindow.z(pixels.get(i));
            }
            return new Path(xs, zs);
        }
    }

    /** Apply the change of receiving plane gradually along the actual detour, including
     * a fractional first or last step. The depth profile travels with the water. */
    static void gradeContact(double[][] rows, int start, double joinWater) {
        int end = rows[0].length - 1;
        double[] water = rows[2], bed = rows[3];
        double drop = water[end] - joinWater;
        if (drop == 0) return;
        double[] distance = ChannelNetwork.arc(rows);
        double span = distance[end] - distance[start];
        for (int q = start + 1; q <= end; q++) {
            double depth = water[q] - bed[q];
            double fraction = (distance[q] - distance[start]) / span;
            double graded = water[q] - drop * fraction;
            water[q] = q == end ? joinWater : Math.clamp(graded, joinWater, water[q - 1]);
            bed[q] = water[q] - depth;
        }
    }

    @FunctionalInterface
    interface Resistance {
        /** A positive cost to enter this column, or infinity for a hard obstacle. */
        double at(int x, int z);
    }

    @FunctionalInterface
    interface Target {
        boolean contains(int x, int z);
    }

    private record Visit(int slot, double cost, int steps) implements Comparable<Visit> {
        @Override public int compareTo(Visit other) {
            int order = Double.compare(cost, other.cost);
            if (order == 0) order = Integer.compare(steps, other.steps);
            // Row-major slots preserve signed (z, x) order even across the origin.
            return order != 0 ? order : Integer.compare(slot, other.slot);
        }
    }

    static final int MAX_CELLS = 131_072;

    static BlockWindow window(double[][] line, int start, double reach) {
        int last = line[0].length - 1;
        int sx = (int) Math.round(line[0][start]), sz = (int) Math.round(line[1][start]);
        int jx = (int) Math.round(line[0][last]), jz = (int) Math.round(line[1][last]);
        int left = Math.min(sx, jx), right = Math.max(sx, jx);
        int top = Math.min(sz, jz), bottom = Math.max(sz, jz);
        for (int q = start; q <= last; q++) {
            left = Math.min(left, (int) Math.floor(line[0][q]));
            right = Math.max(right, (int) Math.ceil(line[0][q]));
            top = Math.min(top, (int) Math.floor(line[1][q]));
            bottom = Math.max(bottom, (int) Math.ceil(line[1][q]));
        }
        long w = (long) right - left + 1, h = (long) bottom - top + 1;
        if (w > MAX_CELLS / h) {
            left = Math.min(sx, jx);
            top = Math.min(sz, jz);
            w = Math.abs((long) sx - jx) + 1;
            h = Math.abs((long) sz - jz) + 1;
            if (w > MAX_CELLS / h) return null;
        }
        int margin = (int) Math.ceil(reach + 1);
        while (margin > 0 && ((w + 2L * margin) > MAX_CELLS / (h + 2L * margin)
                || (long) left - margin < Integer.MIN_VALUE || (long) top - margin < Integer.MIN_VALUE
                || left + w + margin - 1 > Integer.MAX_VALUE || top + h + margin - 1 > Integer.MAX_VALUE)) margin--;
        return new BlockWindow(left - margin, top - margin, (int) w + 2 * margin, (int) h + 2 * margin);
    }

    /** Dijkstra with destination-only weights. The first settled predecessor of a cell is
     * optimal for it: every incoming edge adds the same cost and the same single step. */
    static Path shortestWeighted(BlockWindow window, int sx, int sz, Target targets, Resistance weight,
                                 SolveControl control) {
        int start = window.at(sx, sz);
        if (start < 0 || !Double.isFinite(weight.at(sx, sz))) return null;
        int[] previous = new int[window.size()];
        Arrays.fill(previous, -1);
        previous[start] = start;
        var queue = new java.util.PriorityQueue<Visit>();
        queue.add(new Visit(start, 0, 0));
        int visited = 0;
        while (!queue.isEmpty()) {
            if ((visited++ & 1023) == 0) control.check();
            Visit v = queue.remove();
            if (targets.contains(window.x(v.slot), window.z(v.slot))) {
                int[] x = new int[v.steps + 1], z = new int[x.length];
                for (int i = v.steps, at = v.slot; i >= 0; i--, at = previous[at]) {
                    x[i] = window.x(at);
                    z[i] = window.z(at);
                }
                return new Path(x, z);
            }
            for (int dir = 0; dir < 4; dir++) {
                int to = window.neighbor(v.slot, dir);
                if (to < 0 || previous[to] != -1) continue;
                previous[to] = v.slot;
                double step = weight.at(window.x(to), window.z(to));
                if (Double.isFinite(step)) queue.add(new Visit(to, v.cost + step, v.steps + 1));
            }
        }
        return null;
    }

    /** Cardinal block distance. Equal routes are visited in signed (z, x) order. */
    static Path shortest(int minX, int minZ, int width, int height, int admittedCells,
                         int startX, int startZ, int joinX, int joinZ, LegalStep legal, SolveControl control) {
        if (width <= 0 || height <= 0 || (long) width * height > admittedCells
                || (long) minX + width - 1 > Integer.MAX_VALUE || (long) minZ + height - 1 > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Terminal approach exceeds its admitted window");
        }
        int start = slot(startX, startZ, minX, minZ, width, height);
        int join = slot(joinX, joinZ, minX, minZ, width, height);
        if (start < 0 || join < 0) throw new IllegalArgumentException("Terminal anchor outside its corridor");

        int cells = width * height;
        int[] parent = new int[cells];
        Arrays.fill(parent, -1);
        int[] queue = new int[cells];
        parent[start] = start;
        queue[0] = start;
        int size = 1;
        for (int head = 0; head < size && parent[join] < 0; head++) {
            if ((head & 1023) == 0) control.check();
            int at = queue[head];
            int x = at % width;
            int z = at / width;
            if (z > 0) size = visit(at, at - width, size, parent, queue, minX, minZ, width, legal);
            if (x > 0) size = visit(at, at - 1, size, parent, queue, minX, minZ, width, legal);
            if (x + 1 < width) size = visit(at, at + 1, size, parent, queue, minX, minZ, width, legal);
            if (z + 1 < height) size = visit(at, at + width, size, parent, queue, minX, minZ, width, legal);
        }
        if (parent[join] < 0) return null;
        int count = 1;
        for (int at = join; at != start; at = parent[at]) count++;
        int[] x = new int[count], z = new int[count];
        for (int at = join, i = count - 1; i >= 0; i--, at = parent[at]) {
            x[i] = minX + at % width;
            z[i] = minZ + at / width;
        }
        return new Path(x, z);
    }

    private static int slot(int x, int z, int minX, int minZ, int width, int height) {
        long localX = (long) x - minX;
        long localZ = (long) z - minZ;
        return localX < 0 || localX >= width || localZ < 0 || localZ >= height
            ? -1 : (int) localZ * width + (int) localX;
    }

    private static int visit(int from, int to, int size, int[] parent, int[] queue,
                             int minX, int minZ, int width, LegalStep legal) {
        if (parent[to] >= 0 || !legal.permits(minX + from % width, minZ + from / width,
                                             minX + to % width, minZ + to / width)) return size;
        parent[to] = from;
        queue[size] = to;
        return size + 1;
    }

    /** Uses full wetted widths. Knots include the cap boundary and every switch between linear envelopes. */
    static Widths cap(double[] arc, double[] width, double trunkWidth, double blendSlope) {
        if (arc.length != width.length || arc.length < 2 || arc[0] != 0.0
                || !Double.isFinite(trunkWidth) || trunkWidth <= 0
                || !Double.isFinite(blendSlope) || blendSlope <= 0) {
            throw new IllegalArgumentException("Invalid terminal width profile");
        }
        double start = Math.max(0.0, arc[arc.length - 1] - 2.0 * trunkWidth);
        if (!Double.isFinite(trunkWidth + blendSlope * start)) {
            throw new IllegalArgumentException("Terminal width envelope overflow");
        }
        boolean changed = false;
        for (int i = 0; i < arc.length; i++) {
            if (!Double.isFinite(arc[i]) || (i > 0 && arc[i] <= arc[i - 1])
                    || !Double.isFinite(width[i]) || width[i] <= 0) {
                throw new IllegalArgumentException("Invalid terminal station");
            }
            changed |= width[i] > capAt(arc[i], start, trunkWidth, blendSlope);
        }
        // An interior cap corner can make a difference even if both original station limits pass.
        int corner = Arrays.binarySearch(arc, start);
        if (corner < 0) {
            int next = ~corner;
            changed |= linear(arc[next - 1], width[next - 1], arc[next], width[next], start) > trunkWidth;
        }
        if (!changed) return new Widths(arc, width, false);

        int capacity = Math.addExact(Math.multiplyExact(arc.length, 2), 1);
        double[] stations = new double[capacity], widths = new double[capacity];
        int count = 1;
        widths[0] = Math.min(width[0], capAt(0, start, trunkWidth, blendSlope));
        for (int i = 1; i < arc.length; i++) {
            double left = arc[i - 1], leftWidth = width[i - 1];
            double right = arc[i], rightWidth = width[i];
            if (left < start && start < right) {
                double atStart = linear(left, leftWidth, right, rightWidth, start);
                count = add(stations, widths, count, left, leftWidth, start, atStart, start, trunkWidth, blendSlope);
                left = start;
                leftWidth = atStart;
            }
            count = add(stations, widths, count, left, leftWidth, right, rightWidth, start, trunkWidth, blendSlope);
        }
        return new Widths(Arrays.copyOf(stations, count), Arrays.copyOf(widths, count), true);
    }

    private static int add(double[] stations, double[] widths, int n, double left, double leftWidth,
                           double right, double rightWidth, double start, double trunkWidth, double slope) {
        double capLeft = capAt(left, start, trunkWidth, slope);
        double capRight = capAt(right, start, trunkWidth, slope);
        double gapLeft = leftWidth - capLeft, gapRight = rightWidth - capRight;
        if ((gapLeft < 0 && gapRight > 0) || (gapLeft > 0 && gapRight < 0)) {
            double cross = left + (right - left) * (gapLeft / (gapLeft - gapRight));
            if (cross > left && cross < right) {
                stations[n] = cross;
                widths[n++] = capAt(cross, start, trunkWidth, slope);
            }
        }
        stations[n] = right;
        widths[n++] = Math.min(rightWidth, capRight);
        return n;
    }

    private static double capAt(double at, double start, double trunkWidth, double slope) {
        return trunkWidth + slope * Math.max(0.0, start - at);
    }

    private static double linear(double left, double a, double right, double b, double at) {
        return a + (b - a) * ((at - left) / (right - left));
    }

    /** The unchanged case borrows the original preparation arrays for repacking. */
    record Widths(double[] station, double[] fullWidth, boolean changed) {
        double at(double arc) {
            int next = Arrays.binarySearch(station, arc);
            if (next >= 0) return fullWidth[next];
            next = ~next;
            if (next == 0 || next == station.length) throw new IllegalArgumentException("Arc outside tributary");
            return linear(station[next - 1], fullWidth[next - 1], station[next], fullWidth[next], arc);
        }
    }
}

