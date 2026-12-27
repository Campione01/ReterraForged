package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Eastbound rivers above their own lattice rows. No erosion, loading or landmass preparation. */
final class CourseValley implements Ground {
    static final int STEP = 8;
    final List<RiverCourses.River> rivers = new ArrayList<>();
    final CourseRules rules;
    final double width;
    private CourseNeighbours joined;

    CourseValley(int blocks, int width, int count) {
        this(blocks, width, count, 1);
    }

    CourseValley(int blocks, int width, int count, double valleyWidth) {
        this.width = width;
        int n = blocks / STEP + 1, stride = 3 * width + 8;
        var lattice = new Lattice(n + 4, stride * count + 1, STEP);
        var flow = new FlowRouting(lattice);
        Arrays.fill(flow.receiver, -1);
        float[] base = new float[lattice.size], rock = new float[lattice.size];
        Arrays.fill(rock, 1f);
        var network = CourseMotionTest.rules().network;
        double ox = -2 * STEP, oz = -(stride / 2) * STEP;
        for (int k = 0; k < count; k++) {
            double[][] rows = CourseMotionTest.straight(n, STEP, width);
            int[] nodes = new int[n];
            for (int i = 0; i < n; i++) {
                rows[Z][i] = k * stride * STEP;
                nodes[i] = (k * stride + stride / 2) * lattice.width + i + 2;
                flow.area[nodes[i]] = (float) (400_000 * ChannelNetwork.square(width / 6.0));
                flow.receiver[nodes[i]] = nodes[i] + 1;
            }
            rivers.add(new RiverCourses.River(rows, n - 1, new BitSet(), 42 + k, -1, -1, -1, false, nodes));
        }
        var erosion = ErosionParameters.builder().set("floodplainWidthFactor", Double.toString(PublicSettings.VALLEY_FACTOR * valleyWidth)).build();
        var floor = new FloorShape(lattice, base, rock, flow, new FloorShape.Rule(network, ox, oz), erosion);
        var valley = new CourseTerrain(floor, lattice, ox, oz, rock, (x, z) -> 1f, List.of());
        rules = new CourseRules(network, STEP, new ReadParameters(), valley);
    }

    @Override public double height(double x, double z) { return 81 - 0.0005 * x; }
    @Override public Refusal refusal(double x, double z) { return null; }
    @Override public boolean terrace(double x, double z, double bankTop) { return false; }

    List<Planform.Relict> channels(Drawn line) {
        var lakes = new CourseOxbows(rules, this, joined);
        lakes.add(line.rows()[X], line.rows()[Z], line.rows()[WIDTH], false);
        lakes.loops(line.trace().cuts(), k -> line.trace().widths());
        return lakes.channels();
    }

    CourseLine.Drawn[] draw(int threads, boolean bends) {
        var settings = bends ? rules : new CourseRules(rules.network, STEP, new ReadParameters());
        var drawn = new CourseLine.Drawn[rivers.size()];
        try (var workers = new RowParallel(threads)) {
            joined = RiverCourses.draw(rivers, drawn, settings, this, (river, rows, from) -> true, workers, bytes -> {}, SolveControl.NONE).bands();
        }
        return drawn;
    }
}
