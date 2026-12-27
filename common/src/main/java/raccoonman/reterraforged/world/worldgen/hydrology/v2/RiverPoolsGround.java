package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

/** Dry ring of a prospective pool, in the same float geometry as an old channel. */
final class RiverPoolsGround implements CourseLine.Ground {
    private final HydrologyInput in;
    private final ErosionState state;
    private final CourseRules rules;
    private final double[] wx = new double[4], wz = new double[4];
    private ChannelNetwork.Stream outlet;

    RiverPoolsGround(HydrologyInput in, ErosionState state) {
        this.in = in;
        this.state = state;
        rules = new CourseRules(in.network, in.spacing, in.read);
    }

    int node(double x, double z) {
        int ix = (int) Math.floor((x - in.originX) / in.spacing + 0.5);
        int iz = (int) Math.floor((z - in.originZ) / in.spacing + 0.5);
        return ix < 0 || iz < 0 || ix >= in.width || iz >= in.height ? -1 : iz * in.width + ix;
    }

    boolean land(int i) {
        return i >= 0 && in.owned[i] != 0 && in.nodeKind[i] == HydrologyInput.LAND
            && (state.flags[i] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) == 0 && state.lakeId.get(i) < 0
            && (state.fans == null || !state.fans.raised(i));
    }

    /** The climate is coarser than the floodplain. Rain on a nearby forest alone cannot make a meadow a swamp. */
    boolean wet(double x, double z, double water) {
        int i = node(x, z);
        if (state.levees != null) return i >= 0 && state.levees.wet.get(i);
        if (!land(i) || (state.flags[i] & (NodeFlags.FLOODPLAIN | NodeFlags.FILLED)) == 0
                || state.z[i] < water - 0.5 || state.z[i] > water + 2) return false;
        if (in.climateRunoff == null) return state.runoff != null && state.runoff[i] >= RiverKindRules.WET_RUNOFF;
        var biome = in.climateRunoff.biomeAt((int) Math.round(x), (int) Math.round(z));
        if (biome != null && switch (biome) {
            case GRASSLAND, SAVANNA, DESERT, STEPPE, COLD_STEPPE, TUNDRA, ALPINE -> true;
            default -> false;
        }) return false;
        int ix = (int) Math.round(in.originX + i % in.width * in.spacing);
        int iz = (int) Math.round(in.originZ + i / in.width * in.spacing);
        return in.climateRunoff.weightAt(ix, iz) >= RiverKindRules.WET_RUNOFF;
    }

    /** Compare opposite banks behind the spring lip on the same surface used to check the dry ring. */
    double tilt(double x, double z, double dx, double dz, double radius) {
        double left = height(Math.round(x + dz * radius), Math.round(z - dx * radius));
        double right = height(Math.round(x - dz * radius), Math.round(z + dx * radius));
        return Double.isFinite(left) && Double.isFinite(right) ? Math.clamp(left - right, -1.0, 1.0) : 0;
    }

    double lowest(Planform.Relict pool, ChannelNetwork.Stream outlet) {
        this.outlet = outlet;
        return CourseRim.lowest(List.of(pool), rules, this, 1.5);
    }

    /** Only the core that stays wet even after chord thinning can be an outlet instead of a dry bank. */
    private boolean inOutlet(double x, double z) {
        if (outlet == null) return false;
        double safe = in.read.minHalfWidth - (in.network.c4Hydraulics ? 0 : ChannelVectors.THIN_MARGIN);
        if (safe <= 0) return false;
        for (int q = 0; q < outlet.mouthVertex && outlet.param[q] < outlet.headTaperEnd; q++) {
            double ax = (float) outlet.x[q], az = (float) outlet.z[q];
            double dx = (float) outlet.x[q + 1] - ax, dz = (float) outlet.z[q + 1] - az;
            double t = ColumnComposer.projectionT(x - ax, z - az, dx, dz, dx * dx + dz * dz);
            double u = ax + t * dx - x, v = az + t * dz - z;
            if (u * u + v * v < safe * safe) return true;
        }
        return false;
    }

    @Override public CourseLine.Refusal refusal(double x, double z) {
        return land(node(x, z)) ? null : CourseLine.Refusal.OUTSIDE_LAND;
    }

    @Override public boolean terrace(double x, double z, double bankTop) {
        return false;
    }

    /** Before the first pack the two possible surfaces of a floor bound its blend from below. */
    @Override public double height(double x, double z) {
        double u = (x - in.originX) / in.spacing, v = (z - in.originZ) / in.spacing;
        int ix = (int) Math.floor(u), iz = (int) Math.floor(v);
        if (ix < 1 || iz < 1 || ix + 2 >= in.width || iz + 2 >= in.height) return Double.NaN;
        CubicBSpline.weights(u - ix, wx);
        CubicBSpline.weights(v - iz, wz);
        double floor = 0, change = 0, plain = 0, plainHeight = 0;
        for (int b = 0; b < 4; b++) {
            int row = (iz + b - 1) * in.width + ix - 1;
            for (int a = 0; a < 4; a++) {
                int i = row + a;
                if (!land(i)) return Double.NaN;
                double w = wx[a] * wz[b];
                double h = StoredForm.quantize(state.z[i], StoredForm.Z_QUANTUM) * StoredForm.Z_QUANTUM;
                floor += w * h;
                if ((state.flags[i] & NodeFlags.FLOODPLAIN) != 0) {
                    plain += w;
                    plainHeight += w * h;
                }
                if (in.blockBase != null) {
                    change += w * StoredForm.quantize(state.z[i] - state.z0[i], StoredForm.DZ_QUANTUM);
                }
            }
        }
        if (in.network.c4Hydraulics) floor -= Math.max(0, plain * floor - plainHeight);
        if (in.blockBase != null) {
            double base = in.blockBase.source().height((int) x, (int) z);
            if (!Double.isFinite(base)) return Double.NaN;
            floor = Math.min(floor, base + change * StoredForm.DZ_QUANTUM);
        }
        return inOutlet(x, z) ? Double.POSITIVE_INFINITY : floor;
    }
}
