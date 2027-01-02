package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The channel segments that can matter to a square of blocks, picked once for all the columns that a caller reads there, with bounds
 * that tell for most of them that a column need not measure them. Part of the caller's scratch, so callers gain by reading
 * neighbouring columns one after the other. Any order gives the same samples.
 */
final class ChannelWindow {
    /** Side of a square in blocks. Every index cell holds whole squares. */
    static final int SQUARE = 8;
    private static final int SQUARES_PER_CELL = ChannelVectors.INDEX_CELL / SQUARE;
    /** Windows of one caller: the four squares of a chunk, or four in a row. */
    private static final int KEPT = 4;
    private static final int SEGMENTS = 32;
    private static final double HALF_DIAGONAL = Math.sqrt(0.5) * SQUARE;
    /** Within a segment that falls no more than this, its bank counts at the level of its nearest point. */
    private static final double LEVEL_BLOCKS = 1;
    /** More blocks than rounding can add to a distance or take from it. */
    private static final double ROUNDING = 1.0e-6;

    // Walk the square bounds first, then the seven doubles of each surviving
    // chord. Only projected chords touch the tail of bounds. A negative
    // outside distance there means that only the axis has been measured.
    private static final int EDGE = 0, SLOPE_X = 1, SLOPE_Z = 2, LOWEST_TOP = 3, HIGHEST_TOP = 4;
    private static final int EX = 5, EZ = 6, ROW = 7;
    private static final int PARAMETER = 0, DISTANCE = 1, OUTSIDE = 2, PROJECTION = 3;
    private static final int BOUNDS = ROW + PROJECTION;
    private long projected;
    private int columnX, columnZ;

    /** In index order the segments that shape a dry block of the square, give it a wet neighbour or lie within its water search. A
     * segment left out can still be the nearest channel, but then at sideReach + minBankBlocks from its water or more. */
    private int[] segments = new int[SEGMENTS];
    private float[] flat = new float[SEGMENTS];
    private double[] bounds = new double[BOUNDS * SEGMENTS];
    private int count;
    /** Places in {@link #segments} of those that can wet a block of the square, in the same order. */
    private int[] wetting = new int[SEGMENTS];
    private int wettingCount;
    private boolean cutNear;
    private boolean commonIndex;
    private SealVotes seals;
    private double dryBelow, leastWater, bankCeiling, innerZone, outerZone, strip;
    private boolean localBanks, relict, taper;
    private boolean measuringRoom;
    private boolean groundOnly, withinReach;
    private double widestCap;
    private double omittedEdge;
    /** No bank in the square is higher than this. Infinitely low where the ground does not follow the banks. */
    private double highestTop;
    private double lowestTop;
    private double middleX, middleZ;
    /** Place in {@link #segments} of the one that was nearest to the last block. A good guess for the next. */
    private int guess;
    /** The {@link FluvialReader#identity} of the reader that the window was picked for, or null. */
    private Object reader;
    private int squareX, squareZ;
    private boolean sides;

    /** For the last dry block the segment with the nearest water, or -1, the parameter there, the distance to its water and its width. */
    int nearest;
    double nearestT, nearestEdge, nearestWidth;
    /** Distance still available to meet uncut land, including a wider bank behind this one. */
    double remaining;
    /** Whether out.candidates had no room for all segments that may wet a neighbour of that block. */
    boolean crowded;
    private final DryBankCut.Beyond beyond = new DryBankCut.Beyond();

    private RiverEdges section;

    private ChannelWindow() {}

    static RiverEdges edges(BlockSample scratch) {
        if (scratch == null) return new RiverEdges();
        ChannelWindow[] windows = scratch.windows;
        if (windows == null) {
            windows = new ChannelWindow[Math.max(KEPT, SideSteps.rowSize(scratch))];
            scratch.windows = windows;
        }
        ChannelWindow first = windows[0];
        if (first == null) windows[0] = first = new ChannelWindow();
        if (first.section == null) first.section = new RiverEdges();
        return first.section;
    }

    /** The window around block (x, z), which lies in this cell of the reader's channel index. */
    static ChannelWindow at(FluvialReader r, int x, int z, int cell, BlockSample scratch) {
        return at(r, x, z, cell, scratch, false);
    }

    static ChannelWindow at(FluvialReader r, int x, int z, int cell, BlockSample scratch, boolean sides) {
        ChannelVectors v = r.v;
        int squareX = (int) Math.floor((x - v.indexOriginX) / SQUARE);
        int squareZ = (int) Math.floor((z - v.indexOriginZ) / SQUARE);
        ChannelWindow[] windows = scratch.windows;
        if (windows == null) {
            windows = new ChannelWindow[Math.max(KEPT, sides ? SideSteps.rowSize(scratch) : 0)];
            scratch.windows = windows;
        }
        int slot = windows.length == KEPT ? squareX + 2 * squareZ & KEPT - 1 : Math.floorMod(squareX, windows.length);
        ChannelWindow window = windows[slot];
        if (window == null) windows[slot] = window = new ChannelWindow();
        if (window.reader != r.identity || window.squareX != squareX || window.squareZ != squareZ || window.sides != sides) {
            window.sides = sides;
            window.pick(r, squareX, squareZ, cell);
        }
        window.projected = 0;
        window.columnX = x;
        window.columnZ = z;
        return window;
    }

