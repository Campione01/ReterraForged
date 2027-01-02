package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** Stop dry incision at the local water. Only a stored fill can restore more than the incoming terrain. */
final class ValleyBench implements RillPlan.IndexedVisitor {
    private static final int STEP = ChannelWindow.SQUARE;
    private static final int BENCH = 24;
    private static final int REACH = 48;
    private static final int SKIRT = 80;
    private static final int CARRY = 36, LEAD = 7;
    private static final int WINDOW = 64;
    private static final int UNSEEN = -2;
    // Every pool keeps the first blocks beside it to itself. Farther out a second water counts in
    // full as far as the corners of a square on the line between the two, and not at all past WITHIN.
    private static final int SHORE = 8, LEVEL = 12, WITHIN = 32;
    private static final int WEDGE = 16, TURN = 6;
    private final int stride, radius;
    private ValleyBench filled;
    private double ceiling;
    private final Corner[] corners;
    private final Bound[] bounds;
    private int left, north;
    private Object reader;
    private RillPlan plan;
    private int rillX, rillZ;
    private boolean rillRow, nearRill;
    private Corner a, b, c, d;
    private final Corner junction = new Corner();
    private double high;
    private int stream;
    private boolean separate, uneven, fallen;

    private static final class Corner {
        int x, z, river, lake;
        double distance, level, arc, upstream, lakeX, lakeZ;
        // The bench of the nearest water, lakes included, and the other one that lifts this place most.
        double tread, other, share;
        // The bench with what the water above its own fall leaves of it here.
        double shelf;
        // The place at the nearest water, and whether a lower one is near enough to be the nearest
        // somewhere between this corner and the next.
        double waterX, waterZ;
        boolean below;
    }

    // The nearest chord of each stream around a corner, the farthest of them dropped when they are more.
    private static final int STREAMS = 6;
    private final int[] chord = new int[STREAMS];
    private final double[] chordAt = new double[STREAMS], chordGap = new double[STREAMS];
    private int streams;
    private double creekGap, creekLevel;
    private int creekX, creekZ;
    // East, south and level of the wet rill columns around a corner. No corner, no list.
    private int[] course = new int[3 * 64];
    private int wet;
    private boolean listed;

    private static final class Bound implements RillPlan.IndexedVisitor {
        int x, z;
        double level;

        @Override public void accept(RillPlan source, int index) {
            if (source.wetAt(index)) level = Math.max(level, source.waterAt(index));
        }
    }

    private ValleyBench(int columns, int radius) {
        this.radius = radius;
        stride = Math.max(4, columns);
        corners = new Corner[2 * stride];
        bounds = columns > 4 ? new Bound[4] : null;
    }

