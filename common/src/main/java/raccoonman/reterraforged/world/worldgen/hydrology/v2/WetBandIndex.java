package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Spatial lookup over the directed chords of a network. A proposed chord keeps its source station
 * even when smoothing inserts several samples between the original endpoints. */
final class WetBandIndex {
    private static final int CELL = 64;
    private static final double THIN_MARGIN = ChannelVectors.THIN_POSITION + 0.5 * ChannelVectors.THIN_WIDTH;
    private final Map<Long, List<Band>> cells = new HashMap<>();
    private final Map<Integer, Set<Long>> occupied = new HashMap<>();
    private Map<Integer, Integer> firstBlocked;
    private final double minHalf;
    private final double spacing;

    WetBandIndex(double minHalf, double spacing) {
        this.minHalf = minHalf;
        this.spacing = spacing;
    }

    record Band(int stream, int segment, double ax, double az, double bx, double bz,
                double a, double b, Band original) {
        double radius() {
            return Math.max(a, b);
        }

        double fraction(int x, int z) {
            double dx = bx - ax, dz = bz - az;
            double length2 = dx * dx + dz * dz;
            return length2 == 0 ? 0 : ChannelNetwork.clamp01(((x - ax) * dx + (z - az) * dz) / length2);
        }

        double distance(int x, int z, double t) {
            return Math.hypot(ax + (bx - ax) * t - x, az + (bz - az) * t - z);
        }

        double normalizedDistance(int x, int z) {
            double t = fraction(x, z);
            return distance(x, z, t) / (a + t * (b - a));
        }

        // Minimum of squared centre distance minus squared sum of radii along this tapered chord.
        private boolean touches(double x, double z, double radius) {
            double dx = bx - ax, dz = bz - az, dr = b - a;
            double u = x - ax, v = z - az, r = radius + a;
            double quadratic = dx * dx + dz * dz - dr * dr;
            if (quadratic <= 0) return Math.hypot(u, v) <= r || Math.hypot(x - bx, z - bz) <= radius + b;
            double t = ChannelNetwork.clamp01((u * dx + v * dz + r * dr) / quadratic);
            return Math.hypot(u - t * dx, v - t * dz) <= r + t * dr;
        }

        boolean touches(Band other) {
            return within(other, 0);
        }

        private boolean within(Band other, double gap) {
            if (touches(other.ax, other.az, other.a + gap) || touches(other.bx, other.bz, other.b + gap)
                    || other.touches(ax, az, a + gap) || other.touches(bx, bz, b + gap)) return true;
            // The remaining case is an interior crossing of the two axes.
            double dx = bx - ax, dz = bz - az, ex = other.bx - other.ax, ez = other.bz - other.az;
            double det = dx * ez - dz * ex;
            if (det == 0) return false;
            double px = other.ax - ax, pz = other.az - az;
            double t = (px * ez - pz * ex) / det, u = (px * dz - pz * dx) / det;
            return t > 0 && t < 1 && u > 0 && u < 1;
        }

        /** A dry gap narrower than a block need not contain a dry column. Search only the
         * intersection of this chord's bounds with the other chord's one-block neighbourhood. */
        private boolean wetNeighbours(Band other) {
            double r = radius(), reach = other.radius() + 1;
            int left = (int) Math.ceil(Math.max(Math.min(ax, bx) - r, Math.min(other.ax, other.bx) - reach));
            int right = (int) Math.floor(Math.min(Math.max(ax, bx) + r, Math.max(other.ax, other.bx) + reach));
            int top = (int) Math.ceil(Math.max(Math.min(az, bz) - r, Math.min(other.az, other.bz) - reach));
            int bottom = (int) Math.floor(Math.min(Math.max(az, bz) + r, Math.max(other.az, other.bz) + reach));
            for (int z = top; z <= bottom; z++) {
                for (int x = left; x <= right; x++) {
                    if (normalizedDistance(x, z) >= 1) continue;
                    if (other.normalizedDistance(x, z) < 1 || other.normalizedDistance(x - 1, z) < 1
                            || other.normalizedDistance(x + 1, z) < 1 || other.normalizedDistance(x, z - 1) < 1
                            || other.normalizedDistance(x, z + 1) < 1) return true;
                }
            }
            return false;
        }
    }

    Band chord(int stream, int segment, double[] x, double[] z, double[] width, int i, Band original) {
        return new Band(stream, segment, (float) x[i], (float) z[i], (float) x[i + 1], (float) z[i + 1],
            Math.max(minHalf, 0.5 * (float) width[i]), Math.max(minHalf, 0.5 * (float) width[i + 1]), original);
    }

    /** Refresh the affected stream after a cap, detour or receiving-station insertion. */
    void replace(int stream, ChannelNetwork.Stream s) {
        Set<Long> keys = clear(stream);
        for (int i = 0; i + 1 < s.x.length; i++) add(chord(stream, i, s.x, s.z, s.width, i, null), keys);
    }

