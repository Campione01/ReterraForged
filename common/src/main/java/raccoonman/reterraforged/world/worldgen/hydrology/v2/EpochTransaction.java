package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages.SparseLayer;

/** Private proposal with a reusable rollback bank for the legacy in-place stage kernels. */
final class EpochTransaction implements Round6Contracts.Proposal {
    private final ErosionState state;
    private final EpochDrainage topology;
    private final ErosionParameters parameters;
    private final SolveControl control;
    private final boolean[] touched;
    private long[] oldTouched;
    private final byte[] flags;
    private EpochRollbackLayer lakeIds;
    private final float[] rtf;
    private boolean datumChanges;
    // z and z0, each with a full copy.
    private final float[][] original = new float[2][], oldLayers = new float[2][];
    private float[] originalCover;
    private EpochRollbackLayer cover;
    // Last drop, loose supply and what the sediment pass laid.
    private final SparseColumn[] originalLoose = new SparseColumn[3];
    private final EpochRollbackLayer[] loose = new EpochRollbackLayer[originalLoose.length];
    private SparseColumn originalLakeFill, originalSeaFill, originalFloors;
    // The columns one part copies: z, z0, flags, lake ids, touched, the cover and the three loose layers.
    private static final int COPIES = 9;
    private final float[] shapeReference;
    // A missing layer owns no journal. An existing but empty layer still owns its directory.
    private SparseLayer lakeFill;
    private SparseLayer seaFill;
    private SparseLayer incisionFloor;
    private EpochRollbackPages floors;
    private final Account account = new Account();
    private final Map<Integer, Double> ringMobile = new HashMap<>();
    private boolean ringSettlement;
    private float[] oldLakeLevels = new float[0];
    private int[] oldLakeOutlets = new int[0];
    private float[] lakeLevelStorage;
    private int[] lakeOutletStorage;
    private int oldLakeCount;
    private boolean oldLakesChanged;
    private ErosionState.SubstrateSnapshot oldSubmergedBeds;
    private byte[] oldCorridor;
    private byte[] savedCorridor;
    private double startReleased;
    private double startLand;
    private double startLake;
    private double startExport;
    private double startRetainedCarry;
    private double startShoal;
    private double startCollapse;
    private double openingStock;
    private double incision;
    private double shapeCuts;
    private double shapeStart;
    private double dryBed;
    private double legacyCapture;
    private boolean shapePending;
    private boolean fringeSnapshot;
    private SedimentTransport.Report report;
    private AdaptiveMaterialRouting priorPorts;
    private double[] priorTransfers;
    private final AdaptiveMaterialRouting.Lease materialLease;
    private double priorScale;
    private Map<Integer, ErosionState.SlopeCover> priorSlopeCover;
    private double slopeCoverChange;
    private double slopeMobileChange;
    private double slopeRoundingBound;
    private Round6Contracts.EpochKey key;
    private Round6Contracts.EpochKey priorKey;
    private EpochDrainage.Changes priorChanges;
    private Round6Contracts.Stage stage;
    private boolean open;

    private final RowParallel workers;
    // Validation owns this column only after the earlier stock reductions join.
    private final double[] stockSums;

    RowParallel transactionWorkers() { return workers; }

    EpochTransaction(ErosionState state, EpochDrainage topology, ErosionParameters parameters, SolveControl control,
                     boolean[] touched) {
        this(state, topology, parameters, control, touched, null, null);
    }

    EpochTransaction(ErosionState state, EpochDrainage topology, ErosionParameters parameters, SolveControl control,
                     boolean[] touched, RowParallel workers, double[] stockSums) {
        this(state, topology, parameters, control, touched, workers, stockSums, null);
    }

    /** With {@code rtf}, the original terrain, every active node enters an epoch on {@code baseAt} of it at the datum
     * scale of that moment. The base level is then computed for a rollback and not saved. Null saves a copy. */
    EpochTransaction(ErosionState state, EpochDrainage topology, ErosionParameters parameters, SolveControl control,
                     boolean[] touched, RowParallel workers, double[] stockSums, float[] rtf) {
        this.workers = workers;
        this.stockSums = stockSums;
        this.state = state;
        this.topology = topology;
        this.parameters = parameters;
        this.control = control;
        this.materialLease = control instanceof AdaptiveMaterialRouting.Lease lease ? lease : AdaptiveMaterialRouting.Lease.NONE;
        this.touched = touched;
        this.rtf = rtf;
        flags = new byte[state.lattice.size];
        shapeReference = state.epochColumns == null ? new float[state.lattice.size] : state.epochColumns.shape();
    }

    void begin(Round6Contracts.EpochKey next, SedimentTransport.Report sediment, boolean datumChanges) {
        begin(next, sediment, datumChanges, null);
    }

    void begin(Round6Contracts.EpochKey next, SedimentTransport.Report sediment, boolean datumChanges,
               ErosionSolver.ProposalBudget budget) {
        if (open) throw new IllegalStateException("previous epoch proposal still open");
        try {
            capture(next, sediment, datumChanges, budget);
            if (state.epochWriteMask != null) state.epochWriteMask.begin(state.lattice.size, control);
            topology.pinMaterial(priorPorts);
            open = true;
        } catch (RuntimeException | Error failure) {
            // No kernel can have written yet. Never restore a partly copied bank.
            discard(failure);
            throw failure;
        }
    }

