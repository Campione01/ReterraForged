package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * How far the valley floor of a river reaches, for each side of the river by itself. The planing, the write mask of the epochs and
 * the courses ask this one object, so ground is planed exactly where it may be written.
 *
 * <p>The answer comes from the catchment, the ground before the erosion, the rock and the place. It never asks for a height of the
 * moment, which changes between the mask and the planing of the same epoch. Widths are widths of the drawn river.
 */
public final class FloorShape {
    /**
     * What a solve with these floors knows beside its terrain.
     *
     * @param widths  the network whose rivers are drawn
     * @param originX block of the first column of the lattice
     * @param originZ block of the first row of the lattice
     */
    public record Rule(ChannelNetwork.Parameters widths, double originX, double originZ,
                       java.util.function.IntToDoubleFunction gorge) {
        public Rule(ChannelNetwork.Parameters widths, double originX, double originZ) {
            this(widths, originX, originZ, null);
        }
    }

    /** Least and greatest whole floor, in widths, of a river of so many blocks. Between two rows it runs evenly. */
    private static final double[] RIVER_BLOCKS = {4.5, 8.0, 14.0, 24.0, 40.0};
    private static final double[] LEAST_FLOOR = {1.0, 3.5, 4.5, 7.0, 7.5}, GREATEST_FLOOR = {4.0, 6.0, 8.0, 10.0, 11.0};
    /** The least on mild ground, where small rivers have room for their bends. */
    private static final double[] LEAST_MILD_FLOOR = {3.0, 4.5, 4.5, 7.0, 7.5};
    /** Slope of the ground along the river up to which it is mild, and from which on it is steep. */
    private static final double MILD_SLOPE = 0.015, STEEP_SLOPE = 0.03;
    static final double LEAST_SIDE = 1.0, GREATEST_SIDE = 8.0;
    /** What hard rock leaves of a side at least, in widths. */
    private static final double LEAST_IN_ROCK = 0.5;
    /** The broad side gets at most this much more than half of the floor, as a share of it. */
    private static final double UNEVEN = 0.42;

    /** Erodibility of rock that holds a floor back, of common ground and of soft ground, and what they leave of its width. */
    private static final double HARD = 0.3, COMMON = 1.0, SOFT = 3.0;
    private static final double HARD_SHARE = 0.2, SOFT_SHARE = 1.15;

    /** The ground beside a river is looked at so many times a side, a width apart. */
    private static final int LOOKS = 4;
    /** Ground this much over the river counts as a wall, however high it is. */
    private static final double WALL_BLOCKS = 16.0;
    /** From this mean difference on the ground alone decides which side is the broad one. */
    private static final double DECIDING_BLOCKS = 6.0;

    /** The river's direction is that of its way over this length on both sides of a node. */
    private static final double DIRECTION_WIDTHS = 2.0;
    private static final int LEAST_DIRECTION_NODES = 3, MOST_DIRECTION_NODES = 12;
    /** One side goes over into the other within this sine of the angle to the river. */
    private static final double TURN = 0.5;

    /** From this width on every second node stands for the one between. */
    static final double SPARSE_BLOCKS = 16.0;

    /** Wavelengths in blocks. A broad river changes its sides more slowly than a narrow one. */
    private static final double FLOOR_WAVE = 512.0, NARROW_SIDE_WAVE = 160.0, BROAD_SIDE_WAVE = 640.0, EDGE_WAVE = 240.0;
    private static final double NARROW_RIVER_BLOCKS = 8.0, BROAD_RIVER_BLOCKS = 24.0;
    /** The edge swings to both sides by this share of the floor or of its wave, whichever is less. */
    private static final double EDGE_SWING = 0.2;
    /** The ground beyond the edge rises at this share of the slope its rock can hold. */
    private static final double RAMP_SHARE = 0.5;

    private final Lattice lattice;
    private final float[] ground, rock;
    private final FlowRouting flow;
    private final Rule rule;
    private final ErosionParameters p;
    private final double scale;

    /**
     * @param ground heights before the erosion, in blocks, one per node. Read only
     * @param rock   relative erodibility, one per node. Read only
     */
    FloorShape(Lattice lattice, float[] ground, float[] rock, FlowRouting flow, Rule rule, ErosionParameters p) {
        this.lattice = lattice;
        this.ground = ground;
        this.rock = rock;
        this.flow = flow;
        this.rule = rule;
        this.p = p;
        scale = p.floodplainWidthFactor / PublicSettings.VALLEY_FACTOR;
    }

    /** The floors of a solve on their way through this flow, or null when they have the solver's own width on both sides. */
    static FloorShape of(ErosionState st, FlowRouting flow, ErosionParameters p) {
        if (st.floorRule == null) return null;
        // An uplift moves the base level, the borrowed terrain stays.
        float[] terrain = st.borrowedTerrain();
        var rule = st.floorRule;
        if (st.gorges != null) rule = new Rule(rule.widths, rule.originX, rule.originZ, st.gorges);
        return new FloorShape(st.lattice, terrain == null ? st.z0 : terrain, st.kRock, flow, rule, p);
    }

