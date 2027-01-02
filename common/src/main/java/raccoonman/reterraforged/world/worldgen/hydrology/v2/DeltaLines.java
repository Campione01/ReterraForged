package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The lines of a delta: its arms, the river before them, and where arms are led on into open water. */
final class DeltaLines {
    enum Kind {
        /** Land lies along it. */
        ARM,
        /** An arm led on beyond its own end. */
        TAIL,
        /** The river before its first arm. */
        RIVER
    }

    /** A line of points with the bed of an arm along it. */
    static final class Line {
        final Kind kind;
        /** Null for the river. */
        final DeltaArms.Arm arm;
        final double[] x, z;
        /** Per part between two points its way in x and z, and the square of its length. */
        private final double[] ex, ez, size;
        /** Blocks from the first point. */
        final double[] along;
        /** Half the width of the water, and the depth in the middle, blocks. */
        final double half, depth;
        /** The box around the points. */
        final double minX, minZ, maxX, maxZ;

        Line(Kind kind, DeltaArms.Arm arm, double[] x, double[] z, double half, double depth) {
            this.kind = kind;
            this.arm = arm;
            this.x = x;
            this.z = z;
            this.half = half;
            this.depth = depth;
            this.along = new double[x.length];
            this.ex = new double[x.length - 1];
            this.ez = new double[x.length - 1];
            this.size = new double[x.length - 1];
            for (int q = 0; q < size.length; q++) {
                ex[q] = x[q + 1] - x[q];
                ez[q] = z[q + 1] - z[q];
                size[q] = ex[q] * ex[q] + ez[q] * ez[q];
                along[q + 1] = along[q] + Math.sqrt(size[q]);
            }
            minX = Arrays.stream(x).min().orElseThrow();
            minZ = Arrays.stream(z).min().orElseThrow();
            maxX = Arrays.stream(x).max().orElseThrow();
            maxZ = Arrays.stream(z).max().orElseThrow();
        }

        /** A place is at least this far from the line, blocks: its distance from the box around it. */
        double atLeast(double px, double pz) {
            double dx = Math.max(0.0, Math.max(minX - px, px - maxX)), dz = Math.max(0.0, Math.max(minZ - pz, pz - maxZ));
            return Math.sqrt(dx * dx + dz * dz);
        }
    }

    final List<Line> lines = new ArrayList<>();

    /** Adds the river, if it has more than one point, and all arms. */
    DeltaLines(double[] riverX, double[] riverZ, double width, double depth, List<DeltaArms.Arm> arms) {
        if (riverX.length > 1) lines.add(new Line(Kind.RIVER, null, riverX, riverZ, width / 2, depth));
        for (var arm : arms) {
            lines.add(new Line(Kind.ARM, arm, Arrays.copyOf(arm.x, arm.points), Arrays.copyOf(arm.z, arm.points), arm.width / 2, arm.depth));
        }
    }

    /**
     * Answers for the places of one cell at a time, from the parts of the lines that can be the nearest there. It knows the lines that there
     * are when it is made.
     */
    final class Reach {
        private final Line[] all = lines.toArray(new Line[0]);
        private int[] segments = new int[256];
        private int used;
        private final int[] first = new int[all.length], last = new int[all.length];
        private final boolean[] measured = new boolean[all.length], keep = new boolean[all.length];
        /**
         * Per line its distance from the middle of the cell or the piece entered last, blocks. As long as a line is not measured that of its
         * box, which is no greater.
         */
        final double[] away = new double[all.length];
        /** Per line the answer of the last {@link #at}: the distance and the way along the line, blocks. */
        final double[] distance = new double[all.length], along = new double[all.length];
        boolean right;
        private double[] apart = new double[64];
        /** The parts that are asked now: those of the cell, or of a piece of it. */
        private int[] asked = segments, from = first, to = last;
        private int[] closer = new int[256];
        private final int[] closerFirst = new int[all.length], closerLast = new int[all.length];
        private double middleX, middleZ, wide;

        /** Goes to a cell and measures every line there. @param radius farthest place from the middle, blocks */
        void enter(double x, double z, double radius) {
            begin(x, z, radius);
            for (int k = 0; k < all.length; k++) measure(k);
        }

        /** Goes to a cell. A line must be measured before it is asked there. */
        void begin(double x, double z, double radius) {
            middleX = x;
            middleZ = z;
            wide = radius;
            used = 0;
            for (int k = 0; k < all.length; k++) {
                away[k] = all[k].atLeast(x, z);
                measured[k] = false;
            }
        }

        void measure(int k) {
            var line = all[k];
            int parts = line.x.length - 1;
            if (apart.length < parts) apart = new double[2 * parts];
            double best = distances(line, parts);
            away[k] = Math.sqrt(best);
            measured[k] = true;
            double most = away[k] + 2 * wide;
            most *= most;
            first[k] = used;
            if (segments.length < used + parts) segments = Arrays.copyOf(segments, 2 * (used + parts));
            for (int q = 0; q < parts; q++) if (apart[q] <= most) segments[used++] = q;
            last[k] = used;
            asked = segments;
            from = first;
            to = last;
        }

