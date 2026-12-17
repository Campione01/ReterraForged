package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages.SparseLayer;

/** Private proposal with a reusable rollback bank for the legacy in-place stage kernels. */
final class EpochTransaction implements Round6Contracts.Proposal {
    private final ErosionState state;
    private final EpochDrainage topology;
    private final ErosionParameters parameters;
    private final SolveControl control;
    private final boolean[] touched;
    private final boolean[] oldTouched;
    private final byte[] flags;
    private final int[] lakeIds;
    private final float[][] oldLayers = new float[9][];
    private final float[][] original = new float[9][];
    private final EpochRollbackLayer[] backups = new EpochRollbackLayer[9];
    private final float[] shapeReference;
    private final SparseLayer lakeFill;
    private final SparseLayer seaFill;
    private final SparseLayer incisionFloor;
    private final EpochRollbackPages floors;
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

    EpochTransaction(ErosionState state, EpochDrainage topology, ErosionParameters parameters, SolveControl control,
                     boolean[] touched) {
        this.state = state;
        this.topology = topology;
        this.parameters = parameters;
        this.control = control;
        this.materialLease = control instanceof AdaptiveMaterialRouting.Lease lease ? lease : AdaptiveMaterialRouting.Lease.NONE;
        this.touched = touched;
        oldTouched = touched == null ? null : new boolean[touched.length];
        flags = new byte[state.lattice.size];
        lakeIds = new int[state.lattice.size];
        shapeReference = new float[state.lattice.size];
        lakeFill = new SparseLayer(state.lattice.size, 0f);
        seaFill = new SparseLayer(state.lattice.size, 0f);
        incisionFloor = new SparseLayer(state.lattice.size, Float.NEGATIVE_INFINITY);
        floors = new EpochRollbackPages(state.lattice.size);
    }

    void begin(Round6Contracts.EpochKey next, SedimentTransport.Report sediment, boolean datumChanges) {
        begin(next, sediment, datumChanges, null);
    }

