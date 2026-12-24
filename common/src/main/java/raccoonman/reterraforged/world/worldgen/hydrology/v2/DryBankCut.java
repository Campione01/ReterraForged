package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Additional dry-bank shaping only. Bed incision and the original bank floor keep their own rules. */
enum DryBankCut {
    LEGACY, OFF, BOUNDED, SECTION;

    static final DryBankCut MODE = parse(System.getProperty("rtf.fluvial.sideCut", "section"));
    // An optional selector for a paired read that opens two products in one VM.
    // Only set it when the products have distinct, independently verified vertex counts.
    private static final int VERTICES = Integer.getInteger("rtf.fluvial.sideCut.vertices", -1);

    static DryBankCut parse(String mode) {
        return switch (mode) {
            case "legacy" -> LEGACY;
            case "off" -> OFF;
            case "bounded" -> BOUNDED;
            case "section" -> SECTION;
            default -> throw new IllegalArgumentException("Unknown rtf.fluvial.sideCut: " + mode);
        };
    }

    static boolean applies(ChannelVectors vectors) {
        return VERTICES < 0 || VERTICES == vectors.x.length;
    }

    static boolean sections(ChannelVectors vectors) {
        return MODE == SECTION && applies(vectors);
    }

    /** Slope of a bank at the water. */
    private static final double FOOT_SLOPE = 0.7;
    /** A bank nearer than this weighs no more on the ground beside it. */
    private static final double LEAST_EDGE_BLOCKS = 0.25;

    // Unit-wide quadratic tail followed by a linear ramp. Both value and
    // first derivative vanish at the outer seam, even on a tile boundary.
    static double tail(double remaining) {
        if (remaining <= 0) return 0;
        return remaining < 1 ? 0.5 * remaining * remaining : remaining - 0.5;
    }

    private static double untail(double value) {
        return value < 0.5 ? Math.sqrt(2 * value) : value + 0.5;
    }

    static double reach(double relief, double minimum, double maximum, double slope) {
        return slope > 0 ? Math.clamp(relief / slope, minimum, maximum) : minimum;
    }

    static double upper(double surface, double top, double distance, double radius, double grade) {
        if (distance >= radius || top >= surface) return surface;
        double share = tail(radius - distance) / tail(radius);
        double shoulder = surface - (surface - top) * share;
        return Math.min(surface, Math.max(top + grade * distance, shoulder));
    }

    static void begin(BlockSample out, double surface) {
        out.highSegment = out.lowSegment = -1;
        out.highBound = surface;
        out.sideMost = 0;
        out.lowBound = Double.NEGATIVE_INFINITY;
    }

    // The full strip is in both D4 neighbours' index cells. ChannelVectors.bankReach
    // includes one extra block and waterSearch >= sideReach. The old mean level
    // and the nearest segment of another stream never decide membership.
    static void include(BlockSample out, ReadParameters rp, int q, double t, double edge,
                        double surface, double top, double cap) {
        // Contact belongs to each segment, not to the winner of the outer
        // shoulder. Otherwise a distant, lower segment can switch the near
        // toe off across an inner bend. Reuse the legacy scalar only in SECTION.
        if (edge < rp.sideReach && surface > top) {
            out.sideMost = Math.max(out.sideMost, contact(surface, top, edge, rp.sideReach, rp.sideWallSlope));
        }
        double radius = reach(surface - top, rp.sideReach, cap, rp.sideWallSlope);
        if (edge >= radius) return;
        double high = upper(surface, top, edge, radius, grade(rp, edge));
        // First in immutable stream/vertex order wins an exact tie, in whatever order the segments are included.
        if (out.highSegment < 0 || high < out.highBound || high == out.highBound && q < out.highSegment) {
            out.highBound = high;
            out.highSegment = q;
            out.highT = t;
            out.highEdge = edge;
            out.highTop = top;
        }
        double low = top - rp.cliffSlope * edge * radius / (radius - edge);
        if (low > out.lowBound || low == out.lowBound && q < out.lowSegment) {
            out.lowBound = low;
            out.lowSegment = q;
            out.lowT = t;
            out.lowEdge = edge;
            out.lowTop = top;
        }
    }

