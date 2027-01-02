package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A dry reach can outlast the desert. Only the wet end of a tributary supplies a new source. */
final class DryRivers {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
    private static final byte LOSES_WATER = 1, INFLOW = 2, WET_END = 4;
    private static final double SILL_BLOCKS = 4, SILL_RISE = 1;
    private static final double POOL_LENGTH = 4, LEAST_WIDTH = 3;
    private static final int BETWEEN_POOLS = 100;

    static final class Reach {
        final int river, first;
        final boolean dry, lastPool;
        int last, id;
        Reach next;

        Reach(int river, int first, boolean dry, boolean lastPool) {
            this.river = river;
            this.first = first;
            this.dry = dry;
            this.lastPool = lastPool;
        }

        Reach at(int vertex) {
            Reach here = this;
            while (here.next != null && here.last <= vertex) here = here.next;
            return here;
        }
    }

    record Pool(Reach bed, float x0, float z0, float x1, float z1, float level, float width, boolean terminal) {}

    final ChannelVectors v;
    final double[] arc;
    final Reach[] heads;
    final List<Pool> pools = new ArrayList<>();
    private final StoredForm form;
    private final double minHalfWidth;
    private final byte[] change;
    private final int[] joins;
    int active, dry;
    private int lastPools, returned;

    private DryRivers(StoredForm form, int size) {
        this.form = form;
        v = form.vectors;
        minHalfWidth = form.header.read.minHalfWidth;
        arc = new double[v.start[size]];
        change = new byte[arc.length];
        heads = new Reach[size];
        joins = new int[size];
    }

    /** Keep the dense station nearest the start of a wadi, even on a long straight chord. */
    static void pin(List<ChannelNetwork.Stream> streams, int[] start, ChannelVectors.VertexBits pins) {
        for (int s = 0; s < streams.size(); s++) {
            var river = streams.get(s);
            var kinds = river.kinds;
            if (kinds == null) continue;
            for (int k = 1; k < kinds.pieces(); k++) {
                if (!wadi(kinds.pieceType(k)) || wadi(kinds.pieceType(k - 1))) continue;
                double at = kinds.pieceParam(k);
                int q = ChannelNetwork.atOrBefore(river.param, at);
                if (q + 1 < river.param.length && at - river.param[q] > river.param[q + 1] - at) q++;
                pins.set(start[s] + q);
            }
        }
    }

    static boolean wadi(byte type) { return (type & 127) == RiverTypes.WADI; }

    static StoredForm lay(StoredForm form, List<ChannelNetwork.Stream> streams, SolveControl control) {
        var v = form.vectors;
        var types = v.table.types;
        int starts = 0;
        for (byte type : types.type()) if (wadi(type)) starts++;
        if (v.hasDryRivers()) return form;
        if (starts == 0) {
            if (METRICS) System.err.println("RTF_DRY_RIVERS dryReaches=0 lastPools=0 lonePools=0 wetReturns=0");
            return form;
        }
        var lease = control.riverLease();
        // A start and a tributary can each add at most one cut. No column of the lattice is held here.
        long groups = Math.ceilDiv(v.table.rows() * (long) RiverTable.ROW_BLOCKS, BETWEEN_POOLS);
        long work = 2048 + 9L * v.start[streams.size()] + 288L * v.streamCount + 256L * starts + 96L * groups;
        lease.reserveRequired(RiverTable.PART, work);
        try {
            var plan = new DryRivers(form, streams.size());
            plan.trace(streams, control);
            if (plan.dry == 0) {
                if (METRICS) plan.report(v);
                return form;
            }
            long packing = DryRiversPack.scratch(plan);
            lease.reserveRequired(RiverTable.PART, packing);
            work += packing;
            var result = new DryRiversPack(plan).pack(form, control);
            long retained = result.vectors.table.bytes();
            lease.allocated(RiverTable.PART, retained);
            work -= retained;
            lease.retire(RiverTable.PART, v.table.bytes());
            if (METRICS) plan.report(result.vectors);
            return result;
        } finally {
            lease.releaseReserved(RiverTable.PART, work);
        }
    }