    /** One river node at a time, for one thread. */
    final class Reach {
        private int x, z;
        private double alongX, alongZ, steep, left, right, least, halfLink, gorge;

        /**
         * Turns to a river node that has a receiver.
         *
         * @return false when its neighbours along the river plane its floor too
         */
        boolean aim(int node) {
            x = node % lattice.width;
            z = node / lattice.width;
            double width = rule.widths.baseWidth(flow.area[node]);
            gorge = rule.gorge == null ? 0 : rule.gorge.applyAsDouble(node);
            direction(node, width);
            double floor = floor(width) * scale, share = 0.5 + UNEVEN * uneven(node, width);
            double nodes = width / lattice.spacing;
            left = side(floor * share) * nodes;
            right = side(floor * (1.0 - share)) * nodes;
            least = LEAST_IN_ROCK * nodes;
            boolean sparse = width >= SPARSE_BLOCKS;
            halfLink = sparse ? 1.0 : 0.0;
            return !sparse || ((Math.abs(alongX) >= Math.abs(alongZ) ? x : z) & 1) == 0;
        }

        private double side(double widths) { return Math.clamp(widths, LEAST_SIDE, GREATEST_SIDE * Math.max(1.0, scale)); }

        // A single link has one of eight directions and would throw the sides about.
        private void direction(int node, double width) {
            int steps = Math.clamp((long) Math.ceil(DIRECTION_WIDTHS * width / lattice.spacing), LEAST_DIRECTION_NODES, MOST_DIRECTION_NODES);
            int below = node, above = node;
            for (int i = 0; i < steps && flow.receiver[below] >= 0; i++) below = flow.receiver[below];
            for (int i = 0; i < steps; i++) {
                int donor = -1;
                for (int offset : lattice.offset) {
                    int j = above + offset;
                    if (flow.receiver[j] == above && (donor < 0 || flow.area[j] > flow.area[donor])) donor = j;
                }
                if (donor < 0) break;
                above = donor;
            }
            double dx = below % lattice.width - above % lattice.width, dz = below / lattice.width - above / lattice.width;
            double length = Math.sqrt(dx * dx + dz * dz);
            alongX = length > 0.0 ? dx / length : 1.0;
            alongZ = length > 0.0 ? dz / length : 0.0;
            double slope = length > 0.0 ? ((double) ground[above] - ground[below]) / (length * lattice.spacing) : 0.0;
            steep = Math.clamp((slope - MILD_SLOPE) / (STEEP_SLOPE - MILD_SLOPE), 0.0, 1.0);
        }

        private double floor(double width) {
            double t = wave(47, x, z, FLOOR_WAVE);
            double narrowest = between(LEAST_MILD_FLOOR, width) * (1.0 - steep) + between(LEAST_FLOOR, width) * steep;
            return narrowest * (1.0 - t) + between(GREATEST_FLOOR, width) * t;
        }

        /** From -1, all to the right, to 1, all to the left. Where the ground rises on one side only, the floor lies on the other. */
        private double uneven(int node, double width) {
            double broad = Math.clamp((width - NARROW_RIVER_BLOCKS) / (BROAD_RIVER_BLOCKS - NARROW_RIVER_BLOCKS), 0.0, 1.0);
            double swing = 2.0 * (wave(41, x, z, NARROW_SIDE_WAVE) * (1.0 - broad) + wave(43, x, z, BROAD_SIDE_WAVE) * broad) - 1.0;
            // Smooth noise lies near its middle most of the time. A river seldom has two like sides.
            swing *= 1.6 / (0.6 + Math.abs(swing));
            double step = Math.max(1.0, width / lattice.spacing), higher = 0.0;
            for (int look = 1; look <= LOOKS; look++) higher += rise(node, -look * step) - rise(node, look * step);
            higher /= LOOKS;
            double decided = smooth(Math.min(1.0, Math.abs(higher) / DECIDING_BLOCKS));
            return decided * Math.signum(higher) * (0.65 + 0.35 * Math.abs(swing)) + (1.0 - decided) * swing;
        }

        // Left is positive.
        private double rise(int node, double across) {
            int at = beside(across);
            double rise = at < 0 ? 0.0 : (double) ground[at] - ground[node];
            return rise > 0.0 ? Math.min(rise, WALL_BLOCKS) : 0.0;
        }

        // Nearest node beside the river, or -1 beyond the lattice. Facing downstream with x to the east, left is (alongZ, -alongX).
        private int beside(double across) {
            long col = x + Math.round(across * alongZ), row = z - Math.round(across * alongX);
            return col < 0 || row < 0 || col >= lattice.width || row >= lattice.height ? -1 : (int) (row * lattice.width + col);
        }

