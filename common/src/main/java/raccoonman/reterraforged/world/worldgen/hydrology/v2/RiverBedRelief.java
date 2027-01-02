package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The unevenness of a bed under water. In a river the current draws its shoals out along the way it runs and the grain decides how high
 * they stand: sand moves in long bars, coarse gravel lies flatter, rock and the pale bed of a spring river stay even. In the open water
 * of a mouth nothing gives them a direction. Each scratch belongs to one of the two and rolls the corners of its lattices along a row.
 */
final class RiverBedRelief {
    static final long BYTES = 48 + 4 * 64;
    // Length and width of a shoal in blocks, in rivers 8 and 48 wide, and of the small ones on it.
    private static final double SMALL_LENGTH = 20, SMALL_WIDTH = 6, LARGE_LENGTH = 40, LARGE_WIDTH = 12, FINE_LENGTH = 12, FINE_WIDTH = 4;
    private final Field small = new Field(41, 14);
    private final Field medium = new Field(41, 24);
    private final Field large = new Field(41, 28);
    private final Field fine = new Field(43, 9);

    /** How uneven the bed of this row lies, from 0 to 1. */
    static double rough(RiverTable table, int row) {
        double rough = rough(table.grain[row] & 7);
        return rough != 0 && (table.types.type()[table.types.pieceAt(row)] & 127) == RiverTypes.KARST ? 0 : rough;
    }

    /** The same by the grain alone, one of the {@code GRAIN} kinds of {@link ColumnClass}. */
    static double rough(int grain) {
        return switch (grain) {
            case ColumnClass.GRAIN_ROCK -> 0;
            case ColumnClass.GRAIN_COARSE_GRAVEL -> .5;
            case ColumnClass.GRAIN_FINE_SAND -> 1;
            case ColumnClass.GRAIN_MUD -> .35;
            default -> .8;
        };
    }

    private double drawn(int seed, double along, double across, double width) {
        double t = Math.clamp((width - 8) / 40, 0, 1);
        double a = t == 1 ? 0 : small.drawn(seed, along / SMALL_LENGTH, across / SMALL_WIDTH);
        double b = t == 0 ? 0 : large.drawn(seed, along / LARGE_LENGTH, across / LARGE_WIDTH);
        return limited(RiverEdges.blend(a, b, t), fine.drawn(seed + 1, along / FINE_LENGTH, across / FINE_WIDTH));
    }

    private double open(int x, int z, double width) {
        double a = 0.866 * x + 0.5 * z, c = 0.866 * z - 0.5 * x;
        return limited(broad(a, c, width), fine.at(a, c));
    }

    private static double limited(double broad, double fine) {
        double n = 1.4 * (0.68 * broad + 0.32 * fine);
        return n / (1 + 0.35 * Math.abs(n));
    }

    private double broad(double a, double c, double width) {
        if (width <= 8) return small.at(a, c);
        if (width >= 100) return large.at(a, c);
        double middle = medium.at(a, c);
        return width <= 48 ? RiverEdges.blend(small.at(a, c), middle, (width - 8) / 40)
            : RiverEdges.blend(middle, large.at(a, c), (width - 48) / 52);
    }

    // Reparameterise only the wall. The floor, the top and the order of the
    // contours stay fixed. A shelf trades its own rise for steeper flanks.
    static double wall(double b, double span, boolean arm, double deep, double slope, double wave, double fade) {
        double foot = arm ? 1 : 0;
        double run = span - foot;
        if (run <= 3 || Math.abs(b) <= foot || Math.abs(b) >= span) return b;
        double u = (Math.abs(b) - foot) / run;
        double m = Math.clamp(wave, -1, 1);
        double ledge = 0.58 + 0.18 * m;
        double half = Math.min(1.5, 0.16 * run) * Planform.smooth((slope - 0.35) / 0.55) / run;
        double t = u < ledge - half ? u * ledge / (ledge - half)
            : u > ledge + half ? 1 - (1 - u) * (1 - ledge) / (1 - ledge - half) : ledge;
        // The derivative of the last map stays positive even at the extremes.
        t += 0.84 * m * t * (1 - t);
        double share = fade * Planform.smooth((deep - 3) / 3) * Planform.smooth((run - 3) / 4);
        return Math.copySign(foot + run * (u + share * (t - u)), b);
    }