    private void capture(Round6Contracts.EpochKey next, SedimentTransport.Report sediment, boolean datumChanges,
                         ErosionSolver.ProposalBudget budget) {
        key = next;
        priorKey = topology.key();
        priorChanges = topology.changes();
        priorPorts = topology.materialPorts();
        // No transport runs between the reservation and capture. Reuse its
        // decision so the entry rows are summed only once.
        priorTransfers = priorPorts == null ? null : budget == null ? priorPorts.snapshot(materialLease)
            : priorPorts.snapshot(materialLease, budget.snapshot() != 0);
        priorScale = state.adaptiveDatumScale;
        priorSlopeCover = state.finalSlopeCover;
        stage = Round6Contracts.Stage.INCISION;
        this.datumChanges = datumChanges;
        reserveLayers();
        int parts = EpochRollbackLayer.parts(flags.length);
        if (workers == null) {
            for (int part = 0; part < parts; part++) {
                for (int column = 0; column < COPIES; column++) copy(column, part);
            }
            lakeFill = saveSparse(state.lakeBedFill, lakeFill, control);
            seaFill = saveSparse(state.seaFill, seaFill, control);
            incisionFloor = saveSparse(state.minElevation, incisionFloor, control);
        } else {
            captureLayers(parts);
        }
        lakeLevelStorage = state.lakeLevel;
        lakeOutletStorage = state.lakeOutlet;
        if (oldLakeLevels.length < state.lakeLevel.length) oldLakeLevels = new float[state.lakeLevel.length];
        if (oldLakeOutlets.length < state.lakeOutlet.length) oldLakeOutlets = new int[state.lakeOutlet.length];
        System.arraycopy(state.lakeLevel, 0, oldLakeLevels, 0, state.lakeLevel.length);
        System.arraycopy(state.lakeOutlet, 0, oldLakeOutlets, 0, state.lakeOutlet.length);
        oldLakeCount = state.lakeCount;
        oldLakesChanged = state.lakesChanged;
        oldSubmergedBeds = state.snapshotSubmergedBeds();
        oldCorridor = state.corridor;
        if (oldCorridor != null) {
            if (savedCorridor == null) savedCorridor = new byte[oldCorridor.length];
            System.arraycopy(oldCorridor, 0, savedCorridor, 0, savedCorridor.length);
        }
        // The floor journal can lease and write a cold segment and wait at a live
        // checkpoint. Keep it on the coordinator, after any snapshot tasks have joined.
        if (state.floorRecord == null) {
            floors = null;
        } else {
            if (floors == null) floors = new EpochRollbackPages(state.lattice.size);
            floors.save(state.floorRecord, control);
        }
        startReleased = sediment.released;
        startLand = sediment.deposited;
        startLake = sediment.lakeFill;
        startExport = sediment.exported;
        startRetainedCarry = sediment.unresolvedCarried;
        report = sediment;
        startShoal = sediment.seaShoal;
        startCollapse = sediment.settleCollapse;
        openingStock = workers == null ? stock() : summedStock();
        incision = shapeCuts = shapeStart = dryBed = legacyCapture = 0.0;
        shapePending = fringeSnapshot = false;
        wallRock = wallCover = 0.0;
        slopeCoverChange = 0.0;
        slopeMobileChange = 0.0;
        slopeRoundingBound = 0.0;
        account.clear();
    }

    // Allocation stays with the coordinator, the tasks only fill what exists.
    private void reserveLayers() {
        int n = flags.length;
        original[0] = state.z;
        original[1] = datumChanges && rtf == null ? state.z0 : null;
        originalCover = state.alluvium;
        originalLoose[0] = state.lastDrop;
        originalLoose[1] = state.supply;
        originalLoose[2] = state.deposited;
        originalLakeFill = state.lakeBedFill;
        originalSeaFill = state.seaFill;
        originalFloors = state.minElevation;
        for (int slot = 0; slot < original.length; slot++) {
            if (original[slot] != null && oldLayers[slot] == null) oldLayers[slot] = new float[n];
        }
        if (originalCover == null) cover = null;
        else if (cover == null) cover = new EpochRollbackLayer(n, 0);
        for (int slot = 0; slot < loose.length; slot++) {
            if (originalLoose[slot] == null) loose[slot] = null;
            else if (loose[slot] == null) loose[slot] = new EpochRollbackLayer(n, 0);
        }
        if (lakeIds == null) lakeIds = new EpochRollbackLayer(n, -1);
        if (touched != null && oldTouched == null) oldTouched = new long[Math.ceilDiv(n, Long.SIZE)];
    }

    // The coordinator owns the port snapshot, the lease and the open transition. The passes over a
    // whole layer are the longest tasks and start first.
    private void captureLayers(int parts) {
        workers.forTasks(6 + COPIES * parts, op -> {
            switch (op) {
                case 0 -> stockSums[0] = sum(state.supply);
                case 1 -> stockSums[1] = sum(state.lakeBedFill);
                case 2 -> stockSums[2] = sum(state.seaFill);
                // A worker must not wait at a live checkpoint. The batch checks between tasks.
                case 3 -> lakeFill = saveSparse(state.lakeBedFill, lakeFill, SolveControl.NONE);
                case 4 -> seaFill = saveSparse(state.seaFill, seaFill, SolveControl.NONE);
                case 5 -> incisionFloor = saveSparse(state.minElevation, incisionFloor, SolveControl.NONE);
                default -> copy((op - 6) % COPIES, (op - 6) / COPIES);
            }
        });
    }

    private void copy(int column, int part) {
        int from = EpochRollbackLayer.start(part), to = EpochRollbackLayer.end(part, flags.length);
        switch (column) {
            case 0, 1 -> {
                if (original[column] != null) System.arraycopy(original[column], from, oldLayers[column], from, to - from);
            }
            case 2 -> System.arraycopy(state.flags, from, flags, from, to - from);
            case 3 -> lakeIds.save(state.lakeId, part);
            case 4 -> {
                if (touched != null) saveTouched(from, to);
            }
            case 5 -> {
                if (cover != null) cover.save(originalCover, part);
            }
            default -> {
                int slot = column - 6;
                if (loose[slot] != null) loose[slot].save(originalLoose[slot], part);
            }
        }
    }

