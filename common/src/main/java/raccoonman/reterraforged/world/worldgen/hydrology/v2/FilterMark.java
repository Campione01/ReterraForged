package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/**
 * Classification at the input of the height filters. The sample carries ownership, landform, lock,
 * cut, channel width and the level and identity of standing water. Placement supplies the heights.
 */
public final class FilterMark {
    private FilterMark() {}

    public static void read(FluvialReader r, int x, int z, double base, BlockSample out) {
        read(r, x, z, base, out, null, 0);
    }

    static void read(FluvialReader r, int x, int z, double base, BlockSample out, TileChannels tile, int index) {
        ColumnComposer.sample(r, x, z, base, out, false, null, true, true, true, ColumnComposer.ShoreRead.MARK,
            null, null, tile, index, Divide.NONE);
        r.applyDeltas(x, z, base, out, true);
    }

    /** Placement has either the original mark or a way to recover it at a joined tip. */
    @FunctionalInterface
    public interface Divides {
        Divide at(int x, int z, double level);
    }

    public enum Divide implements Divides {
        NONE, DRY, WET;

        @Override public Divide at(int x, int z, double level) { return this; }

        public static Divide on(double base, double level) { return base > level ? DRY : WET; }
    }

    static boolean needsIncoming(FluvialReader r, int x, int z) {
        return r.rp.gradedFills && r.rp.lakeEnds && !r.hasBaseOverride(x, z) && r.shoreAt(x, z) == null;
    }

    /** Whether the new dry cut can reach the survey ground. A raster cut is checked after sampling.
     * An open shore can retreat inside the line, so a negative distance alone does not rule it out. */
    public static boolean lakeBank(FluvialReader r, int x, int z, double base, BlockSample out) {
        if (!r.rp.iceShores || !LakeOutline.on(r.rp) || r.v.lakeCount == 0) return false;
        LakeOutline line = LakeOutline.line(r, null, x, z, out);
        return line != null && line.canCut(base) && r.shoreAt(x, z) == null;
    }

    /** The same candidate set as placement, before a mark can return early on a lake or channel core. */
    public static boolean lakePlacement(FluvialReader r, int x, int z, BlockSample out) {
        if (!r.rp.gradedFills || r.v.lakeCount == 0) return false;
        if (r.shoreAt(x, z) != null) return true;
        int i = (int) Math.floor((x - r.h.originX) * r.invSpacing);
        int j = (int) Math.floor((z - r.h.originZ) * r.invSpacing);
        if (i < 0 || j < 0 || i >= r.h.width || j >= r.h.height) return false;
        StoredForm.Tile tile = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
        if (tile == null || tile.lake == null) return false;
        if (LakeOutline.on(r.rp)) return LakeOutline.line(r, tile, x, z, out) != null;
        int first = (j % StoredForm.TILE + StoredForm.APRON_LO - 1) * StoredForm.EDGE
            + i % StoredForm.TILE + StoredForm.APRON_LO - 1;
        return LakeBasin.near(r, tile, first, RasterStencil.footprintFlags(tile.flags, first, out));
    }

    /**
     * Decide open shores and thin divides on the incoming terrain. Surveyed columns already have a fixed base.
     *
     * @param out as {@link #read} left it at the same column
     */
    public static Divide divide(FluvialReader r, int x, int z, double base, RillPlan rills, BlockSample out) {
        if (LakeOutline.on(r.rp)) {
            if (!out.shoreNear || !needsIncoming(r, x, z)) return Divide.NONE;
            LakeOutline line = LakeOutline.at(r, null, x, z, rills, out);
            if (line == null) return Divide.NONE;
            if (!line.guarded) return line.divide(base);
            // A mark that was made before its brooks were known leaves no shape.
            if (!line.beyond() && (out.shape & ColumnComposer.LAKE_NEAR) == 0) return Divide.NONE;
        } else if ((out.shape & ColumnComposer.LAKE_NEAR) == 0 || !needsIncoming(r, x, z)) return Divide.NONE;
        int i = (int) Math.floor((x - r.h.originX) * r.invSpacing);
        int j = (int) Math.floor((z - r.h.originZ) * r.invSpacing);
        StoredForm.Tile tile = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
        LakeBasin.locate(r, tile, x, z, rills, out);
        int p = out.basinCell;
        out.basinCell = -1;
        // The basin has asked the outline for its own columns.
        if (out.basin.beyond(p)) return LakeOutline.at(r, tile, x, z, rills, out).word(base);
        return out.basin.divide(r, p, base);
    }

