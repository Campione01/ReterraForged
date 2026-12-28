package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Additional dry-bank shaping only. Bed incision and the original bank floor keep their own rules. */
enum DryBankCut {
    LEGACY, OFF, BOUNDED, SECTION;

    static final DryBankCut MODE = parse(System.getProperty("rtf.fluvial.sideCut", "section"));
    // An optional selector for a paired read that opens two products in one VM.
    // Only set it when the products have distinct, independently verified vertex counts.
    static final int VERTICES = Math.max(-1, Integer.getInteger("rtf.fluvial.sideCut.vertices", -1));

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

    /** The nearest wetted edge owns the flat. Other segments still own their seal and the valley behind it. */
    static double strip(FluvialReader r, int x, int z, int q, double t, double edge, double width,
                        double graded, int flags, BlockSample out) {
        return strip(r, x, z, q, t, edge, width, graded, graded, flags, out);
    }

    static double strip(FluvialReader r, int x, int z, int q, double t, double edge, double width,
                        double original, double graded, int flags, BlockSample out) {
        RiverBand.remember(r, out, q, t, edge);
        if ((out.shape & ColumnComposer.VALLEY_SIDE) != 0) {
            if (!Double.isFinite(out.sideRoof) || edge >= 10 || !Double.isFinite(out.edgeLevel)) return graded;
            // The ordinary strip can cut below the supported section. It limits the
            // return to dry land without lending its water or material to this bank.
            if (out.bankStrip == null) out.bankStrip = new BlockSample();
            BlockSample strip = out.bankStrip;
            strip.edgeLevel = out.edgeLevel;
            strip.bankFloor = out.bankFloor;
            strip.water = Double.NaN;
            strip.sideCut = 0;
            double old = stripGround(r, x, z, q, t, edge, width, original, out.sideRoof, flags, strip);
            if (Double.isFinite(strip.water)) return graded;
            out.sideRoof = Math.min(old, out.sideRoof);
            if (out.sideRoof >= graded) return graded;
            out.sideCut += graded - out.sideRoof;
            return out.sideRoof;
        }
        return stripGround(r, x, z, q, t, edge, width, original, graded, flags, out);
    }

