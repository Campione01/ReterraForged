package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.LinkedHashMap;

/**
 * Bench-only, coordinator-side witness for the T2 seed-14 lake. The outlet is not
 * necessarily the lowest rim cell or the crest setting the certified spill.
 * Keep one epoch of changes on the small set encountered by the wet pass, then
 * print only the actual controls, the start of their route and the two probes.
 * No second lattice pass, solver scratch, result payload or cross-solve state.
 */
final class LakeControlTrace {
    static final int LAKE = 26;
    private static final int MAX_COLUMNS = 1024;
    private static final int MAX_LINKS = 2048;

    static LakeControlTrace open(ErosionState st, EpochDrainage topology, ErosionParameters p) {
        // p.seed is the mixed evolution seed. Identify the island by its material grid.
        if (!Boolean.getBoolean("rtf.fluvial.memoryMetrics") || !Boolean.getBoolean("rtf.fluvial.publicationMetrics")
                || st.epochOriginX != 11904 || st.epochOriginZ != -29376 || st.lattice.spacing != 8
                || st.lattice.width != 1537 || st.lattice.height != 1561) return null;
        return new LakeControlTrace(st, topology, p);
    }

    private final ErosionState st;
    private final EpochDrainage topology;
    private final ErosionParameters p;
    private final LinkedHashMap<Integer, Column> columns = new LinkedHashMap<>();
    private int epoch;
    private boolean truncated;

    private LakeControlTrace(ErosionState st, EpochDrainage topology, ErosionParameters p) {
        this.st = st;
        this.topology = topology;
        this.p = p;
        topology.traceHeights();
    }

    private static final class Column {
        final ArrayList<Change> changes = new ArrayList<>();
        boolean selected;
    }

    private record Change(String phase, Material value) {}
    private record Material(float z, float datum, float floor, float bed, float fill, float cover, float loose,
                            float deposited, float drop, int flags, int member, boolean allowed,
                            int receiver, float area, float spill, int rank, long basin) {}

    private int outlet() { return LAKE < st.lakeCount ? st.lakeOutlet[LAKE] : -1; }
    private float level() { return LAKE < st.lakeCount ? st.lakeLevel[LAKE] : Float.NaN; }
    private static float at(float[] values, int i) { return values == null || i < 0 ? Float.NaN : values[i]; }
    private static float at(SparseColumn values, int i) { return values == null || i < 0 ? Float.NaN : values.get(i); }

    private void log(String kind, Object... fields) {
        DiagnosticLine.print("RTF_LAKE_", kind, " arm=", st.regularEvolution ? "Grid" : "Native",
            " epoch=", epoch, " lake=", LAKE, " ", DiagnosticLine.join(fields));
    }

    private void watch(int node, boolean selected) {
        if (node < 0) return;
        Column c = columns.get(node);
        if (c == null) {
            if (columns.size() == MAX_COLUMNS) {
                truncated = true;
                return;
            }
            columns.put(node, c = new Column());
        }
        c.selected |= selected;
    }

    // Called in the existing wet pass. A lifted bed can itself become the next sill.
    void wet(int node) {
        watch(node, false);
        for (int off : st.lattice.offset) if (st.lakeId.get(node + off) != LAKE) watch(node + off, false);
    }

    void begin(int epoch) {
        this.epoch = epoch;
        if (epoch == 0) log("CONFIG", "solverSeed=", p.seed, " steps=", p.steps,
            " kdt=", p.incisionPerStep(), " threshold=", p.streamPowerThreshold,
            " exponent=", p.thresholdRockExponent, " channelHeadArea=", p.channelHeadArea,
            " areaFloodplain=", p.areaFloodplain, " alluvialSlope=", p.alluvialSlope,
            " coverRatio=", p.coverRatio, " cap=", p.maxIncision, " soft=", p.softIncisionCap,
            " cliff=", p.cliffSlope, " inherited=", p.inheritedSlopeFactor,
            " pathFields=node,surface,area,cover,drop,spill,rank,member");
        // Nearest material nodes to the gained shore and the common wet interior.
        watch(1326 * st.lattice.width + 365, true); // (14824, -18768)
        watch(1337 * st.lattice.width + 367, true); // (14840, -18680)
        if (topology.key() != null) selectRoute(outlet());
        sample(epoch == 0 ? "conditioned" : topology.key() == null ? "beltEntry" : "entry");
    }

