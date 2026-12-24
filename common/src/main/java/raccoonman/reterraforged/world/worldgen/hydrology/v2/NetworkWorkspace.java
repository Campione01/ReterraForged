package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/**
 * Dense columns that the network, the pack and the drainage joins need behind the last epoch, in bytes. Variable geometry,
 * history and collection storage are not in it. This is not an upper bound on a whole product or authority to guarantee an
 * island.
 */
public record NetworkWorkspace(int eligible, long selection, long scratch, long extraction,
                               long packing, long joins, long heritage) {
    public interface Owner {
        void networkWindow(NetworkWorkspace window);
    }

    static void prepare(HydrologyInput in, ErosionState state, FlowRouting flow, boolean statistics) {
        // Only the native C4 path has no Planform.Run, hence no belt reroute,
        // outlet correction packs or restoration. Typed treads skip terrace repacking.
        if (!(in.control instanceof Owner owner) || statistics || !in.network.c4Hydraulics
                || in.adaptiveEpoch == null || in.adaptiveEpoch.exactFinish() == null
                || !in.erosion.epochFlow || !in.erosion.uplift() || !in.erosion.stepSchedule.isEmpty()) return;
        int count = 0;
        // Both LatticeDrainage.canDraw and the unselected physical extraction
        // require these two predicates. No selected or routed data is mutated.
        for (int i = 0; i < flow.area.length; i++) {
            if ((i & 65535) == 0) in.control.check();
            if ((state.flags[i] & NodeFlags.FIXED) == 0 && flow.area[i] >= in.network.areaChannel) count++;
        }
        owner.networkWindow(bound(in.width, in.height, state.lakeCount, count, state.regions));
    }

    public static NetworkWorkspace bound(int width, int height, int lakes, int drawn, HeapRegions regions) {
        int n = Math.multiplyExact(width, height);
        long words = Math.ceilDiv(n, Long.SIZE);
        long selection = 5L * arrayBytes(8 * words);
        long selected = 2L * arrayBytes(8 * words);
        // The stream of a node and its place in it.
        long scratch = ChannelNetwork.actualNetworkWorkspaceBytes(n, drawn, drawn) + 2 * regions.end(4L * n);
        // R reaches and S streams are each <= D drawn nodes. Each node occurs
        // once per partition. Each reach adds a water endpoint. Array padding
        // adds at most 44 per int[] and 40 per double[].
        long columns = regions.array(n) + arrayBytes(4L * lakes) + arrayBytes(8L * drawn)
            + (16L + 96 + 88) * drawn;
        long terrace = regions.array(n) + arrayBytes(16 * words) + arrayBytes(8 * words);
        long classify = arrayBytes(8L * drawn) + 48L * drawn + arrayBytes(4L * drawn)
            + arrayBytes(4L * Long.BYTES) + 4 * arrayBytes(8L * Integer.BYTES);
        long grid = raster(width, height);
        // This path extracts one network: the join reference is also the main one,
        // belt planing reads it too, and typed treads replace the terrace classes.
        // The second set of columns and the classes stay in the bound.
        long extraction = selected + grid + 2 * columns + scratch + arrayBytes(4L * lakes)
            + regions.array(4L * n) + terrace + classify;
        // finalElevation, delta, flags, lake, rock (even if borrowed), alluvium, flags2.
        long planes = 2 * regions.array(4L * n) + regions.array(2L * n) + 4 * regions.array(n);
        // Partition diagnostics use a byte drainage column before packing.
        long packing = selected + columns + terrace + regions.array(n) + planes + 2 * grid;
        // sharing and withJoins may replace tile shells but retain the arrays.
        long joins = columns + terrace + 2 * grid + 2 * directory(width, height);
        long heritage = regions.array(4L * n) + regions.array(n);
        return new NetworkWorkspace(drawn, selection, scratch, extraction, packing, joins, heritage);
    }

    private static long tiles(int width, int height) {
        return (long) Math.ceilDiv(width, StoredForm.TILE) * Math.ceilDiv(height, StoredForm.TILE);
    }

    private static long directory(int width, int height) {
        long tiles = tiles(width, height);
        return arrayBytes(8 * tiles) + 128 * tiles;
    }

    /** The tiles of one stored form. */
    static long raster(int width, int height) {
        long cells = (long) StoredForm.EDGE * StoredForm.EDGE;
        // dz, zFinal, lake; flags, rock, alluvium, flags2, support2; landLaid.
        // At most one extra row mask is under construction. No belt correction.
        long tile = 3 * arrayBytes(2 * cells) + 5 * arrayBytes(cells) + arrayBytes(4 * cells);
        return directory(width, height) + tiles(width, height) * tile + arrayBytes(cells);
    }

    public long peak() {
        return Math.max(Math.max(selection, extraction), Math.max(packing, joins + heritage));
    }
}