    /**
     * What the bank of a segment weighs on the ground beside it: 1 / distance^2, summed over its length, however the river is cut into
     * segments. A long bank then weighs 1 / distance, so that the ground between two of them falls evenly.
     *
     * @param beside blocks from the straight line along the bank
     * @param along  blocks from the start of the segment to the place beside the ground, below 0 or above {@code length} off its ends
     */
    static double nearness(double beside, double along, double length) {
        double near = Math.max(LEAST_EDGE_BLOCKS, beside);
        return (StrictMath.atan((length - along) / near) + StrictMath.atan(along / near)) / near;
    }

    /** Height of a bank that rises from its top as it does at the water, this many blocks from the water. */
    static double foot(double top, double edge) {
        return top + FOOT_SLOPE * edge;
    }

    private static double grade(ReadParameters rp, double edge) {
        return Math.min(rp.sideWallSlope, FOOT_SLOPE + (rp.sideWallSlope - FOOT_SLOPE) * edge / rp.sideRadius);
    }

    /**
     * Tells which segments {@link #include} need not see once it has seen one. Contact, cut and lower bound of a segment all weaken
     * steadily with the distance of its water, so a bound for that distance and for the top of its bank is enough. Segments within
     * {@link FluvialReader#RING_REACH} always count, because they may wet a neighbour.
     */
    static final class Beyond {
        private double from, contactReach, grade, fall;

        /**
         * @param edge      blocks to the water of the segment that include has seen
         * @param widestCap no cap of another segment is wider
         */
        void start(BlockSample out, ReadParameters rp, double edge, double widestCap) {
            boolean included = out.highSegment >= 0;
            from = Math.max(Math.max(edge, FluvialReader.RING_REACH), included ? 0 : rp.sideReach);
            contactReach = rp.sideReach - untail(out.sideMost / rp.sideWallSlope);
            // While nothing is included, only a segment within its own radius counts, which ends where the wall meets the ground.
            grade = included ? grade(rp, edge) : rp.sideWallSlope;
            fall = included ? rp.cliffSlope * widestCap / (widestCap - edge) : Double.POSITIVE_INFINITY;
            // With such a slope the grade falls with the distance.
            if (rp.sideWallSlope < FOOT_SLOPE) from = Double.POSITIVE_INFINITY;
        }

        /** Whether a segment changes nothing whose water is at least this far away and whose top lies between these levels. */
        boolean unchanged(BlockSample out, ReadParameters rp, double surface, double edge, double lowestTop, double highestTop) {
            return edge >= from && (edge >= contactReach || surface - lowestTop - rp.sideWallSlope * edge <= out.sideMost)
                && lowestTop + grade * edge >= out.highBound && highestTop - fall * edge <= out.lowBound;
        }
    }

    static double lower(BlockSample out, double ring, ReadParameters rp) {
        return Double.isFinite(ring) ? Math.min(out.lowBound, ring + rp.freeboard) : out.lowBound;
    }

    static double section(BlockSample out, ReadParameters rp, double surface, double support, double ring,
                          StoredForm.Tile tile, int nearest, double fx, double fz, double spacing,
                          StoredForm.Header header, TileSource source) {
        if (support <= 0 || out.highSegment < 0) return 0;
        double cut = (surface - Math.max(out.highBound, lower(out, ring, rp))) * support;
        if (!(cut > 0) || !rp.confinedTerrainWrites) return Math.max(0, cut);
        double local = supported(out, cut, tile, nearest, fx, fz, spacing);
        // The 5x5 certificate proves only a lower bound on the clearance.
        // Continue at saturated points until either the requested section
        // fits or the nearest real support boundary has been found. A missing
        // node exactly on the apron edge also gives the saturated value.
        if (local >= cut || !out.completeSupport) return local;
        return clearance(cut, tile, nearest, fx, fz, header, source);
    }

