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

    /** @param reach at most how many of the {@code nodes} are ever on a stack or in a flood
     *  @param interior at most how many of them can give material to a port */
    public static Bound afterGraph(AdaptiveDrainage.GraphSize graph, int nodes, int reach, int interior, boolean moving, boolean belt) {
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
        long projection = ErosionSolver.validationIncrement(nodes, reach, donors, true);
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
        return 5 * EpochRollbackLayer.maximumBytes(n) + arrayBytes(4L * n) + RollbackBank.touchedBits(n)
            + EpochRollbackPages.maximumBytes(n);
    }

    public static long floodBytes(int nodes) { return RollbackBank.flood(nodes, nodes, HeapRegions.NONE); }

    /** What a proposal of one solve can still take. Its counts hold for every epoch: land and outlets are final before the first. */
    static final class RollbackBank {
        // Bit sets that the passes of an epoch keep or make beside the masks of the state, each of one bit a node.
        static final int PASS_SETS = 11;
        private final ErosionState state;
        /** Land nodes and the fixed ones beside them. No other node is ever on a stack or in a flood. */
        final int reach;
        /** Pages of {@link SparseWords} columns that hold land. */
        final int land;

        RollbackBank(ErosionState state) {
            this.state = state;
            var lattice = state.lattice;
            int reach = state.activeCount, land = 0, page = -1;
            for (int i = 0; i < lattice.size; i++) {
                if (!state.active(i)) {
                    if (besideLand(state, i)) reach++;
                } else if (i / SparseWords.PAGE != page) {
                    page = i / SparseWords.PAGE;
                    land++;
                }
            }
            this.reach = reach;
            this.land = land;
        }

        EpochEnvelope.Counts counts(long ownBytes) {
            return new EpochEnvelope.Counts(state.lattice.size, state.lattice.height, reach, land, ownBytes, state.regions);
        }

        private static boolean besideLand(ErosionState state, int node) {
            var lattice = state.lattice;
            boolean border = lattice.onBorder(node);
            int x = node % lattice.width, z = node / lattice.width;
            for (int k = 0; k < 8; k++) {
                if (border && (x + Lattice.DX[k] < 0 || x + Lattice.DX[k] >= lattice.width
                    || z + Lattice.DZ[k] < 0 || z + Lattice.DZ[k] >= lattice.height)) continue;
                if (state.active(node + lattice.offset[k])) return true;
            }
            return false;
        }

        /** {@code columns} byte columns are alive at a time while the lakes settle. The bank's payload is a credit in the heap
         * reading, never a limit of what comes. */
        ErosionSolver.ProposalBudget budget(EpochTransaction proposal, EpochDrainage topology, AdaptiveMaterialRouting entry, long live,
                                            int donors, int memoryPages, int columns, boolean datum, boolean terminal, boolean pits) {
            int n = state.lattice.size;
            var regions = state.regions;
            int rows = entry == null ? 0 : entry.size();
            long previous = entry == null ? 0 : entry.bytes();
            long saved = entry != null && entry.needsSnapshot() ? AdaptiveMaterialRouting.snapshotBytes(rows) + regions.end(8L * rows) : 0;
            long replacement = AdaptiveMaterialRouting.projectionBytes(n, Math.min(n, donors));
            long sediment = terminal ? AdaptiveMaterialRouting.sedimentBytes(rows) : 0;
            long growth = state.layerGrowth(land) + topology.growthBytes() + PASS_SETS * touchedBits(n)
                + (state.epochColumns == null ? 0L : state.epochColumns.missingBytes(regions));
            return new ErosionSolver.ProposalBudget(live, growth, proposal.retainedRollbackBytes(), proposal.bankBound(datum), previous,
                replacement, saved, sediment, EpochDrainage.saddlePeakBytes(n, memoryPages), retainedSaddles(n, memoryPages),
                FlowRouting.stackGrowthBytes(n, reach), Math.max(0L, flood(reach, state.lakeCount, regions) - topology.floodHeapBytes()),
                columns * regions.array(n), pits ? PitCheck.workspace(n, reach, regions) : 0);
        }

        static long capacity(int count, int initial) {
            return count <= initial ? initial : Math.multiplyExact(2L, Integer.highestOneBit(count - 1));
        }

        // One EpochDrainage.SaddleRows, including the two-level reference
        // directory, 20-byte records and one read buffer if a run is external.
        static long retainedSaddles(int n, int memoryPages) {
            long pages = Math.ceilDiv(4L * n, EpochDrainage.SADDLE_PAGE);
            long kept = Math.min(memoryPages, pages);
            long blocks = Math.ceilDiv(kept, 256L);
            long directory = blocks == 0 ? 0 : arrayBytes(8L * blocks) + blocks * arrayBytes(8L * 256);
            long rows = Math.multiplyExact(kept + (kept < pages ? 1 : 0), arrayBytes(20L * EpochDrainage.SADDLE_PAGE));
            return Math.addExact(160L + directory, rows);
        }

        static long touchedBits(int n) { return arrayBytes(8L * Math.ceilDiv(n, Long.SIZE)); }

        // Priority flood visits each node once. Sparse refill switches to that
        // flood above half the active nodes. A boundary seed may also receive
        // one improvement from the first (lowest) settled neighbour.
        static long flood(int reach, int lakes, HeapRegions regions) {
            long slots = capacity(reach, 1024);
            long heap = 2L * regions.array(4L * slots) + (slots == 1024 ? 0 : regions.array(2L * slots));
            long labels = 3L * arrayBytes(4L * FlowRouting.CHUNKS) + 2L * arrayBytes(8L * FlowRouting.CHUNKS);
            long recovery = 2L * arrayBytes(lakes) + arrayBytes(4L * lakes);
            return Math.addExact(labels, Math.addExact(heap, recovery));
        }
    }

    /** Material allocation while the coarse solver is suspended. Rollback and growth
     * continue to use the full fixed coarse reservation when the solver resumes. */
    public static long suspendedMaterial(int nodes, ErosionParameters p, boolean wide, long coarse) {
        if (wide) return coarse;
        // Beside the columns of the epochs: base slope, own copies of rock, rain and opening cover, and for unpaired slopes the
        // cliff share, the diffused heights, the critical slopes and their zone. Then every sparse layer with all its pages.
        boolean paired = p.epochFlow && p.sediment;
        long columns = SolverColumns.INPUT + SolverColumns.SETTLED + SolverColumns.EPOCHS + 4L * Float.BYTES
            + (paired ? 0 : 3 * Float.BYTES + Byte.BYTES);
        long layers = 10L * SparseWords.maximumBytes(nodes) + FloorRecord.maximumBytes(nodes);
        return Math.min(coarse, columns * nodes + layers + NodeRanks.bytes(nodes) + FlowRouting.stackGrowthBytes(nodes));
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
