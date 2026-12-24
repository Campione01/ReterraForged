package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The regular flow keeps spatial keys through migration, incision and history. */
final class RegularCorridors {
    private RegularCorridors() {}

    /** Material transfers and leaf lookups use slots in this particular snapshot. */
    static int slot(Round6Contracts.Topology flow, long key) {
        if (!(flow instanceof RegularFlow grid)) {
            return key >= 0 && key < flow.nodeCount() ? (int) key : -1;
        }
        int slot = grid.slot(key);
        if (slot < 0 || slot >= grid.nodeCount() || grid.nodeKey(slot) != key) {
            throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_COVERAGE,
                "unresolved regular corridor anchor " + key + " at " + grid.key());
        }
        return slot;
    }

    /** Only the published span uses coverage ordinals. Its reach still identifies the lineage. */
    static FineCorridor.Span published(Round6Contracts.Topology flow, FineCorridor.Span span,
                                       double[] water, double[] width) {
        if (!(flow instanceof RegularFlow)) return span.withProfile(water, width);
        return span.withProfile(water, width, slot(flow, span.from()), slot(flow, span.to()));
    }

    /** Keep the producer's discharge support and full-width bank checks on the current proposal. */
    record MaterialField(ErosionState state, FineCorridor.Field support) implements FineCorridor.Field {
        @Override public double ground(double x, double z) {
            var lattice = state.lattice;
            double u = (x - state.epochOriginX) / lattice.spacing;
            double v = (z - state.epochOriginZ) / lattice.spacing;
            int col = (int) Math.floor(u), row = (int) Math.floor(v), width = lattice.width;
            if (col < 0 || row < 0 || col >= width - 1 || row >= lattice.height - 1) return Double.NaN;
            int a = row * width + col;
            double tx = u - col, tz = v - row;
            return ((1 - tx) * state.groundAt(a) + tx * state.groundAt(a + 1)) * (1 - tz)
                + ((1 - tx) * state.groundAt(a + width) + tx * state.groundAt(a + width + 1)) * tz;
        }

        @Override public boolean legal(long basin, double ax, double az, double aw, double bx, double bz, double bw) {
            return support.legal(basin, ax, az, aw, bx, bz, bw);
        }

        @Override public double ownedArea(int from, double first, double last) {
            return support.ownedArea(from, first, last);
        }
    }
}