    // A part starts at a multiple of 64 nodes.
    private void saveTouched(int from, int to) {
        for (int i = from; i < to;) {
            int word = i >>> 6;
            long bits = 0;
            for (int end = Math.min(to, i + Long.SIZE); i < end; i++) if (touched[i]) bits |= 1L << i;
            oldTouched[word] = bits;
        }
    }

    private double summedStock() {
        return (stockSums[0] + stockSums[1] + stockSums[2]) * state.lattice.cellArea();
    }

    private void discard(Throwable primary) {
        open = false;
        Arrays.fill(original, null);
        Arrays.fill(oldLayers, null);
        originalCover = null;
        cover = null;
        Arrays.fill(originalLoose, null);
        Arrays.fill(loose, null);
        lakeIds = null;
        oldTouched = null;
        originalLakeFill = originalSeaFill = originalFloors = null;
        lakeFill = seaFill = incisionFloor = null;
        priorSlopeCover = null;
        oldSubmergedBeds = null;
        lakeLevelStorage = null;
        lakeOutletStorage = null;
        oldCorridor = savedCorridor = null;
        report = null;
        endRingSettlement();
        account.clear();
        try {
            release(primary);
        } finally {
            floors = null;
        }
    }

    private void release(Throwable primary) {
        // Detach before callbacks. A failed projection retirement must not strand
        // the independently charged snapshot or prevent the segment from closing.
        double[] snapshot = priorTransfers;
        priorTransfers = null;
        priorPorts = null;
        Throwable pending = primary;
        try {
            topology.unpinMaterial();
        } catch (RuntimeException | Error failure) {
            pending = combine(pending, failure);
        }
        try {
            AdaptiveMaterialRouting.retireSnapshot(snapshot, materialLease);
        } catch (RuntimeException | Error failure) {
            pending = combine(pending, failure);
        }
        try {
            if (floors != null) floors.close();
        } catch (RuntimeException | Error failure) {
            pending = combine(pending, failure);
        }
        if (pending != primary) throw propagate(pending);
    }

    @SuppressWarnings("removal")
    private static boolean fatal(Throwable failure) {
        return failure instanceof VirtualMachineError || failure instanceof ThreadDeath;
    }

    private static Throwable combine(Throwable primary, Throwable secondary) {
        if (primary == null || primary == secondary) return secondary;
        if (fatal(secondary) && !fatal(primary)) {
            secondary.addSuppressed(primary);
            return secondary;
        }
        primary.addSuppressed(secondary);
        return primary;
    }

    private static RuntimeException propagate(Throwable failure) {
        if (failure instanceof Error error) throw error;
        return (RuntimeException) failure;
    }

    /** As {@link #abort} for a solve that ends here. Nobody reads its drainage again, so the entry's is not rebuilt. */
    void abandon(Throwable primary) {
        priorKey = null;
        abort(primary);
    }

    // Topology restoration may itself need memory. Preserve the initiating failure,
    // even if an allocator rejects the rebuild with the same exception instance.
    void abort(Throwable primary) {
        // A failed capture already discarded its bank. A committed proposal
        // belongs to the result even when cleanup propagated a fatal error.
        if (!open) return;
        try {
            rollback();
        } catch (RuntimeException | Error secondary) {
            if (combine(primary, secondary) != primary) throw secondary;
        }
    }

    private static SparseLayer saveSparse(SparseColumn layer, SparseLayer sparse, SolveControl pages) {
        if (layer == null) return null;
        if (sparse == null) sparse = new SparseLayer(layer.size(), layer.common());
        sparse.save(layer, pages);
        return sparse;
    }

    /** Whether a change of the datum still costs a full copy of the base level. */
    boolean copiesBase() { return rtf == null; }

    /** Base level of a node that was active when the epoch began. Only while the datum changes. */
    private float enteringBase(int node) {
        return rtf == null ? oldLayers[1][node] : ErosionSolver.baseAt(rtf[node], state.seaLevel, priorScale);
    }

    long rollbackLayerPayload() {
        long bytes = lakeIds == null ? 0 : lakeIds.payloadBytes();
        if (cover != null) bytes += cover.payloadBytes();
        for (EpochRollbackLayer layer : loose) if (layer != null) bytes += layer.payloadBytes();
        return bytes;
    }

    HeapRegions regions() { return state.regions; }

    /** Heap bytes of the node marks. They belong to no single epoch. */
    long markBytes() { return state.regions.bytes(flags); }

    /** Heap bytes of the bank at most when {@link #begin} saves this state, with or without a change of the datum. What earlier
     * epochs have left in it is part of them. */
    long bankBound(boolean datum) {
        int n = flags.length;
        var regions = state.regions;
        // The directories of the slots, the header of the marks, the heights and a base level that cannot be computed.
        long bytes = 3 * AdaptiveLeaves.arrayBytes(9L * Long.BYTES) + AdaptiveLeaves.arrayBytes(n) - n
            + (datum && copiesBase() || oldLayers[1] != null ? 2 : 1) * regions.array((long) Float.BYTES * n);
        if (touched != null) bytes += AdaptiveLeaves.arrayBytes((long) Long.BYTES * Math.ceilDiv(n, Long.SIZE));
        if (state.alluvium != null) bytes += EpochRollbackLayer.maximumBytes(n);
        bytes += EpochRollbackLayer.bytes(lakeIds, state.lakeId) + EpochRollbackLayer.bytes(loose[0], state.lastDrop);
        if (state.supply != null) bytes += EpochRollbackLayer.bytes(loose[1], state.supply);
        if (state.deposited != null) bytes += EpochRollbackLayer.bytes(loose[2], state.deposited);
        bytes += logBound(lakeFill, state.lakeBedFill) + logBound(seaFill, state.seaFill) + logBound(incisionFloor, state.minElevation);
        if (state.floorRecord != null) {
            bytes += Math.max(floors == null ? 0L : floors.retainedBytes(),
                EpochRollbackPages.floorBytes(n, (long) SparseWords.PAGE * state.floorRecord.openPages()));
        }
        // The saved lakes follow the two arrays of the state, which only grow. An old copy goes after its successor exists.
        long levels = AdaptiveLeaves.arrayBytes((long) Float.BYTES * state.lakeLevel.length);
        long outlets = AdaptiveLeaves.arrayBytes((long) Integer.BYTES * state.lakeOutlet.length);
        bytes += levels + outlets + Math.max(levels, outlets) + 2 * AdaptiveLeaves.arrayBytes((long) Float.BYTES * state.ownBeds());
        if (oldSubmergedBeds != null) bytes += 2 * AdaptiveLeaves.arrayBytes((long) Float.BYTES * oldSubmergedBeds.nodes().length);
        return state.corridor == null ? bytes : bytes + regions.array(state.corridor.length);
    }