    // Admission belongs to the knots. Fading again at the receiving cell would erase
    // the other three controls wherever a dry fourth control has no fill.
    static double ceiling(ReadParameters read, StoredForm.Tile t, int first, double base, int nearest, BlockSample out) {
        // Quick may store other detail bits without a terrain write mask.
        boolean confined = read.confinedTerrainWrites;
        if (confined && t.flags2 == null || t.zFinal == null || (t.flags[nearest] & (StoredForm.OCEAN | StoredForm.OUTSIDE)) != 0
                || (out.flagUnion & StoredForm.FILLED) == 0
                && (t.alluvium == null || confined && (t.support2[first] & StoredForm.RAISED) == 0)) return base;
        double weight = 0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            for (int a = 0; a < 4; a++) {
                int i = row + a, f = t.flags[i];
                if (t.dz[i] <= 0 || confined && (t.flags2[i] & StoredForm.WRITE_SUPPORT) == 0
                        || (f & (StoredForm.OWNED | StoredForm.LAKE | StoredForm.OCEAN | StoredForm.OUTSIDE))
                        != StoredForm.OWNED) continue;
                if ((f & StoredForm.FILLED) != 0 || t.alluvium != null && t.alluvium[i] != 0) {
                    weight += out.wu[a] * out.wv[b];
                }
            }
        }
        if (weight <= 0) return base;
        double stored = RasterStencil.interpolate(t.zFinal, first, out.wu, out.wv) * StoredForm.Z_QUANTUM;
        return base + Math.max(0, stored - base) * Planform.smooth(6 * weight);
    }

    // Channel, lake and wet bank recesses have returned. A rill keeps its own bed, too.
    static void limit(FluvialReader r, RillPlan rills, int x, int z, double base, StoredForm.Tile tile, BlockSample out,
                      double cap) {
        if (!(out.height < cap) || out.height < r.h.seaLevel || Double.isFinite(out.water)) return;
        if (rills != null && (!rills.isRiverColumnPlan() || rills.isEmpty())) rills = null;
        ValleyBench bench = out.bench;
        if (bench == null) out.bench = bench = new ValleyBench(SideSteps.rowSize(out), REACH);
        // The ordinary reader keeps the short search. Never let its truncated distances
        // depend on which column of the tile happened to request the longer skirt first.
        if (cap > base) {
            if (bench.filled == null) bench.filled = new ValleyBench(bench.stride, BENCH + SKIRT);
            bench = bench.filled;
            bench.ceiling = cap;
        }
        double top = bench.floor(r, rills, x, z, base, tile, out);
        if (top <= out.height) return;
        if (rills != null && CreekSides.wetAt(out, rills, x, z)) return;
        double height = Math.min(cap, top);
        double restored = height - out.height;
        out.sideCut = Math.max(0.0, out.sideCut - restored);
        out.relative += restored;
        out.height = height;
        out.correction = height - base;
    }

    private double floor(FluvialReader r, RillPlan rills, int x, int z, double base, StoredForm.Tile tile, BlockSample out) {
        double ground = out.height;
        int i = x & -STEP, j = z & -STEP;
        if (reader != r.identity || plan != rills) {
            java.util.Arrays.fill(corners, null);
            if (bounds != null) java.util.Arrays.fill(bounds, null);
            a = null;
            reader = r.identity;
            plan = rills;
            rillRow = false;
        }
        double shore = r.v.lakeCount > 0 && out.benchLake >= 0 ? r.v.lakeLevel[out.benchLake] : Double.NEGATIVE_INFINITY;
        if (bounds != null && Math.max(shore, bound(r, tile, x & -WINDOW, z & -WINDOW)) + 1.65 <= ground) return ground;
        if (a == null || i != left || j != north) {
            // A corner miss may reuse one of the previous square's four slots.
            a = null;
            left = i;
            north = j;
            Corner first = corner(r, tile, i, j);
            b = corner(r, tile, i + STEP, j);
            c = corner(r, tile, i, j + STEP);
            d = corner(r, tile, i + STEP, j + STEP);
            a = first;
            stream = a.river == b.river && a.river == c.river && a.river == d.river ? a.river : -1;
            // Never travel around a loop between two nearby but unrelated pieces of its valley.
            if (stream >= 0 && Math.max(Math.max(a.arc, b.arc), Math.max(c.arc, d.arc))
                    - Math.min(Math.min(a.arc, b.arc), Math.min(c.arc, d.arc)) > 5 * STEP) stream = -1;
            high = Math.max(Math.max(a.upstream, b.upstream), Math.max(c.upstream, d.upstream));
            separate = stream < 0 && (a.level != b.level || b.level != c.level || c.level != d.level);
            // A solve stores what it reads of this ground, with each bench at its nearest water.
            fallen = false;
            uneven = r.rp.gradedFills && uneven();
        }
        if (r.v.lakeCount > 0) {
            lake(r, tile, out, x, z);
            shore = out.benchLake >= 0 ? r.v.lakeLevel[out.benchLake] : Double.NEGATIVE_INFINITY;
        }
        if (Math.max(high, shore) + 1.65 <= ground) return ground;
        double u = (x - i) / (double) STEP, v = (z - j) / (double) STEP;
        double gap = mix(a.distance, b.distance, c.distance, d.distance, u, v);
        if (separate) {
            locate(r, junction, x, z, false);
            gap = junction.distance;
        }
        double roll = roll(x, z), rubble = rubble(x, z);
        double width = 16 + 11 * roll + 5 * rubble;
        // The shoulder can climb to meet the hillside, never descend towards the old incision.
        double relief = 0.55 + 0.75 * (roll + rubble);
        boolean pool = out.benchLakeGap < gap && Double.isFinite(shore);
        if (pool) gap = out.benchLakeGap;
        double height = ground, level = 0;
        if (!uneven || gap < BENCH) {
            if (pool) level = Math.floor(shore);
            // Interpolate the station, never the height across a flight. Even the short intervening
            // pools keep their treads. The wings of each lip project farther on one flank.
            else if (stream >= 0) level = tread(r, stream, mix(a.arc, b.arc, c.arc, d.arc, u, v), gap, roll, rubble);
            // Across a divide or a rill step no arc is shared. Interpolating the levels here
            // would let the higher branch fill a lower pool's shore.
            else level = separate ? Math.floor((float) junction.level) : a.level;
            height = surface(level + relief, ground, base, width, gap);
        }
        double shared = height;
        if (uneven && gap > SHORE) {
            // From one block to the next another water can be the nearest, or the same one above its fall.
            // The lift of each corner stays steady across that line, and so does their mean.
            double mean = mix(lifted(a, relief, ground, base, width, gap), lifted(b, relief, ground, base, width, gap),
                lifted(c, relief, ground, base, width, gap), lifted(d, relief, ground, base, width, gap), u, v);
            shared = gap >= BENCH ? mean : height + Planform.smooth((gap - SHORE) / (BENCH - SHORE)) * (mean - height);
        }
        // A bank drops with its own fall at first. Farther out that wall ends in a slope, filled up from below.
        // The place where it does wanders, or the end would be the next line. The fill is spent where the bench ends.
        double free = 1.5 * (gap - 9 - roll - 5 * rubble);
        if (gap >= BENCH || free <= 0 || !uneven && !fallen) return shared;
        // Of a tall fall no more than that, or its height would come down between two rows of corners.
        double most = level + WEDGE;
        double shelf = mix(surface(Math.min(most, a.shelf) + relief, ground, base, width, gap),
            surface(Math.min(most, b.shelf) + relief, ground, base, width, gap),
            surface(Math.min(most, c.shelf) + relief, ground, base, width, gap),
            surface(Math.min(most, d.shelf) + relief, ground, base, width, gap), u, v);
        return Math.max(shared, Math.min(Math.min(shelf, height + free), shared + 2 * (BENCH - gap)));
    }

    private boolean uneven() {
        double top = Double.NEGATIVE_INFINITY, bottom = Double.POSITIVE_INFINITY;
        double west = Double.POSITIVE_INFINITY, east = Double.NEGATIVE_INFINITY, north = west, south = east;
        boolean other = false, below = false;
        for (int k = 0; k < 4; k++) {
            Corner p = k == 0 ? a : k == 1 ? b : k == 2 ? c : d;
            if (p.tread == Double.NEGATIVE_INFINITY) continue;
            top = Math.max(top, p.tread);
            bottom = Math.min(bottom, p.tread);
            high = Math.max(high, p.shelf);
            fallen |= p.shelf > p.tread + 1;
            below |= p.below;
            west = Math.min(west, p.waterX);
            east = Math.max(east, p.waterX);
            north = Math.min(north, p.waterZ);
            south = Math.max(south, p.waterZ);
            if (p.share <= 0) continue;
            high = Math.max(high, p.other);
            other |= p.share * (p.other - p.tread) > 1;
        }
        high = Math.max(high, top);
        // Treads of one or two blocks are the river's own. Anything more must not cross the slope in one line.
        // Between two waters of nearly one level each column asks for its nearest, and a lower third one
        // that no corner stands beside would open a pit there. One water alone never shuts it in.
        return other || top - bottom > 2 || below && separate && Math.max(east - west, south - north) > BENCH;
    }

    private double lifted(Corner p, double relief, double ground, double base, double width, double gap) {
        double own = surface(p.tread + relief, ground, base, width, gap);
        if (p.share <= 0) return own;
        return Math.max(own, ground + p.share * (surface(p.other + relief, ground, base, width, gap) - ground));
    }

    // The first eight blocks beside a plunge pool belong to its own water.
    private static double tread(FluvialReader r, int stream, double arc, double gap, double roll, double rubble) {
        double wing = Planform.smooth((gap - SHORE) / 9) * (3.5 + 4 * roll + 3 * rubble);
        double station = Math.max(0, arc - wing);
        int q = StepFront.incoming(r, stream, station);
        return Math.floor((float) r.sectionLevel(q, RiverEdges.fraction(r, q, station)));
    }

    // Which water a corner stands beside, and which higher one is near enough to share its slope.
    private void meet(FluvialReader r, StoredForm.Tile tile, Corner p) {
        if (r.v.lakeCount > 0) findLake(r, tile, p);
        double roll = roll(p.x, p.z), rubble = rubble(p.x, p.z);
        double channel = p.river >= 0 ? tread(r, p.river, p.arc, p.distance, roll, rubble) : p.level;
        double pool = p.lake < 0 ? Double.NEGATIVE_INFINITY : Math.floor(r.v.lakeLevel[p.lake]);
        double shore = p.lake < 0 ? radius : lakeGap(r, p, p.x, p.z);
        double gap = Math.min(shore, p.distance);
        p.tread = gap >= radius ? Double.NEGATIVE_INFINITY : shore < p.distance ? pool : channel;
        p.other = Double.NEGATIVE_INFINITY;
        p.share = 0;
        p.shelf = p.tread;
        p.below = false;
        p.waterX = p.lakeX;
        p.waterZ = p.lakeZ;
        if (gap >= radius) return;
        if (p.distance <= shore) shelve(r, p);
        if (gap < SHORE) return;
        double run = WITHIN - LEVEL - 4 + 5 * roll + 3 * rubble;
        share(p, channel, p.distance, gap, run);
        share(p, pool, shore, gap, run);
        share(p, creekLevel, creekGap, gap, run);
        for (int i = 0; i < streams; i++) {
            if (r.streamOf(chord[i]) == p.river) continue;
            share(p, Math.floor((float) r.sectionLevel(chord[i], chordAt[i])), chordGap[i], gap, run);
        }
    }

    // Below a fall the slope stands on the water above it, one block lower for each block of the way.
    // So it is filled from below, and spent after WEDGE blocks however tall the fall is. A course that
    // climbs steeply for long would get a ridge otherwise.
    private void shelve(FluvialReader r, Corner p) {
        p.shelf = p.tread;
        ChannelVectors v = r.v;
        double east = creekX, south = creekZ;
        if (p.river >= 0) {
            east = p.x - (v.x[nearest] + parameter * ((double) v.x[nearest + 1] - v.x[nearest]));
            south = p.z - (v.z[nearest] + parameter * ((double) v.z[nearest + 1] - v.z[nearest]));
            double limit = r.arcAt[nearest] - WEDGE - TURN;
            for (int q = nearest; q >= v.start[p.river] && r.arcAt[q + 1] >= limit; q--) {
                shelve(p, Math.floor(v.water[q]), p.x - (double) v.x[q], p.z - (double) v.z[q], east, south);
            }
        }
        p.waterX = p.x - east;
        p.waterZ = p.z - south;
        // A river can begin at the foot of a rill.
        for (int i = 0; i < 3 * wet; i += 3) shelve(p, course[i + 2], course[i], course[i + 1], east, south);
    }

    // There is no way where both places at the water are equally far from here, also when the nearest
    // block of a rill jumps by a few. From the middle of a bend all of it is equally far. There the way
    // between the two places counts, or a ridge would stand on the highest of them.
    private static void shelve(Corner p, double level, double dx, double dz, double east, double south) {
        if (level <= p.shelf) return;
        double farther = Math.sqrt(Math.max(0, dx * dx + dz * dz - east * east - south * south));
        double way = Math.max(farther, Math.sqrt((dx - east) * (dx - east) + (dz - south) * (dz - south)) - TURN);
        if (way < WEDGE) p.shelf = Math.max(p.shelf, level - way * Math.max(1, (level - p.tread) / WEDGE));
    }

    // The short search ends at REACH. The longer one must not know a water there that its neighbour cannot see.
    private static void share(Corner p, double level, double gap, double nearest, double run) {
        if (level == Double.NEGATIVE_INFINITY || nearest < REACH && gap >= REACH) return;
        p.below |= level < p.tread - 2 && gap < nearest + LEVEL;
        if (level <= p.tread) return;
        double share = 1 - Planform.smooth((gap - nearest - LEVEL) / run);
        if (share <= 0 || p.share > 0 && share * (level - p.tread) <= p.share * (p.other - p.tread)) return;
        p.other = level;
        p.share = share;
    }

    private static double roll(int x, int z) {
        return ValueNoise.at(7759, (x + 0.5 * z) / 32, (z - 0.5 * x) / 32) - 0.5;
    }

    private static double rubble(int x, int z) {
        return ValueNoise.at(5209, (0.8 * x - 0.6 * z) / 11, (0.8 * z + 0.6 * x) / 11) - 0.5;
    }

    // Bound the same two levels as the ground test in floor, once for the whole window
    // including its east and south controls. Leave reads across raster seams to findLake.
    private double bound(FluvialReader r, StoredForm.Tile tile, int x, int z) {
        int slot = (x / WINDOW) & (bounds.length - 1);
        Bound b = bounds[slot];
        if (b != null && b.x == x && b.z == z) return b.level;
        bounds[slot] = null;
        if (b == null) b = new Bound();
        b.x = x;
        b.z = z;
        b.level = lakeBound(r, tile, x, z);
        if (b.level != Double.POSITIVE_INFINITY) {
            if (plan != null) plan.visitIndexed(x - radius, z - radius, x + WINDOW + radius, z + WINDOW + radius, b);
            ChannelVectors v = r.v;
            int pad = Math.max(0, radius - (int) (r.rp.waterSearch + r.rp.minBankBlocks + 1));
            int first = Math.max(0, (int) Math.floor((x - v.indexOriginX - pad) / ChannelVectors.INDEX_CELL));
            int last = Math.min(v.cellsX - 1, (int) Math.floor((x + WINDOW - v.indexOriginX + pad) / ChannelVectors.INDEX_CELL));
            int start = Math.max(0, (int) Math.floor((z - v.indexOriginZ - pad) / ChannelVectors.INDEX_CELL));
            int end = Math.min(v.cellsZ - 1, (int) Math.floor((z + WINDOW - v.indexOriginZ + pad) / ChannelVectors.INDEX_CELL));
            nextScan();
            for (int j = start; first <= last && j <= end; j++) {
                int row = j * v.cellsX;
                for (int k = v.cellStart[row + first]; k < v.cellStart[row + last + 1]; k++) {
                    int q = v.cellSegment[k];
                    if (skip(r, q)) continue;
                    int head = v.start[r.streamOf(q)], low = q;
                    // carry can select the chord crossing the upstream limit, then
                    // locate can still look a further LEAD back from that chord's start.
                    while (low > head && r.arcAt[low] >= r.arcAt[q] - CARRY) low--;
                    double limit = r.arcAt[low] - LEAD;
                    while (low > head && r.arcAt[low] >= limit) low--;
                    for (int p = low; p <= q; p++) b.level = Math.max(b.level, v.water[p]);
                }
            }
        }
        bounds[slot] = b;
        return b.level;
    }

    private double lakeBound(FluvialReader r, StoredForm.Tile tile, int x, int z) {
        if (r.v.lakeCount == 0) return Double.NEGATIVE_INFINITY;
        double reach = (radius + STEP) * r.invSpacing + 0.5;
        int x0 = tile.tx * StoredForm.TILE, z0 = tile.tz * StoredForm.TILE;
        int first = (int) Math.ceil((x - r.h.originX) * r.invSpacing - reach) - x0;
        int last = (int) Math.floor((x + WINDOW - r.h.originX) * r.invSpacing + reach) - x0;
        int start = (int) Math.ceil((z - r.h.originZ) * r.invSpacing - reach) - z0;
        int end = (int) Math.floor((z + WINDOW - r.h.originZ) * r.invSpacing + reach) - z0;
        if (first < 0 || last >= StoredForm.TILE || start < 0 || end >= StoredForm.TILE) return Double.POSITIVE_INFINITY;
        double level = Double.NEGATIVE_INFINITY;
        if (tile.lake != null) for (int j = start; j <= end; j++) {
            int row = (j + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
            for (int i = first; i <= last; i++) {
                int lake = tile.lake[row + i];
                if (lake > 0 && (tile.flags[row + i] & StoredForm.LAKE) != 0) level = Math.max(level, r.v.lakeLevel[lake - 1]);
            }
        }
        return level;
    }

    // No node beyond the six by six window can be closer than two and a half spacings
    // from the shore. Keep its winner. Only the more distant fringe needs the corner cache.
    private void lake(FluvialReader r, StoredForm.Tile tile, BlockSample out, int x, int z) {
        double assured = 2.5 * r.h.spacing;
        if (out.benchLakeGap < assured || assured >= radius && !Double.isNaN(out.benchLakeGap)) return;
        if (!(out.benchLakeGap < radius)) {
            out.benchLakeGap = radius;
            out.benchLake = -1;
        }
        nearerLake(r, tile, out, x, z, a);
        nearerLake(r, tile, out, x, z, b);
        nearerLake(r, tile, out, x, z, c);
        nearerLake(r, tile, out, x, z, d);
    }

    private void nearerLake(FluvialReader r, StoredForm.Tile tile, BlockSample out, int x, int z, Corner p) {
        if (p.lake == UNSEEN) findLake(r, tile, p);
        if (p.lake < 0) return;
        double gap = lakeGap(r, p, x, z);
        if (gap < out.benchLakeGap) {
            out.benchLakeGap = gap;
            out.benchLake = p.lake;
        }
    }

    private static double lakeGap(FluvialReader r, Corner p, int x, int z) {
        double dx = x - p.lakeX, dz = z - p.lakeZ;
        return Math.max(0, Math.sqrt(dx * dx + dz * dz) - 0.5 * r.h.spacing);
    }

    private void findLake(FluvialReader r, StoredForm.Tile t, Corner p) {
        StoredForm.Header h = r.h;
        double u = (p.x - h.originX) * r.invSpacing, v = (p.z - h.originZ) * r.invSpacing;
        double radius = (this.radius + STEP) * r.invSpacing + 0.5;
        int left = Math.max(0, (int) Math.ceil(u - radius)), right = Math.min(h.width - 1, (int) (u + radius));
        int top = Math.max(0, (int) Math.ceil(v - radius)), bottom = Math.min(h.height - 1, (int) (v + radius));
        int size = StoredForm.TILE;
        int lake = -1;
        double lakeX = 0, lakeZ = 0;
        double best = radius * radius;
        for (int tz = top / size; tz <= bottom / size; tz++) {
            for (int tx = left / size; tx <= right / size; tx++) {
                var owner = t.tx == tx && t.tz == tz ? t : r.tiles.tile(tx, tz);
                if (owner == null || owner.lake == null) continue;
                int x0 = tx * size, z0 = tz * size;
                for (int j = Math.max(top, z0); j <= Math.min(bottom, z0 + size - 1); j++) {
                    int row = (j - z0 + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO - x0;
                    for (int i = Math.max(left, x0); i <= Math.min(right, x0 + size - 1); i++) {
                        if ((owner.flags[row + i] & StoredForm.LAKE) == 0 || owner.lake[row + i] == 0) continue;
                        double d2 = (u - i) * (u - i) + (v - j) * (v - j);
                        if (d2 >= best) continue;
                        best = d2;
                        lake = owner.lake[row + i] - 1;
                        lakeX = h.originX + i * h.spacing;
                        lakeZ = h.originZ + j * h.spacing;
                    }
                }
            }
        }
        p.lakeX = lakeX;
        p.lakeZ = lakeZ;
        p.lake = lake;
    }

    private static double mix(double a, double b, double c, double d, double u, double v) {
        double left = a + u * (b - a);
        return left + v * (c + u * (d - c) - left);
    }

    private double surface(double top, double ground, double base, double width, double gap) {
        if (gap >= radius) return ground;
        // Only the part above the incoming terrain spends the stored fill allowance.
        double fill = radius == REACH ? 0 : Math.max(0, Math.min(top, ceiling) - Math.max(base, ground));
        double height = ground + (fill > 0 ? skirt(fill, width, gap) : 0);
        if (gap >= REACH || ground >= base) return height;
        double shoulder = top + 0.35 * Planform.smooth((gap - BENCH) / width);
        double cut = Math.min(base, shoulder) - ground;
        if (cut <= 0) return height;
        // Reserve the full inner bench even where a deep incision reaches below the raw hillside.
        double grade = 0.93 - Math.min(0.2, fill / (39 + 2 * (width - 8)));
        double run = Math.min(REACH - BENCH, Math.max(width, 1 + cut / grade));
        return height + taper(cut, run, Math.max(0, gap - BENCH));
    }

    static double skirt(double height, double width, double gap) {
        // Ease both ends for one block. The linear part loses at most one in five,
        // including when the full run cannot accommodate the whole depression.
        double rise = Math.min(height, (SKIRT - 1) * 0.2);
        double run = Math.min(SKIRT, Math.max(5 * rise + 1, 40 + 2 * (width - 8)));
        return taper(rise, run, Math.max(0, gap - BENCH));
    }

    private static double taper(double rise, double run, double d) {
        if (d >= run) return 0;
        double remaining = run - d;
        double fall = d < 1 ? 0.5 * d * d : remaining < 1 ? run - 1 - 0.5 * remaining * remaining : d - 0.5;
        return rise * (1 - fall / (run - 1));
    }

    private int x, z, nearest;
    private double distance, parameter, creek;
    // Consecutive index cells usually repeat a whole run of chords. A collision only
    // costs another projection. Never drop a chord on the strength of its slot alone.
    private final long[] seen = new long[128];
    private int stamp;

    // The projection at a control is independent of the tile and the read order. The index already
    // includes the width of the channel and the bank search. Visit the fringe only for a farther slope.
    private Corner corner(FluvialReader r, StoredForm.Tile tile, int x, int z) {
        int slot = Math.floorMod(x / STEP, stride) + ((z / STEP) & 1) * stride;
        Corner point = corners[slot];
        if (point != null && point.x == x && point.z == z) return point;
        corners[slot] = null;
        if (point == null) point = new Corner();
        locate(r, point, x, z, r.rp.gradedFills);
        if (r.rp.gradedFills) meet(r, tile, point);
        return corners[slot] = point;
    }

    private void locate(FluvialReader r, Corner point, int x, int z, boolean others) {
        point.x = this.x = x;
        point.z = this.z = z;
        point.lake = UNSEEN;
        nearest = -1;
        distance = creekGap = radius;
        streams = wet = 0;
        listed = others;
        creek = creekLevel = Double.NEGATIVE_INFINITY;
        nextScan();
        ChannelVectors v = r.v;
        int cell = ChannelVectors.INDEX_CELL;
        int reach = (int) (r.rp.waterSearch + r.rp.minBankBlocks + 1);
        int middle = ColumnComposer.channelCell(v, x, z);
        if (middle >= 0) project(r, middle, others);
        double range = others && distance >= SHORE ? Math.min(distance < REACH ? REACH : radius, distance + WITHIN) : distance;
        int pad = Math.max(0, (int) Math.ceil(range) - reach);
        int first = Math.max(0, (int) Math.floor((x - v.indexOriginX - pad) / cell));
        int last = Math.min(v.cellsX - 1, (int) Math.floor((x - v.indexOriginX + pad) / cell));
        int start = Math.max(0, (int) Math.floor((z - v.indexOriginZ - pad) / cell));
        int end = Math.min(v.cellsZ - 1, (int) Math.floor((z - v.indexOriginZ + pad) / cell));
        for (int j = start; j <= end; j++) {
            for (int i = first; i <= last; i++) {
                int index = i + j * v.cellsX;
                if (index != middle) project(r, index, others);
            }
        }
        if (plan != null) rills();
        point.distance = Math.max(0, distance);
        point.river = -1;
        point.upstream = point.level = creek;
        if (nearest >= 0) {
            point.river = r.streamOf(nearest);
            point.arc = r.arcAt[nearest] + parameter * (r.arcAt[nearest + 1] - r.arcAt[nearest]);
            point.level = r.sectionLevel(nearest, parameter);
            int q = carry(r, point);
            while (q > v.start[point.river] && r.arcAt[q] >= point.arc - LEAD) q--;
            point.upstream = v.water[q];
        }
    }

    // On the inside of a bend the closest chord can jump downstream by many treads.
    // Keep the incoming shelf while its own normal still crosses this flank. A projection
    // clamped to an endpoint would carry high water down the valley into the next pool.
    private int carry(FluvialReader r, Corner point) {
        if (distance <= 8) return nearest;
        int first = r.v.start[point.river], chosen = nearest;
        double limit = point.arc - Math.min(CARRY, distance + 8);
        ChannelVectors v = r.v;
        for (int q = nearest - 1; q >= first && r.arcAt[q + 1] >= limit; q--) {
            if (v.water[q] <= point.level) continue;
            double ax = v.x[q + 1] - (double) v.x[q], az = v.z[q + 1] - (double) v.z[q];
            double px = x - (double) v.x[q], pz = z - (double) v.z[q];
            double length = ax * ax + az * az, dot = px * ax + pz * az;
            if (dot < 0 || dot > length || !(length > 0)) continue;
            double t = dot / length;
            double range = distance + Math.max(STEP, 0.5 * distance)
                + RiverSection.halfWidth(RiverSection.width(v, q, t), r.rp.minHalfWidth);
            if (px * px + pz * pz - dot * t > range * range) continue;
            point.arc = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]);
            point.level = r.sectionLevel(q, t);
            chosen = q;
        }
        return chosen;
    }

    private void nextScan() {
        if (++stamp == 0) {
            java.util.Arrays.fill(seen, 0);
            stamp++;
        }
    }

    private boolean skip(FluvialReader r, int q) {
        int slot = q & (seen.length - 1);
        long tag = (long) stamp << 32 | q;
        if (seen[slot] == tag) return true;
        seen[slot] = tag;
        return r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE;
    }

    private void project(FluvialReader r, int cell, boolean others) {
        ChannelVectors v = r.v;
        for (int i = v.cellStart[cell], stop = v.cellStart[cell + 1]; i < stop; i++) {
            int q = v.cellSegment[i];
            if (skip(r, q)) continue;
            double dx = x - (double) v.x[q], dz = z - (double) v.z[q];
            double ax = (double) v.x[q + 1] - v.x[q], az = (double) v.z[q + 1] - v.z[q];
            double length = ax * ax + az * az;
            if (!(length > 0)) continue;
            double t = ColumnComposer.projectionT(dx, dz, ax, az, length);
            dx -= ax * t;
            dz -= az * t;
            double half = RiverSection.halfWidth(RiverSection.width(v, q, t), r.rp.minHalfWidth);
            double gap = Math.sqrt(dx * dx + dz * dz) - half;
            if (gap < distance || gap == distance && q < nearest) {
                distance = gap;
                nearest = q;
                parameter = t;
            }
            if (others && gap < radius) keep(r, q, t, gap);
        }
    }

    private void keep(FluvialReader r, int q, double t, double gap) {
        int s = r.streamOf(q), slot = 0;
        while (slot < streams && r.streamOf(chord[slot]) != s) slot++;
        if (slot == STREAMS) {
            slot = 0;
            for (int i = 1; i < STREAMS; i++) if (chordGap[i] > chordGap[slot]) slot = i;
        } else if (slot == streams) {
            chordGap[streams++] = radius;
        }
        if (gap > chordGap[slot] || gap == chordGap[slot] && q > chord[slot]) return;
        chord[slot] = q;
        chordAt[slot] = t;
        chordGap[slot] = gap;
    }

    private void rills() {
        int u = x & -128, v = z & -128;
        if (!rillRow || rillX != u || rillZ != v) {
            nearRill = plan.mayWet(u - radius, v - radius, u + 127 + radius, v + 127 + radius);
            rillX = u;
            rillZ = v;
            rillRow = true;
        }
        if (nearRill) plan.visitIndexed(x - radius, z - radius, x + radius, z + radius, this);
    }

    @Override public void accept(RillPlan source, int index) {
        if (!source.wetAt(index)) return;
        int dx = x - source.xAt(index), dz = z - source.zAt(index), water = source.waterAt(index);
        double gap = Math.sqrt(dx * dx + dz * dz);
        if (listed) {
            if (3 * wet == course.length) course = java.util.Arrays.copyOf(course, 2 * course.length);
            course[3 * wet] = dx;
            course[3 * wet + 1] = dz;
            course[3 * wet++ + 2] = water;
        }
        if (gap < creekGap) {
            creekGap = gap;
            creekX = dx;
            creekZ = dz;
            creekLevel = water;
        }
        if (gap < distance) {
            distance = gap;
            nearest = -1;
            creek = water;
        }
    }
}
