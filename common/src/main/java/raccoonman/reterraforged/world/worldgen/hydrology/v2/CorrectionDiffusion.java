package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 3.2. One explicit (Jacobi) step of isotropic 9-point diffusion of the correction {@code dz = z - z0} on hillslope
 * nodes, applied lowering-only: it rounds the shoulders of new valleys without filling gullies or raising any node, which
 * keeps every receiver link valid for the repair pass. RTF's own relief (z0) is never diffused.
 * <p>
 * 5b (hillslopeRhoMax > 0): the nonlinear hillslope flux. Each pair's weight is divided by 1 - rho^2, rho = S / Sc
 * (S the slope of the working surface between the two, Sc the critical slope of the node being lowered, raised toward
 * hillslopeCliffSlope by its cliff share), capped at hillslopeRhoMax: where a cut stands near its critical slope it spreads
 * fast and the wall retreats, on gentle ground it hardly moves, and around a node with no correction nothing moves. Still
 * lowering only; with sediment transport the lowered volume is set loose at the node and routed by the sediment pass.
 * The amplification acts only within hillslopeZoneMargin nodes of the valley zone (every river node, area at least
 * areaHillslopeMax, the incision stage has cut); farther out the flux is the linear diffusion, so it does not carry the wall
 * up RTF's steep relief.
 */
public final class CorrectionDiffusion {
    // Filled basins carry dz > 0 that is fill, not fluvial correction: diffusing it would lower every filled node below its
    // epsilon-graded receiver on every step.
    private static final int EXCLUDED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FLOODPLAIN | NodeFlags.FILLED;
    private static final int ZERO_CORRECTION = NodeFlags.BASE | NodeFlags.LAKE | NodeFlags.FILLED;

    /** Heap bytes of the three columns. */
    static long columnBytes(int nodes, HeapRegions regions) { return 2 * regions.bytes((long) Float.BYTES * nodes) + regions.bytes(nodes); }
    private final Lattice lattice;
    private final float[] next;
    /** 5b: 1 / Sc of the hillslope flux per node (active nodes; +inf elsewhere), filled on first use. */
    private float[] inverseCritical;
    /** 5b: bit 1 node in the valley zone (a river node the incision stage cut), bit 2 within the margin of it. */
    private byte[] zone;

    public CorrectionDiffusion(Lattice lattice) {
        this.lattice = lattice;
        this.next = new float[lattice.size];
    }

    long heldBytes(HeapRegions regions) { return regions.bytes(next) + regions.bytes(inverseCritical) + regions.bytes(zone); }

    private static boolean eligible(byte flag, float area, double areaMax) {
        return (flag & EXCLUDED) == 0 && area < areaMax;
    }

    private static double correction(ErosionState st, int j) {
        return (st.flags[j] & ZERO_CORRECTION) != 0 ? 0.0 : (double) st.z[j] - st.z0[j];
    }

    private static double neighbourCorrection(ErosionState st, int from, int to, double center) {
        return st.epochLandAllowed(to) && st.sameEpochBasin(from, to) ? correction(st, to) : center;
    }

    /** Phase one for rows [rowFrom, rowTo): reads z only. */
    public void proposeRows(ErosionState st, FlowRouting routing, ErosionParameters p, int rowFrom, int rowTo) {
        if (p.hillslopeRhoMax > 0.0) {
            proposeNonlinear(st, routing, p, rowFrom, rowTo);
            return;
        }
        int[] off = lattice.offset;
        double c = p.diffusion / 6.0;
        double areaMax = p.areaHillslopeMax;
        float[] area = routing.area;
        byte[] flags = st.flags;
        for (int i = rowFrom * lattice.width, e = rowTo * lattice.width; i < e; i++) {
            if (!eligible(flags[i], area[i], areaMax) || !st.epochLandAllowed(i)) continue;
            double center = correction(st, i);
            double axis = neighbourCorrection(st, i, i + off[0], center) + neighbourCorrection(st, i, i + off[2], center)
                + neighbourCorrection(st, i, i + off[4], center) + neighbourCorrection(st, i, i + off[6], center);
            double diag = neighbourCorrection(st, i, i + off[1], center) + neighbourCorrection(st, i, i + off[3], center)
                + neighbourCorrection(st, i, i + off[5], center) + neighbourCorrection(st, i, i + off[7], center);
            next[i] = (float) (center + c * (4.0 * axis + diag - 20.0 * center));
        }
    }

