package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Bound the transverse depth represented by a dry control, before cubic reconstruction. */
final class DryValleySection {
    private DryValleySection() {}

    static void project(ErosionState state, FlowRouting flow, ErosionParameters parameters, float[] dz,
                        byte[] flags, byte[] detail, SolveControl control) {
        if (state.epochWriteMask == null) return;
        int width = state.lattice.width;
        int height = state.lattice.height;
        // Relax directed slope constraints in whole stored quanta. Each change reduces
        // a finite depth and all constraints are monotone, including at a divide.
        boolean changed;
        do {
            changed = false;
            for (int pass = 0; pass < 2; pass++) {
                for (int row = 2; row < height - 2; row++) {
                    if ((row & 31) == 2) control.check();
                    int start = (pass == 0 ? row : height - 1 - row) * width;
                    for (int col = 2; col < width - 2; col++) {
                        int i = start + (pass == 0 ? col : width - 1 - col);
                        if (dz[i] >= 0 || (flags[i] & StoredForm.WALL) == 0
                            || !state.epochWriteMask.containsCommittedLand(i) || !dry(flags, detail, i, width)) continue;
                        int depth = -StoredForm.quantize(dz[i], StoredForm.DZ_QUANTUM);
                        double cliff = parameters.cliffSlope;
                        int across = Math.min(bound(state, cliff, dz, i, i - 1), bound(state, cliff, dz, i, i + 1));
                        int along = Math.min(bound(state, cliff, dz, i, i - width), bound(state, cliff, dz, i, i + width));
                        int limit = Math.min(across, along);
                        if (depth > limit) {
                            dz[i] = (float) (-limit * StoredForm.DZ_QUANTUM);
                            changed = true;
                        }
                    }
                }
            }
        } while (changed);
        keepGrade(state, flow, dz, flags, detail, control);
    }

    // Lifts are bounded on a receiver forest. First carry all upstream constraints
    // downstream, then propagate fixed downstream elevations back to the headwaters.
    // Each constraint only withdraws a proposed lift. Neither pass excavates.
    private static void keepGrade(ErosionState state, FlowRouting flow, float[] dz, byte[] flags, byte[] detail,
                                  SolveControl control) {
        for (int pass = 0; pass < 2; pass++) {
            for (int k = 0; k < flow.stackSize; k++) {
                if ((k & 0xffff) == 0) control.check();
                int i = flow.stack[pass == 0 ? flow.stackSize - 1 - k : k];
                int j = flow.receiver[i];
                if (j < 0 || !state.active(i) || !state.active(j)) continue;
                int target = pass == 0 ? j : i;
                if ((flags[target] & StoredForm.WALL) == 0 || !state.sameEpochBasin(i, j)) continue;
                int move = lift(state, dz, flags, detail, target);
                if (move <= 0) continue;
                int other = pass == 0 ? i : j;
                double fall = pass == 0 ? Math.max(0.0, (double) state.z[i] - state.z[j])
                    : state.lattice.distance[flow.direction[i]] * Math.min(state.criticalSlopeAt(i), state.criticalSlopeAt(j));
                int allowed = lift(state, dz, flags, detail, other) + (int) Math.floor(fall / StoredForm.DZ_QUANTUM);
                if (move > allowed) dz[target] -= (float) ((move - allowed) * StoredForm.DZ_QUANTUM);
            }
        }
    }

    private static int lift(ErosionState state, float[] dz, byte[] flags, byte[] detail, int i) {
        if ((flags[i] & StoredForm.WALL) == 0 || (detail[i] & ~StoredForm.WRITE_SUPPORT) != 0) return 0;
        return Math.max(0, StoredForm.quantize(dz[i], StoredForm.DZ_QUANTUM)
            - StoredForm.quantize(state.z[i] - state.z0[i], StoredForm.DZ_QUANTUM));
    }

    // A basis touches two cells on either side. Do not move a surveyed floor,
    // a wet or extraterritorial control, or a historical surface into that footprint.
    private static boolean dry(byte[] flags, byte[] detail, int i, int width) {
        if ((detail[i] & ~StoredForm.WRITE_SUPPORT) != 0) return false;
        for (int z = -2; z <= 2; z++) {
            int center = i + z * width;
            for (int j = center - 2; j <= center + 2; j++) {
                if ((flags[j] & ~StoredForm.WALL) != StoredForm.OWNED
                    || (detail[j] & ~(StoredForm.WRITE_SUPPORT | StoredForm.RAISED)) != 0) return false;
            }
        }
        return true;
    }

    private static int bound(ErosionState state, double cliff, float[] dz, int i, int j) {
        if (!state.sameEpochBasin(i, j)) return Integer.MAX_VALUE;
        double relief = Math.min(0.0, (double) state.z0[i] - state.z0[j]);
        double rise = state.lattice.spacing * cliff;
        int available = (int) Math.floor(Math.max(0.0, rise + relief) / StoredForm.DZ_QUANTUM);
        return Math.max(0, -StoredForm.quantize(dz[j], StoredForm.DZ_QUANTUM)) + available;
    }
}
