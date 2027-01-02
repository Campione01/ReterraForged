package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.DryRivers.Reach;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable.Column;

/** One stable partition for the lines, their parents, row directory and cell index. */
final class DryRiversPack {
    private final DryRivers plan;
    private final ChannelVectors v;
    private final Reach[] reaches;
    private final int[] start, source, order, receiving, parent;
    private final float[] x, z, water, depth, width, shoulder, age;
    private final byte[] kind, end;
    private final int oldStart, poolStart;

    static long scratch(DryRivers plan) {
        var v = plan.v;
        int splits = plan.active + plan.dry - plan.heads.length;
        int pools = plan.pools.size();
        // The same chords, plus one old-channel chord per pool. A cut can add two rows at its caps.
        long bytes = 4096 + 128L * (v.streamCount + splits + pools) + 24L * (v.x.length + (long) splits + 2L * pools)
            + 4L * (v.cellStart.length + (long) v.cellSegment.length) + v.table.bytes() + 96L * (splits + pools);
        for (var pool : plan.pools) {
            long cells = 2 + (long) Math.ceil((2 * ChannelVectors.OLD_SHORE + pool.width() + 8) / ChannelVectors.INDEX_CELL);
            bytes += 4 * cells * cells;
        }
        return bytes;
    }

    DryRiversPack(DryRivers plan) {
        this.plan = plan;
        v = plan.v;
        oldStart = Math.addExact(plan.active, plan.dry);
        poolStart = Math.addExact(oldStart, v.streamCount - plan.heads.length);
        int count = Math.addExact(poolStart, plan.pools.size());
        reaches = new Reach[oldStart];
        for (var head : plan.heads) {
            for (var part = head; part != null; part = part.next) reaches[part.id] = part;
        }
        start = new int[Math.addExact(count, 1)];
        source = new int[oldStart];
        order = new int[count];
        receiving = new int[count];
        parent = new int[count];
        age = new float[count];
        kind = new byte[count];
        end = new byte[count];
        for (int s = 0; s < count; s++) {
            int vertices;
            if (s < oldStart) {
                var part = reaches[s];
                source[s] = part.river;
                vertices = part.last - part.first + 1;
            } else if (s < poolStart) {
                int original = original(s);
                vertices = v.start[original + 1] - v.start[original];
            } else vertices = 2;
            start[s + 1] = Math.addExact(start[s], vertices);
        }
        int size = start[count];
        x = new float[size];
        z = new float[size];
        water = new float[size];
        depth = new float[size];
        width = new float[size];
        shoulder = v.shoulder == null ? null : new float[size];
        if (shoulder != null) Arrays.fill(shoulder, Float.NaN);
    }

    StoredForm pack(StoredForm form, SolveControl control) {
        for (int s = 0; s < oldStart; s++) river(reaches[s]);
        for (int s = oldStart; s < poolStart; s++) relict(s);
        for (int s = poolStart; s < order.length; s++) pool(s);
        control.check();
        int[] rows = RiverTable.rowStarts(start, x, z);
        int pieces = project(rows, null, null, null, null);
        byte[][] columns = new byte[v.table.columns().length][rows[order.length]];
        int[] firstRow = new int[pieces];
        byte[] types = new byte[pieces], strength = new byte[pieces];
        project(rows, columns, firstRow, types, strength);
        var table = RiverTable.of(start, x, z, columns, firstRow, types, strength);
        control.check();
        var result = ChannelVectors.index(form.header.read, start, x, z, water, depth, width, order, receiving, end,
            kind, parent, age, v.lakeLevel, v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, shoulder, true, source, table);
        return form.withTableVectors(result.withDeltas(v.deltas));
    }

    private void copy(int s, int first) {
        int to = start[s], n = start[s + 1] - to;
        System.arraycopy(v.x, first, x, to, n);
        System.arraycopy(v.z, first, z, to, n);
        System.arraycopy(v.water, first, water, to, n);
        System.arraycopy(v.depth, first, depth, to, n);
        System.arraycopy(v.width, first, width, to, n);
        if (shoulder != null) System.arraycopy(v.shoulder, first, shoulder, to, n);
    }

    private void river(Reach part) {
        int s = part.id;
        copy(s, part.first);
        order[s] = v.order[part.river];
        receiving[s] = plan.receiver(part);
        end[s] = part.next == null ? v.end[part.river] : ChannelVectors.END_JOIN;
        parent[s] = -1;
        if (part.dry) {
            kind[s] = ChannelVectors.KIND_DRY_RIVER;
            // An active river can leave the partition as a join without a receiver. A dry reach ends there.
            if (end[s] == ChannelVectors.END_JOIN && receiving[s] < 0) end[s] = ChannelVectors.END_CLOSED;
            for (int i = start[s]; i < start[s + 1]; i++) depth[i] = Math.clamp(depth[i], 1f, 3f);
        }
    }

    private int original(int s) { return s < oldStart ? source[s] : plan.heads.length + (s - oldStart); }

