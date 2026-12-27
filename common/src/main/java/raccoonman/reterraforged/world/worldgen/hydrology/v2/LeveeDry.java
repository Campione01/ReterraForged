package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Loss, wet return and inheritance at forks are decided by the writer on its kept vertices. */
final class LeveeDry {
    private LeveeDry() {}

    static boolean needed(ChannelNetwork network) {
        if (!RiverPieces.TYPES.on() || !RiverPieces.MOUTHS.on()) return false;
        for (var s : network.streams) {
            if (s.kinds == null) continue;
            for (int i = 0; i < s.kinds.pieces(); i++) if (DryRivers.wadi(s.kinds.pieceType(i))) return true;
        }
        return false;
    }

    static BitSet[] segments(HydrologyInput in, ErosionState state, ChannelNetwork net) {
        var lease = in.control.riverLease();
        long work = 4096L + 8L * state.lakeCount + 4L * ChannelVectors.indexCells(in.width, in.height, in.spacing);
        for (var s : net.streams) work += bytes(in.read, s.x, s.z, s.width, false);
        for (var arm : net.relicts) work += bytes(in.read, arm.x, arm.z, arm.width, true);
        lease.reserveRequired(RiverLevees.PART, work);
        try {
            var lines = ChannelVectors.build(net, state, in.read, in.originX, in.originZ);
            var header = new StoredForm.Header(StoredForm.VERSION, in.originX, in.originZ, in.spacing, in.width, in.height,
                in.seaLevel, in.read);
            // Only the lines enter the type projection. Bed contact can change karst, never a wadi.
            var form = new StoredForm(header, new StoredForm.Tile[header.tilesX * header.tilesZ], lines);
            var split = RiverTable.lay(form, net.streams, in.control).vectors;
            try {
                var dry = new BitSet[net.streams.size()];
                if (split.kind != null) for (int k = 0; k < split.streamCount; k++) {
                    if (split.kind[k] != ChannelVectors.KIND_DRY_RIVER) continue;
                    int id = split.sourceStream(k);
                    Stream s = net.streams.get(id);
                    if (dry[id] == null) dry[id] = new BitSet(s.x.length);
                    int first = station(s, dry[id].length(), split, split.start[k]);
                    int last = station(s, first + 1, split, split.start[k + 1] - 1);
                    dry[id].set(first, last);
                }
                return dry;
            } finally {
                lease.retire(RiverTable.PART, split.table.bytes());
            }
        } finally {
            lease.releaseReserved(RiverLevees.PART, work);
        }
    }

    private static int station(Stream s, int start, ChannelVectors v, int q) {
        for (int i = start; i < s.x.length; i++) {
            if ((float) s.x[i] == v.x[q] && (float) s.z[i] == v.z[q] && (float) s.width[i] == v.width[q]) return i;
        }
        throw new IllegalStateException("Dry reach outside the graded line at " + q);
    }

    // Dense and kept columns overlap. A chord longer than the thinning limit can only be an original link.
    private static long bytes(ReadParameters read, double[] x, double[] z, double[] widths, boolean old) {
        double width = 0;
        for (double w : widths) width = Math.max(width, (float) w);
        double diameter = 2 * (old ? ChannelVectors.oldReach(read, width, false) : ChannelVectors.reach(read, width));
        long bytes = 128L + 52L * x.length;
        for (int i = 1; i < x.length; i++) {
            double dx = Math.max(ChannelVectors.THIN_MAX_LENGTH, Math.abs(x[i] - x[i - 1]));
            double dz = Math.max(ChannelVectors.THIN_MAX_LENGTH, Math.abs(z[i] - z[i - 1]));
            bytes += 4L * (1 + (long) Math.ceil((dx + diameter) / ChannelVectors.INDEX_CELL))
                * (1 + (long) Math.ceil((dz + diameter) / ChannelVectors.INDEX_CELL));
        }
        return bytes;
    }
}