    /** Depth in the open water of a mouth. */
    double depth(int x, int z, double b, double span, double deep, double shore, boolean arm,
                 double slope, double width, double fade) {
        if (Math.abs(b) >= span || deep <= shore) return shore;
        return section(b, span, deep, shore, arm, slope, fade, fade == 0 ? 0 : open(x, z, width));
    }

    /**
     * Depth in a river.
     *
     * @param seed  the river's own number
     * @param along blocks along the river
     * @param across blocks from its deep line, signed
     * @param rough {@link #rough}
     * @param b     the same distance as across after {@link #wall}
     */
    double depth(int seed, double along, double across, double rough, double b, double span, double deep, double shore, boolean arm,
                 double slope, double width, double fade) {
        if (Math.abs(b) >= span || deep <= shore) return shore;
        return section(b, span, deep, shore, arm, slope, fade, fade == 0 || rough == 0 ? 0 : rough * drawn(seed, along, across, width));
    }

    private static double section(double b, double span, double deep, double shore, boolean arm, double slope, double fade, double p) {
        double distance = Math.abs(b);
        double u = arm ? Math.max(0, (distance - 1) / (span - 1)) : distance / span;
        double u2 = u * u, u4 = u2 * u2;
        if (fade == 0) return original(arm, deep, shore, u, u4);
        double base = deep - (deep - shore) * (slope * u2 + (1 - slope) * u4);
        double up = Math.min(2, Math.min(0.34 * (deep - 1), 0.9 * (base - shore)))
            * (0.45 + 0.55 * Planform.smooth(u / 0.35));
        double amount = p > 0 ? Math.min(up, deep - base) : up;
        // Neighbouring scales can reinforce one another. Keep the two-block relief envelope.
        double change = Math.clamp(p * amount, -2, 2);
        double shaped = Math.clamp(base + Planform.smooth((span - distance) / 2.5) * change, shore, deep);
        if (fade == 1) return shaped;
        double original = original(arm, deep, shore, u, u4);
        return original + fade * (shaped - original);
    }

    private static double original(boolean arm, double deep, double shore, double u, double u4) {
        return arm ? deep - (deep - shore) * Planform.smooth(u) : shore + (deep - shore) * (1 - u4);
    }

    // Hold the bank end of the wall at the moving shore. The steepest
    // tangent of the original cubic rises 1.5 times its mean slope.
    // Reserve that run on an inward bank too, giving up the shelf before
    // the nearest column to the trough.
    static double foot(double depth, double shore, double deep, double gap, double span, double oldSpan, double half) {
        double room = span - 0.5;
        if (half <= 3 || depth <= shore || gap >= room) return depth;
        double rise = deep - shore;
        double run = Math.min(room, Math.max((oldSpan - 1) / 1.5, rise / 1.2));
        if (gap >= run) return depth;
        double limit = shore + rise * gap / run;
        return depth + Planform.smooth(half - 3) * Math.min(0, limit - depth);
    }

