package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Threshold connectivity of a four-neighbor tile, restricted to its border and outlet sink. */
final class SpillPerimeter {
    private static final byte MISSING = 0, WET = 1, DRY = 2;
    private static final int INACTIVE = Integer.MIN_VALUE;
    private static final int UNMARKED = -1;

    private final int edge;
    private final int side;
    private final int cells;
    private final int sink;
    private final long[] activation;
    private final int[] parent;
    private final int[] representative;

    SpillPerimeter(int edge) {
        this.sink = count(edge);
        this.edge = edge;
        this.side = edge - 1;
        this.cells = edge * edge;
        this.activation = new long[cells];
        this.parent = new int[cells + 1];
        this.representative = new int[cells + 1];
    }

    /** Borrow the activation and component arrays between builds. build()
     * initializes every entry it uses before reading it again. */
    SeamSearch search(RegionalSpill.Grid grid, RegionalSpill.Sampler sample, TerraceDrainage.HeightSource base,
                      SolveControl control, SeamProof.Slot slot, float[] upper, int[] heap, RegionalSpill.Panel panel) {
        return new SeamSearch(grid, sample, base, control, slot, upper, activation, parent, representative, heap, panel);
    }

    static int count(int edge) {
        if (edge < 2 || (long) edge * edge >= Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid square tile edge: " + edge);
        }
        return 4 * (edge - 1);
    }

    /** Row-major index of a clockwise port, starting at (0, 0) and moving east. */
    static int column(int edge, int port) {
        int count = count(edge);
        if (port < 0 || port >= count) {
            throw new IllegalArgumentException("Invalid tile port: " + port);
        }
        int side = edge - 1;
        if (port < side) return port;
        if (port < 2 * side) return (port - side) * edge + side;
        if (port < 3 * side) return side * edge + 3 * side - port;
        return (count - port) * edge;
    }

    /**
     * Writes a connector forest over ports [0, count(edge)) and sink count(edge).
     * Only dry ground and wet water must be finite. Missing cells enter at negative infinity.
     * Inputs have exactly edge * edge entries. Distinct output arrays have at least count(edge).
     * A compressor owns reusable scratch and may be reused sequentially across tiles.
     */
    int build(float[] ground, float[] water, byte[] type, int[] a, int[] b, float[] crest) {
        if (ground.length != cells || water.length != cells || type.length != cells
                || a.length < sink || b.length < sink || crest.length < sink
                || a == b || crest == ground || crest == water) {
            throw new IllegalArgumentException("Invalid tile arrays or connector buffers");
        }
        for (int cell = 0; cell < cells; cell++) {
            float height;
            switch (type[cell]) {
                case MISSING -> height = Float.NEGATIVE_INFINITY;
                case WET -> height = water[cell];
                case DRY -> height = ground[cell];
                default -> throw new IllegalArgumentException("Invalid tile type at column " + cell);
            }
            if (type[cell] != MISSING && !Float.isFinite(height)) {
                throw new IllegalArgumentException("Non-finite activation height at column " + cell);
            }
            int bits = Float.floatToRawIntBits(height);
            // Flip the low 31 bits only for negative floats. Signed long sort then orders
            // by numeric height first and increasing row-major index within a height.
            int key = bits ^ ((bits >> 31) & Integer.MAX_VALUE);
            activation[cell] = ((long) key << 32) | cell;
        }

        Arrays.sort(activation);
        Arrays.fill(parent, INACTIVE);
        parent[cells] = -1;
        representative[cells] = sink;

        int written = 0;
        for (long entry : activation) {
            int cell = (int) entry;
            int key = (int) (entry >> 32);
            float height = Float.intBitsToFloat(key ^ ((key >> 31) & Integer.MAX_VALUE));
            int x = cell % edge;
            parent[cell] = -1;
            representative[cell] = port(cell, x);

            if (type[cell] != DRY) written = join(cell, cells, height, a, b, crest, written);
            if (x > 0) written = join(cell, cell - 1, height, a, b, crest, written);
            if (x < side) written = join(cell, cell + 1, height, a, b, crest, written);
            if (cell >= edge) written = join(cell, cell - edge, height, a, b, crest, written);
            if (cell < cells - edge) written = join(cell, cell + edge, height, a, b, crest, written);
        }
        return written;
    }

    private int port(int cell, int x) {
        if (cell < edge) return x;
        if (cell >= cells - edge) return 3 * side - x;
        if (x == side) return side + cell / edge;
        if (x == 0) return sink - cell / edge;
        return UNMARKED;
    }

    private int join(int cell, int other, float height, int[] a, int[] b, float[] crest, int written) {
        if (parent[other] == INACTIVE) return written;
        int first = root(cell);
        int second = root(other);
        if (first == second) return written;

        if (parent[first] > parent[second]) {
            int swap = first;
            first = second;
            second = swap;
        }
        int firstPort = representative[first];
        int secondPort = representative[second];
        if (firstPort != UNMARKED && secondPort != UNMARKED) {
            a[written] = firstPort;
            b[written] = secondPort;
            crest[written++] = height;
        }
        if (firstPort == UNMARKED) representative[first] = secondPort;

        parent[first] += parent[second];
        parent[second] = first;
        return written;
    }

    private int root(int cell) {
        while (parent[cell] >= 0) {
            int next = parent[cell];
            if (parent[next] >= 0) parent[cell] = parent[next];
            cell = next;
        }
        return cell;
    }
}