    private void selectRoute(int i) {
        for (int hop = 0; i >= 0 && hop < 5; hop++) {
            watch(i, true);
            i = topology.receiver(i);
        }
    }

    // Between rebuilds, the receiver, area, spill and rank describe the entering
    // flow used by the operators, even when the proposed ground has already moved.
    void sample(String phase) {
        int outlet = outlet();
        boolean routed = topology.key() != null;
        watch(outlet, true);
        log("STAGE", "phase=", phase, " level=", level(), " outlet=", outlet,
            " outletZ=", at(st.z, outlet), " scale=", st.adaptiveDatumScale);
        for (var entry : columns.entrySet()) {
            int i = entry.getKey();
            var changes = entry.getValue().changes;
            var value = new Material(st.z[i], st.z0[i], at(st.minElevation, i), st.bedAt(i),
                at(st.lakeBedFill, i), at(st.alluvium, i), at(st.supply, i), at(st.deposited, i),
                st.lastDrop.get(i), st.flags[i] & 255, st.lakeId.get(i), st.epochLandAllowed(i),
                routed ? topology.receiver(i) : -1, routed ? (float) topology.weightedArea(i) : Float.NaN,
                routed ? topology.tracedSpill(i) : Float.NaN, routed ? topology.flatRank(i) : -1,
                routed ? topology.basinKey(i) : -1);
            if (changes.isEmpty() || !changes.getLast().value().equals(value)) changes.add(new Change(phase, value));
        }
    }

    void event(String reason, int wet, int control, float threshold) {
        watch(wet, true);
        selectRoute(control);
        log("EVENT", "reason=", reason, " level=", level(), " outlet=", outlet(),
            " wet=", wet, " wetZ=", at(st.z, wet), " control=", control,
            " controlZ=", at(st.z, control), " threshold=", threshold);
    }

    void drain(int wet, float threshold) {
        // selectDirty encodes just the wet witness. Recover its first matching edge
        // after the worker barrier, before the coordinator changes any lake IDs.
        for (int off : st.lattice.offset) {
            int j = wet + off;
            if (st.lakeId.get(j) != LAKE && st.active(j) && st.z[j] < threshold) {
                event("drain", wet, j, threshold);
                break;
            }
        }
    }

    void route(String phase) {
        int outlet = outlet();
        if (outlet < 0) return;
        int i = outlet, crest = -1, length = 0, last = -1;
        float high = Float.NEGATIVE_INFINITY;
        var path = new StringBuilder();
        while (i >= 0 && length < MAX_LINKS) {
            int id = st.lakeId.get(i);
            float surface = id < 0 ? st.z[i] : st.lakeLevel[id];
            if (surface > high) {
                high = surface;
                crest = i;
            }
            if (length++ > 0) path.append('/');
            path.append(i).append(',').append(surface).append(',').append((float) topology.weightedArea(i))
                .append(',').append(at(st.alluvium, i)).append(',').append(st.lastDrop.get(i))
                .append(',').append(topology.tracedSpill(i)).append(',').append(topology.flatRank(i)).append(',').append(id);
            last = i;
            i = topology.receiver(i);
        }
        selectRoute(outlet);
        selectRoute(crest);
        log("ROUTE", "phase=", phase, " flowEpoch=", topology.key().epoch(),
            " outlet=", outlet, " spill=", topology.tracedSpill(outlet),
            " crest=", crest, " high=", high, " last=", last, " terminal=", topology.terminal(last),
            " length=", length, " truncated=", (i >= 0), " path=", path);
    }

    void finish(String phase) {
        route(phase);
        sample(phase);
        for (var entry : columns.entrySet()) {
            var c = entry.getValue();
            if (c.selected) {
                int i = entry.getKey();
                boolean supplied = st.epochDrivers != null && st.epochDrivers.hasSedimentSupply();
                float driver = supplied ? st.epochDrivers.sedimentSupply(i) : Float.NaN;
                for (var change : c.changes) {
                    log("NODE", "node=", i, " x=", (int) topology.x(i), " worldZ=", (int) topology.z(i),
                        " rock=", st.kRock[i], " critical=", st.criticalSlopeAt(i), " driver=", driver,
                        " phase=", change.phase(), " ", change.value());
                }
            }
            c.changes.clear();
            c.selected = false;
        }
        log("END", "phase=", phase, " columns=", columns.size(), " truncated=", truncated);
    }
}
