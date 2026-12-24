package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** Primitive workspace for a specified occupancy. No terrain, worker pool or output is constructed. */
public record AdaptiveMemoryProjection(long hierarchy, long graph, long solving, long retained,
                                       long validation, long corridor, long replay) {
    public record Occupancy(int visits, int leaves, int active, int edges, int ports, int saddles,
                            int changedPasses, int changedCrossings, int terminalPages, long gridEntries,
                            long replayColumns) {}

    public static int pageSize(int leaves) { return CompactAdaptiveGraph.pageSize(leaves); }

    /** Future snapshots use only the compiled directed contacts. The donor model uses
     * the certified ceiling for both generations. A caller without a donor ceiling
     * can request space for every selected port when it resumes the coarse solve. */
    public record Bound(int ports, int donors, int saddles, long fields, long changes, long hashPeak,
                        long working, long retained, long materialProjectionBound, long callbackIncrementBound,
                        long corridor, long replay) {
        public long validation() { return Math.max(materialProjectionBound, callbackIncrementBound); }
    }

    public static Bound afterGraph(AdaptiveDrainage.GraphSize graph, int nodes, int interior, boolean moving, boolean belt) {
        int ports = graph.portSources();
        // At least N-K distinct owned pairs carry a selected internal receiver.
        // Such a pair is in one basin and can never contribute a saddle.
        long basins = Math.min(graph.terminalIds(), graph.terminalSources());
        long eligiblePairs = (long) graph.ownedPairs() - graph.ownedLeaves() + graph.terminalSources();
        int saddles = (int) Math.min(Math.max(0, eligiblePairs), basins * (basins - 1) / 2);
        int donors = Math.min(interior, Math.min(ports, graph.donorPairs()));
        long fields = AdaptiveFlowStorage.FIXED_BYTES + AdaptiveLeafFlow.Fields.bytes(graph.active(),
            graph.owned() <= 0xffff_ffffL, false);
        long passes = new AdaptiveFlowStorage.Changes(graph.edges(), true).bytesFor(graph.mutableEdges());
        long crossings = new AdaptiveFlowStorage.Changes(graph.edges()).bytesFor(graph.mutablePortEdges());
        long selected = AdaptiveFlowPorts.bytes(ports);
        long rows = new AdaptiveFlowStorage.Rows(3, graph.edges()).bytesFor(saddles);
        long rehash = AdaptiveFlowSaddles.tablePeak(saddles);
        long working = fields + passes + Math.max(crossings + Math.max(selected,
            AdaptiveFloodQueue.queueBytes(graph.active(), graph.edges())), selected + rows + rehash);
        long projection = ErosionSolver.validationIncrement(nodes, donors, true);
        // Only the requested replacement can exceed D. The entering rows, saved
        // volumes and final receipt are backed by actual donors on the same graph.
        long entry = Math.subtractExact(projection, AdaptiveMaterialRouting.projectionBytes(nodes, donors));
        long callback = Math.addExact(entry, AdaptiveMaterialRouting.projectionBytes(nodes, Math.min(nodes, ports)));
        long index = moving ? EpochPlanformCorridor.Workspace.maximumBytes(graph, belt ? 0 : nodes) : 0;
        return new Bound(ports, donors, saddles, fields, passes + crossings, rehash, working, fields + selected + rows,
            projection, callback, index, ExactProfileAssembly.replayBytes(graph.owned()));
    }

    public record ErosionBound(long receipts, long trial, long histories, long capture, long rollbackBank) {
        public long workingExtra() { return Math.addExact(receipts, histories); }
    }

    /** The full lattice, not the observed dry cells of one epoch, bounds payment and history. */
    public static ErosionBound erosionBound(int width, int height, int spacing, int apron,
                                            AdaptiveDrainage.Profile profile, ErosionParameters p, long fluid) {
        int n = Math.multiplyExact(width, height);
        int payable = 0;
        if (p.epochFlow && p.sediment) {
            for (int epoch = 0; epoch < p.steps; epoch++) {
                if (!p.uplift() || ErosionSolver.scaleAt(p, epoch) == 1.0) payable++;
            }
        }
        long receipts = Q4LakePlacement.aprioriEpochReceiptsBytes(width, height, spacing, apron, n, payable);
        long heads = EpochDryLakeHeads.aprioriSettledLakeHeadsBytes(n, n, payable);
        long trial = Math.addExact(EpochDryLakeHeads.aprioriDryLakeHeadsBytes(n, n, payable), fluid);
        trial = Math.addExact(trial, Q4LakePlacement.aprioriProposalMapsBytes(n));
        trial = Math.addExact(trial, Q4LakePlacement.aprioriQ4Bytes(width, height, spacing, apron, p));
        long history = Math.addExact(EpochEventHistory.aprioriEventGeometryBytes(profile, n, p.steps, p.captureBudget),
            EpochEventHistory.aprioriEventDirectoryBytes(p.steps, p.captureBudget, false));
        history = Math.addExact(history, EpochEventHistory.aprioriCaptureLedgerBytes(p.steps, p.captureBudget));
        history = Math.addExact(history, Math.addExact(heads, EpochEventHistory.aprioriCapturePathBytes(n, false)));
        long build = Math.addExact(EpochEventHistory.aprioriCaptureProposalBytes(n, n, p.steps, p.lakeSettleRounds),
            Math.max(EpochEventHistory.aprioriCapturePathBytes(n, true), EpochEventHistory.aprioriCaptureArchiveScratchBytes(n)));
        return new ErosionBound(receipts, trial, history, build, rollbackArrays(n));
    }

    public static long rollbackArrays(int n) {
        return 5 * RollbackBank.backup(n) + arrayBytes(4L * n) + RollbackBank.touchedBits(n)
            + EpochRollbackPages.maximumBytes(n);
    }

    public static long floodBytes(int nodes) { return RollbackBank.flood(nodes, nodes); }

    /** The bank's previous payload is a live-heap credit, not a future allocation limit. */
    static final class RollbackBank {
        private final boolean touched;
        RollbackBank(boolean touched) { this.touched = touched; }
        private boolean savedSubstrate;

        ErosionSolver.ProposalBudget budget(ErosionState st, EpochTransaction proposal, AdaptiveMaterialRouting entry,
                                            long live, int donors, int memoryPages, boolean datum, boolean terminal, boolean pits) {
            int n = st.lattice.size;
            int rows = entry == null ? 0 : entry.size();
            long previous = entry == null ? 0 : entry.bytes();
            long saved = entry != null && entry.needsSnapshot() ? AdaptiveMaterialRouting.snapshotBytes(rows) : 0;
            long replacement = AdaptiveMaterialRouting.projectionBytes(n, Math.min(n, donors));
            long sediment = terminal ? AdaptiveMaterialRouting.sedimentBytes(rows) : 0;
            // Restoring the lake beds that differ from the datum allocates nothing. Their figures
            // below, a full column, bound the pages that the epoch may still add to them.
            boolean substrate = st.hasOwnBeds();
            // A copied z0 survives a subsequent epoch without a datum change. The
            // right-hand side of snapshotSubmergedBeds can overlap the old copy.
            long rollback = capture(st, substrate, savedSubstrate, proposal.copiesBase());
            savedSubstrate = substrate;
            return new ErosionSolver.ProposalBudget(live, proposal.retainedRollbackBytes(), previous, replacement, saved,
                sediment, EpochDrainage.saddlePeakBytes(n, memoryPages), retainedSaddles(n, memoryPages), FlowRouting.stackGrowthBytes(n),
                flood(n, st.lakeCount), substrate ? arrayBytes(4L * n) : 0, rollback,
                masks(n, st.epochWriteMask != null), pits ? PitCheck.workspace(n) : 0);
        }

        private static long capacity(int count, int initial) {
            return count <= initial ? initial : Math.multiplyExact(2L, Integer.highestOneBit(count - 1));
        }

        // One EpochDrainage.SaddleRows, including the two-level reference
        // directory, 20-byte records and one read buffer if a run is external.
        private static long retainedSaddles(int n, int memoryPages) {
            long pages = Math.ceilDiv(4L * n, EpochDrainage.SADDLE_PAGE);
            long kept = Math.min(memoryPages, pages);
            long blocks = Math.ceilDiv(kept, 256L);
            long directory = blocks == 0 ? 0 : arrayBytes(8L * blocks) + blocks * arrayBytes(8L * 256);
            long rows = Math.multiplyExact(kept + (kept < pages ? 1 : 0), arrayBytes(20L * EpochDrainage.SADDLE_PAGE));
            return Math.addExact(160L + directory, rows);
        }

        private long capture(ErosionState st, boolean substrate, boolean oldSubstrate, boolean base) {
            int n = st.lattice.size;
            long word = arrayBytes(4L * n);
            // Three nine-slot directories. The flag and shape payloads are already
            // in loopBytes, include their headers and alignment.
            long columns = 3L * arrayBytes(9L * Long.BYTES) + word - 4L * n + arrayBytes(n) - n;
            if (touched) columns = Math.addExact(columns, touchedBits(n));
            // The saved z, and z0 when it cannot be derived.
            columns = Math.addExact(columns, base ? 2L * word : word);
            // Each sparse column, floor or backup can already own a full bank after
            // a previous epoch, even when this generation no longer writes it. The
            // lake ids have a backup like the four layers.
            columns = Math.addExact(columns, 5L * backup(n));
            // Saved lake arrays follow the two monotonically growing state arrays.
            long levels = arrayBytes(4L * st.lakeLevel.length);
            long outlets = arrayBytes(4L * st.lakeOutlet.length);
            columns = Math.addExact(columns, levels + outlets + Math.max(levels, outlets));
            if (st.corridor != null) columns = Math.addExact(columns, arrayBytes(st.corridor.length));
            if (substrate) columns = Math.addExact(columns, 2L * word);
            if (oldSubstrate) columns = Math.addExact(columns, 2L * word);
            // Each backup holder with its blank block and all four variable logs, including heap fallback.
            return Math.addExact(columns, 5L * (56 + arrayBytes(4L * 256)) + EpochRollbackPages.maximumBytes(n));
        }

        static long touchedBits(int n) { return arrayBytes(8L * Math.ceilDiv(n, Long.SIZE)); }

        // EpochRollbackLayer packs nonempty blocks of 256 values into 16,384-int pages, never
        // more ints than nodes. Include both full bitmaps, the directory, the exact tail and
        // what its save tasks allocate.
        private static long backup(int n) {
            int page = 16_384;
            long pages = Math.multiplyExact((long) n / page, arrayBytes(4L * page));
            if (n % page != 0) pages = Math.addExact(pages, arrayBytes(4L * (n % page)));
            return Math.addExact(pages, 3L * arrayBytes(8L * Math.ceilDiv(n, page)) + EpochRollbackLayer.scratchBytes(n));
        }

        // Priority flood visits each node once. Sparse refill switches to that
        // flood above half the active nodes. A boundary seed may also receive
        // one improvement from the first (lowest) settled neighbour.
        private static long flood(int n, int lakes) {
            long slots = capacity(n, 1024);
            long heap = 2L * arrayBytes(4L * slots) + (slots == 1024 ? 0 : arrayBytes(2L * slots));
            long labels = 3L * arrayBytes(4L * FlowRouting.CHUNKS) + 2L * arrayBytes(8L * FlowRouting.CHUNKS);
            long recovery = 2L * arrayBytes(lakes) + arrayBytes(4L * lakes);
            return Math.addExact(labels, Math.addExact(heap, recovery));
        }

        private static long masks(int n, boolean writable) {
            if (!writable) return 0;
            // Five growable BitSets. A doubling can leave one old column live.
            // The pending drainage mask uses fixed 1,024-bit pages.
            long words = Math.ceilDiv(n, Long.SIZE);
            int pages = Math.ceilDiv(n, 1024);
            long full = 5L * arrayBytes(16L * words) + arrayBytes(8L * words);
            long pending = arrayBytes(8L * pages) + pages * arrayBytes(1024 / Byte.SIZE);
            return Math.addExact(full, pending);
        }
    }

    /** Material allocation while the coarse solver is suspended. Rollback and growth
     * continue to use the full fixed coarse reservation when the solver resumes. */
    public static long suspendedMaterial(int nodes, ErosionParameters p, boolean wide, long coarse) {
        if (wide) return coarse;
        boolean paired = p.epochFlow && p.sediment;
        long loop = ErosionSolver.loopBytes(nodes, ErosionSolver.SHARED_SCRATCH_BYTES_PER_NODE,
            p.sediment, !paired, paired && p.diffusion > 0, p.uplift());
        long layers = 20 + 9 + Float.BYTES * (1L + (p.uplift() ? 1 : 0) + (p.sediment ? 5 : 0)
            + (p.hillslopeRhoMax > 0 && !paired ? 1 : 0));
        long transport = p.sediment ? 9L * nodes : 0;
        return Math.min(coarse, (14L + 55 + layers) * nodes + loop + transport + FlowRouting.stackGrowthBytes(nodes));
    }

    public static AdaptiveMemoryProjection project(AdaptiveDrainage.Bounds bounds, AdaptiveDrainage.Profile profile,
            int initial, int limit, int nodes, Occupancy demand, long backingPages, long codec) {
        return project(bounds, profile, initial, limit, nodes, demand, backingPages, codec, nodes);
    }

    public static AdaptiveMemoryProjection project(AdaptiveDrainage.Bounds bounds, AdaptiveDrainage.Profile profile,
            int initial, int limit, int nodes, Occupancy demand, long backingPages, long codec, int borrowed) {
        int leaves = demand.leaves, active = demand.active, edges = demand.edges;
        long pages = AdaptiveLeaves.projectedBytes(bounds, initial, limit, leaves, demand.terminalPages);
        long growth = AdaptiveLeaves.growthOverlap(bounds, initial, limit, leaves);
        long lookup = AdaptiveLeafLocator.buildBytes(demand.visits) + AdaptiveLeafContacts.scratchBytes(profile);
        long arcs = CompactAdaptiveGraph.projectedBytes(leaves, edges, backingPages, codec);
        long graph = pages + arcs + AdaptiveFlowIndex.maximumBytes(leaves);
        long hierarchy = pages + Math.max(growth + AdaptiveSurfaceSampling.terminalPeak(Math.min(active, nodes)), lookup + arcs);
        long fields = AdaptiveFlowStorage.FIXED_BYTES + AdaptiveLeafFlow.Fields.bytes(active, bounds.area() <= 0xffff_ffffL, false);
        long ports = AdaptiveFlowPorts.bytes(demand.ports);
        long passes = new AdaptiveFlowStorage.Changes(edges, true).bytesFor(demand.changedPasses);
        long crossings = new AdaptiveFlowStorage.Changes(edges).bytesFor(demand.changedCrossings);
        long saddles = new AdaptiveFlowStorage.Rows(3, edges).bytesFor(demand.saddles);
        long working = Math.max(crossings + Math.max(AdaptiveFloodQueue.queueBytes(active, edges), ports),
            ports + saddles + AdaptiveFlowSaddles.tablePeak(demand.saddles));
        long flow = graph + fields;
        long corridor = demand.gridEntries == 0 ? 0 : EpochPlanformCorridor.Workspace.bytes(active, borrowed);
        return new AdaptiveMemoryProjection(hierarchy, graph, flow + passes + working, flow + ports + saddles,
            ErosionSolver.validationIncrement(nodes, demand.ports, true), corridor,
            ExactProfileAssembly.replayBytes(demand.replayColumns));
    }
}