    /** 5b: critical slope of node j for the hillslope flux (its rock's, raised toward the cliff slope by its cliff share). */
    private static double fluxCritical(ErosionState st, ErosionParameters p, int j) {
        double sc = st.criticalSlopeAt(j);
        float[] cliff = st.cliff;
        if (cliff != null && cliff[j] > 0f && p.hillslopeCliffSlope > sc) sc += cliff[j] * (p.hillslopeCliffSlope - sc);
        return sc;
    }

    /** 5b: fills the per-node 1 / Sc of the hillslope flux; the coordinator calls it before the first row pass. */
    public void prepare(ErosionState st, ErosionParameters p) {
        if (p.hillslopeRhoMax <= 0.0 || inverseCritical != null) return;
        float[] inv = new float[lattice.size];
        for (int i = 0; i < inv.length; i++) {
            double sc = st.active(i) ? fluxCritical(st, p, i) : 0.0;
            inv[i] = sc > 0.0 ? (float) (1.0 / sc) : Float.POSITIVE_INFINITY;
        }
        inverseCritical = inv;
    }

    /**
     * 5b: adds the river nodes this step's incision stage cut to the valley zone and marks the margin around them;
     * serial, before the row passes of the step.
     */
    public void markZone(ErosionState st, FlowRouting routing, ErosionParameters p) {
        if (p.hillslopeRhoMax <= 0.0 || st.epochWriteMask != null) return;
        if (zone == null) zone = new byte[lattice.size];
        SparseColumn drop = st.lastDrop;
        float[] area = routing.area;
        double head = p.areaHillslopeMax;
        int w = lattice.width;
        int h = lattice.height;
        int m = p.hillslopeZoneMargin;
        for (int i = 0; i < zone.length; i++) {
            if ((zone[i] & 1) != 0 || !(drop.get(i) > 0f) || area[i] < head) continue;
            zone[i] |= 1;
            int x = i % w;
            int z = i / w;
            for (int zz = Math.max(0, z - m); zz <= Math.min(h - 1, z + m); zz++) {
                for (int xx = Math.max(0, x - m); xx <= Math.min(w - 1, x + m); xx++) zone[zz * w + xx] |= 2;
            }
        }
    }

    private void proposeNonlinear(ErosionState st, FlowRouting routing, ErosionParameters p, int rowFrom, int rowTo) {
        float[] invSc = inverseCritical;
        int[] off = lattice.offset;
        double[] inv = lattice.inverseDistance;
        double c = p.diffusion / 6.0;
        double rhoMax = p.hillslopeRhoMax;
        double areaMax = p.areaHillslopeMax;
        float[] area = routing.area;
        byte[] flags = st.flags;
        float[] z = st.z;
        double[] cn = new double[8];
        for (int i = rowFrom * lattice.width, e = rowTo * lattice.width; i < e; i++) {
            if (!eligible(flags[i], area[i], areaMax) || !st.epochLandAllowed(i)) continue;
            double ci = correction(st, i);
            boolean differs = false;
            for (int k = 0; k < 8; k++) {
                double cj = neighbourCorrection(st, i, i + off[k], ci);
                cn[k] = cj;
                differs |= cj != ci;
            }
            if (!differs) {
                next[i] = (float) ci;
                continue;
            }
            // Node i is the one lowered, so its own rock's critical slope sets the factor of all its pairs; outside the valley
            // zone's margin the pairs keep their linear weight.
            double scale = st.epochWriteMask != null || (zone != null && (zone[i] & 2) != 0) ? invSc[i] : 0.0;
            double zi = z[i];
            double sum = 0.0;
            for (int k = 0; k < 8; k++) {
                double rho = Math.min(Math.abs(zi - z[i + off[k]]) * inv[k] * scale, rhoMax);
                sum += ((k & 1) == 0 ? 4.0 : 1.0) * (cn[k] - ci) / (1.0 - rho * rho);
            }
            next[i] = (float) (ci + c * sum);
        }
    }

    /** Phase two for rows [rowFrom, rowTo): lowers eligible nodes to z0 + proposed correction. */
    public void applyRows(ErosionState st, FlowRouting routing, ErosionParameters p, int rowFrom, int rowTo) {
        double areaMax = p.areaHillslopeMax;
        float[] area = routing.area;
        byte[] flags = st.flags;
        float[] z = st.z;
        float[] z0 = st.z0;
        SparseColumn supply = st.supply;
        for (int i = rowFrom * lattice.width, e = rowTo * lattice.width; i < e; i++) {
            if (!eligible(flags[i], area[i], areaMax) || !st.epochLandAllowed(i)) continue;
            float proposed = (float) ((double) z0[i] + next[i]);
            if (proposed < z[i]) {
                float zn = st.floorAt(i, proposed, z[i]);
                if (supply != null && zn < z[i]) {
                    supply.add(i, z[i] - zn);
                    st.takeAlluvium(i, (double) z[i] - zn);
                }
                z[i] = zn;
            }
        }
    }