    /** {@link #bankBound} of any epoch at most, for a base level that is computed: with {@code land} pages of {@link SparseWords} that
     * hold land, lake arrays of {@code lakes} slots and {@code beds} lake nodes with a bed of their own. */
    static long maximumBank(int nodes, int land, int lakes, int beds, HeapRegions regions) {
        return bank(nodes, land, Math.ceilDiv(nodes, SparseWords.PAGE), lakes, beds, regions);
    }

    /** The same when {@code wet} pages hold the deposits and the fill of the sea. */
    static long bank(int nodes, int land, int wet, int lakes, int beds, HeapRegions regions) {
        long entries = (long) SparseWords.PAGE * land;
        return 3 * AdaptiveLeaves.arrayBytes(9L * Long.BYTES) + AdaptiveLeaves.arrayBytes(nodes) - nodes
            + regions.array((long) Float.BYTES * nodes) + AdaptiveLeaves.arrayBytes((long) Long.BYTES * Math.ceilDiv(nodes, Long.SIZE))
            // Alluvium everywhere, deposits, and lake ids, last drops and supply on land.
            + EpochRollbackLayer.maximumBytes(nodes) + EpochRollbackLayer.maximumBytes(nodes, wet) + 3 * EpochRollbackLayer.maximumBytes(nodes, land)
            + 2 * EpochRollbackPages.sparseBytes(nodes, entries)
            + EpochRollbackPages.sparseBytes(nodes, Math.min(nodes, (long) SparseWords.PAGE * wet))
            + EpochRollbackPages.floorBytes(nodes, entries)
            + 3 * AdaptiveLeaves.arrayBytes((long) Float.BYTES * lakes) + 4 * AdaptiveLeaves.arrayBytes((long) Float.BYTES * beds)
            + regions.array(nodes);
    }

    private static long logBound(SparseLayer old, SparseColumn column) {
        if (column == null) return 0;
        return Math.max(old == null ? 0L : old.retainedBytes(),
            EpochRollbackPages.sparseBytes(column.size(), (long) SparseWords.PAGE * column.openPages()));
    }

    /** Distinct rollback storage retained across a synchronous graph call. Do not include original
     * arrays or the flag and shape buffers already counted by runFixedEpochs. */
    long retainedRollbackBytes() {
        long bytes = rollbackLayerPayload();
        for (float[] layer : oldLayers) bytes += state.regions.bytes(layer);
        if (oldTouched != null) bytes += (long) Long.BYTES * oldTouched.length;
        if (lakeFill != null) bytes += lakeFill.retainedBytes();
        if (seaFill != null) bytes += seaFill.retainedBytes();
        if (incisionFloor != null) bytes += incisionFloor.retainedBytes();
        bytes += (long) Float.BYTES * oldLakeLevels.length + (long) Integer.BYTES * oldLakeOutlets.length;
        if (oldSubmergedBeds != null) bytes += (long) (Integer.BYTES + Float.BYTES) * oldSubmergedBeds.nodes().length;
        bytes += state.regions.bytes(savedCorridor);
        return floors == null ? bytes : bytes + floors.retainedBytes();
    }

    float[] enteringHeights() { return oldLayers[0]; }

    void stage(Round6Contracts.Stage next) {
        stage(next, null);
    }

    void stage(Round6Contracts.Stage next, int[] scratch) {
        stage = next;
        control.check();
        if (!open) return;
        int stages = Round6Contracts.Stage.values().length;
        PublicationProgress.report(control, PublicationProgress.Step.EPOCH, (key.epoch() - 1) * stages + next.ordinal(), key.age() * stages);
        if (state.supply == null) return;
        switch (next) {
            case TRANSPORT -> incision = orderedLowering(oldLayers[0], scratch, false);
            case FLOW -> {
                if (shapePending && forcedShapeInterval()) {
                    // Unpaired kernels have no callback before relief rescaling and pit repair.
                    // Meter their net input at the interval boundaries, excluding paired carry.
                    shapeCuts = stock() - shapeStart - slopeMobileChange;
                    shapePending = false;
                }
                finishShape();
            }
            case CAPTURE -> {
                if (parameters.captureBudget > 0 && state.epochWriteMask == null) captureGround();
            }
            case FINE_HISTORY -> {
                if (parameters.captureBudget > 0 && state.epochWriteMask == null) legacyCapture = lowering(shapeReference);
                if (state.joinWetFringe && state.lakeCount > 0) {
                    for (int i = 0; i < shapeReference.length; i++) {
                        shapeReference[i] = state.lakeId.get(i) < 0 ? state.alluvium[i] : 0f;
                    }
                    fringeSnapshot = true;
                }
            }
            default -> {}
        }
    }

    /** Both inherited optional shape kernels only lower. Their accepted cuts buy the released material. */
    void beginOptionalShape() {
        beginOptionalShape(null);
    }