    void begin(Round6Contracts.EpochKey next, SedimentTransport.Report sediment, boolean datumChanges,
               ErosionSolver.ProposalBudget budget) {
        if (open) throw new IllegalStateException("previous epoch proposal still open");
        try {
            capture(next, sediment, datumChanges, budget);
            if (state.epochWriteMask != null) state.epochWriteMask.begin(state.lattice.size);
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
        save(0, state.z);
        save(1, datumChanges ? state.z0 : null);
        saveBackup(2, state.lastDrop);
        saveBackup(3, state.alluvium);
        saveBackup(4, state.supply);
        save(5, state.lakeBedFill, lakeFill);
        save(6, state.seaFill, seaFill);
        saveBackup(7, state.deposited);
        save(8, state.minElevation, incisionFloor);
        System.arraycopy(state.flags, 0, flags, 0, flags.length);
        System.arraycopy(state.lakeId, 0, lakeIds, 0, lakeIds.length);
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
        if (touched != null) System.arraycopy(touched, 0, oldTouched, 0, touched.length);
        floors.save(state.floorRecord, control);
        startReleased = sediment.released;
        startLand = sediment.deposited;
        startLake = sediment.lakeFill;
        startExport = sediment.exported;
        startRetainedCarry = sediment.unresolvedCarried;
        report = sediment;
        startShoal = sediment.seaShoal;
        startCollapse = sediment.settleCollapse;
        openingStock = stock();
        incision = shapeCuts = shapeStart = dryBed = legacyCapture = 0.0;
        shapePending = fringeSnapshot = false;
        slopeCoverChange = 0.0;
        slopeMobileChange = 0.0;
        slopeRoundingBound = 0.0;
        account.clear();
    }

    private void discard(Throwable primary) {
        open = false;
        Arrays.fill(original, null);
        Arrays.fill(oldLayers, null);
        Arrays.fill(backups, null);
        lakeFill.clear();
        seaFill.clear();
        incisionFloor.clear();
        floors.clear();
        priorSlopeCover = null;
        oldSubmergedBeds = null;
        lakeLevelStorage = null;
        lakeOutletStorage = null;
        oldCorridor = savedCorridor = null;
        report = null;
        endRingSettlement();
        account.clear();
        release(primary);
    }

    private void release(Throwable primary) {
        try {
            releaseMaterial();
        } catch (RuntimeException | Error failure) {
            if (primary == null) {
                floors.close(failure);
                throw failure;
            }
            if (failure != primary) primary.addSuppressed(failure);
        }
        floors.close(primary);
    }

    // Topology restoration may itself need memory. Preserve the initiating failure,
    // even if an allocator rejects the rebuild with the same exception instance.
    void abort(Throwable primary) {
        if (!open) {
            discard(primary);
            return;
        }
        try {
            rollback();
        } catch (RuntimeException | Error secondary) {
            if (secondary != primary) primary.addSuppressed(secondary);
        }
    }

    private void save(int slot, float[] layer) {
        original[slot] = layer;
        if (layer == null) return;
        if (oldLayers[slot] == null) oldLayers[slot] = new float[layer.length];
        System.arraycopy(layer, 0, oldLayers[slot], 0, layer.length);
    }

    private void save(int slot, float[] layer, SparseLayer sparse) {
        original[slot] = layer;
        sparse.save(layer, control);
    }

    private void saveBackup(int slot, float[] layer) {
        original[slot] = layer;
        if (layer == null) {
            backups[slot] = null;
            return;
        }
        if (backups[slot] == null) backups[slot] = new EpochRollbackLayer(layer.length);
        backups[slot].save(layer);
    }

    long rollbackLayerPayload() {
        long bytes = 0;
        for (EpochRollbackLayer backup : backups) if (backup != null) bytes += backup.payloadBytes();
        return bytes;
    }

    /** Distinct rollback storage retained across a synchronous graph call. Do not include original
     * arrays or the flag, lake ID, shape and touched buffers already counted by runFixedEpochs. */
    long retainedRollbackBytes() {
        long bytes = rollbackLayerPayload();
        for (float[] layer : oldLayers) if (layer != null) bytes += (long) Float.BYTES * layer.length;
        bytes += lakeFill.payload() + seaFill.payload() + incisionFloor.payload();
        bytes += (long) Float.BYTES * oldLakeLevels.length + (long) Integer.BYTES * oldLakeOutlets.length;
        if (oldSubmergedBeds != null) bytes += (long) (Integer.BYTES + Float.BYTES) * oldSubmergedBeds.nodes().length;
        if (savedCorridor != null) bytes += savedCorridor.length;
        return bytes + floors.payload();
    }

    void stage(Round6Contracts.Stage next) {
        stage = next;
        control.check();
        if (!open || state.supply == null) return;
        switch (next) {
            case TRANSPORT -> incision = lowering(oldLayers[0]);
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
                        shapeReference[i] = state.lakeId[i] < 0 ? state.alluvium[i] : 0f;
                    }
                    fringeSnapshot = true;
                }
            }
            default -> {}
        }
    }

    /** Both inherited optional shape kernels only lower. Their accepted cuts buy the released material. */
    void beginOptionalShape() {
        state.beginOptionalShape(captureGround());
        if (state.supply == null) return;
        if (oldLakeCount > 0) {
            for (int i = 0; i < lakeIds.length; i++) {
                if (lakeIds[i] >= 0 && state.lakeId[i] < 0) dryBed += state.alluvium[i];
            }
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

    private boolean forcedShapeInterval() {
        return original[1] != null || (parameters.uplift() && parameters.upliftAdditive && oldLakeCount > 0);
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
        state.deposited[node] = Math.min(state.alluvium[node], state.deposited[node] + credit.thickness());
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
            float expected = outletDatum != null && !state.wall(i) && outletDatum[i] > state.seaLevel
                ? ErosionSolver.baseAt(outletDatum[i], state.seaLevel, scale) : oldLayers[0][i];
            if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(state.z[i])) {
                throw new IllegalStateException("epoch changed fixed ground at node " + i);
            }
            if (state.seaFill != null) {
                float fill = state.seaFill[i];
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
        int lake = state.lakeId[i];
        if (lake >= 0) {
            int outlet = state.lakeOutlet[lake];
            if (outlet < 0 || state.wall(outlet) || state.lakeId[outlet] == lake || height > state.lakeLevel[lake]
                || (state.lakeId[receiver] != lake && receiver != outlet)
                || topology.basinKey(outlet) != topology.basinKey(i) || topology.spill(i) > state.lakeLevel[lake]) {
                throw new IllegalStateException("bad epoch lake spill at node " + i + " lake " + lake);
            }
        }
        float oldHeight = oldLayers[0][i];
        if ((flags[i] & NodeFlags.LAKE) != 0) {
            float oldBed = original[1] == null ? state.bed()[i] : oldLayers[1][i];
            oldHeight = oldBed + (original[5] == null ? 0f : lakeFill.at(i));
        }
        return Math.abs((double) height - oldHeight);
    }

    private static boolean nonnegative(float[] values, int node) {
        return values == null || (values[node] >= 0f && Float.isFinite(values[node]));
    }

    private void releaseMaterial() {
        double[] snapshot = priorTransfers;
        priorTransfers = null;
        priorPorts = null;
        topology.unpinMaterial();
        AdaptiveMaterialRouting.retireSnapshot(snapshot, materialLease);
    }

    long entryMaterialBytes(boolean publish) {
        if (priorPorts == null) return 0L;
        long saved = priorTransfers == null ? 0 : AdaptiveMaterialRouting.snapshotBytes(priorTransfers.length);
        long result = publish ? AdaptiveMaterialRouting.sedimentBytes(priorPorts.size()) : 0;
        return Math.addExact(priorPorts.bytes(), Math.addExact(saved, result));
    }

    // Only the final receipt escapes runFixedEpochs. Prepare it before commit so that
    // a refusal still rolls back all material writes and leaves no published columns.
    void commit(ErosionSolver.Result result, boolean terminal) {
        var sediment = terminal && priorPorts != null ? priorPorts.sediment(materialLease) : null;
        try {
            commit();
        } catch (RuntimeException | Error failure) {
            if (sediment != null) AdaptiveMaterialRouting.retireSediment(sediment, materialLease);
            throw failure;
        }
        if (sediment != null) result.adaptiveSediment = sediment;
    }

    void commit() {
        control.check();
        account.checkClosed();
        if (state.supply != null) checkBalance();
        if (state.epochWriteMask != null) state.epochWriteMask.commit();
        open = false;
        release(null);
    }

    private double stock() {
        return (sum(state.supply) + sum(state.lakeBedFill) + sum(state.seaFill)) * state.lattice.cellArea();
    }

    private static double sum(float[] layer) {
        double total = 0;
        if (layer != null) for (float value : layer) total += value;
        return total;
    }

    /** Mobile sediment plus lake and sea deposits. Transfers within this volume cancel. */
    private void checkBalance() {
        double area = state.lattice.cellArea();
        double submerged = 0.0;
        if (fringeSnapshot) {
            for (int i = 0; i < shapeReference.length; i++) {
                if (state.lakeId[i] >= 0) submerged += shapeReference[i];
            }
        }
        double cuts = account.volume(Round6Contracts.MaterialTransfer.BEDROCK_TO_MOBILE)
            + account.volume(Round6Contracts.MaterialTransfer.COVER_TO_MOBILE);
        double inputs = incision + shapeCuts + legacyCapture + cuts + (report.settleCollapse - startCollapse + submerged) * area;
        // Export already includes shoals. An unresolved parcel is still stored in supply.
        double netExport = (report.exported - startExport - (report.seaShoal - startShoal)) * area;
        double outputs = (report.deposited - startLand) * area + dryBed + slopeCoverChange
            + account.volume(Round6Contracts.MaterialTransfer.RELICT) + netExport;
        double closing = stock();
        double residual = openingStock - closing + inputs - outputs;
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
            if (layer != null && backups[slot] != null) backups[slot].restore(layer);
        }
        state.minElevation = original[8];
        state.lakeBedFill = original[5];
        state.seaFill = original[6];
        if (state.minElevation != null) incisionFloor.restore(state.minElevation);
        if (state.lakeBedFill != null) lakeFill.restore(state.lakeBedFill);
        if (state.seaFill != null) seaFill.restore(state.seaFill);
        System.arraycopy(flags, 0, state.flags, 0, flags.length);
        System.arraycopy(lakeIds, 0, state.lakeId, 0, lakeIds.length);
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
        if (touched != null) System.arraycopy(oldTouched, 0, touched, 0, oldTouched.length);
        try {
            floors.restore(state.floorRecord);
        } catch (RuntimeException | Error failure) {
            try {
                restoreTopology();
            } catch (RuntimeException | Error secondary) {
                if (failure != secondary) failure.addSuppressed(secondary);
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
        if (!open || !state.active(node) || state.lakeId[node] >= 0) return false;
        var mask = state.epochWriteMask;
        return mask == null || (stage == Round6Contracts.Stage.FINE_HISTORY ? mask.historyAllowed(node) : mask.land().get(node));
    }
    @Override public float ground(int node) { return state.groundAt(node); }
    @Override public float bedrock(int node) { return ground(node) - cover(node); }
    @Override public float cover(int node) { return state.alluvium == null ? 0f : state.alluvium[node]; }
    @Override public double mobileCubicBlocks(int node) {
        return ringSettlement ? ringMobile.getOrDefault(node, 0.0)
            : state.supply == null ? 0.0 : state.supply[node] * state.lattice.cellArea();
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
                state.deposited[node] = (float) Math.clamp(state.deposited[node] + change, 0.0, coverBlocks);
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
        float previous = state.supply[node];
        float updated = (float) (previous + volume / area);
        if (!(updated >= 0f) || !Float.isFinite(updated)) throw new IllegalArgumentException("invalid mobile balance at " + node);
        if (stage == Round6Contracts.Stage.SLOPE_RELAXATION) {
            slopeMobileChange += ((double) updated - previous) * area;
            slopeRoundingBound += Math.ulp(updated) * area;
        }
        state.supply[node] = updated;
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