    static boolean flat(FluvialReader r, int x, int z, BlockSample out) {
        return r.v.deltas != null && DeltaColumns.flat(DeltaColumns.kind(r.v.deltas.at(x, z, out)));
    }

    // A wet core does not need even the ground stencil. An expansion must still
    // test the actual ground, and a dry bank, flat or silted loop may depend on it.
    static ChannelWindow pick(FluvialReader r, int x, int z, double base, StoredForm.Tile tile, int firstRow,
                              double u, double v, int marks, int flags, int cell, BlockSample out, TileChannels choices, int index) {
        int hollow = -1;
        boolean shaped = false;
        if (LakeOutline.on(r.rp)) {
            LakeOutline line = LakeOutline.at(r, tile, firstRow, flags, x, z, null, out);
            out.shoreNear = line != null;
            if (line != null && line.guarded && line.beyond() && line.word(base) == Divide.WET) {
                hollow = line.lake;
                shaped = line.shaped();
            }
            if (line != null && line.wet(r, x, z, base, Divide.NONE)
                    && lake(r, x, z, base, tile, firstRow, u, v, marks, flags, line.lake, out)) {
                // Kept here, before the brooks are known. A lock alone never asks for them, and the two have to agree.
                out.shapedFloor = line.shaped();
                return null;
            }
        } else if ((flags & StoredForm.LAKE) != 0) {
            // The four lake corners are the central four positive weights of the cubic stencil.
            int lake = LakeColumns.lakeWet(r, tile, firstRow + StoredForm.EDGE + 1, u, v);
            if (lake >= 0 && lake(r, x, z, base, tile, firstRow, u, v, marks, flags, lake, out)) return null;
        }
        if (cell < 0 || r.rp.sideReach <= 0 || !r.rp.softWaters) {
            if (hollow >= 0 && lake(r, x, z, base, tile, firstRow, u, v, marks, flags, hollow, out)) out.shapedFloor = shaped;
            return null;
        }
        ChannelWindow window = ChannelWindow.at(r, x, z, cell, out);
        SealVotes votes = choices != null ? window.seals(x, z) : null;
        double nd = votes == null ? window.nearestWater(r, x, z, out) : votes.vote(r, x, z, out, window);
        RiverChoice choice = ChannelWindow.edges(out).choice;
        if (choices != null) choices.keep(index, window, choice);
        if (nd >= 1) {
            if (votes != null && !window.cuts()) votes.remember(x, z, -1, 0);
            // Beside its rivers a lake fills its own hollow, where no river has the column.
            if (hollow >= 0 && lake(r, x, z, base, tile, firstRow, u, v, marks, flags, hollow, out)) out.shapedFloor = shaped;
            return window;
        }
        if (choice.expansion()) return window;
        int q = out.waterSegment;
        if (RiverEdges.active(r, q) && (r.v.deltas == null || r.v.deltas.at(x, z, out) == 0)) {
            double t = out.waterParameter;
            int s = r.streamOf(q);
            // A vote knows the section, but only the underlying ground can support a dry bank at sea.
            if (base < r.h.seaLevel && MouthFans.needsFloor(r, q, t)) return window;
            // A seal vote does not classify a moved front or an exposed sill.
            if (votes != null && (r.rp.riffleFronts || r.rp.waterfalls)) {
                int row = (int) RiverSection.row(r.v, r.arcAt, s, q, t);
                byte front = r.rp.riffleFronts ? r.fronts(s)[row] : 0;
                if (front != 0 && !Riffle.beds(r, front) || RiverSill.nearStone(r, s, q, row)) votes = null;
            }
            if (votes != null && votes.remembered(x, z)) {
                out.absolute = true;
                out.stream = s;
                if (votes.wet(x, z)) {
                    out.landform = BlockSample.CHANNEL;
                    out.water = r.effectiveLevel(q, t);
                } else {
                    out.landform = BlockSample.BANK;
                    out.waterSegment = -1;
                }
            } else {
                channel(r, x, z, base, base, q, t, nd, out);
                if (votes != null) votes.remember(x, z, out.landform == BlockSample.CHANNEL ? q : -1, t);
            }
        }
        return window;
    }

