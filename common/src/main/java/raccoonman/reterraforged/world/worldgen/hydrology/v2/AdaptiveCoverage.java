package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;

/** Final spatial coverage in leaf-key order, without the adaptive Flow or preparation inputs. */
public final class AdaptiveCoverage {
    private static final int STRIDE = 11;
    private static final int HEADER_INTS = 8;

    public record Leaf(Bounds bounds, int spacing, Coverage coverage, int x, int z) {}

    private final Bounds bounds;
    private final Profile profile;
    private final Coverage coverage;
    private final int sampledNodes;
    private final FactsInput.Ints leaves;
    private final AdaptiveLeaves.FrozenView frozen;

    private AdaptiveCoverage(Bounds bounds, Profile profile, int sampledNodes, FactsInput.Ints leaves) {
        this.bounds = bounds;
        this.profile = profile;
        this.sampledNodes = sampledNodes;
        this.leaves = leaves;
        this.frozen = null;
        if (size() == 0 || sampledNodes < size()) throw new IllegalArgumentException("invalid adaptive coverage node count");

        long owned = 0, sea = 0, foreign = 0, guard = 0;
        int[] tiers = {profile.coarse(), profile.middle(), profile.thalweg(), 1};
        for (int i = 0; i < leaves.length; i += STRIDE) {
            int x0 = leaves.get(i), z0 = leaves.get(i + 1), x1 = leaves.get(i + 2), z1 = leaves.get(i + 3), spacing = leaves.get(i + 4);
            int own = leaves.get(i + 5), water = leaves.get(i + 6), other = leaves.get(i + 7), apron = leaves.get(i + 8);
            int x = leaves.get(i + 9), z = leaves.get(i + 10);
            if ((spacing != tiers[0] && spacing != tiers[1] && spacing != tiers[2] && spacing != 1)
                    || !clippedCell(bounds.x0(), bounds.x1(), x0, x1, spacing, x)
                    || !clippedCell(bounds.z0(), bounds.z1(), z0, z1, spacing, z)
                    || own < 0 || water < 0 || other < 0 || apron < 0
                    || (long) own + water + other + apron != (long) (x1 - x0) * (z1 - z0)
                    || (i != 0 && !ordered(tiers, i - STRIDE, i))) {
                throw new IllegalArgumentException("invalid or overlapping adaptive coverage leaf " + i / STRIDE);
            }
            owned += own;
            sea += water;
            foreign += other;
            guard += apron;
        }
        this.coverage = new Coverage(owned, sea, foreign, guard);
        if (coverage.area() != bounds.area()) throw new IllegalArgumentException("incomplete adaptive coverage");
    }

    // Snapshot nodes are ordinal keys and the hierarchy has already certified their total coverage.
    AdaptiveCoverage(Bounds bounds, Profile profile, int sampledNodes, Coverage coverage, AdaptiveLeaves.FrozenView frozen) {
        this.bounds = bounds;
        this.profile = profile;
        this.sampledNodes = sampledNodes;
        this.coverage = coverage;
        this.frozen = frozen;
        this.leaves = null;
    }

    static AdaptiveCoverage of(AdaptiveDrainage.Snapshot snapshot) {
        return new AdaptiveCoverage(snapshot.bounds(), snapshot.profile(), snapshot.sampledNodeCount(),
            snapshot.coverage(), snapshot.frozenLeaves());
    }

    /** Array and view charge. The graph still owns the columns until retirement. */
    public long bytes() {
        if (frozen != null) return frozen.bytes();
        // FactsInput.Ints decodes into 16K-int pages.
        int pages = Math.ceilDiv(leaves.length, 16384);
        return 32 + AdaptiveLeaves.arrayBytes(8L * pages)
            + (pages - 1L) * AdaptiveLeaves.arrayBytes(65536)
            + AdaptiveLeaves.arrayBytes(4L * (leaves.length - (pages - 1) * 16384));
    }

    public long additionalBytes() { return frozen != null ? frozen.directoryBytes() : bytes(); }