    private void trace(List<ChannelNetwork.Stream> streams, SolveControl control) {
        var pending = new int[heads.length];
        var order = new int[heads.length];
        int count = 0;
        for (int s = 0; s < heads.length; s++) {
            survey(s);
            if (streams.get(s).forkStation < 0 && v.receiving[s] >= 0) pending[v.receiving[s]]++;
        }
        for (int s = 0; s < heads.length; s++) {
            if (pending[s] == 0 && streams.get(s).forkStation < 0) order[count++] = s;
        }
        for (int i = 0; i < count; i++) {
            control.check();
            int s = order[i], receiver = v.receiving[s];
            boolean wet = trace(s, false);
            if (receiver < 0) continue;
            int last = v.start[s + 1] - 1;
            int join = joins[s] = closest(receiver, v.x[last], v.z[last]);
            if (wet && v.x[join] == v.x[last] && v.z[join] == v.z[last]) {
                change[join] |= INFLOW;
                change[last] |= WET_END;
            }
            if (--pending[receiver] == 0) order[count++] = receiver;
        }
        // A branch takes its water from the fork. Its return is not a new tributary.
        for (int s = 0; s < heads.length; s++) {
            if (heads[s] != null) continue;
            int parent = v.receiving[s];
            if (streams.get(s).forkStation < 0 || parent < 0 || heads[parent] == null) {
                throw new IllegalArgumentException("dry river network at " + s);
            }
            int first = v.start[s], last = v.start[s + 1] - 1;
            int fork = closest(parent, v.x[first], v.z[first]);
            joins[s] = closest(parent, v.x[last], v.z[last]);
            trace(s, heads[parent].at(fork).dry);
        }
        int wetId = 0, dryId = active;
        for (var head : heads) {
            for (var part = head; part != null; part = part.next) {
                part.id = part.dry ? dryId++ : wetId++;
                if (part.dry) pools(part);
            }
        }
    }

    private void survey(int s) {
        int first = v.start[s], last = v.start[s + 1] - 1;
        for (int q = first + 1; q <= last; q++) {
            double dx = (double) v.x[q] - v.x[q - 1], dz = (double) v.z[q] - v.z[q - 1];
            arc[q] = arc[q - 1] + Math.sqrt(dx * dx + dz * dz);
        }
        if (last <= first) return;
        var types = v.table.types;
        int start = v.table.start[s], end = v.table.start[s + 1], q = first;
        for (int k = types.pieceAt(start); k < types.type().length && types.firstRow()[k] < end; k++) {
            if (!wadi(types.type()[k]) || types.firstRow()[k] > start && wadi(types.type()[k - 1])) continue;
            double at = (types.firstRow()[k] - start) * (double) RiverTable.ROW_BLOCKS;
            while (q + 1 < last && arc[q] + arc[q + 1] < 2 * at) q++;
            change[q] |= LOSES_WATER;
        }
    }

    private boolean trace(int s, boolean dryAtFork) {
        int first = v.start[s], last = v.start[s + 1] - 1;
        Reach part = null;
        boolean empty = dryAtFork;
        for (int q = first; q < last; q++) {
            if ((change[q] & LOSES_WATER) != 0) empty = true;
            if ((change[q] & INFLOW) != 0) empty = false;
            if (part != null && empty == part.dry) continue;
            int cut = empty && part != null ? poolStart(part.first, q, last) : q;
            var next = new Reach(s, cut, empty, empty && part != null);
            if (empty) dry++;
            else active++;
            if (part == null) heads[s] = next;
            else {
                if (!empty) returned++;
                part.last = cut;
                part.next = next;
            }
            part = next;
        }
        if (part == null) {
            heads[s] = part = new Reach(s, first, false, false);
            active++;
        }
        part.last = last;
        return !part.dry || (change[last] & INFLOW) != 0;
    }

    int closest(int s, float x, float z) {
        int best = v.start[s];
        double distance = Double.POSITIVE_INFINITY;
        for (int q = best; q < v.start[s + 1]; q++) {
            double dx = (double) v.x[q] - x, dz = (double) v.z[q] - z;
            double square = dx * dx + dz * dz;
            if (square < distance) {
                distance = square;
                best = q;
                if (distance == 0) break;
            }
        }
        return best;
    }