    static void channel(FluvialReader r, int x, int z, double base, double ground, int q, double t, double nd,
                        BlockSample out) {
        int stream = r.streamOf(q);
        out.stream = stream;
        out.absolute = true;
        byte kind = r.kindAt == null ? ChannelVectors.KIND_ACTIVE : r.kindAt[q];
        double level = r.effectiveLevel(q, t);
        if (r.v.table != null && kind == ChannelVectors.KIND_ACTIVE) {
            double at = RiverSection.row(r.v, r.arcAt, stream, q, t);
            double across = RiverSection.offset(r.v, q, t, x, z);
            if (!core(r, stream, q, t, at, across, x, z, out)) {
                RiverEdges edges = r.rp.softWaters ? ChannelWindow.edges(out).choice.banks(r) : null;
                if (RiverSection.classify(r, q, t, x, z, base, ground, level, nd, at, across, out, edges, true)) return;
                level = out.water;
            }
        }
        out.water = level;
        out.landform = kind == ChannelVectors.KIND_ACTIVE ? BlockSample.CHANNEL
            : kind == ChannelVectors.KIND_OXBOW ? BlockSample.OXBOW
            : kind == ChannelVectors.KIND_WETLAND ? BlockSample.WETLAND : BlockSample.OPEN_BRANCH;
        // A dry delta flat at sea stands above any submerged column it can replace.
        // A submerged apron preserves an active river. A drainage join supplies its own height.
        // Without a river table such an apron replaces the river wherever it stands above the bed itself.
        if (r.v.deltas != null) {
            out.height = Math.min(ground, r.v.table == null ? RiverSection.bed(r, q, t, level, nd * nd) : level - r.rp.edgeDepth);
        }
        if (kind != ChannelVectors.KIND_ACTIVE) {
            out.relict = stream;
            if (r.rp.riverSurface && (kind == ChannelVectors.KIND_OXBOW || kind == ChannelVectors.KIND_WETLAND)) {
                LoopSilt.place(r, x, z, base, ground, q, t, nd, out, true);
            }
        }
    }

    // No section is needed if no bar reaches this far. Allow one more face for DepositEdge,
    // three blocks for a spur and the whole jog of a brook.
    private static boolean core(FluvialReader r, int s, int q, double t, double at, double across,
                                int x, int z, BlockSample out) {
        double width = out.channelWidth;
        double jog = r.rp.softWaters ? RiverEdges.extent(r, q, width) : 0;
        double room = RiverSection.halfWidth(width, r.rp.minHalfWidth) - Math.abs(across) - jog;
        if (r.rp.softWaters && r.v.tapers != null && r.v.tapers[s] != 0
                && (RiverEdges.handover(r, q, t) || t == 1 && MouthTaper.fraction(r, s, r.arcAt[q + 1]) > 0)) return false;
        RiverTable table = r.v.table;
        int first = table.start[s], last = table.start[s + 1] - 1;
        int i = (int) at, j = Math.min(i + 1, last);
        if (RiverSill.nearStone(r, s, q, i)) return false;
        byte front = r.rp.riffleFronts ? r.fronts(s)[i] : 0;
        if (Riffle.beds(r, front)) front = 0;
        if (front != 0 && front != RiffleFront.PIN || r.v.deltas != null && r.v.deltas.at(x, z, out) != 0) return false;
        // The rock mark belongs to the head of the stream. Beyond the last possible shoulder,
        // and where the outlet has no ledge, it cannot expose this column.
        if (r.rp.lakeEnds && table.reach[first] == ColumnClass.PLACE_ROCK && r.arcAt[q] <= 4 * r.v.width[r.v.start[s]] + 3
                && (!r.rp.softWaters || LakeOutletSill.ledge(r.v, s))) return false;
        // A bend pin moves only the submerged profile. Even there the
        // sill itself can borrow a later water row, and a spur can stand dry.
        if (room <= 3 || front != 0) {
            if (!r.rp.softWaters || RiverSection.hasIslands(table, i, j)
                    || RiverSill.crest(table, i) || RiverSill.crest(table, j)) return false;
            if (jog > 0) room = ChannelWindow.edges(out).choice.banks(r).bank(across) - Math.abs(across);
            if (room > 0 && room <= 3 && RiverSection.hasLobes(table, i, j)) return false;
            return room < -1 || clear(table, at, last, room, across);
        }
        return !Double.isFinite(RiverSection.island(table, s, at, across)) && clear(table, at, last, room, across);
    }