    // A shifted row can bring the next pool's full depth onto a wide,
    // nearly level shoulder. Keep the local grade's curved flank there.
    // The flank meets the bank at shore depth with zero slope. Only the
    // extra shoal fades in the last two blocks. Fading the flank there
    // would bring back the deep section just before the water ends.
    static double shoulder(int x, int z, double side, double span, double depth, double shore,
                           double stationDepth, double grade) {
        if (side <= 1 || side >= span) return depth;
        double run = span - 1;
        double height = Math.max(0, stationDepth - shore);
        // Only a broad, shallow flank has room to turn sooner. Withdraw
        // the extra bend between a rise of one in two and one in one.
        double room = Planform.smooth(2 * (1 - height / run));
        double u = (side - 1) / run;
        // A wide, deep pool can lose several blocks of shoulder where
        // two projections meet. Bound the extra bend in blocks as well
        // as by slope, especially at a steep moving bank.
        double bend = (0.12 + 0.68 * room) * (5 / Math.max(5, height));
        double flank = u + bend * u * (1 - u);
        double local = shore + height * (1 - Planform.smooth(flank));
        double shoulder = Math.min(depth, local);
        // The tongue ends at 7 + 2 * drift, at most nine blocks from the line.
        // Its lift can vanish while the local shoulder still changes the depth.
        double lift = 0;
        if (side < 9 && shoulder > shore) {
            double drift = ShoreCurve.noise(47, x, z, 13);
            double tongue = Planform.smooth((side - 1) / 2) * Planform.smooth((7 + 2 * drift - side) / 3);
            if (tongue != 0) {
                double shoal = (0.38 + 0.07 * ShoreCurve.noise(53, x, z, 7)) * tongue;
                lift = shoal * Planform.smooth((span - side) / 2) * Planform.smooth((shoulder - shore) / 0.9);
            }
        }
        // Carry the first block of the curved shoulder closer to a
        // riffle or shoal. The rest of a tall wall still needs the
        // full run-out. Both end at the same pinned section.
        double rise = depth - shoulder + lift;
        double first = Math.min(1, rise) * room;
        double tail = 1 - grade;
        return depth - (1 - tail * tail * tail) * first - grade * (rise - first);
    }

    // Reuse the original corner hash and preserve ValueNoise's interpolation order.
    static final class Field {
        private final int scale;
        private int salt;
        private int x = Integer.MIN_VALUE, z = Integer.MIN_VALUE;
        private double a, b, c, d;

        Field(int salt, int scale) {
            this.salt = salt;
            this.scale = scale;
        }

        // Adjacent mouths can alternate in the same scratch. Only equal seeds share corners.
        double sample(int seed, double along, double across) {
            return drawn(seed, along / scale, across / scale);
        }

        double at(double along, double across) {
            return cell(along / scale, across / scale);
        }

        // Cells of a length and width of their own, whatever the scale of this field.
        private double drawn(int seed, double u, double v) {
            if (salt != seed) {
                salt = seed;
                x = z = Integer.MIN_VALUE;
            }
            return cell(u, v);
        }

        private double cell(double u, double v) {
            int i = (int) Math.floor(u), j = (int) Math.floor(v);
            if (i != x || j != z) move(i, j);
            double tx = Planform.smooth(u - i), tz = Planform.smooth(v - j);
            double top = a + (b - a) * tx, bottom = c + (d - c) * tx;
            return 2 * (top + (bottom - top) * tz) - 1;
        }

        private void move(int i, int j) {
            if (j == z && i == x + 1) {
                a = b;
                c = d;
                b = ValueNoise.corner(salt, i + 1, j);
                d = ValueNoise.corner(salt, i + 1, j + 1);
            } else if (j == z && i == x - 1) {
                b = a;
                d = c;
                a = ValueNoise.corner(salt, i, j);
                c = ValueNoise.corner(salt, i, j + 1);
            } else if (i == x && j == z + 1) {
                a = c;
                b = d;
                c = ValueNoise.corner(salt, i, j + 1);
                d = ValueNoise.corner(salt, i + 1, j + 1);
            } else if (i == x && j == z - 1) {
                c = a;
                d = b;
                a = ValueNoise.corner(salt, i, j);
                b = ValueNoise.corner(salt, i + 1, j);
            } else {
                a = ValueNoise.corner(salt, i, j);
                b = ValueNoise.corner(salt, i + 1, j);
                c = ValueNoise.corner(salt, i, j + 1);
                d = ValueNoise.corner(salt, i + 1, j + 1);
            }
            x = i;
            z = j;
        }
    }
}