    Set<Long> clear(int stream) {
        Set<Long> keys = occupied.computeIfAbsent(stream, unused -> new HashSet<>());
        for (long key : keys) cells.get(key).removeIf(band -> band.stream == stream);
        keys.clear();
        return keys;
    }

    private static int cell(double p) {
        return (int) Math.floor(p / CELL);
    }

    private double reserve(Band band) {
        return band.radius() + Math.min(0.5 * spacing, band.radius()) + THIN_MARGIN;
    }

    void add(Band band, Set<Long> keys) {
        double r = reserve(band);
        int x1 = cell(Math.max(band.ax, band.bx) + r), z1 = cell(Math.max(band.az, band.bz) + r);
        for (int z = cell(Math.min(band.az, band.bz) - r); z <= z1; z++) {
            for (int x = cell(Math.min(band.ax, band.bx) - r); x <= x1; x++) {
                long key = BlockWindow.key(x, z);
                cells.computeIfAbsent(key, unused -> new ArrayList<>()).add(band);
                if (keys != null) keys.add(key);
            }
        }
    }

    // Once a later band disappears, both rejected and rerouted earlier approaches
    // may have a better path. Keep just the first such user in this pass.
    private void recordBlock(int stream, int obstacle) {
        if (obstacle > stream) {
            if (firstBlocked == null) firstBlocked = new HashMap<>();
            firstBlocked.putIfAbsent(obstacle, stream);
        }
    }

    boolean blockedBefore(int obstacle, int root) {
        return firstBlocked != null && firstBlocked.getOrDefault(obstacle, Integer.MAX_VALUE) < root;
    }

    boolean thirdStream(int stream, int receiver, int pinX, int pinZ, int x, int z) {
        return thirdStream(stream, receiver, pinX, pinZ, x, z, band -> false);
    }

    /** A new contact with a third chord is always forbidden. Where that same chord already covers the
     * registered pin, stay on the receiver's side of the existing overlap, using the reader's normalized
     * distance and stored stream order. A detour cannot use any other part of the third stream. */
    boolean thirdStream(int stream, int receiver, int pinX, int pinZ, int x, int z, Predicate<Band> incomingCap) {
        int winner = -1;
        double best = 1;
        for (Band band : cells.getOrDefault(BlockWindow.key(cell(x), cell(z)), List.of())) {
            if (band.stream == stream) continue;
            // Dropping a knot can shift the chord and increase its half-width. Reserve both errors
            // for a third stream, without enlarging the receiver or inventing a shared pin.
            double nd = band.stream == receiver ? band.normalizedDistance(x, z)
                : band.distance(x, z, band.fraction(x, z)) / (band.radius() + THIN_MARGIN);
            if (nd >= 1) continue;
            if (band.stream != receiver) {
                if (incomingCap.test(band)) continue;
                if (band.normalizedDistance(pinX, pinZ) >= 1) {
                    recordBlock(stream, band.stream);
                    return true;
                }
            }
            if (nd < best || nd == best && band.stream < winner) {
                winner = band.stream;
                best = nd;
            }
        }
        if (winner < 0 || winner == receiver) return false;
        recordBlock(stream, winner);
        return true;
    }

    boolean reservedByOther(int stream, int x, int z) {
        return reservedByOther(stream, -1, x, z);
    }

    boolean reservedByOther(int stream, int receiver, int x, int z) {
        for (Band band : cells.getOrDefault(BlockWindow.key(cell(x), cell(z)), List.of())) {
            if (band.stream != stream && band.stream != receiver
                    && band.distance(x, z, band.fraction(x, z)) <= reserve(band)) {
                if (receiver >= 0) recordBlock(stream, band.stream);
                return true;
            }
        }
        return false;
    }

    /** Compare each pair before and after. Immediate neighbours share a vertex by construction. */
    boolean createsContact(Band moved) {
        double r = moved.radius() + 1;
        int x1 = cell(Math.max(moved.ax, moved.bx) + r), z1 = cell(Math.max(moved.az, moved.bz) + r);
        for (int z = cell(Math.min(moved.az, moved.bz) - r); z <= z1; z++) {
            for (int x = cell(Math.min(moved.ax, moved.bx) - r); x <= x1; x++) {
                for (Band other : cells.getOrDefault(BlockWindow.key(x, z), List.of())) {
                    if (other.stream != moved.stream || Math.abs(other.segment - moved.segment) <= 1) continue;
                    Band before = other.original == null ? other : other.original;
                    if (moved.touches(other) && !moved.original.touches(before)) return true;
                    if (moved.within(other, 1) && moved.wetNeighbours(other)
                            && !moved.original.wetNeighbours(before)) return true;
                }
            }
        }
        return false;
    }
}