    /** Post-settlement finite-volume faces. The caller supplies the prospective eligible slots in canonical order. */
    static final class Paired {
        private final Lattice lattice;
        private final NodeRanks position;
        private double[] east = {}, south = {}, outgoingScale = {}, incomingScale = {};

        Paired(Lattice lattice) {
            this.lattice = lattice;
            position = new NodeRanks(lattice.size);
        }

        long retainedFaceBytes() { return NodeRanks.bytes(lattice.size) + columnBytes(); }

        /** Heap bytes of the columns with one entry for each slot. They only grow. */
        long columnBytes() {
            return SolverColumns.bytes(east) + SolverColumns.bytes(south) + SolverColumns.bytes(outgoingScale)
                + SolverColumns.bytes(incomingScale);
        }

        /** Heap bytes that a pass over so many slots allocates before it drops the old columns. */
        long missingBytes(int slots) { return slots <= east.length ? 0L : 4L * Double.BYTES * slots; }

        record Report(double pairedCubicBlocks, double carriedCubicBlocks, double talusCubicBlocks,
                      double discretizationResidual) {}

        @FunctionalInterface
        interface Provenance {
            void credit(int donor, int recipient, double volume, boolean talus);
        }

        Report apply(Round6Contracts.Proposal p, int[] slots, java.util.BitSet banks,
                java.util.BitSet channels, ErosionParameters params, RowParallel parallel, Provenance provenance) {
            return apply(p, slots, banks, channels, params, parallel, provenance, null);
        }

        Report apply(Round6Contracts.Proposal p, int[] slots, java.util.BitSet banks,
                java.util.BitSet channels, ErosionParameters params, RowParallel parallel, Provenance provenance,
                int[] scratch) {
            if (p.stage() != Round6Contracts.Stage.SLOPE_RELAXATION || p.entryFlow().nodeCount() != lattice.size) {
                throw new IllegalArgumentException("Paired flux requires the post-settlement lattice proposal");
            }
            if (slots.length == 0 || params.diffusion == 0.0) return new Report(0, 0, 0, 0);
            if (east.length < slots.length) {
                east = new double[slots.length];
                south = new double[slots.length];
                outgoingScale = new double[slots.length];
                incomingScale = new double[slots.length];
            }
            var flow = p.entryFlow();
            int[] refused = new int[Math.ceilDiv(slots.length, 1024)];
            parallel.forTasks(refused.length, band -> {
                int at = band * 1024, end = Math.min(slots.length - at, 1024) + at;
                while (at < end && faceOwner(p, banks, slots, at)) at++;
                refused[band] = at < end ? at : -1;
            });
            for (int at : refused) if (at >= 0) throw new IllegalArgumentException("Invalid slope face owner " + slots[at]);
            try {
                for (int node : slots) position.add(node);
                position.number();
                int coordinates = lattice.width;
                parallel.forTasks(Math.ceilDiv(slots.length, 1024), band -> {
                    for (int i = band * 1024, end = Math.min(slots.length, i + 1024); i < end; i++) {
                        int node = slots[i];
                        east[i] = node % coordinates == coordinates - 1 ? 0 :
                            request(p, node, node + 1, channels, params);
                        south[i] = node >= lattice.size - coordinates ? 0 :
                            request(p, node, node + coordinates, channels, params);
                    }
                });
                parallel.forTasks(Math.ceilDiv(slots.length, 1024), band -> {
                    for (int i = band * 1024, end = Math.min(slots.length, i + 1024); i < end; i++) {
                        scales(p, slots[i], i, channels);
                    }
                });
                p.checkCancelled();
                int[] faces = p instanceof EpochTransaction && slots.length >= 4096 && parallel.threads() > 1
                    && scratch != null && scratch != slots && scratch.length >= slots.length ? scratch : null;
                if (faces != null) prepareSettlement(p, slots, channels, params, parallel, faces);
                return settle(p, slots, channels, params, provenance, faces);
            } finally {
                position.clear();
            }
        }

