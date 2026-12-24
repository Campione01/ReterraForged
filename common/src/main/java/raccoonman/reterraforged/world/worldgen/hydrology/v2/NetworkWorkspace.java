package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/**
 * Dense coarse columns that can replace the final proposal bank. Variable geometry,
 * history, joins and collection storage stay in the unclassified balance. This is
 * not an upper bound on a whole product or authority to guarantee an island.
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
        owner.networkWindow(bound(in.width, in.height, state.lakeCount, count));
    }

    public static NetworkWorkspace bound(int width, int height, int lakes, int drawn) {
        int n = Math.multiplyExact(width, height);
        long words = Math.ceilDiv(n, Long.SIZE);
        long selection = 5L * arrayBytes(8 * words);
        long selected = 2L * arrayBytes(8 * words);
        long scratch = ChannelNetwork.actualNetworkWorkspaceBytes(n, drawn, drawn);
        // R reaches and S streams are each <= D drawn nodes. Each node occurs
        // once per partition. Each reach adds a water endpoint. Array padding
        // adds at most 44 per int[] and 40 per double[].
        long columns = arrayBytes(n) + arrayBytes(4L * lakes) + arrayBytes(8L * drawn)
            + (16L + 96 + 88) * drawn;
        long terrace = arrayBytes(n) + arrayBytes(16 * words) + arrayBytes(8 * words);
        long classify = arrayBytes(8L * drawn) + 48L * drawn + arrayBytes(4L * drawn)
            + arrayBytes(4L * Long.BYTES) + 4 * arrayBytes(8L * Integer.BYTES);
        long grid = raster(width, height);
        // This path extracts one network: the join reference is also the main one,
        // belt planing reads it too, and typed treads replace the terrace classes.
        // The second set of columns and the classes stay in the bound.
        long extraction = selected + grid + 2 * columns + scratch + arrayBytes(4L * lakes)
            + arrayBytes(4L * n) + terrace + classify;
        // finalElevation, delta, flags, lake, rock (even if borrowed), alluvium, flags2.
        long planes = 2 * arrayBytes(4L * n) + arrayBytes(2L * n) + 4 * arrayBytes(n);
        // Partition diagnostics use a byte drainage column before packing.
        long packing = selected + columns + terrace + arrayBytes(n) + planes + 2 * grid;
        // sharing and withJoins may replace tile shells but retain the arrays.
        long joins = columns + terrace + 2 * grid + 2 * directory(width, height);
        long heritage = arrayBytes(4L * n) + arrayBytes(n);
        return new NetworkWorkspace(drawn, selection, scratch, extraction, packing, joins, heritage);
    }

    private static long tiles(int width, int height) {
        return (long) Math.ceilDiv(width, StoredForm.TILE) * Math.ceilDiv(height, StoredForm.TILE);
    }

    private static long directory(int width, int height) {
        long tiles = tiles(width, height);
        return arrayBytes(8 * tiles) + 128 * tiles;
    }

    private static long raster(int width, int height) {
        long cells = (long) StoredForm.EDGE * StoredForm.EDGE;
        // dz, zFinal, lake; flags, rock, alluvium, flags2, support2; landLaid.
        // At most one extra row mask is under construction. No belt correction.
        long tile = 3 * arrayBytes(2 * cells) + 5 * arrayBytes(cells) + arrayBytes(4 * cells);
        return directory(width, height) + tiles(width, height) * tile + arrayBytes(cells);
    }

    public long peak() {
        return Math.max(Math.max(selection, extraction), Math.max(packing, joins + heritage));
    }

    /** Both branches of the final proposal paid for the capture bank.
     * The rebuild arm also paid for saddle growth and flood. Do not subtract
     * masks, ports, the routing stack or topology here. */
    public static long exclusive(int nodes, ErosionSolver.ProposalBudget proposal) {
        long loop = ErosionSolver.loopBytes(nodes, ErosionSolver.SHARED_SCRATCH_BYTES_PER_NODE, false, false, false, false);
        return loop + proposal.rollback() + proposal.saddles() + proposal.flood();
    }

    /** A second lower bound on the same funded window, never added to the
     * rebuild arm. The committed branch of ProposalBudget.increment includes
     * stack, flood, retained saddles, replacement, sediment and pits. After
     * commit the account still owns the actual stack and material pages.
     * The transport flux is part of loopBytes only when sediment is enabled. */
    public static long committedWindow(int nodes, ErosionSolver.ProposalBudget p, boolean transport) {
        long loop = ErosionSolver.loopBytes(nodes, ErosionSolver.SHARED_SCRATCH_BYTES_PER_NODE, transport, false, false, false);
        long routing = Math.addExact(p.stack(), Math.addExact(p.flood(), p.retainedSaddles()));
        long finish = Math.addExact(p.replacement(), Math.addExact(p.sediment(), p.pits()));
        return Math.addExact(loop, Math.addExact(p.rollback(), Math.addExact(routing, finish)));
    }
}
