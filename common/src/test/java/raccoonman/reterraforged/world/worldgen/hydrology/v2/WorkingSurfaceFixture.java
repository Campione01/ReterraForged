package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Small real material lattice, native projection and routing topology for exact-column proof tests. */
public final class WorkingSurfaceFixture {
    public final HydrologyInput input;
    public final ErosionState state;

    public WorkingSurfaceFixture(int side, double spacing) {
        this(side, spacing, 0, 0);
    }

    public WorkingSurfaceFixture(int side, double spacing, int x, int z) {
        Lattice lattice = new Lattice(side, side, spacing);
        float[] base = new float[lattice.size], unit = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(base, 63f);
        Arrays.fill(unit, 1f);
        Arrays.fill(land, HydrologyInput.LAND);
        input = new HydrologyInput(x, z, spacing, side, side, 63, base, land, land, unit, unit,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE,
            null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        state = new ErosionState(lattice, base, land, unit, unit, 63);
        state.configureEpoch(input, land);
    }

    public AdaptiveWorkingSurface view(double datum) {
        state.adaptiveDatumScale = datum;
        return new AdaptiveWorkingSurface(input, state, new EpochDrainage(state, new FlowRouting(state.lattice)));
    }
}
