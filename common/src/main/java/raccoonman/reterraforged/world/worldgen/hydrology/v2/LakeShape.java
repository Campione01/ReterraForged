package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Shape of a lake at a given level: the nodes connected to the lake's deepest node (8-neighbour) whose bed lies below the
 * level, inside an allowed mask. Reports area in nodes, perimeter in 4-neighbour edges, compactness {@code 4 pi A / P^2}
 * (about 0.6 for a disc, 0.79 for a square, about 0.14 for a 2 x 40 valley lake) and arms: the connected parts of the lake
 * farther than half its maximum geodesic distance from the deepest node (1 for a disc, 2 for a valley lake, k for a star of k
 * radial arms).
 */
public final class LakeShape {
    public int area;
    public int perimeter;
    public int arms;

    public double compactness() {
        return perimeter == 0 ? 0.0 : 4.0 * Math.PI * area / ((double) perimeter * perimeter);
    }

    /** Scratch arrays shared by repeated measurements; {@code n} = lattice size. */
    public static final class Scratch {
        final int[] queue;
        final int[] distance;
        final int[] visited;
        int stamp;

        public Scratch(int n) {
            queue = new int[n];
            distance = new int[n];
            visited = new int[n];
        }
    }

    public static LakeShape measure(Lattice lat, float[] bed, int pit, float level, int[] mask, int allowed, Scratch s) {
        LakeShape shape = new LakeShape();
        int[] off = lat.offset;
        int[] queue = s.queue;
        int[] distance = s.distance;
        int[] visited = s.visited;
        int grown = ++s.stamp;
        int head = 0;
        int tail = 0;
        queue[tail++] = pit;
        visited[pit] = grown;
        distance[pit] = 0;
        int maxDistance = 0;
        while (head < tail) {
            int c = queue[head++];
            shape.area++;
            maxDistance = Math.max(maxDistance, distance[c]);
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                boolean inside = mask[j] == allowed && bed[j] < level;
                if ((k & 1) == 0 && !inside) shape.perimeter++;
                if (inside && visited[j] != grown) {
                    visited[j] = grown;
                    distance[j] = distance[c] + 1;
                    queue[tail++] = j;
                }
            }
        }
        int threshold = Math.max(2, maxDistance / 2);
        int counted = ++s.stamp;
        int lakeNodes = tail;
        int[] nodes = java.util.Arrays.copyOf(queue, lakeNodes);
        for (int q = 0; q < lakeNodes; q++) {
            int start = nodes[q];
            if (distance[start] <= threshold || visited[start] == counted) continue;
            shape.arms++;
            head = 0;
            tail = 0;
            queue[tail++] = start;
            visited[start] = counted;
            while (head < tail) {
                int c = queue[head++];
                for (int k = 0; k < 8; k++) {
                    int j = c + off[k];
                    if (visited[j] != grown || distance[j] <= threshold) continue;
                    visited[j] = counted;
                    queue[tail++] = j;
                }
            }
        }
        return shape;
    }
}