    void beginOptionalShape(LakeEvolution lakes) {
        if (lakes != null && workers != null && workers.threads() > 1 && state.supply != null && oldLakeCount > 0) {
            finishShape();
            int n = shapeReference.length, parts = LakeEvolution.bands(n);
            workers.forTasks(parts, b -> {
                int start = LakeEvolution.edge(n, b, parts);
                System.arraycopy(state.z, start, shapeReference, start, LakeEvolution.edge(n, b + 1, parts) - start);
            });
            state.beginOptionalShape(shapeReference);
        } else {
            state.beginOptionalShape(captureGround());
            if (state.supply == null) return;
        }
        if (oldLakeCount > 0) {
            lakeIds.forEachSaved((node, id) -> {
                if (id >= 0 && state.lakeId.get(node) < 0) dryBed += state.alluvium[node];
            });
            dryBed *= state.lattice.cellArea();
        }
        if (forcedShapeInterval()) shapeStart = stock();
        shapePending = true;
    }

    float[] captureGround() {
        finishShape();
        System.arraycopy(state.z, 0, shapeReference, 0, shapeReference.length);
        return shapeReference;
    }

    /** The pre-planation reference is already the right snapshot wherever the
     * ground did not change. Borrow the completed slope selection for change
     * lists and replay just the affected nodes in the original lattice order. */
    float[] captureSlopeGround(int[] scratch) {
        if (!shapePending) return captureGround();
        shapeCuts = orderedLowering(shapeReference, scratch, true);
        shapePending = false;
        return shapeReference;
    }

    // Both incision and optional shape use this ordered sum. Only the shape
    // reference can be updated; the original rollback heights are read-only.
    private double orderedLowering(float[] before, int[] scratch, boolean refresh) {
        final int span = 8192;
        int nodes = before.length;
        int bands = Math.ceilDiv(nodes, span);
        int stride = scratch == null || bands == 0 ? 0 : scratch.length / bands;
        if (workers == null || workers.threads() <= 1 || bands < 4 || stride < 2) {
            double volume = lowering(before);
            if (refresh) System.arraycopy(state.z, 0, before, 0, nodes);
            return volume;
        }
        float[] ground = state.z;
        workers.forTasks(bands, band -> {
            int first = band * span, end = first + Math.min(span, nodes - first);
            int base = band * stride, count = 0;
            for (int i = first; i < end; i++) {
                float old = before[i];
                // Keep signed-zero changes and always evaluate non-finite differences.
                if (Float.isFinite(old) && Float.floatToRawIntBits(old) == Float.floatToRawIntBits(ground[i])) continue;
                if (++count == stride) {
                    count = -1; // Dense band: replay the entire interval without growing the buffer.
                    break;
                }
                scratch[base + count] = i;
            }
            scratch[base] = count;
        });
        double sum = 0.0;
        for (int band = 0; band < bands; band++) {
            int first = band * span, base = band * stride;
            int count = scratch[base];
            int length = count < 0 ? Math.min(span, nodes - first) : count;
            for (int k = 0; k < length; k++) {
                int i = count < 0 ? first + k : scratch[base + 1 + k];
                if ((flags[i] & NodeFlags.FIXED) == 0) sum += Math.max(0.0, (double) before[i] - ground[i]);
                if (refresh) before[i] = ground[i];
            }
        }
        return sum * state.lattice.cellArea();
    }

    private boolean forcedShapeInterval() {
        return datumChanges || (parameters.uplift() && parameters.upliftAdditive && oldLakeCount > 0);
    }

    private void finishShape() {
        if (!shapePending) return;
        shapeCuts = lowering(shapeReference);
        shapePending = false;
    }

    private double lowering(float[] before) {
        double sum = 0.0;
        for (int i = 0; i < before.length; i++) {
            if ((flags[i] & NodeFlags.FIXED) == 0) sum += Math.max(0.0, (double) before[i] - state.z[i]);
        }
        return sum * state.lattice.cellArea();
    }

    void beginRingSettlement() {
        if (!open || stage != Round6Contracts.Stage.SETTLEMENT || ringSettlement) {
            throw new IllegalStateException("ring bank outside settlement");
        }
        ringSettlement = true;
    }

    void closeRingSettlement(double offered, double retainedAtSources) {
        double residual = 0.0;
        for (double volume : ringMobile.values()) residual += Math.abs(volume);
        if (retainedAtSources != 0 || residual > 1e-11 * Math.max(1, offered)) {
            throw new IllegalStateException("ring bank has unresolved mobile balance: " + residual);
        }
    }

    void endRingSettlement() {
        ringSettlement = false;
        ringMobile.clear();
    }

    void recordRingCredit(LateralPlanation.RingCredit credit) {
        int node = credit.node();
        state.deposited.set(node, Math.min(state.alluvium[node], state.deposited.get(node) + credit.thickness()));
        state.flags[node] |= NodeFlags.FLOODPLAIN;
    }

    double pairedCarry() { return slopeMobileChange; }

    double pairedResidual() {
        finishShape();
        double residual = slopeCoverChange + slopeMobileChange;
        if (!Double.isFinite(residual) || Math.abs(residual) > slopeRoundingBound + Math.ulp(slopeCoverChange)) {
            throw new IllegalStateException("paired slope material does not balance: " + residual);
        }
        return residual;
    }

    double transportResidual(SedimentTransport.Report sediment) {
        double released = sediment.released - startReleased;
        double residual = released - (sediment.deposited - startLand) - (sediment.lakeFill - startLake)
            - (sediment.exported - startExport) - (sediment.unresolvedCarried - startRetainedCarry);
        double relative = Math.abs(residual) / Math.max(released, 1.0);
        if (!Double.isFinite(relative) || relative > parameters.sedimentTolerance) {
            throw new IllegalStateException("epoch transport ledger does not close: " + relative);
        }
        return residual * state.lattice.cellArea();
    }

