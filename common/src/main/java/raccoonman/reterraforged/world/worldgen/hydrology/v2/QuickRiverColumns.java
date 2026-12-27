package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Quick has no epochs, but lakes, sediment, floors, the network and the kinds can still take turns with their columns. */
public final class QuickRiverColumns {
    private final Lattice lattice;
    private final EpochColumns steps;
    private final PackColumns pack;

    public QuickRiverColumns(ErosionState state, byte[] rock) {
        lattice = state.lattice;
        // Quick computes slope limits from the links. Its report slope is idle after incision.
        steps = new EpochColumns(lattice.size, state.baseSlope, rock);
        state.baseSlope = null;
        pack = new PackColumns(lattice.size);
    }

    public LakeEvolution lakes() { return new LakeEvolution(lattice, steps); }

    public float[] sediment() {
        float[] load = steps.heights();
        Arrays.fill(load, 0f);
        return load;
    }

    public int[] lakeCells() { return steps.nodes(); }

    public float[] beforePlaning(float[] ground) {
        float[] before = steps.shape();
        System.arraycopy(ground, 0, before, 0, lattice.size);
        return before;
    }

    public LateralPlanation planation(java.util.function.LongConsumer lists) {
        return LateralPlanation.ofOneStep(lattice, lists, steps);
    }

    /** Pass the two integer lookups and the terrain to extraction. The marks are free for rock. */
    public void toNetwork(ErosionState state) {
        steps.passOn(pack);
        state.packColumns = pack;
    }

    public float[] surface(ErosionState state) {
        state.packColumns = null;
        return state.finalElevation(pack.heights());
    }

    /** The survey overwrites the old planing surface. The pack overwrites it again, including the inactive cells. */
    public float[] changes() { return pack.changes(); }
}