        private boolean faceOwner(Round6Contracts.Proposal p, java.util.BitSet banks, int[] slots, int at) {
            var flow = p.entryFlow();
            int node = slots[at];
            return node > (at == 0 ? -1 : slots[at - 1]) && node < lattice.size && flow.owned(node) && p.writeAllowed(node)
                && flow.ownedArea(node) > 0.0 && Double.isFinite(flow.ownedArea(node))
                && flow.terminal(node) == Round6Contracts.Terminal.NONE && !banks.get(node);
        }

        private double request(Round6Contracts.Proposal p, int a, int b, java.util.BitSet channel,
                ErosionParameters params) {
            if (position.at(b) == 0 || p.entryFlow().basinKey(a) != p.entryFlow().basinKey(b)) return 0.0;
            double fall = (double) p.ground(a) - p.ground(b);
            int donor = fall > 0 ? a : b;
            if (fall == 0 || channel.get(donor) || p.cover(donor) <= 0) return 0.0;
            double area = Math.min(p.entryFlow().ownedArea(a), p.entryFlow().ownedArea(b));
            double bank = p.drivers().bankResistance(donor);
            double slope = Math.abs(fall) / lattice.spacing;
            double critical = critical(p, params, donor);
            double rho = Math.min(params.hillslopeRhoMax, slope / critical);
            double k = params.diffusion * area * (1.0 - 0.75 * bank) / 4.0;
            return Math.copySign(Math.min(k * slope / (1 - rho * rho), 0.45 * Math.abs(fall) * area), fall);
        }

        private static double critical(Round6Contracts.Proposal p, ErosionParameters params, int donor) {
            double base = params.criticalSlopeFor(p.drivers().erodibility(donor));
            return base + Math.max(0, params.hillslopeCliffSlope - base) * p.drivers().bankResistance(donor);
        }

        private double west(int node) {
            int at = node % lattice.width == 0 ? 0 : position.at(node - 1);
            return at == 0 ? 0 : -east[at - 1];
        }

        private double north(int node) {
            int at = node < lattice.width ? 0 : position.at(node - lattice.width);
            return at == 0 ? 0 : -south[at - 1];
        }

        private void scales(Round6Contracts.Proposal p, int node, int i, java.util.BitSet channels) {
            var flow = p.entryFlow();
            double area = flow.ownedArea(node), center = p.ground(node);
            double out = 0.0, in = 0.0, lower = Double.POSITIVE_INFINITY, raise = Double.POSITIVE_INFINITY;
            int column = node % lattice.width, row = node / lattice.width;
            for (int k = 0; k < 8; k++) {
                int x = column + Lattice.DX[k];
                int z = row + Lattice.DZ[k];
                if (x < 0 || z < 0 || x >= lattice.width || z >= lattice.height) continue;
                int other = node + lattice.offset[k];
                double amount = switch (k) {
                    case 0 -> east[i];
                    case 2 -> south[i];
                    case 4 -> west(node);
                    case 6 -> north(node);
                    default -> 0.0;
                };
                double fall = center - p.ground(other);
                if (amount > 0) {
                    out += amount;
                    lower = Math.min(lower, fall);
                } else if (amount < 0) {
                    in -= amount;
                    raise = Math.min(raise, -fall);
                }
                if (flow.receiver(node) == other) lower = Math.min(lower, fall);
                if (flow.receiver(other) == node) raise = Math.min(raise, -fall);
            }
            double roomDown = Math.min(p.cover(node), 0.45 * Math.max(0.0, lower)) * area;
            outgoingScale[i] = out == 0 ? 0 : Math.min(1.0, roomDown / out);
            incomingScale[i] = channels.get(node) ? 1.0 :
                in == 0 ? 0 : Math.min(1.0, 0.45 * Math.max(0.0, raise) * area / in);
        }

        private double limited(double volume, int a, int b) {
            if (volume == 0.0) return 0.0;
            return volume > 0 ? volume * Math.min(outgoingScale[a], incomingScale[b]) :
                volume * Math.min(outgoingScale[b], incomingScale[a]);
        }

        // Two bits per face: 0 absent, 1 fine, 2 coarse. Each face is limited
        // exactly once by its west or north owner, using the frozen scales.
        private int limitFace(Round6Contracts.Proposal p, ErosionParameters params, int i, int node, int k) {
            double[] row = k == 0 ? east : south;
            if (row[i] == 0) return 0;
            int other = node + (k == 0 ? 1 : lattice.width);
            double volume = row[i] = limited(row[i], i, position.at(other) - 1);
            if (volume == 0) return 0;
            int donor = volume > 0 ? node : other;
            int recipient = volume > 0 ? other : node;
            return p.drivers().bankResistance(donor) >= 0.65 &&
                Math.abs((double) p.ground(donor) - p.ground(recipient)) / lattice.spacing >=
                0.85 * critical(p, params, donor) ? 2 : 1;
        }

