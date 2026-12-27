package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Comparator;
import java.util.List;

/** Inputs borrowed for a single network drawing. Only the coordinator samples rain at a join. */
record CourseTerrain(FloorShape floor, Lattice lattice, double originX, double originZ, float[] rock,
                     Drivers.RunoffSampler rain, List<RiverFans.Fan> fans, GorgeTrace gorges) {

    CourseTerrain(FloorShape floor, Lattice lattice, double originX, double originZ, float[] rock,
                  Drivers.RunoffSampler rain, List<RiverFans.Fan> fans) {
        this(floor, lattice, originX, originZ, rock, rain, fans, null);
    }

    CourseTerrain {
        if (fans.size() > 1) fans = fans.stream().sorted(Comparator.comparingInt(RiverFans.Fan::node)
            .thenComparingDouble(RiverFans.Fan::directionX).thenComparingDouble(RiverFans.Fan::directionZ)
            .thenComparingDouble(RiverFans.Fan::radius)).toList();
    }

    record Climate(ErosionParameters erosion, Drivers.RunoffSampler rain) {}

    static Planform.Parameters epochs(ErosionState state, HydrologyInput input) {
        if (!RiverPieces.BENDS.on() || state.floorRule == null || !input.network.naturalCourses) return input.network.planform;
        // The floor rule lives on this solve. The input network can belong to more than one solve.
        var widths = new ChannelNetwork.Parameters();
        input.network.asMap().forEach((name, value) -> widths.set(name, value.toString()));
        widths.courseClimate = new Climate(input.erosion, input.driverControls == null ? null : input.driverControls.grid().runoffSampler());
        state.floorRule = new FloorShape.Rule(widths, input.originX, input.originZ);
        return null;
    }

    static CourseTerrain full(ErosionState state, FlowRouting routing) {
        var climate = state.floorRule == null ? null : state.floorRule.widths().courseClimate;
        return climate == null ? null : of(state, routing, climate.erosion, climate.rain);
    }

    static CourseTerrain of(ErosionState state, FlowRouting flow, ErosionParameters erosion, Drivers.RunoffSampler rain) {
        var rule = state.floorRule;
        if (rule == null || !RiverPieces.BENDS.on()) return null;
        Lattice grid = state.lattice;
        if (rain == null) rain = (x, z) -> {
            int column = Math.clamp(Math.round((x - rule.originX()) / grid.spacing), 0, grid.width - 1);
            int row = Math.clamp(Math.round((z - rule.originZ()) / grid.spacing), 0, grid.height - 1);
            return state.rain[row * grid.width + column];
        };
        return new CourseTerrain(FloorShape.of(state, flow, erosion), grid, rule.originX(), rule.originZ(), state.kRock, rain,
            rule.widths().courseFans, state.gorges);
    }

    boolean besideFan(double x, double z, double width) {
        for (var fan : fans) {
            double dx = x - originX - (fan.node() % lattice.width) * lattice.spacing;
            double dz = z - originZ - (fan.node() / lattice.width) * lattice.spacing;
            if (dx * fan.directionX() + dz * fan.directionZ() > 0 && Math.hypot(dx, dz) <= fan.radius() + 3.5 * width) return true;
        }
        return false;
    }
}
