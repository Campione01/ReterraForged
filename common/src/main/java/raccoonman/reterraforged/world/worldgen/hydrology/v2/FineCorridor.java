package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Topology;

/** Prepares anchored fine sections inside one permitted post-capture Flow edge. */
public final class FineCorridor {
    private FineCorridor() {}

    /** Native candidates use distinct owned supports and at most coarse / 2 sections. */
    public static long aprioriCorridorBytes(int ownedLeaves, AdaptiveDrainage.Profile profile) {
        long directory = AdaptiveFacts.listBytes(ownedLeaves);
        int stations = Math.addExact(1, profile.coarse() / 2);
        long span = Span.storageBytes(Math.multiplyExact(stations, Span.STRIDE), Math.subtractExact(stations, 1));
        return Math.addExact(directory, Math.multiplyExact(ownedLeaves, span));
    }

    /** The immutable list and published spans, after the network has selected the used corridors. */
    public static long actualCorridorBytes(List<Span> corridors) {
        long bytes = AdaptiveFacts.listBytes(corridors.size());
        for (var span : corridors) bytes = Math.addExact(bytes, span.bytes());
        return bytes;
    }

    /** The adapter checks actual horizontal, bank, ownership, water and divide coverage in a segment. */
    public interface Field {
        double ground(double x, double z);
        boolean legal(long basin, double ax, double az, double aw, double bx, double bz, double bw);

        /**
         * Area owned by this interval of the original parent support. Partition tie-breaks and actual
         * masks belong to the exact hierarchy, independent of a station's lateral displacement.
         */
        double ownedArea(int from, double first, double last);
    }

    public record Reach(long id, int from, int to, double startWidth, double endWidth, double startWater, double endWater,
                 double slope, double cover, double bankResistance) {}

    /** Point on the committed section, with its directed parent support and longitudinal coordinate. */
    public record Section(long reach, long from, long to, int spacing, double x, double z, double ground, double water,
                          double width, double along) {}

    /** Provisional normalized eligibility, measured on both qualities before promotion. */
    static int target(Reach r, double weightedArea, double threshold) {
        if (weightedArea < threshold || r.slope > .04 || r.cover < .5 || r.bankResistance > .7) return 0;
        if (weightedArea >= 2 * threshold && r.slope <= .01 && r.cover >= 1.5 && r.bankResistance <= .45) return 8;
        if (r.slope <= .02 && r.cover >= 1 && r.bankResistance <= .6) return 16;
        return 32;
    }

    /** Concise immutable output. Coordinates and widths are in blocks, along is relative to the coarse anchors. */
    public static final class Span implements Round6Contracts.Span {
        static final int STRIDE = 6;
        private final long reach, from, to;
        private final int spacing;
        private final double[] stations, area;
        private final double minX, minZ, maxX, maxZ;

        private Span(long reach, long from, long to, int spacing, double[] stations, double[] area) {
            this.reach = reach;
            this.from = from;
            this.to = to;
            this.spacing = spacing;
            this.stations = stations;
            this.area = area;
            double left = Double.POSITIVE_INFINITY, top = Double.POSITIVE_INFINITY;
            double right = Double.NEGATIVE_INFINITY, bottom = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < size(); i++) {
                double half = width(i) * 0.5;
                left = Math.min(left, x(i) - half);
                top = Math.min(top, z(i) - half);
                right = Math.max(right, x(i) + half);
                bottom = Math.max(bottom, z(i) + half);
            }
            this.minX = left;
            this.minZ = top;
            this.maxX = right;
            this.maxZ = bottom;
        }

        /** Takes ownership of fresh arrays decoded from the stored form. */
        static Span restore(long reach, long from, long to, int spacing, double[] stations, double[] area) {
            int size = stations.length / STRIDE;
            if (reach < 0 || from == to || size < 2 || stations.length % STRIDE != 0 || area.length != size - 1
                    || (spacing == 0 ? size != 2 : spacing != 32 && spacing != 16 && spacing != 8)) {
                throw new IllegalArgumentException("invalid stored fine corridor shape");
            }
            if (stations[5] != 0 || stations[stations.length - 1] != 1) {
                throw new IllegalArgumentException("invalid stored fine corridor anchors");
            }
            for (int i = 0; i < stations.length; i += STRIDE) {
                if (!Double.isFinite(stations[i]) || !Double.isFinite(stations[i + 1]) || !Double.isFinite(stations[i + 2])
                        || !Double.isFinite(stations[i + 3]) || !finitePositive(stations[i + 4])
                        || !Double.isFinite(stations[i + 5])) {
                    throw new IllegalArgumentException("invalid stored fine corridor station");
                }
                if (i != 0 && (stations[i + 3] > stations[i + 3 - STRIDE] || stations[i + 5] <= stations[i + 5 - STRIDE])) {
                    throw new IllegalArgumentException("invalid stored fine corridor order");
                }
            }
            double totalArea = 0;
            for (double part : area) {
                if (!Double.isFinite(part) || part < 0) throw new IllegalArgumentException("invalid stored fine corridor area");
                totalArea += part;
            }
            if (!finitePositive(totalArea)) throw new IllegalArgumentException("invalid stored fine corridor area");
            return new Span(reach, from, to, spacing, stations, area);
        }

