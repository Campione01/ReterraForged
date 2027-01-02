package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import it.unimi.dsi.fastutil.ints.IntArrays;

/** Submerged fans and outlet sills of active rivers. Positions and grades come from the stored lines. */
public final class LakeEnds {
    private static final double MIN_WIDTH_BLOCKS = 12.0;
    private static final double GRADE_LENGTH_BLOCKS = 160.0;
    private static final double MAX_GRADE = 0.002;
    private static final double MIN_AREA_WIDTHS_SQUARED = 20.0;

    private LakeEnds() {}

    // A submerged shoal split the cross-section and also limited the stored depth
    // to fit the narrower arm. Use the intact sections either side of the whole
    // shoal, stopping at the riffles that bound this pool.
    static double poolBed(FluvialReader r, int q, double t, double at, double across, BlockSample out) {
        int place = ColumnClass.place(out.columnClass);
        if (!r.rp.lakeEnds || place != ColumnClass.PLACE_POOL && place != ColumnClass.PLACE_BAR
            && place != ColumnClass.PLACE_BED) return out.bed;
        var v = r.v;
        var table = v.table;
        int s = out.stream;
        int i = (int) at, j = Math.min(i + 1, table.start[s + 1] - 1);
        if ((table.islandTop[i] | table.islandTop[j]) == 0 || island(table, i) || island(table, j)) return out.bed;
        int first = table.start[s], last = table.start[s + 1] - 1;
        int a = i, b = j;
        while (a > first && submerged(table, a)) a--;
        while (b < last && submerged(table, b)) b++;
        if (a == b || !pool(table, a, b, first, last)) return out.bed;
        double f = (at - a) / (b - a);
        double half = RiverSection.halfWidth(out.channelWidth, r.rp.minHalfWidth);
        double left = RiverSection.edge(table, s, at, half, -half, false);
        double right = RiverSection.edge(table, s, at, half, half, true);
        if (across <= left || across >= right) return out.bed;
        double offset = half * RiverTable.DEEP_AT_SHARE * (table.deepAt[a] + f * (table.deepAt[b] - table.deepAt[a]));
        double radius = (right - left) * 0.5;
        double depth = RiverSection.depth(v, q, t) + RiverTable.FINE_BLOCKS * (table.deepBy[a] + f * (table.deepBy[b] - table.deepBy[a]));
        depth = Math.clamp(depth, 1, radius + 1);
        double margin = Math.max(Math.max(1.5, radius * 0.25), Math.min(0.65 * radius, 0.75 * (depth - 1)));
        double line = radius <= margin ? (left + right) * 0.5 : Math.clamp(offset, left + margin, right - margin);
        double span = across < line ? line - left : right - line;
        double shoulder = span > 1 ? Planform.smooth((Math.abs(across - line) - 1) / (span - 1)) : 1;
        double edge = Math.clamp(r.rp.edgeDepth, 1, depth);
        if (place == ColumnClass.PLACE_BAR) {
            out.columnClass = ColumnClass.of(ColumnClass.grain(out.columnClass), table.reach[(int) Math.round(at)],
                ColumnClass.BAND_NONE, ColumnClass.strength(out.columnClass));
        }
        return out.water - depth + (depth - edge) * shoulder;
    }

    private static boolean island(RiverTable table, int row) {
        return table.islandHalf[row] != 0 || table.island2Half != null && table.island2Half[row] != 0;
    }

    private static boolean submerged(RiverTable table, int row) {
        return table.islandTop[row] != 0 && !island(table, row)
            && (table.reach[row] == ColumnClass.PLACE_POOL || table.reach[row] == ColumnClass.PLACE_BED);
    }

    private static boolean pool(RiverTable table, int a, int b, int first, int last) {
        for (int row = a; row <= b; row++) if (table.reach[row] == ColumnClass.PLACE_POOL) return true;
        while (a > first && table.reach[a] == ColumnClass.PLACE_BED) a--;
        while (b < last && table.reach[b] == ColumnClass.PLACE_BED) b++;
        return table.reach[a] == ColumnClass.PLACE_POOL || table.reach[b] == ColumnClass.PLACE_POOL;
    }

