package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** One cross section per swamp segment. The two sides of a fork may bypass the same water. */
final class BranchBanks {
    static final int LEFT = 1, RIGHT = 2, BOTH = LEFT | RIGHT;
    private static final int OPEN = 4, BYPASS = 3;
    private byte[] banks;
    private double swamp, covered, eligible, eligibleCovered, paired;
    private int left, right;

    void start(int size) {
        banks = new byte[size];
    }

    void survey(CourseBranches.Plain plain, Stream s, int i, double blocks) {
        swamp += blocks;
        int a = Math.max(0, i - 1), b = i + 1;
        double dx = s.x[b] - s.x[a], dz = s.z[b] - s.z[a], length = Math.hypot(dx, dz);
        if (!(length > 0)) return;
        double w = s.width[i], need = 6 * w;
        double high = s.water[i] + Math.max(4, 0.35 * w);
        double l = floor(plain, s.x[i], s.z[i], dz / length, -dx / length, need, high);
        double r = floor(plain, s.x[i], s.z[i], -dz / length, dx / length, need, high);
        if (l + r >= need) banks[i] = OPEN;
        if (l >= need) banks[i] |= LEFT;
        if (r >= need) banks[i] |= RIGHT;
        if ((banks[i] & BOTH) != 0) eligible += blocks;
    }

    private static double floor(CourseBranches.Plain plain, double x, double z, double nx, double nz, double need, double high) {
        double d = 0;
        while (d < need) {
            double next = Math.min(d + 0.5 * plain.step(), need);
            if (!(plain.at(x + nx * next, z + nz * next) <= high)) break;
            d = next;
        }
        return d;
    }

    /** The ordinary single-arm sites still need six widths across the whole valley. */
    int sides(int i, int wanted) {
        if (wanted != 0) return banks[i] & wanted;
        return (banks[i] & OPEN) == 0 ? 0 : BOTH & ~banks[i];
    }

    record Opening(int start, int end, int side) {}

    /** Each surveyed flag describes one link. Compare distances, since the links have unequal lengths. */
    Opening longest(double[] arc, double[] width, int first, int last) {
        int start = first, end = first, side = 0;
        double best = 0;
        int a = first, b = first;
        for (int i = first; i < last; i++) {
            int open = width[i] < 24 ? 0 : banks[i] & BOTH;
            if ((open & LEFT) == 0) a = i + 1;
            if ((open & RIGHT) == 0) b = i + 1;
            if (open == 0) continue;
            int hand = open == LEFT || open == BOTH && arc[a] <= arc[b] ? LEFT : RIGHT;
            int from = hand == LEFT ? a : b;
            double distance = arc[i + 1] - arc[from];
            // Equal runs prefer the left bank, then the earlier start on that bank.
            if (distance > best || distance == best && hand == LEFT && side == RIGHT) {
                best = distance;
                start = from;
                end = i + 1;
                side = hand;
            }
        }
        // When both banks are open throughout, either is longest. Let the paired intervals
        // stagger their forks together instead of reserving the middle for one bank.
        if (a == first && b == first) return null;
        return best >= BranchCourse.MIN_WOOD ? new Opening(start, end, side) : null;
    }

    void bypass(double[] arc, int fork, int join, int side) {
        if (side == LEFT) left++;
        else right++;
        for (int i = fork; i < join; i++) {
            double blocks = arc[i + 1] - arc[i];
            int previous = banks[i] >> BYPASS;
            if (previous == 0) covered += blocks;
            if ((previous & banks[i]) == 0 && (side & banks[i]) != 0) eligibleCovered += blocks;
            if (previous != 0 && previous != BOTH && previous != side) paired += blocks;
            banks[i] |= (byte) (side << BYPASS);
        }
    }

    void finish() {
        banks = null;
    }

    String report() {
        return " swamp=" + Math.round(swamp) + " covered=" + Math.round(covered) + " share=" + (swamp > 0 ? covered / swamp : 0)
            + " eligible=" + Math.round(eligible) + " eligibleCovered=" + Math.round(eligibleCovered)
            + " eligibleShare=" + (eligible > 0 ? eligibleCovered / eligible : 0)
            + " left=" + left + " right=" + right + " bothSidesLength=" + Math.round(paired);
    }
}