    int receiver(Reach part) {
        if (part.next != null) return part.next.id;
        int target = v.receiving[part.river];
        return target < 0 ? -1 : heads[target].at(joins[part.river]).id;
    }

    // The upstream cap cannot shrink. Move it only when no full dry section fits beyond it.
    private int poolStart(int wetStart, int loss, int last) {
        int join = loss + 1;
        while (join <= last && (change[join] & INFLOW) == 0) join++;
        if (join > last) return loss;
        while (loss > wetStart + 1 && (change[loss - 1] & INFLOW) == 0
            && poolRoom(loss, join) < poolRadius(loss)) loss--;
        return loss;
    }

    private double poolRadius(int first) {
        return RiverSection.halfWidth(Math.max(LEAST_WIDTH, v.width[first]), minHalfWidth);
    }

    // Water stops strictly inside its radius. On an axis the last whole coordinate outside the cap is dry.
    private double poolRoom(int first, int join) {
        double dx = (double) v.x[join] - v.x[first], dz = (double) v.z[join] - v.z[first];
        double radius = RiverSection.halfWidth(v.width[join], minHalfWidth);
        double room;
        if (dx != 0 && dz != 0) room = Math.sqrt(dx * dx + dz * dz) - radius - 1;
        else {
            double from = dx == 0 ? v.z[first] : v.x[first];
            if (dx + dz < 0) from = -from;
            room = Math.floor(from + Math.abs(dx + dz) - radius) - from;
        }
        double cap = poolRadius(first);
        room = Math.min(room, cap + POOL_LENGTH);
        while (room >= cap && inflowAcross(first, join, room)) {
            if (room == cap) return 0;
            room = Math.max(cap, room - 1);
        }
        return room;
    }

    // A slanting tributary can wet one bank several blocks before it reaches the centre.
    private boolean inflowAcross(int first, int join, double room) {
        double at = arc[first] + room;
        int q = first;
        while (q + 1 < join && arc[q + 1] < at) q++;
        double t = (at - arc[q]) / (arc[q + 1] - arc[q]);
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double cx = v.x[q] + t * dx, cz = v.z[q] + t * dz;
        double length = Math.sqrt(dx * dx + dz * dz);
        double half = RiverSection.halfWidth(RiverSection.width(v, q, t), minHalfWidth);
        double rx = half * Math.abs(dz) / length + 1, rz = half * Math.abs(dx) / length + 1;
        for (int z = (int) Math.ceil(cz - rz); z <= cz + rz; z++) {
            for (int x = (int) Math.ceil(cx - rx); x <= cx + rx; x++) {
                double along = (x - cx) * dx + (z - cz) * dz;
                if (along < 0 || along >= length) continue;
                if (Math.abs((x - cx) * dz - (z - cz) * dx) >= half * length) continue;
                if (inflowAt(join, x, z)) return true;
            }
        }
        return false;
    }