    private static double stripGround(FluvialReader r, int x, int z, int q, double t, double edge, double width,
                                      double original, double graded, int flags, BlockSample out) {
        if (edge >= 7 && width >= 18) {
            if (edge >= 40 || edge >= RiverSection.sideReach(r, q, width)
                || out.entrenched >= 0 || out.cliffBand || (flags & StoredForm.WALL) != 0
                || graded < r.h.seaLevel || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return graded;
            double crest = ridges(r, q, t, x, z, edge, width, graded, out);
            if (edge >= 10 || crest > graded) return crest;
        }
        double limit = RiverSection.limit(width);
        double reach = width < 8 ? 2 : width < 21 ? 6 : 10;
        if (edge >= reach || !Double.isFinite(out.edgeLevel) || out.entrenched >= 0 || out.cliffBand
                || (flags & StoredForm.WALL) != 0 || graded < r.h.seaLevel) return graded;
        ChannelVectors v = r.v;
        RiverTable table = v.table;
        int stream = r.streamOf(q);
        double at = RiverSection.row(v, r.arcAt, stream, q, t);
        int nearest = (int) Math.round(at);
        int type = table.types.type()[table.types.pieceAt(nearest)] & 255;
        if (type == RiverTypes.NONE || (type & RiverTypes.GORGE) != 0) return graded;

        double level = out.edgeLevel;
        boolean right = RiverSection.right(v, q, x, z);
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        int shift = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        if (edge < limit + 1 && ((table.causes[i] | table.causes[j]) >> shift & 15) != 0) {
            double move = RiverSection.motion(table, i, j, at - i, shift, RiverSection.halfWidth(width, r.rp.minHalfWidth));
            if (move != 0) out.distanceToWater = Math.max(0, edge - move);
            if (edge < move) {
                double cut = graded - (level - 1);
                if (cut <= limit && out.bankFloor <= level + 1 && graded >= level - 1) {
                    out.water = level;
                    out.waterSegment = q;
                    out.waterParameter = t;
                    out.channelWidth = width;
                    out.stream = stream;
                    out.columnClass = ColumnClass.of(ColumnClass.GRAIN_GRAVEL_SAND, ColumnClass.PLACE_BAR, 0, 4);
                    out.sideCut += cut;
                    return level - 1;
                }
                // A recess that runs into high ground dies out on the bank, within the same cut allowance.
                out.distanceToWater = edge;
                cut = Math.clamp(graded - level, 0, limit);
                out.sideCut += cut;
                if (edge < 1 && RiverSection.feature(table, stream, at, right) == RiverTable.CAUSE_SCAR) {
                    return toe(graded - cut, level, out);
                }
                return graded - cut;
            }
            if (move > 0 && edge - move < 1 && RiverSection.feature(table, stream, at, right) == RiverTable.CAUSE_SCAR) {
                double cut = Math.clamp(graded - level, 0, limit);
                out.sideCut += cut;
                return toe(graded - cut, level, out);
            }
        }
        // Use the surface entering the section. Its own cut may already have taken the crest below the threshold.
        int rim = RiverTable.rimHeight(r.rp.shortRims, original - level);
        double a = stripWidth(table, i, right, width, rim), b = stripWidth(table, j, right, width, rim);
        double span = a + RiverSection.sectionShare(at - i) * (b - a);
        if ((nearest == i ? a : b) == 0 || edge >= span + limit) return graded;
        int cause = table.causes[nearest] >> shift & 15;
        boolean watering = cause == RiverTable.CAUSE_WATERING_PLACE;
        boolean beach = cause == RiverTable.CAUSE_BAR || width < 8;
        double rise = beach || watering ? 0 : RiverTable.bank(right ? table.bankRight : table.bankLeft, nearest, rim) * RiverTable.FINE_BLOCKS;
        // Limit only the additional beach cut. Restoring the valley excavation would leave a wall at the water.
        double back = edge < span ? 0 : 1 + edge - span;
        double cut = Math.max(0, Math.min(graded - (level + rise), limit) - back);
        double result = graded - cut;
        if (edge < span && graded >= Math.floor(level) && Math.max(result, out.bankFloor) <= level + 1) {
            if (watering) out.columnClass = ColumnClass.of(0, ColumnClass.PLACE_WATERING_PLACE, 0, 0);
            else if (beach && result <= level) {
                int grain = type == RiverTypes.MEANDERING ? ColumnClass.GRAIN_FINE_SAND : ColumnClass.GRAIN_COARSE_GRAVEL;
                out.columnClass = ColumnClass.of(grain, ColumnClass.PLACE_BAR, 0, ColumnClass.STRENGTH_MAX);
            }
        }
        out.sideCut += cut;
        return result;
    }

    // Only the nearest leg's projection reaches here. Both arcs start behind its level strip
    // and taper in width, so even a flat plain has pointed ends after rounding to blocks.
    private static double ridges(FluvialReader r, int q, double t, int x, int z, double edge, double width,
                                 double graded, BlockSample out) {
        var table = r.v.table;
        int stream = r.streamOf(q);
        double at = RiverSection.row(r.v, r.arcAt, stream, q, t);
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        int a = table.scroll[i], b = table.scroll[j];
        if ((a | b) == 0) return graded;
        double turn = (a + (at - i) * (b - a)) / 127.0;
        if (turn == 0 || (turn > 0) != RiverSection.right(r.v, q, x, z)) return graded;
        int mark = (int) Math.round(at);
        if (table.types.type()[table.types.pieceAt(mark)] != RiverTypes.MEANDERING
            || table.reach[mark] == ColumnClass.PLACE_DRY_BED
            || ((turn > 0 ? table.bankRight : table.bankLeft)[mark] & 255) == RiverTable.BANK_AS_GROUND) return graded;
        double bend = Math.abs(turn);
        // The water can be farther away than the nominal bank by the width of the exposed bar.
        byte[] bar = turn > 0 ? table.barRight : table.barLeft;
        double shelf = ((bar[i] & 255) + (at - i) * ((bar[j] & 255) - (bar[i] & 255))) * RiverTable.FINE_BLOCKS;
        double room = Math.min(40 - shelf, RiverSection.sideReach(r, q, width));
        double first = 10;
        double space = 8;
        if (room < first + space + 2.5) return graded;
        double from = edge - first;
        int crest = (int) Math.round(from / space);
        if (crest < 0 || crest > 2) return graded;
        double distance = Math.abs(from - crest * space);
        double power = crest == 2 ? Math.max(0, (bend - 0.65) / 0.35)
            * Planform.smooth((room - first - 2 * space - 2.5) / 3) : Math.min(1, bend / 0.65);
        double flank = 2.5 * power;
        if (distance >= flank) return graded;
        double level = r.effectiveLevel(q, t);
        if (graded < Math.floor(level) || graded > level + 8 || out.bankFloor > graded) return graded;
        double rise = Planform.smooth((flank - distance) / (0.32 * flank)) * Planform.smooth(power * 3)
            * Planform.smooth((level + 8 - graded) / 3);
        if (rise <= 0) return graded;
        out.columnClass = ColumnClass.of(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_NONE, 0, ColumnClass.STRENGTH_MAX);
        if (r.rp.riverSurface) out.bankSegment = q;
        return graded + rise;
    }

    private static double toe(double ground, double level, BlockSample out) {
        if (Math.max(ground, out.bankFloor) <= level + 1) {
            out.columnClass = ColumnClass.of(ColumnClass.GRAIN_GRAVEL_SAND, ColumnClass.PLACE_SCAR, 0, 6);
        }
        return Math.max(level, ground);
    }

    static double stripWidth(RiverTable table, int row, boolean right, double width, int rim) {
        int bank = RiverTable.bank(right ? table.bankRight : table.bankLeft, row, rim);
        int shift = right ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        int cause = table.causes[row] >> shift & 15;
        if (bank > 8 || cause == RiverTable.CAUSE_SCAR || cause == RiverTable.CAUSE_SLUMP
                || cause == RiverTable.CAUSE_ROCK) return 0;
        double shallow = ((right ? table.barRight : table.barLeft)[row] & 255) * RiverTable.FINE_BLOCKS;
        if (width < 8) return bank == 0 && shallow > 0 && cause != RiverTable.CAUSE_SPIT ? 1 : 0;
        int opposite = table.causes[row] >> (RiverTable.CAUSE_RIGHT_SHIFT - shift) & 15;
        if (cause == RiverTable.CAUSE_BAR) {
            return width < 21 ? 1 + 3 * Math.min(1, shallow / 6) : 2 + 5 * Math.min(1, shallow / 15);
        }
        if (opposite == RiverTable.CAUSE_BAR) return 1;
        // The phase wraps at the riffle. Both limits of the cycle have the same width.
        double wave = 1 - Math.abs((table.phase[row] & 255) - 128) / 128.0;
        return 1 + (width < 21 ? 2 : 5) * wave * (bank == 0 ? 1 : 0.5);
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

    static void include(FluvialReader r, int x, int z, int q, double t, double edge, double surface, double cap, BlockSample out) {
        double top = RiverSection.bankTop(r, q, t, x, z, r.sectionLevel(q, t), surface);
        include(out, r.rp, q, t, edge, surface, top, cap);
    }

    // The full strip is in both D4 neighbours' index cells. ChannelVectors.bankReach
    // includes one extra block and waterSearch >= sideReach. The old mean level
    // and the nearest segment of another stream never decide membership.
    static void include(BlockSample out, ReadParameters rp, int q, double t, double edge,
                        double surface, double top, double cap) {
        // Contact belongs to each segment, not to the winner of the outer
        // shoulder. Otherwise a distant, lower segment can switch the near
        // toe off across an inner bend. Reuse the legacy scalar only in SECTION.
        double minimum = Math.min(rp.sideReach, cap);
        if (edge < minimum && surface > top) {
            out.sideMost = Math.max(out.sideMost, contact(surface, top, edge, minimum, rp.sideWallSlope));
        }
        double radius = reach(surface - top, minimum, cap, rp.sideWallSlope);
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
            double ring = FluvialReader.RING_REACH + (rp.riverTable ? 3 : 0);
            from = Math.max(Math.max(edge, ring), included ? 0 : rp.sideReach);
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

    /** @param ringTop top of the bank of the channel water beside the block, or -infinity without such water */
    static double lower(BlockSample out, double ringTop) {
        return Double.isFinite(ringTop) ? Math.min(out.lowBound, ringTop) : out.lowBound;
    }

    /** @param ringTop as for {@link #lower} */
    static double section(BlockSample out, ReadParameters rp, double surface, double support, double ringTop,
                          StoredForm.Tile tile, int nearest, double fx, double fz, double spacing,
                          StoredForm.Header header, TileSource source) {
        boolean valley = (out.shape & ColumnComposer.VALLEY_SIDE) != 0;
        if (support <= 0) return 0;
        // The ordinary bank can end before the valley shoulder. Its contribution there
        // is zero, while the new cut still has the same continuous weight.
        double cut = out.highSegment < 0 ? 0 : Math.max(0, surface - Math.max(out.highBound, lower(out, ringTop)));
        double ordinary = cut * support;
        if (valley) cut += out.sideShare * (out.sideWide - cut);
        cut *= support;
        if (!rp.confinedTerrainWrites) return Math.max(0, cut);
        // A shoulder may restore its own cut, never the pre-existing bank. Both
        // sections have the same clearance, so measure it once for the deeper cut.
        if (valley) cut = Math.max(cut, ordinary);
        double local = cut > 0 ? supported(out, cut, tile, nearest, fx, fz, spacing) : 0;
        // The 5x5 certificate proves only a lower bound on the clearance.
        // Continue at saturated points until either the requested section
        // fits or the nearest real support boundary has been found. A missing
        // node exactly on the apron edge also gives the saturated value.
        if (local < cut && out.completeSupport) local = clearance(cut, tile, nearest, fx, fz, header, source);
        if (valley) {
            double bank = Math.max(Math.min(ordinary, local), toe(out, surface, ringTop));
            out.sideRoof = surface - bank;
            local = Math.max(local, bank);
        }
        return local;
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

    /** @param ringTop as for {@link #lower} */
    static double toe(BlockSample out, double surface, double ringTop) {
        if (out.highSegment < 0) return 0;
        double seal = Math.max(ringTop, lower(out, ringTop));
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