    static double clearance(double cut, StoredForm.Tile tile, int nearest, double fx, double fz,
                            StoredForm.Header header, TileSource source) {
        int size = StoredForm.TILE;
        int x = tile.tx * size + nearest % StoredForm.EDGE - StoredForm.APRON_LO;
        int z = tile.tz * size + nearest / StoredForm.EDGE - StoredForm.APRON_LO;
        double spacing = header.spacing;
        for (int r = 3; 3 * tail((r - 1.0) * spacing) < cut; r++) {
            for (int j = -r; j <= r; j++) {
                int step = Math.abs(j) == r ? 1 : 2 * r;
                for (int i = -r; i <= r; i += step) {
                    double distance = Math.max(Math.abs(i - fx), Math.abs(j - fz)) - 0.5;
                    double bound = 3 * tail(distance * spacing);
                    if (bound >= cut) continue;
                    int xx = x + i, zz = z + j;
                    if (xx < 0 || xx >= header.width || zz < 0 || zz >= header.height) {
                        cut = bound;
                        continue;
                    }
                    int tx = xx / size, tz = zz / size;
                    var other = tx == tile.tx && tz == tile.tz ? tile : source.tile(tx, tz);
                    int index = (zz % size + StoredForm.APRON_LO) * StoredForm.EDGE + xx % size + StoredForm.APRON_LO;
                    if (other == null || !admitted(other, index)) cut = bound;
                }
            }
        }
        return cut;
    }

    // A neighbouring free surface imposes an absolute cross-section, like the
    // seal on the opposite side of the same profile. It cannot enable a dz
    // coefficient. The two ramps meet only within the wet feature's own reach.
    static double contact(double surface, double top, double distance, double reach, double slope) {
        double open = surface - (top + slope * distance);
        if (!(open > 0) || distance >= reach) return 0;
        return Math.min(open, slope * tail(reach - distance));
    }

    static double toe(BlockSample out, ReadParameters rp, double surface, double ring) {
        if (out.highSegment < 0) return 0;
        double seal = Math.max(ring + rp.freeboard, lower(out, ring, rp));
        return Math.max(0, Math.min(out.sideMost, surface - seal));
    }

    // Tile arrays are immutable. A certificate belongs to that exact tile
    // object and nearest node, never to a coordinate in a different product.
    static double supported(BlockSample out, double cut, StoredForm.Tile tile, int nearest,
                            double fx, double fz, double spacing) {
        if (out.rockTile != tile || out.supportCenter != nearest) {
            out.completeSupport = complete(tile, nearest);
            out.rockTile = tile;
            out.supportCenter = nearest;
        }
        if (out.completeSupport) return Math.min(cut, 3.0 * tail(2 * spacing));
        return supported(cut, tile, nearest, fx, fz, spacing);
    }

    static boolean admitted(StoredForm.Tile tile, int at) {
        int flags = tile.flags[at];
        return (flags & StoredForm.OWNED) != 0 && ((flags & StoredForm.OCEAN) != 0
            || tile.flags2 != null && (tile.flags2[at] & StoredForm.WRITE_SUPPORT) != 0);
    }

    private static boolean complete(StoredForm.Tile tile, int nearest) {
        for (int j = -2; j <= 2; j++) {
            int row = nearest + j * StoredForm.EDGE;
            for (int i = -2; i <= 2; i++) if (!admitted(tile, row + i)) return false;
        }
        return true;
    }

    static double supported(double cut, StoredForm.Tile tile, int nearest, double fx, double fz, double spacing) {
        double distance = 2 * spacing;
        for (int j = -2; j <= 2; j++) {
            double dz = Math.abs(j - fz) - 0.5;
            if (3.0 * tail(Math.max(0, dz) * spacing) >= cut) continue;
            for (int i = -2; i <= 2; i++) {
                int at = nearest + j * StoredForm.EDGE + i;
                if (admitted(tile, at)) continue;
                double d = Math.max(dz, Math.abs(i - fx) - 0.5);
                distance = Math.min(distance, Math.max(0, d) * spacing);
            }
        }
        return Math.min(cut, 3.0 * tail(distance));
    }

    static double bounded(double cut, double edge, double radius, double reach) {
        double r = Math.min(radius, reach);
        if (!(cut > 0.0) || !(r > 0.0) || edge >= r) return 0.0;
        double run = r - Math.max(0.0, edge);
        // Integral of the weathered slope, falling linearly to zero at the rim.
        double budget = 0.7 * run * run / (2.0 * r);
        return cut * budget / (cut + budget);
    }
}