        @Override public int size() { return stations.length / STRIDE; }
        @Override public double x(int i) { return stations[STRIDE * i]; }
        @Override public double z(int i) { return stations[STRIDE * i + 1]; }
        @Override public double ground(int i) { return stations[STRIDE * i + 2]; }
        @Override public double water(int i) { return stations[STRIDE * i + 3]; }
        public double width(int i) { return stations[STRIDE * i + 4]; }
        public double along(int i) { return stations[STRIDE * i + 5]; }
        public double area(int i) { return area[i]; }
        public int spacing() { return spacing; }
        public long reach() { return reach; }
        public long from() { return from; }
        public long to() { return to; }

        // Seven 64-bit fields, spacing and two array references, with a 16-byte object header.
        long bytes() {
            return storageBytes(stations.length, area.length);
        }

        private static long storageBytes(int stationDoubles, int intervals) {
            long columns = AdaptiveLeaves.arrayBytes(Math.multiplyExact((long) stationDoubles, Double.BYTES));
            long support = AdaptiveLeaves.arrayBytes(Math.multiplyExact((long) intervals, Double.BYTES));
            return Math.addExact(96L, Math.addExact(columns, support));
        }

        /** Keeps the committed geometry and support, with the levels and widths of its published wet section. */
        Span withProfile(double[] water, double[] width) {
            return withProfile(water, width, from, to);
        }

        Span withProfile(double[] water, double[] width, long publishedFrom, long publishedTo) {
            double[] result = stations.clone();
            for (int i = 0; i < size(); i++) {
                result[STRIDE * i + 3] = water[i];
                result[STRIDE * i + 4] = width[i];
            }
            return restore(reach, publishedFrom, publishedTo, spacing, result, area);
        }

