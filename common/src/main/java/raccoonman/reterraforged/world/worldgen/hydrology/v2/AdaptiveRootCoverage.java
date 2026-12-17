package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Counts for the four actual world-aligned sampling tiers, built by visiting a root's census runs once. */
final class AdaptiveRootCoverage implements AdaptiveSamplingRows.RunVisitor {
    final Bounds root;
    final Profile profile;
    private final int originX, originZ;
    private final int[] rootCounts = new int[4];
    private short[] middleCounts;
    private byte[] fineCounts, columns;
    private int background = -1, nextX, nextZ;
    AdaptiveSamplingRows.OwnedRoot prepared;

    AdaptiveRootCoverage(Bounds root, Profile profile) {
        this.root = root;
        this.profile = profile;
        originX = root.x0() & -profile.coarse();
        originZ = root.z0() & -profile.coarse();
        nextX = root.x0();
        nextZ = root.z0();
    }

    static long bytes(Profile p) {
        int middle = p.coarse() / p.middle(), fine = p.coarse() / p.thalweg();
        return 1024L + AdaptiveLeaves.arrayBytes(8L * middle * middle) + AdaptiveLeaves.arrayBytes(4L * fine * fine)
            + AdaptiveLeaves.arrayBytes((long) p.coarse() * p.coarse());
    }

    void read(AdaptiveSamplingRows source) {
        source.samplingRuns(root, this);
        if (nextZ != root.z1() || nextX != root.x0()) throw invalid();
    }

    @Override
    public void accept(int z, int x0, int x1, Kind kind) {
        if (z != nextZ || x0 != nextX || x1 <= x0 || x1 > root.x1() || z >= root.z1() || kind == null) throw invalid();
        nextX = x1;
        if (x1 == root.x1()) {
            nextX = root.x0();
            nextZ++;
        }
        int value = kind.ordinal();
        if (background == -1) background = value;
        if (value == background) return;
        int coarse = profile.coarse(), middle = profile.middle(), fine = profile.thalweg();
        if (columns == null) {
            middleCounts = new short[4 * (coarse / middle) * (coarse / middle)];
            fineCounts = new byte[4 * (coarse / fine) * (coarse / fine)];
            columns = new byte[coarse * coarse];
        }
        int length = x1 - x0;
        rootCounts[background] -= length;
        rootCounts[value] += length;
        int left = x0 - originX, right = x1 - originX, row = z - originZ;
        Arrays.fill(columns, row * coarse + left, row * coarse + right, (byte) (value ^ background));
        for (int x = left; x < right;) {
            int end = Math.min(right, (x & -middle) + middle);
            int at = 4 * ((row / middle) * (coarse / middle) + x / middle);
            middleCounts[at + background] -= (short) (end - x);
            middleCounts[at + value] += (short) (end - x);
            x = end;
        }
        for (int x = left; x < right;) {
            int end = Math.min(right, (x & -fine) + fine);
            int at = 4 * ((row / fine) * (coarse / fine) + x / fine);
            fineCounts[at + background] -= (byte) (end - x);
            fineCounts[at + value] += (byte) (end - x);
            x = end;
        }
    }

    Coverage coverage(Bounds box, int level) {
        int area = Math.toIntExact(box.area()), kind = background;
        int owned = 0, sea = 0, foreign = 0, guard = 0;
        if (columns != null) {
            int row = box.z0() - originZ, col = box.x0() - originX;
            if (level == 0) {
                owned = rootCounts[0]; sea = rootCounts[1]; foreign = rootCounts[2]; guard = rootCounts[3];
            } else if (level == 3) {
                kind ^= columns[row * profile.coarse() + col];
            } else {
                int step = level == 1 ? profile.middle() : profile.thalweg();
                int at = 4 * (row / step * (profile.coarse() / step) + col / step);
                if (level == 1) {
                    owned = middleCounts[at]; sea = middleCounts[at + 1]; foreign = middleCounts[at + 2]; guard = middleCounts[at + 3];
                } else {
                    owned = fineCounts[at]; sea = fineCounts[at + 1]; foreign = fineCounts[at + 2]; guard = fineCounts[at + 3];
                }
            }
        }
        return new Coverage(owned + (kind == 0 ? area : 0), sea + (kind == 1 ? area : 0),
            foreign + (kind == 2 ? area : 0), guard + (kind == 3 ? area : 0));
    }

    boolean allOwned() { return columns == null && background == Kind.OWNED.ordinal(); }

    private Refusal invalid() { return new Refusal(Reason.UNCERTIFIED_COVERAGE, "incomplete adaptive census runs at " + root); }
}