    private void relict(int s) {
        int from = original(s);
        copy(s, v.start[from]);
        order[s] = v.order[from];
        kind[s] = v.kind[from];
        age[s] = v.age[from];
        boolean open = kind[s] == ChannelVectors.KIND_OPEN_BRANCH;
        int at = open ? start[s + 1] - 1 : (start[s] + start[s + 1]) >>> 1;
        int old = v.parent[from];
        var owner = plan.heads[old];
        if (owner.next != null) owner = owner.at(plan.closest(old, x[at], z[at]));
        parent[s] = owner.id;
        if (open && owner.dry) {
            kind[s] = ChannelVectors.KIND_PALEOCHANNEL;
            open = false;
        }
        receiving[s] = open ? parent[s] : -1;
        end[s] = open ? ChannelVectors.END_JOIN : ChannelVectors.END_CLOSED;
    }

    private void pool(int s) {
        var pool = plan.pools.get(s - poolStart);
        int first = start[s];
        parent[s] = pool.bed().id;
        order[s] = order[parent[s]];
        kind[s] = ChannelVectors.KIND_OXBOW;
        receiving[s] = -1;
        end[s] = ChannelVectors.END_CLOSED;
        x[first] = pool.x0();
        z[first] = pool.z0();
        x[first + 1] = pool.x1();
        z[first + 1] = pool.z1();
        water[first] = water[first + 1] = pool.level();
        width[first] = width[first + 1] = pool.width();
        depth[first] = depth[first + 1] = pool.terminal() ? 2f : 1.5f;
    }

    /** The last interval of both the old and the split line can be shorter than four blocks. */
    private int project(int[] rows, byte[][] columns, int[] firstRow, byte[] types, byte[] strength) {
        int pieces = 0;
        var old = v.table;
        int[] boundaries = old.types.firstRow();
        for (int s = 0; s < order.length; s++) {
            int begin = rows[s], stop = rows[s + 1];
            if (begin == stop) continue;
            if (s >= poolStart) {
                if (columns != null) {
                    firstRow[pieces] = begin;
                    types[pieces] = RiverTypes.WADI;
                    strength[pieces] = (byte) 255;
                    for (int row = begin; row < stop; row++) {
                        columns[Column.REACH.ordinal()][row] = ColumnClass.PLACE_POOL;
                        columns[Column.GRAIN.ordinal()][row] = ColumnClass.GRAIN_MUD;
                        banks(columns, row);
                    }
                }
                pieces++;
                continue;
            }
            int river = original(s);
            int first = old.start[river], last = old.start[river + 1] - 1;
            var part = s < oldStart ? reaches[s] : null;
            boolean split = part != null && (part.first != v.start[river] || part.last + 1 != v.start[river + 1]);
            double offset = split ? plan.arc[part.first] : 0;
            double length = split ? plan.arc[v.start[river + 1] - 1] : 0;
            int previous = -1, piece = old.types.pieceAt(first);
            for (int row = begin; row < stop; row++) {
                int from = first + row - begin;
                if (split) {
                    double at = row + 1 == stop ? plan.arc[part.last] : offset + (row - begin) * (double) RiverTable.ROW_BLOCKS;
                    from = (int) Math.round(RiverSection.row(first, last, at, length));
                }
                while (piece + 1 < boundaries.length && boundaries[piece + 1] <= from) piece++;
                if (piece != previous) {
                    if (columns != null) {
                        firstRow[pieces] = row;
                        byte type = old.types.type()[piece];
                        if (part != null && part.dry) type = (byte) ((type & RiverTypes.GORGE) | RiverTypes.WADI);
                        else if (part != null && DryRivers.wadi(type)) type = (byte) ((type & RiverTypes.GORGE) | RiverTypes.DESERT_GUEST);
                        types[pieces] = type;
                        strength[pieces] = old.types.strength()[piece];
                    }
                    previous = piece;
                    pieces++;
                }
                if (columns == null) continue;
                for (int i = 0; i < columns.length; i++) columns[i][row] = old.columns()[i][from];
                if (part == null) continue;
                if (part.dry) {
                    columns[Column.REACH.ordinal()][row] = (byte) (part.lastPool && row == begin
                        ? ColumnClass.PLACE_STEP : ColumnClass.PLACE_DRY_BED);
                    columns[Column.GRAIN.ordinal()][row] = (byte) ((old.grain[from] & ~7) | ColumnClass.GRAIN_GRAVEL_SAND);
                } else if (part.next != null && row + 2 >= stop) {
                    columns[Column.REACH.ordinal()][row] = ColumnClass.PLACE_POOL;
                    columns[Column.ISLAND_HALF.ordinal()][row] = 0;
                    if (old.island2Half != null) columns[Column.ISLAND2_HALF.ordinal()][row] = 0;
                    columns[Column.BAR_LEFT.ordinal()][row] = columns[Column.BAR_RIGHT.ordinal()][row] = 0;
                    banks(columns, row);
                } else if (old.reach[from] == ColumnClass.PLACE_DRY_BED) {
                    columns[Column.REACH.ordinal()][row] = ColumnClass.PLACE_BED;
                }
            }
        }
        return pieces;
    }

    private static void banks(byte[][] columns, int row) {
        byte rise = (byte) (RiverSection.PLAIN_BANK_BLOCKS / RiverTable.FINE_BLOCKS);
        columns[Column.BANK_LEFT.ordinal()][row] = columns[Column.BANK_RIGHT.ordinal()][row] = rise;
    }
}