        /** No node farther from the river node than this, in nodes along a row or a column, can be reached. */
        double farthest() {
            double plain = Math.max(left, right) * SOFT_SHARE;
            if (gorge > 0) return narrow(plain + swing(plain)) + p.bluffMarginNodes + halfLink;
            return plain + swing(plain) + p.bluffMarginNodes + halfLink;
        }

        /**
         * Where a node lies to the edge of the floor.
         *
         * @param dx nodes from the river node to it, along a row
         * @param dz the same along a column
         * @return 0 on the floor, else blocks beyond its edge, infinite where the ramp has ended
         */
        double beyond(int node, int dx, int dz) {
            double across = dx * alongZ - dz * alongX;
            double along = Math.max(0.0, Math.abs(dx * alongX + dz * alongZ) - halfLink);
            double r = Math.sqrt(across * across + along * along);
            double plain = reach(across, r) * rockShare(rock[node]);
            double swing = swing(plain);
            if (r <= narrow(plain - swing)) return 0.0;
            if (r > narrow(plain + swing) + p.bluffMarginNodes) return Double.POSITIVE_INFINITY;
            double nodes = r - edge(plain, dx, dz);
            if (nodes <= 0.0) return 0.0;
            return nodes <= p.bluffMarginNodes ? nodes * lattice.spacing : Double.POSITIVE_INFINITY;
        }

        /** Height that the ground keeps over the edge of the floor, so many blocks beyond it, in blocks. */
        double ramp(int node, double beyond) { return beyond == 0.0 ? 0.0 : sideSlope(rock[node], p) * beyond; }

        private double edge(double plain, int dx, int dz) {
            return narrow(plain + swing(plain) * (2.0 * wave(53, x + dx, z + dz, EDGE_WAVE) - 1.0));
        }

        private double narrow(double plain) {
            double normal = Math.max(least, plain);
            if (gorge == 0) return normal;
            return least + (normal - least) * (1 - gorge);
        }

        // Kept small against its wave, or parts of a broad floor would lie apart from it.
        private double swing(double plain) { return EDGE_SWING * Math.min(plain, EDGE_WAVE / lattice.spacing); }

        // The narrow side has its width already where the way leads aside only a little, so no neighbour widens it.
        private double reach(double across, double r) {
            double middle = 0.5 * (left + right);
            if (r == 0.0) return middle;
            double t = Math.min(1.0, Math.abs(across) / (r * TURN));
            return middle + ((across > 0.0 ? left : right) - middle) * (0.5 * t * (3.0 - t * t));
        }

        /**
         * How far the floor reaches beside the river, straight across it. Hard rock on the way ends it. May be asked for every
         * river node after {@link #aim}, whatever that answered: its answer is about the planing only. Ground too high to be planed
         * does not count here.
         *
         * @param leftSide the side of the left hand when one looks downstream
         * @return blocks from the middle of the river
         */
        double room(boolean leftSide) {
            double side = leftSide ? left : right, room = 0.0;
            for (int away = 1; ; away++) {
                int at = beside(leftSide ? away : -away);
                if (at < 0) return room * lattice.spacing;
                double edge = edge(side * rockShare(rock[at]), at % lattice.width - x, at / lattice.width - z);
                if (away >= edge) return Math.max(room, edge) * lattice.spacing;
                room = away;
            }
        }
    }

    /**
     * Slope to which the side of a planed floor is laid back, in blocks per block.
     *
     * @param erodibility the relative erodibility of its rock
     */
    public static double sideSlope(double erodibility, ErosionParameters p) { return RAMP_SHARE * p.criticalSlopeFor(erodibility); }

    /** What {@link Reach#ramp} never exceeds, in blocks. */
    double highestRamp() { return RAMP_SHARE * p.criticalSlopeHard * p.bluffMarginNodes * lattice.spacing; }

    private static double rockShare(double erodibility) {
        if (erodibility <= HARD) return HARD_SHARE;
        if (erodibility <= COMMON) return HARD_SHARE + (1.0 - HARD_SHARE) * (erodibility - HARD) / (COMMON - HARD);
        return 1.0 + (SOFT_SHARE - 1.0) * (Math.min(erodibility, SOFT) - COMMON) / (SOFT - COMMON);
    }

    private double wave(int salt, int x, int z, double blocks) {
        return ValueNoise.at(p.seed + salt, (rule.originX + x * lattice.spacing) / blocks, (rule.originZ + z * lattice.spacing) / blocks);
    }

    private static double smooth(double t) { return t * t * (3.0 - 2.0 * t); }

    private static double between(double[] values, double width) {
        int last = RIVER_BLOCKS.length - 1;
        if (width <= RIVER_BLOCKS[0]) return values[0];
        if (width >= RIVER_BLOCKS[last]) return values[last];
        int i = 1;
        while (width > RIVER_BLOCKS[i]) i++;
        double t = (width - RIVER_BLOCKS[i - 1]) / (RIVER_BLOCKS[i] - RIVER_BLOCKS[i - 1]);
        return values[i - 1] + (values[i] - values[i - 1]) * t;
    }
}