        private double distances(Line line, int parts) {
            double best = Double.POSITIVE_INFINITY;
            for (int first = 0; first < parts; first += 8) {
                int end = Math.min(parts, first + 8);
                // The run lies within its length either side of the middle vertex. No point outside
                // the present best plus two radii can win anywhere in the cell, even at a fold.
                int mid = (first + end) >>> 1;
                double span = Math.max(line.along[mid] - line.along[first], line.along[end] - line.along[mid]);
                double bound = Math.sqrt(best) + 2 * wide + span + DeltaShape.ROUNDING;
                double dx = line.x[mid] - middleX, dz = line.z[mid] - middleZ;
                if (dx * dx + dz * dz > bound * bound) {
                    Arrays.fill(apart, first, end, Double.POSITIVE_INFINITY);
                    continue;
                }
                for (int q = first; q < end; q++) {
                    double d = square(line, q, middleX, middleZ);
                    apart[q] = d;
                    if (d < best) best = d;
                }
            }
            return best;
        }

        /**
         * Goes on to a piece of the cell entered last. Until the next cell only these lines may be asked. They have been measured.
         *
         * @param of     numbers of the lines, the first {@code count} entries
         * @param radius farthest place from the middle of the piece, blocks
         */
        void closer(int[] of, int count, double x, double z, double radius) {
            if (closer.length < segments.length) closer = new int[segments.length];
            int kept = 0;
            for (int u = 0; u < count; u++) {
                int k = of[u], start = first[k], end = last[k];
                var line = all[k];
                double best = distances(line, start, end, x, z);
                away[k] = Math.sqrt(best);
                double most = away[k] + 2 * radius;
                most *= most;
                closerFirst[k] = kept;
                // Keep the same last part for the bound on narrowing land in least().
                while (end > start && apart[end - start - 1] > most) end--;
                double bound = best + DeltaShape.ROUNDING * (1 + away[k]);
                for (int s = start; s < end; s++) {
                    double d = apart[s - start];
                    if (d > most) continue;
                    int q = segments[s];
                    // Relative to the winning point at the centre, the gain in squared distance of any point P
                    // is at most twice the shift times their separation. The path along the line bounds that separation.
                    double span = Math.max(centreAlong - line.along[q], line.along[q + 1] - centreAlong);
                    if (s == end - 1 || d <= bound + 2 * radius * span) closer[kept++] = q;
                }
                closerLast[k] = kept;
            }
            asked = closer;
            from = closerFirst;
            to = closerLast;
        }

        private double centreAlong;

        private double distances(Line line, int start, int end, double x, double z) {
            double best = Double.POSITIVE_INFINITY;
            for (int s = start; s < end; s++) {
                int q = segments[s];
                double t = nearest(line, q, x, z), d = square(line, q, x, z, t);
                apart[s - start] = d;
                if (d < best) {
                    best = d;
                    centreAlong = position(line, q, t);
                }
            }
            return best;
        }

        /** Blocks to the water of a line, no more than from any place here. */
        private double water(int k, double radius) { return away[k] - radius - all[k].half; }

        /** The same for the nearest of some lines. */
        double leastWater(int[] of, int count, double radius) {
            double least = Double.POSITIVE_INFINITY;
            for (int u = 0; u < count; u++) least = Math.min(least, water(of[u], radius));
            return least;
        }

        /** Blocks that a place here lies inside the land of an arm, at most. @param land half the width of the land, blocks */
        private double most(int k, double radius, double land) { return land + all[k].half - away[k] + radius; }

        /** The same at least. The land of an arm narrows along it, so the last part that is asked says how much of it is left. */
        private double least(int k, double radius, double land) {
            var line = all[k];
            double along = to[k] == from[k] ? 0.0 : line.along[asked[to[k] - 1] + 1];
            return land * DeltaShape.landShare(line.arm, along) + DeltaShape.landStart(line.arm, away[k] + radius, along);
        }

        /**
         * Blocks that a place here lies inside the land of all these lines merged, at most and without the noise of the shore.
         *
         * @param land  per line half the width of its land at scale 1, blocks, 0 without land
         * @param scale factor of that width
         */
        double mostInside(int[] of, int count, double radius, double[] land, double scale) {
            double merged = Double.NEGATIVE_INFINITY;
            for (int u = 0; u < count; u++) {
                int k = of[u];
                if (land[k] == 0) continue;
                double inside = most(k, radius, scale * land[k]);
                merged = merged == Double.NEGATIVE_INFINITY ? inside : DeltaShape.merge(merged, inside);
            }
            return merged;
        }

