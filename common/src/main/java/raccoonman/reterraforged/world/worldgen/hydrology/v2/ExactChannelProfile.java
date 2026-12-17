package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_NODE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** Integer bed and water bounds on the complete, pinned active graph, including shared join nodes. */
final class ExactChannelProfile {
    private ExactChannelProfile() {}

    /** Input is borrowed synchronously in canonical block order. Bank caps come from actual dry boundary columns. */
    record Columns(int[] receiver, int[] lowestBed, int[] lowerEnvelopeBed, int[] minimumWater,
                   int[] targetWater, int[] bank, int[] fixedWater) {}

    enum Constraint { BED_ROOM, WATER_BOUNDS, DOWNSTREAM_WATER }

    static final class Infeasible extends IllegalStateException {
        final Constraint constraint;
        final int column;

        Infeasible(Constraint constraint, int column) {
            super(constraint + " at active column " + column);
            this.constraint = constraint;
            this.column = column;
        }
    }

    static final class Profile {
        private final int[] bed, water;

        private final int size;

        private Profile(int[] bed, int[] water, int size) {
            this.bed = bed;
            this.water = water;
            this.size = size;
        }

        int size() { return size; }
        int bedY(int at) { return bed[at]; }
        int waterY(int at) { return water[at]; }
    }

    /**
     * Targets must be the placed block Y values, after applying the supplied world quantizer.
     * All shared columns are interned by the caller. An eligible lake/sea contact is a fixed terminal.
     * Optional geometry must be withdrawn by the caller before retrying an infeasible profile.
     */
    static Profile solve(Columns c, SolveControl control) {
        int n = c.receiver.length;
        if (c.lowestBed.length != n || c.lowerEnvelopeBed.length != n || c.minimumWater.length != n
                || c.targetWater.length != n || c.bank.length != n || c.fixedWater.length != n) {
            throw new IllegalArgumentException("Active column shape");
        }
        return solve(c, control, n, new int[n], new int[n], new int[n], new int[n]);
    }

    /** A single peak-tree allocation. Only the current prefix belongs to this solve. */
    static final class Workspace implements AutoCloseable {
        private final BlockCompositionAssembly.Lease lease;
        final Columns columns;
        private final int[] donorCount, order, upper, bed;

        Workspace(int capacity, BlockCompositionAssembly.Lease lease) {
            this.lease = lease;
            lease.reserveRequired("profile-solve", bytes(capacity));
            columns = new Columns(new int[capacity], new int[capacity], new int[capacity], new int[capacity],
                new int[capacity], new int[capacity], new int[capacity]);
            donorCount = new int[capacity];
            order = new int[capacity];
            upper = new int[capacity];
            bed = new int[capacity];
            lease.allocated("profile-solve", bytes());
        }

        static long bytes(int capacity) { return 160L + 11L * BlockCompositionAssembly.Lease.array(4L * capacity); }
        long bytes() { return bytes(bed.length); }
        @Override public void close() { lease.retire("profile-solve", bytes()); }

        Profile solve(int n, SolveControl control) {
            java.util.Arrays.fill(donorCount, 0, n, 0);
            return ExactChannelProfile.solve(columns, control, n, donorCount, order, upper, bed);
        }
    }

    private static Profile solve(Columns c, SolveControl control, int n, int[] donorCount, int[] order, int[] upper, int[] bed) {
        for (int q = 0; q < n; q++) {
            if ((q & 8191) == 0) control.check();
            int r = c.receiver[q];
            if (r < NO_NODE || r >= n || r == q || c.lowestBed[q] == NO_Y
                    || c.lowestBed[q] == Integer.MAX_VALUE || c.lowerEnvelopeBed[q] == NO_Y
                    || c.minimumWater[q] == NO_Y || c.targetWater[q] == NO_Y
                    || (r == NO_NODE && c.fixedWater[q] == NO_Y) || (c.bank[q] == NO_Y && c.fixedWater[q] == NO_Y)) {
                throw new IllegalArgumentException("Invalid active column " + q);
            }
            upper[q] = c.bank[q] == NO_Y ? c.fixedWater[q] : c.bank[q] - 1;
            if (c.fixedWater[q] != NO_Y) upper[q] = Math.min(upper[q], c.fixedWater[q]);
            if (r != NO_NODE) donorCount[r]++;
        }

        int size = 0;
        for (int q = 0; q < n; q++) {
            if (donorCount[q] == 0) order[size++] = q;
        }
        for (int i = 0; i < size; i++) {
            if ((i & 8191) == 0) control.check();
            int q = order[i], r = c.receiver[q];
            if (r == NO_NODE) continue;
            // A low upstream bank restricts every downstream station in its branch.
            upper[r] = Math.min(upper[r], upper[q]);
            if (--donorCount[r] == 0) order[size++] = r;
        }
        if (size != n) throw new IllegalArgumentException("Cycle in active block graph");

        // The least feasible upstream bed must be at least as high as every downstream cut floor.
        for (int i = n - 1; i >= 0; i--) {
            if ((i & 8191) == 0) control.check();
            int q = order[i], r = c.receiver[q];
            int neededBed = c.lowestBed[q];
            if (r != NO_NODE) neededBed = Math.max(neededBed, bed[r]);
            if (neededBed > c.lowerEnvelopeBed[q]) throw new Infeasible(Constraint.BED_ROOM, q);
            bed[q] = neededBed;
            int lower = Math.max(c.minimumWater[q], neededBed + 1);
            int pin = c.fixedWater[q];
            if (pin != NO_Y) lower = Math.max(lower, pin);
            if (lower > upper[q]) throw new Infeasible(Constraint.WATER_BOUNDS, q);
            if (r != NO_NODE) lower = Math.max(lower, upper[r]);
            if (lower > upper[q]) throw new Infeasible(Constraint.DOWNSTREAM_WATER, q);
            upper[q] = Math.max(lower, Math.min(upper[q], c.targetWater[q]));
        }

        // Upper now contains the chosen water; reuse the exhausted donor counts for shared bed caps.
        for (int q = 0; q < n; q++) donorCount[q] = Math.min(c.lowerEnvelopeBed[q], upper[q] - 1);
        for (int i = 0; i < n; i++) {
            if ((i & 8191) == 0) control.check();
            int q = order[i], r = c.receiver[q];
            bed[q] = donorCount[q];
            if (r != NO_NODE) donorCount[r] = Math.min(donorCount[r], bed[q]);
        }
        return new Profile(bed, upper, n);
    }

    /** An asymmetric floor section records actual extrema and both measured extents. */
    record ValleySection(int valleyFloorY, double leftExtent, double rightExtent) {
        ValleySection {
            if (valleyFloorY == NO_Y || !Double.isFinite(leftExtent) || !Double.isFinite(rightExtent)
                    || leftExtent < 0 || rightExtent < 0) {
                throw new IllegalArgumentException("Invalid cross-section");
            }
        }

        double halfWidth() { return leftExtent * 0.5 + rightExtent * 0.5; }
    }
}