    private static boolean clear(RiverTable table, double row, int last, double room, double across) {
        int i = (int) row, j = Math.min(i + 1, last);
        int left = across > 0 ? 0 : Math.max(table.barLeft[i] & 255, table.barLeft[j] & 255);
        int right = across < 0 ? 0 : Math.max(table.barRight[i] & 255, table.barRight[j] & 255);
        return (left | right) == 0 || room > 1 + Math.max(left, right) * RiverTable.FINE_BLOCKS;
    }

    private static boolean lake(FluvialReader r, int x, int z, double base, StoredForm.Tile tile, int firstRow, double u, double v,
                                int marks, int flags, int lake, BlockSample out) {
        double level = r.v.lakeLevel[lake];
        if (r.rp.lakeStrip > 0 && LakeColumns.lowerChannelNear(r, x, z, level, out)) return false;
        out.absolute = true;
        out.landform = BlockSample.LAKE;
        out.lake = lake;
        out.water = level;
        out.height = level - r.rp.edgeDepth;
        int first = r.rp.lakeEnds ? LakeEnds.firstAtLevel(r, level) : -1;
        if (first < 0 || !nearBar(r, x, z, level, first)) return true;
        // Only an exposed inlet bar can turn this lake column into land.
        CubicBSpline.weights(u, out.wu);
        CubicBSpline.weights(v, out.wv);
        out.hasZWeights = false;
        double floor = RasterStencil.interpolate(tile.zFinal, firstRow, out.wu, out.wv) * StoredForm.Z_QUANTUM;
        if ((marks & StoredForm.RAISED) != 0 && (flags & StoredForm.OCEAN) != 0 && base >= r.h.seaLevel) {
            floor -= RasterStencil.shoal(tile, firstRow, out.wu, out.wv) * StoredForm.DZ_QUANTUM;
        }
        floor = LakeEnds.shelf(r, tile, firstRow + StoredForm.EDGE + 1, u, v, lake, level, Math.min(floor, out.height));
        // Partial cover compares with the actual substrate, which can include
        // a second same-level inlet. Keep that comparison inside the ridge.
        double top = ColumnComposer.lakeBed(r, x, z, tile, lake, level, floor, out);
        if (top >= level) {
            out.lake = -1;
            out.water = Double.NaN;
            out.landform = BlockSample.BANK;
            out.height = top;
        }
        return true;
    }

    // LakeFan's only emergence is within .24 + .13 + .09 widths of
    // the ridge between .98 and 1.45 widths along the inlet axis.
    private static boolean nearBar(FluvialReader r, int x, int z, double level, int first) {
        ChannelVectors v = r.v;
        int[] ends = r.derived().lakeEnds();
        for (int i = first; i < ends.length && v.water[ends[i]] == level; i++) {
            int last = ends[i];
            double dx = x - (double) v.x[last], dz = z - (double) v.z[last], width = v.width[last];
            if (dx * dx + dz * dz > 25 * width * width) continue;
            int start = v.start[r.streamOf(last)], before = last - 1;
            while (before >= start && v.x[before] == v.x[last] && v.z[before] == v.z[last]) before--;
            if (before < start) continue;
            double ax = (double) v.x[last] - v.x[before], az = (double) v.z[last] - v.z[before];
            double along = (dx * ax + dz * az) / (width * Math.sqrt(ax * ax + az * az));
            if (along > .5 && along < 2) return true;
        }
        return false;
    }
}