        /** Only ownership changes. All stations, the profile and the historical reach are immutable. */
        Span withCoverage(int ordinal, int receiver, double[] projected) {
            return restore(reach, ordinal, receiver, spacing, stations, Arrays.equals(area, projected) ? area : projected);
        }
    }

    static Section sectionAt(List<Span> spans, double x, double z) {
        Span nearest = null;
        int station = 0;
        double along = 0.0, best = Double.POSITIVE_INFINITY;
        for (Span span : spans) {
            if (x < span.minX || x > span.maxX || z < span.minZ || z > span.maxZ) continue;
            for (int i = 0; i < span.size() - 1; i++) {
                double dx = x - span.x(i), dz = z - span.z(i);
                double ex = span.x(i + 1) - span.x(i), ez = span.z(i + 1) - span.z(i);
                double lengthSquared = ex * ex + ez * ez;
                if (!(lengthSquared > 0)) continue;
                double t = Math.clamp((dx * ex + dz * ez) / lengthSquared, 0.0, 1.0);
                double distance = Math.hypot(dx - t * ex, dz - t * ez);
                if (!(distance < best && distance < 0.5 * interpolate(span.width(i), span.width(i + 1), t))) continue;
                nearest = span;
                station = i;
                along = t;
                best = distance;
            }
        }
        if (nearest == null) return null;
        int a = station, b = station + 1;
        return new Section(nearest.reach(), nearest.from(), nearest.to(), nearest.spacing(),
            interpolate(nearest.x(a), nearest.x(b), along), interpolate(nearest.z(a), nearest.z(b), along),
            interpolate(nearest.ground(a), nearest.ground(b), along), interpolate(nearest.water(a), nearest.water(b), along),
            interpolate(nearest.width(a), nearest.width(b), along), interpolate(nearest.along(a), nearest.along(b), along));
    }

    private static double interpolate(double a, double b, double t) {
        return t == 1.0 ? b : a + t * (b - a);
    }

    /**
     * An unsafe original edge has no visible corridor. A refused level retains the last lawful level.
     * The caller adopts all selected disjoint supports once. No topology or working height is changed.
     */
    static Span refine(Topology flow, Reach r, Field field, double threshold, int permittedSections, SolveControl control) {
        if (r.id < 0 || r.from < 0 || r.from >= flow.nodeCount() || r.to < 0 || r.to >= flow.nodeCount()
                || flow.receiver(r.from) != r.to || !flow.owned(r.from) || permittedSections < 1
                || !finitePositive(r.startWidth) || !finitePositive(r.endWidth) || !finitePositive(threshold)
                || !Double.isFinite(r.startWater) || !Double.isFinite(r.endWater) || r.startWater < r.endWater
                || !Double.isFinite(r.slope) || !Double.isFinite(r.cover) || r.cover < 0
                || !Double.isFinite(r.bankResistance) || r.bankResistance < 0 || r.bankResistance > 1) {
            throw new IllegalArgumentException("Invalid fine corridor input");
        }
        control.check();
        double x0 = flow.x(r.from), z0 = flow.z(r.from), x1 = flow.x(r.to), z1 = flow.z(r.to);
        double length = Math.hypot(x1 - x0, z1 - z0);
        long basin = flow.basinKey(r.from);
        if (!finitePositive(length) || !field.legal(basin, x0, z0, r.startWidth, x1, z1, r.endWidth)) return null;
        double oldGround = field.ground(x0, z0), newGround = field.ground(x1, z1);
        if (!Double.isFinite(oldGround) || !Double.isFinite(newGround)) return null;

        var stations = new double[]{x0, z0, oldGround, r.startWater, r.startWidth, 0,
                                     x1, z1, newGround, r.endWater, r.endWidth, 1};
        int spacing = 0;
        int target = target(r, flow.weightedArea(r.from), threshold);
        double nx = -(z1 - z0) / length, nz = (x1 - x0) / length;
        for (int next = 32; target > 0 && next >= target; next /= 2) {
            double[] finer = refineLevel(stations, next, permittedSections, length, nx, nz, basin, field, control);
            if (finer == null) break;
            stations = finer;
            spacing = next;
        }
        int segments = stations.length / Span.STRIDE - 1;
        double[] area = new double[segments];
        double sum = 0;
        for (int i = 0; i < segments; i++) {
            double part = field.ownedArea(r.from, stations[i * Span.STRIDE + 5], stations[(i + 1) * Span.STRIDE + 5]);
            if (!Double.isFinite(part) || part < 0) throw new IllegalArgumentException("Invalid corridor support");
            area[i] = part;
            sum += part;
        }
        double parent = flow.ownedArea(r.from);
        if (!finitePositive(parent) || !Double.isFinite(sum) || Math.abs(sum - parent) > 4 * Math.ulp(parent)) {
            throw new IllegalStateException("Fine corridor does not conserve owning area at node " + flow.nodeKey(r.from));
        }
        return new Span(r.id, flow.nodeKey(r.from), flow.nodeKey(r.to), spacing, stations, area);
    }

    private static double[] refineLevel(double[] old, int spacing, int limit, double length, double nx, double nz, long basin,
                                        Field field, SolveControl control) {
        int stride = Span.STRIDE;
        int size = old.length / stride;
        long count = 0;
        for (int i = 1; i < size; i++) {
            count += subdivisions(old, i * stride, spacing, limit, length);
            if (count > limit) return null;
        }
        if (count == size - 1) return old;
        double[] next = Arrays.copyOf(old, Math.multiplyExact(Math.toIntExact(count + 1), stride));
        int at = stride;
        for (int right = stride; right < old.length; right += stride) {
            int left = right - stride;
            int pieces = subdivisions(old, right, spacing, limit, length);
            for (int k = 1; k < pieces; k++) {
                if ((k & 1023) == 0) control.check();
                double t = (double) k / pieces;
                for (int j = 0; j < stride; j++) next[at + j] = old[left + j] + t * (old[right + j] - old[left + j]);
                if (!thalweg(next, at, old, right, spacing, nx, nz, basin, field)) return null;
                at += stride;
            }
            System.arraycopy(old, right, next, at, stride);
            at += stride;
        }
        return next;
    }

    private static int subdivisions(double[] stations, int right, int spacing, int limit, double length) {
        int left = right - Span.STRIDE;
        double along = length * (stations[right + 5] - stations[left + 5]);
        int pieces = 1;
        while (along / pieces > spacing && pieces <= (limit >>> 1)) pieces <<= 1;
        if (along / pieces > spacing) return limit == Integer.MAX_VALUE ? limit : limit + 1;
        return pieces;
    }

    private static boolean thalweg(double[] next, int at, double[] old, int right, int spacing,
                                   double nx, double nz, long basin, Field field) {
        int prev = at - Span.STRIDE;
        double cx = next[at], cz = next[at + 1], width = next[at + 4];
        double best = Double.POSITIVE_INFINITY;
        double offset = Math.min(8, spacing * 0.5);
        // Centre first. Tied lateral positions take signed (z,x) order.
        boolean negativeFirst = nz > 0 || (nz == 0 && nx > 0);
        double first = negativeFirst ? -offset : offset;
        for (int side = 0; side < 3; side++) {
            double shift = side == 0 ? 0 : side == 1 ? first : -first;
            double x = cx + nx * shift, z = cz + nz * shift;
            double ground = field.ground(x, z);
            if (!Double.isFinite(ground) || ground >= best
                    || !field.legal(basin, next[prev], next[prev + 1], next[prev + 4], x, z, width)
                    || !field.legal(basin, x, z, width, old[right], old[right + 1], old[right + 4])) continue;
            best = ground;
            next[at] = x;
            next[at + 1] = z;
            next[at + 2] = ground;
        }
        return Double.isFinite(best);
    }

    private static boolean finitePositive(double value) {
        return value > 0 && Double.isFinite(value);
    }
}