        private void prepareSettlement(Round6Contracts.Proposal p, int[] slots, java.util.BitSet channels,
                ErosionParameters params, RowParallel parallel, int[] faces) {
            int bands = Math.ceilDiv(slots.length, 1024);
            parallel.forTasks(bands, band -> {
                int start = band * 1024, end = start + Math.min(1024, slots.length - start);
                for (int i = start; i < end; i++) {
                    int node = slots[i];
                    faces[i] = limitFace(p, params, i, node, 0) | (limitFace(p, params, i, node, 1) << 2);
                }
            });
            // All west/north faces are now final. Reuse the two retired scale
            // columns for the signed net and the rounded cover at this owner.
            var flow = p.entryFlow();
            parallel.forTasks(bands, band -> {
                int start = band * 1024, end = start + Math.min(1024, slots.length - start);
                for (int i = start; i < end; i++) {
                    int node = slots[i];
                    double net = -(east[i] + south[i] + west(node) + north(node));
                    incomingScale[i] = net;
                    if (net != 0.0 && !channels.get(node)) {
                        outgoingScale[i] = (float) Math.max(0.0, p.cover(node) + net / flow.ownedArea(node));
                    }
                }
            });
        }

        private Report settle(Round6Contracts.Proposal p, int[] slots, java.util.BitSet channels,
                ErosionParameters params, Provenance provenance, int[] faces) {
            var flow = p.entryFlow();
            var ledger = p.ledger();
            // Preserve the ledger, material credits and every floating-point
            // reduction in slot order, east before south, then all layer writes.
            double total = 0, carry = 0, talus = 0, residual = 0;
            boolean summed = faces != null && provenance == null;
            if (summed) {
                for (int i = 0; i < slots.length; i++) {
                    if ((faces[i] & 3) != 0) {
                        total += Math.abs(east[i]);
                        if ((faces[i] & 3) == 2) talus += Math.abs(east[i]);
                    }
                    if (faces[i] >>> 2 != 0) {
                        total += Math.abs(south[i]);
                        if (faces[i] >>> 2 == 2) talus += Math.abs(south[i]);
                    }
                }
                // The account of an epoch keeps one sum per kind, added up in this same order.
                if (total != 0) ledger.transfer(Round6Contracts.MaterialTransfer.PAIRED_SLOPE, flow.nodeKey(slots[0]),
                    Round6Contracts.NO_KEY, total);
            }
            for (int i = 0; i < slots.length && !summed; i++) {
                if (faces != null && faces[i] == 0) continue;
                int node = slots[i];
                for (int k = 0; k < 2; k++) {
                    int kind = faces == null ? limitFace(p, params, i, node, k) : (faces[i] >>> (2 * k)) & 3;
                    if (kind == 0) continue;
                    int other = node + (k == 0 ? 1 : lattice.width);
                    double volume = k == 0 ? east[i] : south[i];
                    int donor = volume > 0 ? node : other;
                    int recipient = volume > 0 ? other : node;
                    double amount = Math.abs(volume);
                    boolean coarse = kind == 2;
                    ledger.transfer(Round6Contracts.MaterialTransfer.PAIRED_SLOPE,
                        flow.nodeKey(donor), flow.nodeKey(recipient), amount);
                    total += amount;
                    if (coarse) talus += amount;
                    if (provenance != null) provenance.credit(donor, recipient, amount, coarse);
                }
            }
            for (int i = 0; i < slots.length; i++) {
                int node = slots[i];
                double net = faces == null ? -(east[i] + south[i] + west(node) + north(node)) : incomingScale[i];
                if (net == 0.0) continue;
                if (channels.get(node)) {
                    p.adjustMobile(node, net);
                    carry += net;
                } else {
                    double area = flow.ownedArea(node);
                    float before = p.cover(node);
                    float after = faces == null ? (float) Math.max(0.0, before + net / area) : (float) outgoingScale[i];
                    p.putLayers(node, p.bedrock(node), after);
                    residual += ((double) after - before) * area - net;
                }
            }
            return new Report(total, carry, talus, residual);
        }
    }
}