    double validate(double[] maxByBand, RowParallel workers, float[] outletDatum, double scale) {
        account.checkClosed();
        int bands = maxByBand.length;
        workers.forTasks(bands, band -> {
            int n = state.lattice.size;
            int from = (int) ((long) band * n / bands);
            int to = (int) ((long) (band + 1) * n / bands);
            double max = 0.0;
            for (int i = from; i < to; i++) max = Math.max(max, validateNode(i, outletDatum, scale));
            maxByBand[band] = max;
        });
        double max = 0.0;
        for (double value : maxByBand) max = Math.max(max, value);
        return max;
    }

    private double validateNode(int i, float[] outletDatum, double scale) {
        if ((flags[i] & (NodeFlags.BASE | NodeFlags.WALL)) != (state.flags[i] & (NodeFlags.BASE | NodeFlags.WALL))) {
            throw new IllegalStateException("epoch changed ownership/boundary at node " + i);
        }
        if (!state.active(i)) {
            float outlet = outletDatum == null || state.wall(i) ? Float.NaN : state.outletDatum(outletDatum, i);
            float expected = outlet > state.seaLevel ? ErosionSolver.baseAt(outlet, state.seaLevel, scale) : oldLayers[0][i];
            if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(state.z[i])) {
                throw new IllegalStateException("epoch changed fixed ground at node " + i);
            }
            if (state.seaFill != null) {
                float fill = state.seaFill.get(i);
                if (!Float.isFinite(fill) || fill < 0f || (fill > 0f && (state.wall(i) || state.z0[i] + fill >= state.seaLevel))) {
                    throw new IllegalStateException("epoch sediment breached sea/base at node " + i);
                }
            }
            return 0.0;
        }
        float height = state.groundAt(i);
        if (!Float.isFinite(height) || !Float.isFinite(state.z0[i]) || !Float.isFinite(state.z[i])
            || !nonnegative(state.alluvium, i) || !nonnegative(state.supply, i)
            || !nonnegative(state.deposited, i) || !nonnegative(state.lakeBedFill, i)) {
            throw new IllegalStateException("invalid epoch material at node " + i);
        }
        int receiver = topology.receiver(i);
        if (receiver < 0 || topology.basinKey(i) < 0 ||
            !(topology.spill(receiver) < topology.spill(i) || (topology.spill(receiver) == topology.spill(i)
                && topology.flatRank(receiver) < topology.flatRank(i)))) {
            throw new IllegalStateException("cyclic or incomplete epoch Flow at node " + i);
        }
        int lake = state.lakeId.get(i);
        if (lake >= 0) {
            int outlet = state.lakeOutlet[lake];
            if (outlet < 0 || state.wall(outlet) || state.lakeId.get(outlet) == lake || height > state.lakeLevel[lake]
                || (state.lakeId.get(receiver) != lake && receiver != outlet)
                || topology.basinKey(outlet) != topology.basinKey(i) || topology.spill(i) > state.lakeLevel[lake]) {
                throw new IllegalStateException("bad epoch lake spill at node " + i + " lake " + lake);
            }
        }
        float oldHeight = oldLayers[0][i];
        if ((flags[i] & NodeFlags.LAKE) != 0) {
            float oldBed = datumChanges ? enteringBase(i) : state.bedAt(i);
            oldHeight = oldBed + (originalLakeFill == null ? 0f : lakeFill.at(i));
        }
        return Math.abs((double) height - oldHeight);
    }

    private static boolean nonnegative(float[] values, int node) {
        return values == null || nonnegative(values[node]);
    }

    private static boolean nonnegative(SparseColumn values, int node) {
        return values == null || nonnegative(values.get(node));
    }

    private static boolean nonnegative(float value) { return value >= 0f && Float.isFinite(value); }

    long entryMaterialBytes(boolean publish) {
        if (priorPorts == null) return 0L;
        long saved = priorTransfers == null ? 0 : AdaptiveMaterialRouting.snapshotBytes(priorTransfers.length);
        long result = publish ? AdaptiveMaterialRouting.sedimentBytes(priorPorts.size()) : 0;
        return Math.addExact(priorPorts.bytes(), Math.addExact(saved, result));
    }

    // Only the final receipt escapes runFixedEpochs. Prepare it before commit so that
    // a refusal still rolls back all material writes and leaves no published columns.
    void commit(ErosionSolver.Result result, boolean terminal) {
        commit(result, terminal, (epoch, failure) -> System.getLogger(EpochTransaction.class.getName())
            .log(System.Logger.Level.WARNING, "Rollback cleanup failed after committing " + epoch, failure));
    }

    void commit(ErosionSolver.Result result, boolean terminal, BiConsumer<Round6Contracts.EpochKey, Throwable> warning) {
        var sediment = terminal && priorPorts != null ? priorPorts.sediment(materialLease) : null;
        try {
            control.check();
            account.checkClosed();
            if (state.supply != null) checkBalance();
            if (state.epochWriteMask != null) state.epochWriteMask.commit();
        } catch (RuntimeException | Error failure) {
            if (sediment != null) {
                try {
                    AdaptiveMaterialRouting.retireSediment(sediment, materialLease);
                } catch (RuntimeException | Error refund) {
                    throw propagate(combine(failure, refund));
                }
            }
            throw failure;
        }
        // The mask and material are now committed. Transfer the receipt before
        // releasing the rollback bank so a close failure cannot trigger abort.
        open = false;
        if (sediment != null) result.adaptiveSediment = sediment;
        try {
            release(null);
        } catch (RuntimeException | Error failure) {
            if (fatal(failure)) throw failure;
            try {
                warning.accept(key, failure);
            } catch (RuntimeException | Error logging) {
                if (combine(failure, logging) != failure) throw logging;
            }
        }
    }

    void commit() {
        commit(null, false);
    }

    private double stock() {
        if (workers != null) {
            // Sum each whole layer in lattice order, including fixed nodes.
            workers.forTasks(3, layer -> stockSums[layer] = switch (layer) {
                case 0 -> sum(state.supply);
                case 1 -> sum(state.lakeBedFill);
                case 2 -> sum(state.seaFill);
                default -> throw new AssertionError(layer);
            });
            return summedStock();
        }
        return (sum(state.supply) + sum(state.lakeBedFill) + sum(state.seaFill)) * state.lattice.cellArea();
    }

    // The common value of these layers is zero, which changes no sum.
    private static double sum(SparseColumn layer) {
        double total = 0;
        if (layer != null) for (int node = layer.next(0); node < layer.size(); node = layer.next(node + 1)) total += layer.get(node);
        return total;
    }

    private double balanceResidual;
    private double wallRock, wallCover;

    void beginWallExchange() {
        if (!open || stage != Round6Contracts.Stage.SLOPE_RELAXATION) throw new IllegalStateException("wall phase");
        finishShape();
    }

    void recordWallExchange(ValleyWallRetreat.Report wall) {
        wallRock = wall.volume() - wall.cover();
        wallCover = wall.deposited() - wall.cover();
    }


    double balanceResidual() { return balanceResidual; }

    /** Mobile sediment plus lake and sea deposits. Transfers within this volume cancel. */
    private void checkBalance() {
        double area = state.lattice.cellArea();
        double submerged = 0.0;
        if (fringeSnapshot) {
            for (int i = 0; i < shapeReference.length; i++) {
                if (state.lakeId.get(i) >= 0) submerged += shapeReference[i];
            }
        }
        double cuts = account.volume(Round6Contracts.MaterialTransfer.BEDROCK_TO_MOBILE)
            + account.volume(Round6Contracts.MaterialTransfer.COVER_TO_MOBILE);
        double inputs = wallRock + incision + shapeCuts + legacyCapture + cuts + (report.settleCollapse - startCollapse + submerged) * area;
        // Export already includes shoals. An unresolved parcel is still stored in supply.
        double netExport = (report.exported - startExport - (report.seaShoal - startShoal)) * area;
        double outputs = (report.deposited - startLand) * area + dryBed + slopeCoverChange + wallCover
            + account.volume(Round6Contracts.MaterialTransfer.RELICT) + netExport;
        double closing = stock();
        double residual = openingStock - closing + inputs - outputs;
        balanceResidual = residual;
        double tolerance = parameters.sedimentTolerance * Math.max(1.0, report.released - startReleased) * area
            + slopeRoundingBound;
        if (!Double.isFinite(residual) || shapeCuts < -tolerance || Math.abs(residual) > tolerance) {
            throw new IllegalStateException("epoch material balance does not close: " + residual
                + " opening=" + openingStock + " inputs=" + inputs + " outputs=" + outputs + " closing=" + closing);
        }
    }

    void rollback() {
        if (!open) return;
        try {
            restore();
        } catch (RuntimeException | Error failure) {
            discard(failure);
            throw failure;
        }
        discard(null);
    }

    private void restore() {
        if (state.epochWriteMask != null) state.epochWriteMask.endEpoch();
        for (int slot = 0; slot < original.length; slot++) {
            float[] layer = original[slot];
            if (layer != null && oldLayers[slot] != null) System.arraycopy(oldLayers[slot], 0, layer, 0, layer.length);
        }
        if (cover != null) cover.restore(originalCover);
        for (int slot = 0; slot < loose.length; slot++) if (loose[slot] != null) loose[slot].restore(originalLoose[slot]);
        if (datumChanges && rtf != null) {
            // A fixed node keeps its base level, and rtf holds its outlet height instead.
            for (int i = 0; i < flags.length; i++) if ((flags[i] & NodeFlags.BASE) == 0) state.z0[i] = enteringBase(i);
        }
        state.minElevation = originalFloors;
        state.lakeBedFill = originalLakeFill;
        state.seaFill = originalSeaFill;
        if (state.minElevation != null) incisionFloor.restore(state.minElevation);
        if (state.lakeBedFill != null) lakeFill.restore(state.lakeBedFill);
        if (state.seaFill != null) seaFill.restore(state.seaFill);
        System.arraycopy(flags, 0, state.flags, 0, flags.length);
        lakeIds.restore(state.lakeId);
        state.lakeLevel = lakeLevelStorage;
        state.lakeOutlet = lakeOutletStorage;
        System.arraycopy(oldLakeLevels, 0, state.lakeLevel, 0, state.lakeLevel.length);
        System.arraycopy(oldLakeOutlets, 0, state.lakeOutlet, 0, state.lakeOutlet.length);
        state.lakeCount = oldLakeCount;
        state.lakesChanged = oldLakesChanged;
        state.fringeChanged = false;
        state.restoreSubmergedBeds(oldSubmergedBeds);
        state.adaptiveDatumScale = priorScale;
        state.finalSlopeCover = priorSlopeCover;
        state.corridor = oldCorridor;
        if (oldCorridor != null) System.arraycopy(savedCorridor, 0, oldCorridor, 0, savedCorridor.length);
        if (touched != null) {
            for (int i = 0; i < touched.length; i++) touched[i] = (oldTouched[i >>> 6] & 1L << i) != 0;
        }
        try {
            if (floors != null) floors.restore(state.floorRecord);
        } catch (RuntimeException | Error failure) {
            try {
                restoreTopology();
            } catch (RuntimeException | Error secondary) {
                if (combine(failure, secondary) != failure) throw secondary;
            }
            throw failure;
        }
        restoreTopology();
    }

    private void restoreTopology() {
        boolean rebuild = stage.ordinal() >= Round6Contracts.Stage.FLOW.ordinal() && priorKey != null;
        try {
            if (rebuild) topology.restore(priorKey, priorChanges);
        } finally {
            // Keep both arithmetic passes even if the old topology could not be rebuilt.
            if (priorPorts != null) priorPorts.restore(priorTransfers);
        }
        topology.restorePorts(priorPorts, rebuild);
    }

    @Override public Round6Contracts.EpochKey key() { return key; }
    @Override public Round6Contracts.Stage stage() { return stage; }
    @Override public Round6Contracts.Topology entryFlow() {
        if (stage.ordinal() >= Round6Contracts.Stage.FLOW.ordinal()) throw new IllegalStateException("entry Flow borrow ended");
        return topology;
    }
    @Override public Round6Contracts.Settings settings() {
        return parameters.round6();
    }
    @Override public Round6Contracts.DriverFields drivers() {
        if (state.epochDrivers != null) return state.epochDrivers;
        return new Round6Contracts.DriverFields() {
            @Override public float erodibility(int node) { return state.kRock[node]; }
            @Override public float runoff(int node) { return state.runoff[node]; }
            @Override public float bankResistance(int node) { return state.kRock[node]; }
            @Override public float sedimentSupply(int node) { return 1f; }
            @Override public Round6Contracts.ReliefHistory baseLevelHistory() {
                return new Round6Contracts.ReliefHistory(parameters.upliftFactor, parameters.upliftSteps, parameters.upliftAdditive);
            }
            @Override public double upliftRate() { return 0.0; }
            @Override public double climatePulse() { return parameters.climatePulse; }
        };
    }
    @Override public boolean writeAllowed(int node) {
        if (!open || !state.active(node) || state.lakeId.get(node) >= 0) return false;
        var mask = state.epochWriteMask;
        return mask == null || (stage == Round6Contracts.Stage.FINE_HISTORY ? mask.historyAllowed(node) : mask.land().get(node));
    }
    @Override public float ground(int node) { return state.groundAt(node); }
    @Override public float bedrock(int node) { return ground(node) - cover(node); }
    @Override public float cover(int node) { return state.alluvium == null ? 0f : state.alluvium[node]; }
    @Override public double mobileCubicBlocks(int node) {
        return ringSettlement ? ringMobile.getOrDefault(node, 0.0)
            : state.supply == null ? 0.0 : state.supply.get(node) * state.lattice.cellArea();
    }
    @Override public void putLayers(int node, float bedrockY, float coverBlocks) {
        if (!writeAllowed(node) || state.alluvium == null || !Float.isFinite(bedrockY) || !(coverBlocks >= 0f)
            || !Float.isFinite(bedrockY + coverBlocks)) {
            throw new IllegalArgumentException("invalid epoch layer write at " + node);
        }
        if (stage == Round6Contracts.Stage.SLOPE_RELAXATION || stage == Round6Contracts.Stage.FINE_HISTORY) {
            float previous = state.alluvium[node];
            double change = (double) coverBlocks - previous;
            if (stage == Round6Contracts.Stage.SLOPE_RELAXATION) {
                slopeCoverChange += change * state.lattice.cellArea();
                slopeRoundingBound += Math.ulp(coverBlocks) * state.lattice.cellArea();
            }
            if (state.deposited != null) {
                state.deposited.set(node, (float) Math.clamp(state.deposited.get(node) + change, 0.0, coverBlocks));
            }
        }
        state.z[node] = bedrockY + coverBlocks;
        state.alluvium[node] = coverBlocks;
    }
    @Override public void adjustMobile(int node, double volume) {
        if (!writeAllowed(node) || state.supply == null) throw new IllegalArgumentException("invalid mobile write at " + node);
        if (ringSettlement) {
            double prior = ringMobile.getOrDefault(node, 0.0);
            double updated = prior + volume;
            if (!Double.isFinite(updated) || updated < -1e-10 * Math.max(1, Math.abs(volume))) {
                throw new IllegalStateException("ring source overspent at " + node);
            }
            ringMobile.put(node, Math.max(0, updated));
            return;
        }
        double area = state.lattice.cellArea();
        float previous = state.supply.get(node);
        float updated = (float) (previous + volume / area);
        if (!(updated >= 0f) || !Float.isFinite(updated)) throw new IllegalArgumentException("invalid mobile balance at " + node);
        if (stage == Round6Contracts.Stage.SLOPE_RELAXATION) {
            slopeMobileChange += ((double) updated - previous) * area;
            slopeRoundingBound += Math.ulp(updated) * area;
        }
        state.supply.set(node, updated);
    }
    @Override public Round6Contracts.Ledger ledger() { return account; }
    SolveControl solveControl() { return control; }

    @Override public void checkCancelled() { control.check(); }

    private final class Account implements Round6Contracts.Ledger {
        private final Map<Round6Contracts.MaterialTransfer, Double> totals = new EnumMap<>(Round6Contracts.MaterialTransfer.class);
        private final Map<Long, Double> openAllowance = new HashMap<>();

        void clear() {
            totals.clear();
            openAllowance.clear();
        }

        void checkClosed() {
            if (!openAllowance.isEmpty()) throw new IllegalStateException("epoch with unclosed material allowance");
        }

        double volume(Round6Contracts.MaterialTransfer kind) {
            return totals.getOrDefault(kind, 0.0);
        }

        @Override public void transfer(Round6Contracts.MaterialTransfer kind, long from, long to, double volume) {
            if (!open || from < 0 || to < Round6Contracts.NO_KEY || !Double.isFinite(volume) || !(volume > 0.0)) {
                throw new IllegalArgumentException("invalid epoch transfer");
            }
            totals.merge(kind, volume, Double::sum);
        }

        @Override public boolean reserve(long allowance, long source, double volume) {
            if (!open || allowance < 0 || source < 0 || !Double.isFinite(volume) || !(volume > 0.0)) {
                throw new IllegalArgumentException("invalid epoch allowance");
            }
            return openAllowance.putIfAbsent(allowance, volume) == null;
        }

        @Override public void settle(long allowance, double volume) {
            Double reserved = openAllowance.get(allowance);
            if (reserved == null || !(volume >= 0.0) || volume > reserved) throw new IllegalArgumentException("epoch allowance overspent");
            openAllowance.remove(allowance);
        }
    }
}