    private boolean inflowAt(int join, int x, int z) {
        int cell = ColumnComposer.channelCell(v, x, z);
        if (cell < 0) return false;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k], s = v.streamOf(q);
            if (s >= heads.length || joins[s] != join || (change[v.start[s + 1] - 1] & WET_END) == 0 || heads[s].at(q).dry) continue;
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            double t = ColumnComposer.projectionT(x - (double) v.x[q], z - (double) v.z[q], dx, dz, dx * dx + dz * dz);
            double px = v.x[q] + t * dx - x, pz = v.z[q] + t * dz - z;
            if (Math.sqrt(px * px + pz * pz) / RiverSection.halfWidth(RiverSection.width(v, q, t), minHalfWidth) < 1) return true;
        }
        return false;
    }

    private void pools(Reach part) {
        int first = part.first, last = part.last;
        if (part.lastPool) {
            double to = Math.min(arc[last], arc[first] + POOL_LENGTH);
            float width = Math.max((float) LEAST_WIDTH, v.width[first]);
            if ((change[last] & INFLOW) != 0) {
                double room = poolRoom(first, last);
                // Keep one block of still water beyond the active line when its full width will not fit.
                width = (float) Math.min(width, Math.max(LEAST_WIDTH, 2 * (room - 1)));
                double length = Math.max(0, room - RiverSection.halfWidth(width, minHalfWidth));
                to = Math.min(to, arc[first] + length);
            }
            addPool(part, arc[first], to, v.water[first], width, true);
            lastPools++;
        }
        int start = v.table.start[part.river], end = v.table.start[part.river + 1];
        double next = arc[first] + Math.max(24, 2 * v.width[first]);
        int q = first;
        for (int row = start + (int) Math.ceil(next / RiverTable.ROW_BLOCKS); row < end; row++) {
            double at = (row - start) * (double) RiverTable.ROW_BLOCKS;
            if (at + Math.max(24, 2 * v.width[last]) >= arc[last]) break;
            if (at < next || v.table.reach[row] != ColumnClass.PLACE_POOL
                || !wadi(v.table.types.type()[v.table.types.pieceAt(row)])) continue;
            while (q + 1 < last && arc[q + 1] <= at) q++;
            if (v.water[q] - v.water[q + 1] > 0.02 * (arc[q + 1] - arc[q])) continue;
            // The line runs at the height of the fill there, and its floor lies deeper. A pool at the line would stand on a mound.
            if (ColumnComposer.hollowBelow(form, along(v.x, q, at), along(v.z, q, at)) >= 1) continue;
            float width = Math.clamp(0.5f * v.width[q], 2f, 4f);
            addPool(part, at, at + 2, v.water[q + 1] - 1, width, false);
            next = at + BETWEEN_POOLS;
        }
    }

    private void addPool(Reach part, double from, double to, float level, float width, boolean terminal) {
        int q = part.first;
        while (q + 1 < part.last && arc[q + 1] <= from) q++;
        float x = along(v.x, q, from), z = along(v.z, q, from);
        while (q + 1 < part.last && arc[q + 1] < to) q++;
        pools.add(new Pool(part, x, z, along(v.x, q, to), along(v.z, q, to), level, width, terminal));
    }

    private float along(float[] values, int q, double at) {
        double span = arc[q + 1] - arc[q];
        double share = span > 0 ? (at - arc[q]) / span : 0;
        return (float) (values[q] + share * ((double) values[q + 1] - values[q]));
    }

    static double sillEnd(FluvialReader reader, int first) {
        double radius = RiverSection.halfWidth(Math.max(LEAST_WIDTH, reader.v.width[first]), reader.rp.minHalfWidth);
        return POOL_LENGTH + radius + SILL_BLOCKS;
    }

    /** This runs only on an already dry column. The first step extends one sill beyond the pool's round cap. */
    static double bed(FluvialReader reader, int q, double t, int x, int z, double ground, BlockSample out) {
        var v = reader.v;
        int s = reader.streamOf(q), row = v.table.start[s];
        if (v.table.reach[row] != ColumnClass.PLACE_STEP && v.table.reach[row] != ColumnClass.PLACE_DRY_BED) return ground;
        int nearest = (int) Math.round(RiverSection.row(v, reader.arcAt, s, q, t));
        out.columnClass = ColumnClass.of(ColumnClass.GRAIN_GRAVEL_SAND, ColumnClass.PLACE_DRY_BED, ColumnClass.BAND_NONE,
            (v.table.grain[nearest] & 255) >> RiverTable.GRAIN_STRENGTH_SHIFT);
        if (v.table.reach[row] != ColumnClass.PLACE_STEP) return ground;
        int first = v.start[s];
        double[] arc = reader.arcAt;
        double along = arc[q] - arc[first] + t * (arc[q + 1] - arc[q]);
        double crest = v.water[first] + SILL_RISE;
        double beyond = along - sillEnd(reader, first);
        if (beyond > 0) {
            if (!reader.rp.softWaters || beyond >= EndPools.RUNOUT || ground >= crest) return ground;
            double half = RiverSection.halfWidth(v.width[first], reader.rp.minHalfWidth);
            crest = EndPools.runout(v, first, q, t, x, z, half, beyond, crest, ground);
            if (crest <= ground) return ground;
        }
        out.bankFloor = Math.max(out.bankFloor, crest);
        if (crest > ground) out.absolute = true;
        return Math.max(ground, crest);
    }

    static boolean remapsOutlets(ChannelVectors v, RiverDeltas.Rivers original) {
        return original != null && v.readerCache != null && v.readerCache.source != null;
    }

    /** Keep the original candidates, including a dry river whose sediment still reaches the sea. */
    static RiverDeltas.Rivers outlets(ChannelVectors v, RiverDeltas.Rivers original) {
        if (!remapsOutlets(v, original)) return original;
        int count = v.readerCache.source.length;
        var rivers = new RiverDeltas.Rivers(new int[count], new double[count], new double[count], new double[count], new double[count]);
        Arrays.fill(rivers.outlet(), -1);
        for (int s = 0; s < count; s++) {
            if (v.end[s] != ChannelVectors.END_OCEAN) continue;
            int source = v.sourceStream(s);
            rivers.outlet()[s] = original.outlet()[source];
            rivers.discharge()[s] = original.discharge()[source];
            rivers.sediment()[s] = original.sediment()[source];
            rivers.width()[s] = original.width()[source];
            rivers.depth()[s] = original.depth()[source];
        }
        return rivers;
    }

    /** Valley stations use dense geometry, with the original reach and node numbers even after a dry gap. */
    static ChannelNetwork activeNetwork(ChannelNetwork network, ChannelVectors v) {
        if (v.readerCache == null || v.readerCache.source == null) return network;
        var active = ChannelNetwork.loopGeometry(network.params);
        active.reaches.addAll(network.reaches);
        for (int s = 0; s < v.streamCount && v.kind[s] == ChannelVectors.KIND_ACTIVE; s++) {
            var river = network.streams.get(v.sourceStream(s));
            int first = station(river, 0, v, v.start[s]);
            int last = station(river, first, v, v.start[s + 1] - 1) + 1;
            if (first == 0 && last == river.x.length) active.streams.add(river);
            else {
                var part = new ChannelNetwork.Stream();
                part.nodes = river.nodes;
                part.reaches = river.reaches;
                part.endNode = river.endNode;
                part.phaseLinks = river.phaseLinks;
                part.x = Arrays.copyOfRange(river.x, first, last);
                part.z = Arrays.copyOfRange(river.z, first, last);
                part.water = Arrays.copyOfRange(river.water, first, last);
                part.bed = Arrays.copyOfRange(river.bed, first, last);
                part.width = Arrays.copyOfRange(river.width, first, last);
                part.param = Arrays.copyOfRange(river.param, first, last);
                active.streams.add(part);
            }
        }
        return active;
    }

    private static int station(ChannelNetwork.Stream river, int from, ChannelVectors v, int q) {
        for (int i = from; i < river.x.length; i++) {
            if ((float) river.x[i] == v.x[q] && (float) river.z[i] == v.z[q] && (float) river.width[i] == v.width[q]) return i;
        }
        throw new IllegalStateException("dry reach outside its original line at vertex " + q);
    }

    private void report(ChannelVectors packed) {
        String example = "";
        double longest = -1;
        for (int i = 0; i < pools.size(); i++) {
            var pool = pools.get(i);
            var bed = pool.bed();
            double length = arc[bed.last] - arc[bed.first];
            if (!pool.terminal() || length <= longest) continue;
            longest = length;
            example = " lastPool=(" + Math.round(pool.x1()) + "," + Math.round(pool.z1()) + ") stream="
                + (packed.streamCount - pools.size() + i) + " dryStream=" + bed.id + " source=" + bed.river
                + " dryBlocks=" + Math.round(length);
        }
        if (lastPools == 0) {
            for (var head : heads) {
                for (var bed = head; bed != null; bed = bed.next) {
                    if (!bed.dry || arc[bed.last] - arc[bed.first] <= longest) continue;
                    longest = arc[bed.last] - arc[bed.first];
                    int q = (bed.first + bed.last) >>> 1;
                    example = " dryBed=(" + Math.round(v.x[q]) + "," + Math.round(v.z[q]) + ") dryStream=" + bed.id
                        + " source=" + bed.river + " dryBlocks=" + Math.round(longest);
                }
            }
        }
        System.err.println("RTF_DRY_RIVERS dryReaches=" + dry + " lastPools=" + lastPools + " lonePools=" + (pools.size() - lastPools)
            + " wetReturns=" + returned + example);
    }
}