    private static double upstream(FluvialReader r, int q, double t, int last) {
        return r.arcAt[last] - (r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]));
    }

    // A reader's raster decides this, not the vector cache shared across rasters.
    // Do not fetch any lake tiles while a deferred reader is being constructed.
    static boolean drowned(FluvialReader r, int s) {
        var v = r.v;
        if (!r.rp.lakeEnds || v.lakeCount == 0 || v.end[s] != ChannelVectors.END_LAKE || v.receiving[s] >= 0
            || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return false;
        var slots = r.shorePatches;
        var slot = slots == null ? null : slots[s & (slots.length - 1)];
        int tag = slot == null ? 0 : slot.lakeLink;
        if (Math.abs(tag) == s + 1) return tag > 0;
        // A river starting on land can have its last several widths in the lake.
        // Both pins must belong to lake water in the same block.
        int first = v.start[s], last = v.start[s + 1] - 1;
        double top = Math.floor(v.water[last]);
        boolean covered = Math.floor(v.water[first]) == top && lakeAtLevel(r, first, top) && lakeAtLevel(r, last, top);
        if (slot != null) slot.lakeLink = covered ? s + 1 : -s - 1;
        return covered;
    }

    private static boolean lakeAtLevel(FluvialReader r, int vertex, double top) {
        int col = Math.round(r.v.x[vertex]), row = Math.round(r.v.z[vertex]);
        var shore = r.shoreAt(col, row);
        if (shore != null) return Math.floor(shore.level()) == top;
        int lake = r.latticeLakeAt(col, row);
        return lake >= 0 && Math.floor(r.v.lakeLevel[lake]) == top;
    }

    // The river and its overlap on the lake side share the same rising bed. A cap
    // has zero remaining length, so even its centre takes the receiving floor.
    static double arrival(FluvialReader r, int q, double t, double radius2, double level,
                          double bed, double floor, int x, int z, BlockSample channel) {
        if (!r.rp.lakeEnds) return bed;
        if (LakeOutline.on(r.rp)) return LakeInflow.river(r, q, t, radius2, level, bed, floor, x, z, channel);
        var v = r.v;
        int s = r.streamOf(q);
        if (v.end[s] != ChannelVectors.END_LAKE || v.receiving[s] >= 0
            || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return bed;
        int last = v.start[s + 1] - 1;
        double width = Math.max(2 * r.rp.minHalfWidth, v.width[last]);
        double distance = upstream(r, q, t, last) / width;
        if (distance >= 1.75 || channel != null && ColumnClass.sill(channel.columnClass)) return bed;
        if (drowned(r, s)) return Double.isFinite(floor) ? Math.min(level - r.rp.edgeDepth, floor) : bed;
        double transition = Planform.smooth((1.75 - distance) / 0.75);
        double axis = Math.max(0, 1 - radius2);
        double shelf = level - Math.max(1, r.rp.edgeDepth);
        if (Double.isFinite(floor)) shelf = Math.min(shelf, floor);
        double upstreamBed = level - 1 - (Math.max(1, RiverSection.depth(v, q, t)) - 1) * axis * axis;
        double target = shelf + (upstreamBed - shelf) * Planform.smooth(distance);
        if (channel != null && distance <= 1 && ColumnClass.place(channel.columnClass) == ColumnClass.PLACE_POOL) {
            channel.columnClass = ColumnClass.of(ColumnClass.grain(channel.columnClass), ColumnClass.PLACE_BED,
                ColumnClass.BAND_NONE, ColumnClass.strength(channel.columnClass));
        }
        return bed + (target - bed) * transition;
    }

    static double opening(FluvialReader r, int x, int z, int lake, BlockSample probe) {
        if (!Double.isFinite(ChannelBanks.channelWater(r, x, z, probe, true))) return 0;
        var v = r.v;
        int q = probe.waterSegment;
        if (q < 0) return 0;
        int s = r.streamOf(q), last = v.start[s + 1] - 1;
        if (v.end[s] != ChannelVectors.END_LAKE || v.receiving[s] >= 0 || v.water[last] != v.lakeLevel[lake]
            || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return 0;
        double width = v.width[last];
        double run = upstream(r, q, probe.waterParameter, last);
        if (run >= 1.75 * width || r.latticeLakeAt(Math.round(v.x[last]), Math.round(v.z[last])) != lake
            || drowned(r, s)) return 0;
        return width * 0.4 * Planform.smooth(1.75 - run / width);
    }

    // A sill can extend beyond the bank index. Keep both ends by level and resolve their
    // lake against the reader's own raster only where the end can change a column.
    static int[] index(ChannelVectors v) {
        int count = collect(v, null);
        if (count == 0) return null;
        int[] ends = new int[count];
        collect(v, ends);
        IntArrays.quickSort(ends, (a, b) -> {
            int order = Float.compare(v.water[a], v.water[b]);
            return order == 0 ? Integer.compare(a, b) : order;
        });
        return ends;
    }

    static long bytes(ChannelVectors v) {
        int count = collect(v, null);
        return count == 0 ? 0 : AdaptiveLeaves.arrayBytes((long) Integer.BYTES * count);
    }

    private static int collect(ChannelVectors v, int[] ends) {
        if (v.lakeCount == 0) return 0;
        int count = 0;
        for (int s = 0; s < v.streamCount; s++) {
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
            int first = v.start[s], last = v.start[s + 1] - 1;
            if (last <= first) continue;
            if (v.table != null && v.table.reach[v.table.start[s]] == ColumnClass.PLACE_ROCK) {
                if (ends != null) ends[count] = first;
                count++;
            }
            if (v.end[s] != ChannelVectors.END_LAKE || v.receiving[s] >= 0
                || v.width[last] < MIN_WIDTH_BLOCKS || !gentle(v, first, last)) continue;
            if (ends != null) ends[count] = last;
            count++;
        }
        return count;
    }

    private static boolean gentle(ChannelVectors v, int first, int last) {
        double length = 0.0, rise = 0.0;
        for (int q = last; q > first && length < GRADE_LENGTH_BLOCKS; q--) {
            double dx = (double) v.x[q] - v.x[q - 1], dz = (double) v.z[q] - v.z[q - 1];
            double span = Math.sqrt(dx * dx + dz * dz);
            if (span == 0.0) continue;
            double used = Math.min(span, GRADE_LENGTH_BLOCKS - length);
            rise += (v.water[q - 1] - (double) v.water[q]) * (used / span);
            length += used;
        }
        return length > 0 && rise >= 0 && rise <= MAX_GRADE * length;
    }

    private static boolean room(StoredForm.Header h, ChannelVectors v, int lake, double width) {
        return v.lakeNodes[lake] * h.spacing * h.spacing >= MIN_AREA_WIDTHS_SQUARED * width * width;
    }

    static int firstAtLevel(FluvialReader r, double level) {
        int[] ends = r.derived().lakeEnds();
        if (ends == null) return -1;
        int lo = 0, hi = ends.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (r.v.water[ends[mid]] < level) lo = mid + 1;
            else hi = mid;
        }
        return lo < ends.length && r.v.water[ends[lo]] == level ? lo : -1;
    }

    // The fan and the full sill toe have their own grades. Ease the open
    // shelf in over the following bank instead of moving either contact.
    static double shelfRoom(FluvialReader r, int x, int z, double level) {
        int first = firstAtLevel(r, level);
        if (first < 0) return 1;
        int[] ends = r.derived().lakeEnds();
        var v = r.v;
        double gap = 10;
        for (int k = first; k < ends.length && v.water[ends[k]] == level; k++) {
            int q = ends[k];
            double radius = q == v.start[r.streamOf(q)] ? v.width[q] / LakeOutletSill.THROAT + 24 : 5 * v.width[q];
            double dx = x - (double) v.x[q], dz = z - (double) v.z[q];
            double d2 = dx * dx + dz * dz;
            if (d2 <= radius * radius) return 0;
            if (d2 < (radius + gap) * (radius + gap)) gap = Math.sqrt(d2) - radius;
        }
        return Planform.smooth(gap / 10);
    }

    static double deltaBed(FluvialReader r, StoredForm.Tile tile, int x, int z, int lake, double level, double bed,
                           int first, LakeBasin basin) {
        int[] ends = r.derived().lakeEnds();
        ChannelVectors v = r.v;
        if (!room(r.h, v, lake, MIN_WIDTH_BLOCKS)) return bed;
        for (int i = first; i < ends.length && v.water[ends[i]] == level; i++) {
            int last = ends[i];
            if (last == v.start[r.streamOf(last)]) continue;
            double width = v.width[last];
            double dx = x - (double) v.x[last], dz = z - (double) v.z[last];
            if (dx * dx + dz * dz > 25 * width * width || !room(r.h, v, lake, width)) continue;
            if (drowned(r, r.streamOf(last))) continue;
            int before = last - 1;
            while (v.x[before] == v.x[last] && v.z[before] == v.z[last]) before--;
            double ax = (double) v.x[last] - v.x[before], az = (double) v.z[last] - v.z[before];
            double scale = 1.0 / (width * Math.sqrt(ax * ax + az * az));
            double along = (dx * ax + dz * az) * scale;
            double across = (dz * ax - dx * az) * scale;
            int seed = 739 * Math.round(v.x[last]) + 1973 * Math.round(v.z[last]);
            double shaped = LakeFan.bed(along, across, width, level, bed, x, z, seed, basin);
            if (shaped != bed && LakeColumns.lakeAt(r, Math.round(v.x[last]), Math.round(v.z[last]), tile) == lake) {
                return shaped;
            }
            if (basin != null) basin.fanCover = 0;
        }
        return bed;
    }

    /** Only the current raster tile, including the apron used by the distance calculation. */
    static int margin(FluvialReader r, int x, int z) {
        double u = (x - r.h.originX) * r.invSpacing, v = (z - r.h.originZ) * r.invSpacing;
        int i = (int) Math.floor(u), j = (int) Math.floor(v);
        if (i < 0 || j < 0 || i >= r.h.width || j >= r.h.height) return 0;
        var tile = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
        if (tile == null || tile.lake == null) return 0;
        int first = (j % StoredForm.TILE) * StoredForm.EDGE + i % StoredForm.TILE;
        double fu = u - i + StoredForm.APRON_LO, fv = v - j + StoredForm.APRON_LO;
        int nearest = -1;
        double best = Double.POSITIVE_INFINITY;
        for (int b = 0; b < 6; b++) {
            int row = first + b * StoredForm.EDGE;
            for (int a = 0; a < 6; a++) {
                if (tile.lake[row + a] == 0 || (tile.flags[row + a] & StoredForm.LAKE) == 0) continue;
                double d = (a - fu) * (a - fu) + (b - fv) * (b - fv);
                if (d < best) {
                    nearest = row + a;
                    best = d;
                }
            }
        }
        if (nearest < 0) return 0;
        return margin(r, tile, nearest, fu - (nearest - first) % StoredForm.EDGE, fv - (nearest - first) / StoredForm.EDGE,
            Math.max(0, Math.sqrt(best) - 0.5) * r.h.spacing);
    }

    private static int margin(FluvialReader r, StoredForm.Tile t, int node, double dx, double dz, double distance) {
        int id = t.lake[node] - 1;
        if (id < 0 || !Float.isFinite(r.v.lakeLevel[id]) || distance > LakeMargin.MAX_REACH) return 0;
        double level = r.v.lakeLevel[id];
        int row = StoredForm.EDGE;
        int column = node % row, line = node / row;
        boolean eastWest = Math.abs(dx) >= Math.abs(dz);
        // A point close to a straight shore can be farther along it from the nearest node
        // than across it. Prefer the axis that actually leaves this lake.
        if (column > 0 && line > 0 && column + 1 < row && line + 1 < row) {
            boolean acrossX = dx != 0 && t.lake[node + (dx < 0 ? -1 : 1)] != id + 1;
            boolean acrossZ = dz != 0 && t.lake[node + (dz < 0 ? -row : row)] != id + 1;
            if (acrossX != acrossZ) eastWest = acrossX;
        }
        int out = eastWest ? (dx < 0 ? -1 : 1) : (dz < 0 ? -row : row);
        int across = eastWest ? row : 1;
        double span = Math.sqrt(r.v.lakeNodes[id]) * r.h.spacing;
        // Even the smallest pond can fit inside one patch. Leave a break on one bearing.
        if (span < LakeMargin.POND && ((eastWest ? 0 : 2) + (out < 0 ? 1 : 0)) == (id & 3)) return 0;
        int axis = eastWest ? 4 : 0;
        boolean deep = false, steep = false;
        // Stay inside the apron even when the nearest wet corner lies at its very edge.
        if (column > 0 && line > 0 && column + 1 < row && line + 1 < row) {
            double rise = ShoreCurve.corner(t, node + out, id, level, r.rp.floorShore);
            steep = rise >= 0.28 * r.h.spacing;
            int back = node - out;
            deep = span >= LakeMargin.POND && t.lake[back] == id + 1
                && t.lake[back - across] == id + 1 && t.lake[back + across] == id + 1
                && ShoreCurve.corner(t, back, id, level, r.rp.floorShore) < -2;
        }
        boolean outlet = false, inlet = false;
        int first = firstAtLevel(r, level);
        if (first >= 0) {
            int[] ends = r.derived().lakeEnds();
            for (int i = first; i < ends.length && r.v.water[ends[i]] == level; i++) {
                int q = ends[i];
                double x = (r.v.x[q] - r.h.originX) * r.invSpacing - (t.tx * StoredForm.TILE - StoredForm.APRON_LO);
                double z = (r.v.z[q] - r.h.originZ) * r.invSpacing - (t.tz * StoredForm.TILE - StoredForm.APRON_LO);
                int a = (int) Math.round(x), b = (int) Math.round(z);
                if (a >= 0 && b >= 0 && a < row && b < row && t.lake[b * row + a] != id + 1) continue;
                if (r.v.start[r.streamOf(q)] == q) {
                    outlet = true;
                } else {
                    x = (column + dx - x) * r.h.spacing;
                    z = (line + dz - z) * r.h.spacing;
                    inlet |= x * x + z * z <= 9 * r.v.width[q] * r.v.width[q] && !drowned(r, r.streamOf(q));
                }
            }
        }
        // The nearest node can lie several blocks inside the lake. Start the beach at the
        // interpolated waterline, with one width along each normal through that crossing.
        if (steep || deep && !inlet) {
            int uphill = outlet ? 0 : LakeMargin.seepHint(id, axis, distance);
            double along = eastWest ? dx : dz, offset = eastWest ? dz : dx;
            int side = offset < 0 ? -across : across;
            if (column <= 0 || column + 1 >= row || line <= 0 || line + 1 >= row || Math.abs(offset) > 1) return uphill;
            double inner = edge(t, node, side, Math.abs(offset), id, level, r.rp.floorShore);
            double outer = edge(t, node + out, side, Math.abs(offset), id, level, r.rp.floorShore);
            if (inner >= 0 || outer < 0) return uphill;
            double crossing = -inner / (outer - inner);
            distance = (Math.abs(along) - crossing) * r.h.spacing;
            if (distance < 0 || distance >= 5) return uphill;
            double shoreX = r.h.originX + (t.tx * StoredForm.TILE - StoredForm.APRON_LO + column
                + (eastWest ? Math.copySign(crossing, dx) : dx)) * r.h.spacing;
            double shoreZ = r.h.originZ + (t.tz * StoredForm.TILE - StoredForm.APRON_LO + line
                + (eastWest ? dz : Math.copySign(crossing, dz))) * r.h.spacing;
            double beach = ValueNoise.at(id + 1479, shoreX / 14, shoreZ / 14);
            if (beach < 0.43 || distance >= LakeMargin.beachWidth(beach)) return uphill;
            return LakeMargin.encode(id, axis, distance, steep, true, !outlet);
        }
        return LakeMargin.encode(id, axis, distance, false, false, !outlet);
    }

    private static double edge(StoredForm.Tile t, int node, int side, double offset, int lake, double level, boolean floor) {
        return ShoreCurve.corner(t, node, lake, level, floor) * (1 - offset)
            + ShoreCurve.corner(t, node + side, lake, level, floor) * offset;
    }

    private static double smooth(double t) {
        double a = Math.clamp(t, 0.0, 1.0);
        return a * a * (3 - 2 * a);
    }

    // Follow the same level crossings as lakeWet along the two grid axes. Two spacings in
    // each direction fit inside the tile apron, so shelves need neither a raster nor a search.
    static double shelf(FluvialReader r, StoredForm.Tile tile, int e, double u, double v, int lake, double level, double bed) {
        double top = level - Math.max(1.0, r.rp.edgeDepth);
        if (bed >= top) return bed;
        int row = StoredForm.EDGE;
        boolean planed = r.rp.floorShore;
        double a = ShoreCurve.corner(tile, e, lake, level, planed);
        double b = ShoreCurve.corner(tile, e + 1, lake, level, planed);
        double c = ShoreCurve.corner(tile, e + row, lake, level, planed);
        double d = ShoreCurve.corner(tile, e + row + 1, lake, level, planed);
        double north = a * (1 - u) + b * u, south = c * (1 - u) + d * u;
        double west = a * (1 - v) + c * v, east = b * (1 - v) + d * v;
        double g = north * (1 - v) + south * v;
        double spacing = r.h.spacing;
        double open = Math.clamp((Math.sqrt(r.v.lakeNodes[lake]) * spacing - 64) / 256, 0.0, 1.0);
        double share = shore(tile, lake, level, e, 1, -row, u, v, g, north, spacing, open, planed);
        if (share < 1) share = Math.max(share, shore(tile, lake, level, e + row, 1, row, u, 1 - v, g, south, spacing, open, planed));
        if (share < 1) share = Math.max(share, shore(tile, lake, level, e, row, -1, v, u, g, west, spacing, open, planed));
        if (share < 1) share = Math.max(share, shore(tile, lake, level, e + 1, row, 1, v, 1 - u, g, east, spacing, open, planed));
        return share >= 1 ? top : bed + share * (top - bed);
    }

    private static double shore(StoredForm.Tile tile, int lake, double level, int at, int across, int step,
                                double fraction, double distance, double g, double next, double spacing, double open, boolean planed) {
        double span = distance;
        while (next < 0.0) {
            if (distance >= 2.0) return 0;
            g = next;
            at += step;
            next = ShoreCurve.corner(tile, at, lake, level, planed) * (1 - fraction)
                + ShoreCurve.corner(tile, at + across, lake, level, planed) * fraction;
            distance += 1.0;
            span = 1.0;
        }
        double blocks = (distance - span * next / (next - g)) * spacing;
        double steep = smooth((next / spacing - 0.06) / 0.03);
        double width = Math.min(2.0 * spacing, (16 - 7 * open) * (1 - steep) + (5 - 2 * open) * steep);
        return 1 - smooth(2 * blocks / width - 1);
    }

    /** Solve diagnostics for a completed in-memory form. The location is the widest admitted inlet, in blocks. */
    public static void report(StoredForm form) {
        var h = form.header;
        if (!h.read.lakeEnds) return;
        var v = form.vectors;
        var tiles = form.source();
        int count = 0, best = -1, id = -1, second = -1;
        int[] ends = index(v);
        if (ends != null) for (int last : ends) {
            if (last == v.start[v.streamOf(last)]) continue;
            int lake = LakeColumns.lakeAt(h, v, tiles, 1.0 / h.spacing, Math.round(v.x[last]), Math.round(v.z[last]), null);
            if (lake < 0 || v.water[last] != v.lakeLevel[lake] || !room(h, v, lake, v.width[last])) continue;
            count++;
            if (best < 0 || v.width[last] > v.width[best]) {
                second = best;
                best = last;
                id = lake;
            } else if (second < 0 || v.width[last] > v.width[second]) second = last;
        }
        System.err.println("lakeDeltas=" + count + (best < 0 ? "" : " x=" + Math.round(v.x[best]) + " z=" + Math.round(v.z[best])
            + " width=" + v.width[best] + " lake=" + id + " level=" + v.lakeLevel[id])
            + (second < 0 ? "" : " second=" + Math.round(v.x[second]) + "," + Math.round(v.z[second]) + " width=" + v.width[second]));
    }
}