        /**
         * Picks from some lines those that matter to the places here, in their order. The water of one left out is the nearest nowhere, and
         * merging the land of all arms gives the same bits without those left out: from a place where an arm has {@link DeltaShape#MERGE}
         * blocks more than another, that other changes nothing. Measures what it picks.
         *
         * @param land  as for {@link #mostInside}
         * @param least the choice holds for all scales from here
         * @param most  to here
         * @param kept  gets the numbers
         * @return how many
         */
        int matter(int[] of, int count, double radius, double[] land, double least, double most, int[] kept) {
            if (count == 1) {
                int k = of[0];
                if (!measured[k]) measure(k);
                kept[0] = k;
                return 1;
            }
            double water = Double.POSITIVE_INFINITY;
            for (int u = 0; u < count; u++) if (measured[of[u]]) water = Math.min(water, mostWater(of[u], radius));
            for (int u = 0; u < count; u++) {
                int k = of[u];
                if (measured[k] || water(k, radius) > water + DeltaShape.ROUNDING) continue;
                measure(k);
                water = Math.min(water, mostWater(k, radius));
            }
            boolean missingLand = false;
            for (int u = 0; u < count; u++) {
                int k = of[u];
                keep[k] = water(k, radius) <= water + DeltaShape.ROUNDING;
                if (!keep[k] && land[k] > 0) missingLand = true;
            }
            while (missingLand) {
                int more = missing(of, count, radius, land, least, most);
                if (more < 0) break;
                if (!measured[more]) measure(more);
                else keep[more] = true;
            }
            int picked = 0;
            for (int u = 0; u < count; u++) if (keep[of[u]]) kept[picked++] = of[u];
            return picked;
        }

        /** Blocks to the water of a line from any place here, no less. The start of the river is no water of the delta. */
        private double mostWater(int k, double radius) {
            return all[k].kind == Kind.RIVER ? Double.POSITIVE_INFINITY : away[k] + radius - all[k].half;
        }

        /**
         * An arm without which merging could give something else, or -1. What an arm has inside its land grows evenly with the scale and what
         * merging gives is convex in it, so both ends of the range answer for all scales between them.
         */
        private int missing(int[] of, int count, double radius, double[] land, double least, double most) {
            int first = -1, highest = -1;
            for (int u = 0; u < count && first < 0; u++) if (keep[of[u]] && land[of[u]] > 0) first = of[u];
            double lowLeast = first < 0 ? 0.0 : least(first, radius, least * land[first]);
            double lowMost = first < 0 ? 0.0 : least(first, radius, most * land[first]);
            double beforeLeast = Double.NEGATIVE_INFINITY, beforeMost = beforeLeast, over = beforeLeast;
            for (int u = 0; u < count; u++) {
                int k = of[u];
                if (keep[k] || land[k] == 0) continue;
                double insideLeast = most(k, radius, least * land[k]), insideMost = most(k, radius, most * land[k]);
                double above = Math.max(insideLeast - lowLeast, insideMost - lowMost);
                if (highest < 0 || above > over) {
                    highest = k;
                    over = above;
                }
                // Those before the first one kept are merged with one another before it comes.
                if (k > first) continue;
                beforeLeast = beforeLeast == Double.NEGATIVE_INFINITY ? insideLeast : DeltaShape.merge(beforeLeast, insideLeast);
                beforeMost = beforeMost == Double.NEGATIVE_INFINITY ? insideMost : DeltaShape.merge(beforeMost, insideMost);
            }
            // Without any arm the place would lie outside of all land: the one that comes nearest to it stands for the others.
            if (highest < 0 || first < 0) return highest;
            over = Math.max(over, Math.max(beforeLeast - lowLeast, beforeMost - lowMost));
            return over + DeltaShape.MERGE + DeltaShape.ROUNDING > 0 ? highest : -1;
        }

        /** Asks one line for a place of the cell. */
        void at(int k, double x, double z) {
            var line = all[k];
            int part = -1;
            double best = Double.POSITIVE_INFINITY, share = 0;
            for (int s = from[k], end = to[k]; s < end; s++) {
                int q = asked[s];
                double t = nearest(line, q, x, z), d = square(line, q, x, z, t);
                if (d < best) {
                    best = d;
                    part = q;
                    share = t;
                }
            }
            distance[k] = Math.sqrt(best);
            along[k] = part < 0 ? 0.0 : position(line, part, share);
            right = part >= 0 && line.ex[part] * (z - line.z[part]) > line.ez[part] * (x - line.x[part]);
        }
    }

    private static double position(Line line, int q, double t) {
        return line.along[q] + t * (line.along[q + 1] - line.along[q]);
    }

    /** Share of the way along part q at which the line is nearest. */
    static double nearest(Line line, int q, double x, double z) {
        double way = (x - line.x[q]) * line.ex[q] + (z - line.z[q]) * line.ez[q];
        return way <= 0 ? 0.0 : way >= line.size[q] ? 1.0 : way / line.size[q];
    }

    /** Square of the distance to that point. */
    static double square(Line line, int q, double x, double z, double t) {
        double dx = line.x[q] + t * line.ex[q] - x, dz = line.z[q] + t * line.ez[q] - z;
        return dx * dx + dz * dz;
    }

    /** Square of the distance to part q. */
    static double square(Line line, int q, double x, double z) { return square(line, q, x, z, nearest(line, q, x, z)); }
}