    private void pick(FluvialReader r, int squareX, int squareZ, int cell) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        reader = null;
        count = wettingCount = guess = 0;
        if (seals != null) seals.clear();
        commonIndex = rp.softWaters && rp.riverTable && rp.waterSearch >= 4;
        dryBelow = leastWater = innerZone = Double.POSITIVE_INFINITY;
        outerZone = strip = 0;
        bankCeiling = Double.NEGATIVE_INFINITY;
        localBanks = commonIndex && rp.sideWallSlope >= .7 && rp.bankBlendWidths >= 0;
        relict = taper = false;
        cutNear = false;
        groundOnly = sides || localBanks;
        withinReach = false;
        widestCap = 0;
        omittedEdge = Double.POSITIVE_INFINITY;
        middleX = v.indexOriginX + SQUARE * (squareX + 0.5);
        middleZ = v.indexOriginZ + SQUARE * (squareZ + 0.5);
        double least = Double.POSITIVE_INFINITY;
        highestTop = Double.NEGATIVE_INFINITY;
        lowestTop = Double.POSITIVE_INFINITY;
        for (int k = v.cellStart[cell], e = v.cellStart[cell + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (r.dryAt != null && r.dryAt[q]) {
                if (!relict) {
                    double radius = RiverSection.halfWidth(RiverSection.widest(v, q), rp.minHalfWidth)
                        + HALF_DIAGONAL + ROUNDING;
                    relict = middleX >= Math.min(v.x[q], v.x[q + 1]) - radius && middleX <= Math.max(v.x[q], v.x[q + 1]) + radius
                        && middleZ >= Math.min(v.z[q], v.z[q + 1]) - radius && middleZ <= Math.max(v.z[q], v.z[q + 1]) + radius;
                }
                continue;
            }
            if (!r.inOrdinaryCell(q, squareX / SQUARES_PER_CELL, squareZ / SQUARES_PER_CELL)) {
                commonIndex = false;
                continue;
            }
            double width = RiverSection.widest(v, q);
            double halfWidth = RiverSection.halfWidth(width, rp.minHalfWidth);
            double cap = RiverSection.sideReach(r, q, width);
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
            double t = ColumnComposer.projectionT(middleX - v.x[q], middleZ - v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = middleX - v.x[q] - t * ex, dz = middleZ - v.z[q] - t * ez;
            double distance = Math.sqrt(dx * dx + dz * dz), edge = distance - halfWidth - ROUNDING;
            double raw = edge - HALF_DIAGONAL;
            boolean warped = false;
            if (v.tapers != null && raw < RiverEdges.DRY_REACH) {
                int s = r.streamOf(q);
                if (v.tapers[s] > 0) {
                    double start = r.arcAt[v.start[s + 1] - 1] - 2 * v.tapers[s];
                    if (r.arcAt[q + 1] >= start) taper = true;
                    warped = r.arcAt[q + 1] + ROUNDING >= start;
                }
            }
            if (RiverEdges.active(r, q)) edge -= RiverEdges.pad(r, q);
            double search = RiverSection.oldChannel(r, q) ? cap : Math.max(FluvialReader.RING_REACH, Math.max(rp.waterSearch, cap));
            if (edge - HALF_DIAGONAL >= search) {
                omittedEdge = Math.min(omittedEdge, edge - HALF_DIAGONAL);
                continue;
            }
            if (edge - HALF_DIAGONAL < cap) withinReach = true;
            if (count == segments.length) {
                segments = Arrays.copyOf(segments, 2 * count);
                wetting = Arrays.copyOf(wetting, 2 * count);
                flat = Arrays.copyOf(flat, 2 * count);
                bounds = Arrays.copyOf(bounds, 2 * BOUNDS * count);
            }
            // The distance to a segment is convex, so its gradient at the middle never overestimates it anywhere. Beside the
            // middle itself the direction is lost in rounding, but no distance is less than 0.
            boolean lost = distance < 1.0e-3;
            int row = ROW * count;
            bounds[row + EDGE] = lost ? edge - distance : edge;
            bounds[row + SLOPE_X] = lost ? 0 : dx / distance;
            bounds[row + SLOPE_Z] = lost ? 0 : dz / distance;
            bounds[row + EX] = ex;
            bounds[row + EZ] = ez;
            // Across this square the tangent can lose at most the half diagonal.
            double floor = bounds[row + EDGE] - HALF_DIAGONAL - ROUNDING;
            double narrow = v.width[q] + Math.min(0.0, v.width[q + 1] - v.width[q]);
            // The taper alone can move the projected point to another chord.
            flat[count] = warped ? Float.NEGATIVE_INFINITY : Math.nextDown((float) floor);
            bounds[row + LOWEST_TOP] = r.lowestSectionLevel(q) + RiverSection.lowestBank(r, q);
            bounds[row + HIGHEST_TOP] = RiverSection.highestTop(r, q, Double.POSITIVE_INFINITY);
            // Outside the last scroll and the moving slope, the cut must reach
            // this distance at the prescribed wall slope to affect a mark.
            if (raw < RiverEdges.DRY_REACH || raw < Math.min(cap, rp.sideReach)) dryBelow = Double.NEGATIVE_INFINITY;
            else if (raw < cap && rp.sideWallSlope > 0) {
                dryBelow = Math.min(dryBelow, bounds[row + LOWEST_TOP] + rp.sideWallSlope * raw - ROUNDING);
            }
            if (localBanks) {
                if (!RiverEdges.active(r, q)) localBanks = false;
                leastWater = Math.min(leastWater, r.lowestSectionLevel(q));
                bankCeiling = Math.max(bankCeiling, bounds[row + HIGHEST_TOP]);
                innerZone = Math.min(innerZone, RiverSection.bankZone(rp, narrow));
                outerZone = Math.max(outerZone, RiverSection.bankZone(rp, width));
                if (!sides && raw < 35 && strip < 28.5) strip = Math.max(strip, lastStrip(r, q, width));
            }
            // On a wall both banks often use the column itself. Infinity in the low slot means
            // that the tighter bound for this whole chord is available when the surface is known.
            if ((sides || groundOnly) && v.table != null && bounds[row + HIGHEST_TOP] == Double.POSITIVE_INFINITY && groundBanks(r, q)) {
                if (sides) bounds[row + LOWEST_TOP] = Double.POSITIVE_INFINITY;
            } else groundOnly = false;
            lowestTop = Math.min(lowestTop, bounds[row + LOWEST_TOP]);
            if (rp.heldBetweenRivers) highestTop = Math.max(highestTop, bounds[row + HIGHEST_TOP]);
            if (edge < least) {
                least = edge;
                guess = count;
            }
            widestCap = Math.max(widestCap, cap);
            if (edge < HALF_DIAGONAL) wetting[wettingCount++] = count;
            if (!cutNear && edge < HALF_DIAGONAL + 4 + ROUNDING && v.table != null) cutNear = cutNear(r, q);
            segments[count++] = q;
        }
        this.squareX = squareX;
        this.squareZ = squareZ;
        localBanks &= !relict && !taper;
        reader = r.identity;
    }

    private static boolean groundBanks(FluvialReader r, int q) {
        var v = r.v;
        int s = r.streamAt[q];
        int first = (int) RiverSection.row(v, r.arcAt, s, q, 0);
        int last = Math.min(v.table.start[s + 1] - 1, (int) Math.ceil(RiverSection.row(v, r.arcAt, s, q, 1)));
        for (int i = first; i <= last; i++) {
            if ((v.table.leftTop()[i] & v.table.rightTop()[i] & 255) != RiverTable.BANK_AS_GROUND) return false;
        }
        return true;
    }

    // DryBankCut.stripGround: past the strip only a raised scroll
    // can reach land. The outermost scroll ends at 10 + 2 * 8 + 2.5.
    private static double lastStrip(FluvialReader r, int q, double width) {
        if (width >= 18) {
            int s = r.streamOf(q);
            int first = (int) RiverSection.row(r.v, r.arcAt, s, q, 0);
            int last = (int) Math.ceil(RiverSection.row(r.v, r.arcAt, s, q, 1));
            for (int i = first; i <= last; i++) if (r.v.table.scroll[i] != 0) return 28.5;
        }
        return DryBankCut.stripReach(width);
    }

    static boolean cutNear(FluvialReader r, int q) {
        var v = r.v;
        int stream = r.streamOf(q);
        int first = (int) RiverSection.row(v, r.arcAt, stream, q, 0);
        int last = (int) Math.ceil(RiverSection.row(v, r.arcAt, stream, q, 1));
        for (int i = first; i <= last; i++) {
            int both = v.table.causes[i] & 255;
            if (both == 0) continue;
            int a = both & 15, b = both >> RiverTable.CAUSE_RIGHT_SHIFT;
            if (a == RiverTable.CAUSE_SCAR || a == RiverTable.CAUSE_WATERING_PLACE
                || b == RiverTable.CAUSE_SCAR || b == RiverTable.CAUSE_WATERING_PLACE) return true;
        }
        return false;
    }

    /** The least distance from a block of the square to the water of a segment, in blocks. Below 0 the segment may wet the block. */
    private double leastEdge(int row, double fromMiddleX, double fromMiddleZ) {
        return bounds[row + EDGE] + bounds[row + SLOPE_X] * fromMiddleX + bounds[row + SLOPE_Z] * fromMiddleZ;
    }

    // A taper can move the dry projection onto the next chord. The raw
    // tangent cannot reject it just because another chord was tried first.
    private double bankLeast(int k, double dx, double dz, boolean soft) {
        return soft && flat[k] == Float.NEGATIVE_INFINITY ? 0 : leastEdge(k * ROW, dx, dz);
    }

    // Compare distance with a circle about the closest point, including
    // the two end caps. Round outwards before testing a strict separation.
    private boolean outsideCircle(int row, double dx, double dz, double radius) {
        double ex = bounds[row + EX], ez = bounds[row + EZ], squared = ex * ex + ez * ez;
        double dot = dx * ex + dz * ez;
        radius += ROUNDING;
        if (dot > 0 && dot < squared) {
            double cross = dx * ez - dz * ex;
            return cross * cross > radius * radius * squared;
        }
        if (dot > 0) {
            dx -= ex;
            dz -= ez;
        }
        return dx * dx + dz * dz > radius * radius;
    }

    // Try the tangent first. Only compare squared distances where it
    // straddles a winner. At a taper the projected point itself can move.
    private boolean missesBank(FluvialReader r, int row, int q, int x, int z, double width,
                               double least, double surface, BlockSample out) {
        if (!localBanks && (taper || !RiverEdges.active(r, q))) return false;
        double ring = FluvialReader.RING_REACH + (cutNear ? 3 : 0);
        if (bounds[row + EDGE] + HALF_DIAGONAL <= ring) return false;
        double cap = RiverSection.sideReach(r.rp, width);
        double limit = Math.max(nearestEdge + 4 * ROUNDING, ring);
        boolean locate = Double.isNaN(surface);
        if (locate || measuringRoom) limit = Math.max(limit, cap - remaining);
        if (!locate && !missesCut(r, out, row, q, surface, Math.max(limit, least), cap)) {
            // Even an undecided cut ends where its steepest reach ends.
            // A ground bank cannot reach past the minimum radius.
            double low = bounds[row + LOWEST_TOP];
            double reach = surface - low <= r.rp.sideReach * r.rp.sideWallSlope - ROUNDING
                ? Math.min(r.rp.sideReach, cap) : cap;
            limit = Math.max(limit, reach);
        }
        if (least >= limit) return true;
        double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
        return outsideCircle(row, x - (double) r.v.x[q], z - (double) r.v.z[q], half + RiverEdges.pad(r, q) + limit);
    }

    private void candidate(FluvialReader r, int q, double width, double distance, BlockSample out) {
        double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
        double extra = cutNear ? 3 : 0;
        if (localBanks || RiverEdges.active(r, q)) extra += RiverEdges.pad(r, q);
        if (distance >= (half + FluvialReader.RING_REACH) + extra) return;
        if (out.candidateCount < out.candidates.length) out.candidates[out.candidateCount++] = q;
        else crowded = true;
    }

    /**
     * Record the winning segment, parameter and width in out. The nearest relative to its half-width wins,
     * the first in index order among equals. Returns that distance in half-widths, or 1 when the block is dry.
     */
    double nearestWater(FluvialReader r, int x, int z, BlockSample out) {
        ChannelVectors v = r.v;
        if (r.rp.softWaters) {
            RiverEdges edges = edges(out);
            RiverChoice choice = edges.choice.begin();
            project(r, x, z, choice);
            return choice.shore(r, x, z, edges, this, out, true).publish(out);
        }
        double fromMiddleX = x - middleX, fromMiddleZ = z - middleZ, nearest = 1.0;
        for (int i = 0; i < wettingCount; i++) {
            int row = ROW * wetting[i];
            int q = segments[wetting[i]];
            double half = RiverSection.halfWidth(RiverSection.widest(v, q), r.rp.minHalfWidth);
            if (leastEdge(row, fromMiddleX, fromMiddleZ) >= (nearest - 1.0) * half) continue;
            double ex = bounds[row + EX], ez = bounds[row + EZ];
            double t = ColumnComposer.projectionT(x - (double) v.x[q], z - (double) v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = v.x[q] + t * ex - x, dz = v.z[q] + t * ez - z;
            double width = RiverSection.width(v, q, t);
            double nd = Math.sqrt(dx * dx + dz * dz) / RiverSection.halfWidth(width, r.rp.minHalfWidth);
            if (nd < nearest) {
                nearest = nd;
                out.channelWidth = width;
                out.waterSegment = q;
                out.waterParameter = t;
            }
        }
        return nearest;
    }

    boolean withinReach() { return withinReach; }

    boolean empty() { return count == 0; }
    boolean hasRelict() { return relict; }

    // The centre's candidate band contains the neighbour's whole wet radius plus
    // one step. Where a recess can occur it includes all three extra blocks too.
    // Both dry passes keep that band in index order. Only share a vote where
    // its raw faces also have the same index as the window, including its high rim.
    SealVotes seals(int x, int z) {
        if (!commonIndex || wettingCount == 0 && !cutNear) return null;
        double dx = x - middleX, dz = z - middleZ;
        double half = SQUARE * .5;
        if (dx < -half || dx >= half || dz < -half || dz >= half) return null;
        if (dx + 1 == half && (squareX + 1) % SQUARES_PER_CELL == 0
                || dz + 1 == half && (squareZ + 1) % SQUARES_PER_CELL == 0) return null;
        if (seals == null) seals = new SealVotes();
        return seals;
    }

    double neighbor(FluvialReader r, int x, int z, BlockSample out) {
        SealVotes votes = seals(x, z);
        return votes == null ? ChannelBanks.channelWater(r, x, z, out, false) : votes.neighbor(r, x, z, out);
    }

    boolean cuts() { return cutNear; }

    private int projection(int k) {
        return ROW * count + PROJECTION * k;
    }

    // Both passes build the same ordered segment list. The dry search can
    // also supply locateBank if every omitted chord loses on both criteria.
    private void keepBank(FluvialReader r, TileChannels tile, int index, double skipped, double surface, BlockSample out) {
        if (nearest < 0 || guess >= Long.SIZE || (projected & 1L << guess) == 0
                || !RiverEdges.active(r, nearest)) return;
        double distance = bounds[projection(guess) + DISTANCE];
        double d = distance - RiverSection.halfWidth(nearestWidth, r.rp.minHalfWidth);
        boolean located = measuringRoom && remaining > 0 && skipped > nearestEdge && widestCap - skipped <= remaining;
        if (located || !RiverEdges.stays(r, nearest, nearestT, nearestWidth, d)) {
            tile.bank(index, guess, nearest, nearestT, distance, nearestEdge, located ? remaining : 0, surface, out);
        }
    }

    void seedBank(FluvialReader r, int k, double t, double distance, double edge) {
        int slot = projection(k);
        projected |= 1L << k;
        bounds[slot + PARAMETER] = t;
        bounds[slot + DISTANCE] = distance;
        nearestWidth = RiverSection.width(r.v, segments[k], t);
        bounds[slot + OUTSIDE] = edge;
    }

    void located(int k, double room, BlockSample out) {
        guess = k;
        nearest = segments[k];
        nearestT = bounds[projection(k) + PARAMETER];
        nearestEdge = bounds[projection(k) + OUTSIDE];
        remaining = room;
        crowded = false;
        DryBankCut.begin(out, Double.POSITIVE_INFINITY);
        out.highSegment = nearest;
        out.highT = nearestT;
        out.highEdge = nearestEdge;
    }

    boolean beyondBanks(FluvialReader r, double surface) {
        // The taper alone moves the projection itself, so the
        // tangent bound for that segment is insufficient.
        if (count == 0 || surface < dryBelow) return true;
        // This proof needs neither high water nor write support: no floor,
        // scroll, strip, crest or cut can change the entering ground. The
        // mark visits the same column that opened this window in at().
        if (localBanks && clearGround(r.rp, surface)) return true;
        if (withinReach || r.rp.sideReach < 19) return false; // Never proved for a shorter reach.
        if (r.v.tapers != null) {
            for (int i = 0; i < count; i++) if (r.v.tapers[r.streamOf(segments[i])] != 0) return false;
        }
        return true;
    }

    // One upper bound on every cut in the square. A ground bank's
    // infinite low sentinel stands for this column's entering surface.
    private double cutLimit(ReadParameters rp, double surface, double cap) {
        double relief = surface - Math.min(surface, lowestTop);
        return DryBankCut.reach(relief + ROUNDING, Math.min(rp.sideReach, cap), cap, rp.sideWallSlope);
    }

    private boolean clearGround(ReadParameters rp, double surface) {
        double dx = columnX - middleX, dz = columnZ - middleZ;
        double limit = Math.max(strip, FluvialReader.RING_REACH + 3);
        double far = Math.max(Math.max(limit, FluvialReader.RING_REACH + 9),
            Math.max(outerZone, cutLimit(rp, surface, rp.sideReach + outerZone)));
        boolean outside = true, possible = false;
        for (int k = 0; k < count; k++) {
            if (flat[k] > far) continue;
            int row = k * ROW;
            double d = leastEdge(row, dx, dz);
            if (d <= limit) return false;
            outside &= d >= outerZone;
            if (d >= rp.sideReach + outerZone) continue;
            double relief = surface - bounds[row + LOWEST_TOP];
            // Past the minimum radius even the nearest chord must clear
            // the wall slope to contribute a section, hence a bank mark.
            if (d >= rp.sideReach && (groundOnly || relief < d * rp.sideWallSlope - ROUNDING)) continue;
            possible = true;
            if (!outside || !(groundOnly || relief <= 0 || belowRamp(rp, relief, d))) return false;
        }
        // One chord can set the cut while a nearer one sets the zone.
        return !possible || outside;
    }

    // MARK needs the bank zone and the sign of the cut. The tangents already
    // include the full outward swing. One chord with its full retreat bounds
    // the nearest edge above. Placement still measures its own exact section.
    boolean highBank(FluvialReader r, int x, int z, double surface, int nearestNode, double fx, double fz, BlockSample out) {
        var rp = r.rp;
        if (!localBanks || !rp.confinedTerrainWrites || surface < r.h.seaLevel) return false;
        double near = Double.POSITIVE_INFINITY;
        double low = lowestTop;
        for (int k = 0; k < count; k++) {
            if (flat[k] > Math.max(near, FluvialReader.RING_REACH + 9)) continue;
            int row = k * ROW;
            double d = leastEdge(row, x - middleX, z - middleZ);
            if (d <= FluvialReader.RING_REACH + 3) return false;
            near = Math.min(near, d);
        }
        // Past the minimum radius a section can only exist if the wall
        // reaches this high. Without a section even a wide bank has no mark.
        boolean clear = near > strip || surface <= leastWater;
        if (clear && near >= rp.sideReach && (groundOnly || surface < low + rp.sideWallSlope * near - ROUNDING)) {
            return mark(r, x, z, surface, false, 0, out);
        }
        boolean outside = near >= outerZone;
        boolean uncut = clear && (groundOnly || surface <= low || belowRamp(rp, surface - low, near));
        if (uncut && outside) return mark(r, x, z, surface, false, 0, out);
        if (!uncut && (leastWater < r.h.seaLevel + 4 || surface <= bankCeiling + rp.sideWallSlope * near)) return false;
        int q = segments[guess];
        var v = r.v;
        double ax = v.x[q], az = v.z[q], dx = v.x[q + 1] - ax, dz = v.z[q + 1] - az;
        double t = ColumnComposer.projectionT(x - ax, z - az, dx, dz, dx * dx + dz * dz);
        double a = ax + t * dx - x, b = az + t * dz - z;
        double width = RiverSection.width(v, q, t);
        double far = Math.sqrt(a * a + b * b) - RiverSection.halfWidth(width, rp.minHalfWidth)
            + RiverEdges.pad(r, q) + ROUNDING;
        if (!outside && (far >= innerZone || far >= rp.sideReach + rp.minBankBlocks
                && omittedEdge <= Math.max(far, RiverEdges.DRY_REACH))) {
            return false;
        }
        if (uncut) return far < rp.sideReach && mark(r, x, z, surface, true, 0, out);
        double top = bankCeiling + ROUNDING;
        double contact = DryBankCut.contact(surface, top, far, rp.sideReach, rp.sideWallSlope);
        if (contact <= 0) {
            // Beyond the toe, leave one block inside the cut's radius. Both
            // the ramp and the shoulder then lie strictly below the input.
            double radius = DryBankCut.reach(surface - top, rp.sideReach, innerZone + rp.sideReach, rp.sideWallSlope);
            if (far + 1 >= radius) return false;
            contact = surface - DryBankCut.upper(surface, top, far, radius, rp.sideWallSlope);
            if (contact <= ROUNDING || DryBankCut.supported(out, contact, out.rockTile, nearestNode, fx, fz, r.h.spacing) <= 0) {
                return false;
            }
        }
        return mark(r, x, z, surface, !outside, contact, out);
    }

    // DryBankCut.upper can round a crest over at most 0.8 of the relief.
    // Its ramp rises at least 0.7 per block, and at the full slope past sideRadius.
    private static boolean belowRamp(ReadParameters rp, double relief, double near) {
        double slope = near >= rp.sideRadius ? rp.sideWallSlope : 0.7;
        return slope * near > 1.8 * relief + ROUNDING;
    }

    private static boolean mark(FluvialReader r, int x, int z, double surface, boolean bank, double contact, BlockSample out) {
        var v = r.v;
        // A delta can compare the actual crest or ask which material holds it.
        if (v.deltas != null) {
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                if (v.deltas.cellAt(x + i * DeltaColumns.CELL, z + j * DeltaColumns.CELL, out) >= 0) return false;
            }
        }
        out.height = surface;
        if (bank) out.landform = BlockSample.BANK;
        out.sideCut = contact;
        return true;
    }

    // The nearest segment was already compared with every ordinary chord
    // in this square. Only a chord beyond its own, narrower cap can intrude.
    boolean includesNearest() {
        return omittedEdge > nearestEdge && (!taper || nearestEdge >= RiverEdges.DRY_REACH);
    }

    // Only the square itself is covered by the wetting list. At a seam the
    // other face reads its own index cell without evicting this window.
    boolean covers(int x, int z) {
        return Math.abs(x - middleX) <= 0.5 * SQUARE && Math.abs(z - middleZ) <= 0.5 * SQUARE;
    }

    long square() {
        return ((long) squareX << 32) | (squareZ & 0xffffffffL);
    }

    void project(FluvialReader r, int x, int z, RiverChoice choice) {
        for (int i = 0; i < wettingCount; i++) {
            int k = wetting[i];
            int row = ROW * k;
            double half = RiverSection.halfWidth(RiverSection.widest(r.v, segments[k]), r.rp.minHalfWidth);
            if (choice.competes(leastEdge(row, x - middleX, z - middleZ), half)) {
                choice.offer(r, segments[k], x, z);
            }
        }
    }

    // A short creek slope starts at the first dry block. Count steps along
    // the dominant normal, then hand back the continuous distance for all seals.
    void shapeSide(FluvialReader r, StoredForm.Tile tile, int x, int z, double surface, BlockSample out) {
        double edge = nearestEdge, room = remaining;
        if (nearest >= 0 && nearestWidth < 8 && edge < 18 && RiverEdges.active(r, nearest)) {
            int q = nearest;
            double offset = RiverSection.offset(r.v, q, nearestT, x, z);
            double bank = RiverEdges.at(r, q, nearestT, out).bank(offset);
            double dx = Math.abs((double) r.v.x[q + 1] - r.v.x[q]), dz = Math.abs((double) r.v.z[q + 1] - r.v.z[q]);
            double step = Math.max(dx, dz) / Math.sqrt(dx * dx + dz * dz);
            double run = Math.floor(Math.max(0, Math.abs(offset) - bank) / step) * step;
            double share = Planform.smooth((8 - nearestWidth) / 2) * (1 - Planform.smooth((run - 8) / 8));
            nearestEdge += share * (run - edge);
        }
        if (out.sides == null && nearest >= 0 && room > 0 && surface > r.h.seaLevel && r.rp.softWaters) {
            out.sides = new SideField(SideSteps.rowSize(out));
            out.sides.section = edges(out).face();
        }
        ValleySides.shape(r, this, tile, x, z, surface, out);
        nearestEdge = edge;
        remaining = room;
    }

    /** A bank tied to the entering ground can contribute no ordinary cut to the blend. */
    boolean groundOnly() { return groundOnly; }

    /** A fully shaped section needs only its distance and the candidates for the four water seals. */
    void locateBank(FluvialReader r, int x, int z, BlockSample out) {
        nearest = -1;
        nearestEdge = Double.POSITIVE_INFINITY;
        remaining = 0;
        crowded = false;
        out.candidateCount = 0;
        DryBankCut.begin(out, Double.POSITIVE_INFINITY);
        if (count == 0) return;
        double band = FluvialReader.RING_REACH + (cutNear ? 3 : 0);
        int first = guess;
        double firstDistance = include(r, x, z, Double.NaN, first, out);
        double far = Math.max(Math.max(nearestEdge, band), widestCap - remaining);
        for (int k = 0; k < count; k++) {
            if (flat[k] > Math.max(far, band + 6)) continue;
            int q = segments[k];
            double width;
            if (k != first) {
                double least = bankLeast(k, x - middleX, z - middleZ, r.rp.softWaters);
                if (least > band && least > far) continue;
                width = RiverSection.widest(r.v, q);
                if (r.rp.softWaters && missesBank(r, k * ROW, q, x, z, width, least, Double.NaN, out)) continue;
            } else width = RiverSection.widest(r.v, q);
            double distance = k == first ? firstDistance : include(r, x, z, Double.NaN, k, out);
            if (k != first) far = Math.max(Math.max(nearestEdge, band), widestCap - remaining);
            candidate(r, q, width, distance, out);
        }
        out.highSegment = nearest;
        out.highT = nearestT;
        out.highEdge = nearestEdge;
    }

    /**
     * Measures dry block (x, z), whose ground stands at {@code surface}: finds the nearest water, puts the segments that may wet a
     * neighbour into out.candidates in index order, and includes every segment that can change the block in its section.
     */
    void measureDry(FluvialReader r, int x, int z, double surface, BlockSample out) {
        measureDry(r, x, z, surface, out, null, 0);
    }

    void measureDry(FluvialReader r, int x, int z, double surface, BlockSample out, TileChannels tile, int index) {
        nearest = -1;
        nearestEdge = Double.POSITIVE_INFINITY;
        crowded = false;
        out.candidateCount = 0;
        DryBankCut.begin(out, surface);
        if (count == 0) return;
        measuringRoom = tile != null && r.rp.valleySides && surface > r.h.seaLevel && localBanks && withinReach;
        if (measuringRoom) remaining = 0;
        double skipped = Double.POSITIVE_INFINITY;
        int first = guess;
        double firstDistance = include(r, x, z, surface, first, out);
        beyond.start(out, r.rp, nearestEdge, widestCap);
        // Only a nearer chord, a seal candidate, a cut or additional room
        // for the slope can change the result. None of those radii grows.
        double ring = FluvialReader.RING_REACH + (cutNear ? 3 : 0);
        double reach = Math.max(ring + 6, cutLimit(r.rp, surface, widestCap));
        double far = Math.max(nearestEdge, measuringRoom ? Math.max(reach, widestCap - remaining) : reach);
        double fromMiddleX = x - middleX, fromMiddleZ = z - middleZ;
        for (int k = 0; k < count; k++) {
            if (flat[k] > far) {
                skipped = Math.min(skipped, flat[k]);
                continue;
            }
            int row = ROW * k;
            double distance = firstDistance;
            int q = segments[k];
            double width;
            if (k != first) {
                double least = bankLeast(k, fromMiddleX, fromMiddleZ, r.rp.softWaters);
                double low = bounds[row + LOWEST_TOP];
                if (least > nearestEdge && least > Math.max(r.rp.sideReach, FluvialReader.RING_REACH + 3)
                        && beyondCut(r, q, least, surface, low)) {
                    skipped = Math.min(skipped, least);
                    continue;
                }
                double highest = bounds[row + HIGHEST_TOP];
                if (highest == Double.POSITIVE_INFINITY) highest = RiverSection.highestTop(r, q, surface);
                if (beyond.unchanged(out, r.rp, surface, least,
                    low == Double.POSITIVE_INFINITY ? surface : low, highest)) {
                    skipped = Math.min(skipped, least);
                    continue;
                }
                width = RiverSection.widest(r.v, q);
                if (r.rp.softWaters && (k >= Long.SIZE || (projected & 1L << k) == 0)
                        && missesBank(r, row, q, x, z, width, least, surface, out)) continue;
                distance = include(r, x, z, surface, k, out);
                far = Math.max(nearestEdge, measuringRoom ? Math.max(reach, widestCap - remaining) : reach);
            } else width = RiverSection.widest(r.v, q);
            candidate(r, q, width, distance, out);
        }
        if (highestTop > Double.NEGATIVE_INFINITY && out.highSegment >= 0) followBanks(r, x, z, surface, out);
        if (tile != null) keepBank(r, tile, index, skipped, surface, out);
        measuringRoom = false;
    }

    /**
     * The valley side of the water below a cascade would also cut the ground beside the water above it, and leave that water on a
     * dam. The ground therefore stays at least at the mean height of the banks around it, weighted by their nearness, and rises from
     * there as a bank does. Beside a cascade it falls with the river, and between two waters evenly from one to the other.
     */
    private void followBanks(FluvialReader r, int x, int z, double surface, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        // Ground no higher than this changes nothing.
        double least = Math.max(out.lowBound, Math.min(out.highBound, surface - out.sideMost));
        if (least >= surface || DryBankCut.foot(highestTop, nearestEdge) <= least) return;
        double sum = 0, weights = 0;
        for (int k = 0; k < count; k++) {
            if (flat[k] > widestCap) continue;
            int q = segments[k];
            int row = ROW * k;
            double ex = bounds[row + EX], ez = bounds[row + EZ], squared = ex * ex + ez * ez;
            if (squared == 0) continue;
            boolean seen = k < Long.SIZE && (projected & 1L << k) != 0 && x == columnX && z == columnZ;
            if (!seen && localBanks && leastEdge(row, x - middleX, z - middleZ) > widestCap) continue;
            double fromX = x - (double) v.x[q], fromZ = z - (double) v.z[q];
            int slot = projection(k);
            double t = seen ? bounds[slot + PARAMETER] : ColumnComposer.projectionT(fromX, fromZ, ex, ez, squared);
            double w = RiverSection.width(v, q, t);
            double dx = fromX - t * ex, dz = fromZ - t * ez;
            double halfWidth = RiverSection.halfWidth(w, rp.minHalfWidth), cap = RiverSection.sideReach(r, q, w);
            double d = seen && t == 0 ? bounds[slot + DISTANCE] : Math.sqrt(dx * dx + dz * dz);
            double length = Math.sqrt(squared);
            // Here the origin was subtracted first. Share the finished
            // edge only when both projection roundings agree.
            double edge = d - halfWidth;
            if (seen && d == bounds[slot + DISTANCE] && (!rp.softWaters || bounds[slot + OUTSIDE] >= 0)) {
                edge = bounds[slot + OUTSIDE];
            } else if (rp.softWaters) edge = RiverEdges.outside(r, q, t, x, z, d, w, out);
            if (edge >= cap) continue;
            double beside = Math.abs(fromX * ez - fromZ * ex) / length - halfWidth, along = (fromX * ex + fromZ * ez) / length;
            if (r.rp.softWaters) beside += edge - (d - halfWidth);
            double share = 1 - edge * edge / (cap * cap);
            // Each block of a fall has its own level.
            int parts = r.sectionLevel(q, 0) - r.sectionLevel(q, 1) > LEVEL_BLOCKS ? (int) Math.ceil(length) : 1;
            for (int i = 0; i < parts; i++) {
                double start = length * i / parts, end = length * (i + 1) / parts;
                double weight = share * DryBankCut.nearness(beside, along - start, end - start);
                double place = Math.max(start, Math.min(end, along)) / length;
                sum += weight * RiverSection.bankTop(r, q, place, x, z, r.sectionLevel(q, place), surface);
                weights += weight;
            }
        }
        if (weights == 0) return; // Point chords have no bank length to contribute.
        double low = DryBankCut.foot(sum / weights, nearestEdge);
        if (!(low > least)) return;
        out.lowBound = low;
        out.lowSegment = nearest;
        out.lowT = nearestT;
        out.lowEdge = nearestEdge;
        out.lowTop = RiverSection.bankTop(r, nearest, nearestT, x, z, r.sectionLevel(nearest, nearestT), surface);
    }

    // The minimum cut radius has already been passed. The only way to
    // reach this column is for (surface - top) / wallSlope to exceed edge.
    private static boolean beyondCut(FluvialReader r, int q, double least, double surface, double low) {
        if (r.v.tapers != null && r.v.tapers[r.streamOf(q)] > 0) return false;
        if (low == Double.POSITIVE_INFINITY) low = r.lowestSectionLevel(q);
        return r.rp.sideWallSlope <= 0 || surface - low < least * r.rp.sideWallSlope - ROUNDING;
    }

    // A chord that loses the nearest-edge comparison can still supply the
    // most room for the hillside or either bound of the ground section.
    private boolean missesCut(FluvialReader r, BlockSample out, int row, int q, double surface, double edge, double cap) {
        if (edge >= cap) return true;
        double bottom = bounds[row + LOWEST_TOP];
        if (bottom == Double.POSITIVE_INFINITY) bottom = surface;
        else bottom -= ROUNDING;
        double top = bounds[row + HIGHEST_TOP];
        if (top == Double.POSITIVE_INFINITY) top = RiverSection.highestTop(r, q, surface);
        return DryBankCut.misses(out, r.rp, q, surface, edge, cap, bottom, top + ROUNDING);
    }

    /** Returns the distance from the block to the axis of the segment at place k. */
    private double include(FluvialReader r, int x, int z, double surface, int k, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int q = segments[k];
        int row = k * ROW;
        int slot = projection(k);
        double t, distance;
        boolean share = k < Long.SIZE && x == columnX && z == columnZ;
        boolean seen = share && (projected & 1L << k) != 0;
        if (seen) {
            t = bounds[slot + PARAMETER];
            distance = bounds[slot + DISTANCE];
        } else {
            double ex = bounds[row + EX], ez = bounds[row + EZ];
            t = ColumnComposer.projectionT(x - (double) v.x[q], z - (double) v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = v.x[q] + t * ex - x, dz = v.z[q] + t * ez - z;
            distance = Math.sqrt(dx * dx + dz * dz);
            if (share) {
                projected |= 1L << k;
                bounds[slot + PARAMETER] = t;
                bounds[slot + DISTANCE] = distance;
                bounds[slot + OUTSIDE] = -1;
            }
        }
        double w = RiverSection.width(v, q, t);
        double cap = RiverSection.sideReach(r, q, w);
        double edge;
        if (seen && (!rp.softWaters || bounds[slot + OUTSIDE] >= 0)) edge = bounds[slot + OUTSIDE];
        else {
            edge = rp.softWaters ? RiverEdges.outside(r, q, t, x, z, distance, w, out)
                : distance - RiverSection.halfWidth(w, rp.minHalfWidth);
            if (share) bounds[slot + OUTSIDE] = edge;
        }
        // Revision 5a: a segment further than its own cap takes no part, so a stream's nearest segment is the
        // same in every index cell (the index lists a segment for all blocks within that cap).
        if (edge > cap && RiverSection.oldChannel(r, q)) return distance;
        if (Double.isNaN(surface) || measuringRoom) {
            if (cap - edge > remaining && SideField.water(r, q) && !ChannelBanks.gorge(v, q)) remaining = cap - edge;
        }
        if (!Double.isNaN(surface) && edge < cap && (edge < rp.sideReach || bounds[row + LOWEST_TOP] == Double.POSITIVE_INFINITY
                || surface - bounds[row + LOWEST_TOP] >= edge * rp.sideWallSlope - ROUNDING)
                && (!rp.softWaters || out.highSegment < 0 || !missesCut(r, out, row, q, surface, edge, cap))) {
            if (bounds[row + LOWEST_TOP] == Double.POSITIVE_INFINITY && surface >= v.water[q]) {
                DryBankCut.include(out, rp, q, t, edge, surface, surface, cap);
            } else DryBankCut.include(r, x, z, q, t, edge, surface, cap, out);
        }
        if (edge < nearestEdge || edge == nearestEdge && q < nearest) {
            nearest = q;
            nearestT = t;
            nearestEdge = edge;
            nearestWidth = w;
            guess = k;
        }
        return distance;
    }

    // A new fill picks even a repeated square afresh. Its seal votes belong only to the previous fill.
    static long recycle(ChannelWindow[] windows) {
        long bytes = AdaptiveLeaves.arrayBytes(8L * windows.length);
        for (ChannelWindow w : windows) {
            if (w == null) continue;
            w.reader = null;
            bytes += 392 + 3 * AdaptiveLeaves.arrayBytes(4L * w.segments.length)
                + AdaptiveLeaves.arrayBytes(8L * BOUNDS * w.segments.length);
            if (w.seals != null) bytes += SealVotes.BYTES;
            if (w.section != null) {
                // Owner, borrowed sections and their two independently growing choices.
                bytes += 2 * RiverEdges.BYTES + w.section.choice.retainedBytes() + w.section.adjacent.retainedBytes();
            }
        }
        return bytes;
    }

    /** All windows of one caller as they are created. Only a square with more segments than that lets them grow. */
    static long bytes() {
        // Both the composer and SideField can have a live section.
        return 2 * RiverEdges.BYTES + RiverChoice.INDEX_BYTES + AdaptiveLeaves.arrayBytes(8L * KEPT)
            + KEPT * (344 + 3 * AdaptiveLeaves.arrayBytes(4L * SEGMENTS)
            + AdaptiveLeaves.arrayBytes(8L * BOUNDS * SEGMENTS));
    }
}