    /** No view when leaves is zero. While the graph lives it still pays for the backing columns. */
    public static long aprioriLeafViewBytes(int leaves, Bounds frame, boolean graphLive) {
        return AdaptiveLeaves.FrozenView.maximumBytes(leaves, frame, graphLive);
    }

    /** The last page's allocated length, not the number of used slots. */
    public static long actualLeafViewBytes(int leaves, Bounds frame, int tailCapacity, boolean graphLive) {
        return AdaptiveLeaves.FrozenView.viewBytes(leaves, frame, tailCapacity, graphLive);
    }

    public static long actualLeafViewBytes(AdaptiveCoverage coverage, boolean graphLive) {
        if (coverage == null) return 0;
        return graphLive ? coverage.additionalBytes() : coverage.bytes();
    }

    private static boolean clippedCell(int boundMin, int boundMax, int min, int max, int spacing, int sample) {
        long aligned = (long) Math.floorDiv(min, spacing) * spacing;
        return min == Math.max(boundMin, aligned) && max == Math.min(boundMax, aligned + spacing)
            && sample >= min && sample < max;
    }

    private boolean ordered(int[] tiers, int a, int b) {
        for (int spacing : tiers) {
            int za = Math.floorDiv(leaves.get(a + 1), spacing), zb = Math.floorDiv(leaves.get(b + 1), spacing);
            if (za != zb) return za < zb;
            int xa = Math.floorDiv(leaves.get(a), spacing), xb = Math.floorDiv(leaves.get(b), spacing);
            if (xa != xb) return xa < xb;
            if (leaves.get(a + 4) == spacing || leaves.get(b + 4) == spacing) return false;
        }
        return false;
    }

    public Bounds bounds() { return bounds; }
    public Profile profile() { return profile; }
    public Coverage coverage() { return coverage; }
    public int sampledNodeCount() { return sampledNodes; }
    public int size() { return frozen != null ? frozen.size() : leaves.length / STRIDE; }

    public Leaf leaf(int key) {
        java.util.Objects.checkIndex(key, size());
        if (frozen != null) return frozen.leaf(key);
        int i = key * STRIDE;
        return new Leaf(new Bounds(leaves.get(i), leaves.get(i + 1), leaves.get(i + 2), leaves.get(i + 3)), leaves.get(i + 4),
            new Coverage(leaves.get(i + 5), leaves.get(i + 6), leaves.get(i + 7), leaves.get(i + 8)), leaves.get(i + 9), leaves.get(i + 10));
    }

    int ownedAtAnchor(long key, double x, double z) {
        if (key < 0 || key >= size()) return -1;
        if (frozen != null) return frozen.ownedAtAnchor((int) key, x, z);
        int i = (int) key * STRIDE;
        return leaves.get(i + 9) == x && leaves.get(i + 10) == z ? leaves.get(i + 5) : -1;
    }

    static long encodedBytes(int count) {
        return count == 0 ? 0 : ((long) count * STRIDE + HEADER_INTS) * Integer.BYTES;
    }

    void write(DataOutputStream output) throws IOException {
        output.writeInt(bounds.x0());
        output.writeInt(bounds.z0());
        output.writeInt(bounds.x1());
        output.writeInt(bounds.z1());
        output.writeInt(profile.coarse());
        output.writeInt(profile.middle());
        output.writeInt(profile.thalweg());
        output.writeInt(sampledNodes);
        if (frozen != null) frozen.write(output);
        else leaves.write(output);
    }

    static AdaptiveCoverage read(FactsInput input, int count) throws IOException {
        var bounds = new Bounds(input.getInt(), input.getInt(), input.getInt(), input.getInt());
        var profile = new Profile(input.getInt(), input.getInt(), input.getInt());
        int sampledNodes = input.getInt();
        if (count > sampledNodes || count > bounds.area()) throw new IllegalArgumentException("invalid adaptive coverage node count");
        var leaves = new FactsInput.Ints(input, Math.multiplyExact(count, STRIDE));
        return new AdaptiveCoverage(bounds, profile, sampledNodes, leaves);
    }
}
