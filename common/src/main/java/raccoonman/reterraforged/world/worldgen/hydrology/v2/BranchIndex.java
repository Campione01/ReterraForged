package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Bounds and receiving stations of the fixed rivers, in network order. New arms can still move. */
final class BranchIndex {
    static final int GROUP = 16;
    private static final int FIELDS = 5;
    private final int[] head, next;
    private final double[] boxes;

    static long bytes(int rivers) {
        return 48L + 2 * AdaptiveLeaves.arrayBytes(4L * rivers)
            + AdaptiveLeaves.arrayBytes(8L * FIELDS * (rivers + Math.ceilDiv(rivers, GROUP)));
    }

    BranchIndex(ChannelNetwork net) {
        int n = net.streams.size();
        head = new int[n];
        next = new int[n];
        boxes = new double[FIELDS * (n + Math.ceilDiv(n, GROUP))];
        // One-based links leave zero for the end of each receiver's list.
        for (int k = n - 1; k >= 0; k--) {
            var river = net.streams.get(k);
            int receiver = river.receivingStream;
            if (receiver >= 0 && receiver < n) {
                next[k] = head[receiver];
                head[receiver] = k + 1;
            }
            double west = Double.POSITIVE_INFINITY, east = Double.NEGATIVE_INFINITY;
            double north = west, south = east, width = 0;
            // Let the segment walk encounter an incomplete profile in its usual order.
            if (river.x == null || river.z == null || river.width == null
                    || river.z.length < river.x.length || river.width.length < river.x.length) {
                width = Double.NaN;
            } else {
                for (int i = 0; i < river.x.length; i++) {
                    west = Math.min(west, river.x[i]);
                    east = Math.max(east, river.x[i]);
                    north = Math.min(north, river.z[i]);
                    south = Math.max(south, river.z[i]);
                    width = Math.max(width, river.width[i]);
                }
            }
            int p = FIELDS * k;
            boxes[p] = west;
            boxes[p + 1] = east;
            boxes[p + 2] = north;
            boxes[p + 3] = south;
            boxes[p + 4] = 0.5 * width;
            int group = FIELDS * (n + k / GROUP);
            if (k == n - 1 || (k + 1) % GROUP == 0) {
                System.arraycopy(boxes, p, boxes, group, FIELDS);
            } else {
                boxes[group] = Math.min(boxes[group], west);
                boxes[group + 1] = Math.max(boxes[group + 1], east);
                boxes[group + 2] = Math.min(boxes[group + 2], north);
                boxes[group + 3] = Math.max(boxes[group + 3], south);
                boxes[group + 4] = Math.max(boxes[group + 4], boxes[p + 4]);
            }
        }
    }

    boolean hasJoin(ChannelNetwork net, int receiver, int from, int to) {
        for (int i = head[receiver]; i != 0; i = next[i - 1]) {
            int station = net.streams.get(i - 1).joinStation;
            if (station >= from && station <= to) return true;
        }
        return false;
    }

    int nearby(BranchCourse course, int k) {
        int n = head.length;
        while (k < n) {
            if (k % GROUP == 0 && outside(course, n + k / GROUP)) k = Math.min(n, k + GROUP);
            else if (outside(course, k)) k++;
            else break;
        }
        return k;
    }

    private boolean outside(BranchCourse course, int index) {
        int p = FIELDS * index;
        return course.outside(boxes[p], boxes[p + 1], boxes[p + 2], boxes[p + 3], boxes[p + 4]);
    }
}
