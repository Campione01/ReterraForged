package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;

/** Final spatial coverage in leaf-key order, without the adaptive Flow or preparation inputs. */
public final class AdaptiveCoverage {
    /** Ints of one leaf in the canonical payload. */
    static final int STRIDE = 11;
    private static final int HEADER_INTS = 8;

    public record Leaf(Bounds bounds, int spacing, Coverage coverage, int x, int z) {}

    @FunctionalInterface
    public interface RunConsumer {
        void accept(int z, int left, int right, Kind kind, boolean unattached);
    }

    @FunctionalInterface
    public interface RunSource {
        void visit(Bounds clip, RunConsumer consumer);
    }

    /** Immutable exact world columns. Aggregate leaf counts alone cannot implement this interface. */
    public interface ExactColumns extends RunSource {
        Bounds bounds();
        Kind kindAt(int x, int z);
        boolean unattachedAt(int x, int z);
        Coverage coverage(Bounds box);
        long bytes();
    }

    private final Bounds bounds;
    private final Profile profile;
    private final Coverage coverage;
    private final int sampledNodes, size;
    // One of the three holds the leaves, or none after withoutLeaves().
    private final FactsInput.Ints leaves;
    private final AdaptiveLeaves.FrozenView frozen;
    private final Supports supports;

    private AdaptiveCoverage(Bounds bounds, Profile profile, int sampledNodes, FactsInput.Ints leaves) {
        this.bounds = bounds;
        this.profile = profile;
        this.sampledNodes = sampledNodes;
        this.size = leaves.length / STRIDE;
        this.leaves = leaves;
        this.frozen = null;
        this.supports = null;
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
        this.size = frozen.size();
        this.coverage = coverage;
        this.frozen = frozen;
        this.leaves = null;
        this.supports = null;
    }

    private AdaptiveCoverage(AdaptiveCoverage whole) {
        this.bounds = whole.bounds;
        this.profile = whole.profile;
        this.sampledNodes = whole.sampledNodes;
        this.size = whole.size;
        this.coverage = whole.coverage;
        this.leaves = null;
        this.frozen = null;
        this.supports = null;
    }

    private AdaptiveCoverage(Profile profile, int sampledNodes, Supports supports) {
        this.bounds = supports.columns.bounds();
        this.profile = profile;
        this.sampledNodes = sampledNodes;
        this.size = supports.count;
        this.coverage = supports.columns.coverage(bounds);
        this.leaves = null;
        this.frozen = null;
        this.supports = supports;
    }

    static AdaptiveCoverage of(AdaptiveDrainage.Snapshot snapshot) {
        return new AdaptiveCoverage(snapshot.bounds(), snapshot.profile(), snapshot.sampledNodeCount(),
            snapshot.coverage(), snapshot.frozenLeaves());
    }

    /** Array and view charge. The graph still owns the columns until retirement. */
    public long bytes() {
        if (supports != null) return supports.bytes();
        if (frozen != null) return frozen.bytes();
        if (leaves == null) return 0;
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
    public int size() { return size; }

    /**
     * The same coverage without its leaves, for a landmass that has been read and checked. Asking it for a leaf fails. Published exact
     * columns stay, because readers ask them.
     */
    AdaptiveCoverage withoutLeaves() { return supports != null ? this : new AdaptiveCoverage(this); }

    private FactsInput.Ints leaves() {
        if (leaves == null) throw new IllegalStateException("The leaves of an open landmass are not kept");
        return leaves;
    }

    public ExactColumns exactColumns() { return supports == null ? null : supports.columns; }

    public Leaf leaf(int key) {
        java.util.Objects.checkIndex(key, size());
        if (supports != null) return supports.leaf(key);
        if (frozen != null) return frozen.leaf(key);
        var leaves = leaves();
        int i = key * STRIDE;
        return new Leaf(new Bounds(leaves.get(i), leaves.get(i + 1), leaves.get(i + 2), leaves.get(i + 3)), leaves.get(i + 4),
            new Coverage(leaves.get(i + 5), leaves.get(i + 6), leaves.get(i + 7), leaves.get(i + 8)), leaves.get(i + 9), leaves.get(i + 10));
    }

    int ownedAtAnchor(long key, double x, double z) {
        if (key < 0 || key >= size()) return -1;
        if (supports != null) {
            var leaf = supports.leaf((int) key);
            return leaf.x == x && leaf.z == z ? Math.toIntExact(leaf.coverage.owned()) : -1;
        }
        if (frozen != null) return frozen.ownedAtAnchor((int) key, x, z);
        var leaves = leaves();
        int i = (int) key * STRIDE;
        return leaves.get(i + 9) == x && leaves.get(i + 10) == z ? leaves.get(i + 5) : -1;
    }

    static long encodedBytes(int count) {
        return count == 0 ? 0 : ((long) count * STRIDE + HEADER_INTS) * Integer.BYTES;
    }

    /** Writes to the output of a range. Leaves outside it are skipped where they have an address, that is without a support map. */
    void write(DataOutputStream output, AdaptiveFacts.Range range) throws IOException {
        output.writeInt(bounds.x0());
        output.writeInt(bounds.z0());
        output.writeInt(bounds.x1());
        output.writeInt(bounds.z1());
        output.writeInt(profile.coarse());
        output.writeInt(profile.middle());
        output.writeInt(profile.thalweg());
        output.writeInt(sampledNodes);
        if (supports != null) {
            supports.writeLegacy(output);
            return;
        }
        long leafBytes = (long) STRIDE * Integer.BYTES, total = size() * leafBytes;
        int first = (int) (range.first(total) / leafBytes), last = (int) Math.ceilDiv(range.last(total), leafBytes);
        range.skip(first * leafBytes);
        if (frozen != null) frozen.write(output, first, last);
        else leaves().write(output, first * STRIDE, last * STRIDE);
        range.skip((size() - last) * leafBytes);
    }

    /**
     * Encode only the topology and the actual published representatives. Class counts are
     * reconstructed from the independent census, including at mixed thalwegs. The ordinal
     * remains the one that the published fine corridors refer to, never a live flow slot.
     */
    public AdaptiveCoverage compact(ExactColumns columns) {
        if (!bounds.equals(columns.bounds()) || !coverage.equals(columns.coverage(bounds)))
            throw new IllegalArgumentException("Different native coverage frame or totals");
        var map = new Supports(columns, profile, size());
        var cursor = map.new Cursor(bounds.x0(), bounds.z0());
        for (int i = 0; i < size(); i++) {
            Leaf leaf = leaf(i);
            int tier = 0;
            while (tier < map.spacing.length && map.spacing[tier] != leaf.spacing) tier++;
            if (tier == map.spacing.length) throw new IllegalArgumentException("Unsupported publication spacing");
            map.levels[i >>> 2] |= (byte) (tier << (2 * (i & 3)));
            Bounds box = cursor.box(tier);
            if (!box.equals(leaf.bounds) || !box.contains(leaf.x, leaf.z) || !leaf.coverage.equals(columns.coverage(box)))
                throw new IllegalArgumentException("Census disagrees with published support " + i + " at " + box);
            map.checkpoint(i, cursor, map.shifted);
            int delta = (leaf.x - box.x0()) | (leaf.z - box.z0()) << 8;
            if (delta != 0) {
                map.moved[i >>> 6] |= 1L << i;
                map.append(delta);
            }
            cursor.advance(tier);
        }
        cursor.requireComplete();
        return new AdaptiveCoverage(profile, sampledNodes, map);
    }

    /** Size of the published support map, separate from the exact classification pages. */
    public long supportBytes() { return Supports.length(size(), supports.shifted); }

    public void writeSupports(DataOutputStream out) throws IOException {
        out.writeInt(profile.coarse());
        out.writeInt(profile.middle());
        out.writeInt(profile.thalweg());
        out.writeInt(sampledNodes);
        out.writeInt(size());
        out.writeInt(supports.shifted);
        out.write(supports.levels);
        for (long word : supports.moved) out.writeLong(word);
        for (int i = 0; i < supports.shifted; i++) out.writeShort(supports.delta(i));
    }

    public static AdaptiveCoverage readSupports(DataInputStream in, long length, ExactColumns columns) throws IOException {
        if (length < 24) throw new IOException("Truncated support map");
        var profile = new Profile(in.readInt(), in.readInt(), in.readInt());
        int sampled = in.readInt(), count = in.readInt(), shifted = in.readInt();
        if (count < 1 || count > sampled || count > columns.bounds().area()
                || encodedBytes(count) > AdaptiveFacts.aprioriEncodedBytes() || shifted < 0 || shifted > count
                || length != Supports.length(count, shifted)) throw new IOException("Invalid published support count");
        var map = new Supports(columns, profile, count);
        in.readFully(map.levels);
        if ((count & 3) != 0 && (map.levels[count >>> 2] & 255) >>> ((count & 3) * 2) != 0)
            throw new IOException("Unexpected tier padding");
        int offsets = 0;
        for (int i = 0; i < map.moved.length; i++) {
            long word = in.readLong();
            if (i == map.moved.length - 1 && (count & 63) != 0 && word >>> (count & 63) != 0)
                throw new IOException("Unexpected anchor padding");
            map.moved[i] = word;
            offsets += Long.bitCount(word);
        }
        if (offsets != shifted) throw new IOException("Invalid representative count");
        for (int i = 0; i < shifted; i++) {
            int delta = in.readUnsignedShort();
            if (delta == 0) throw new IOException("Redundant representative");
            map.append(delta);
        }
        var cursor = map.new Cursor(columns.bounds().x0(), columns.bounds().z0());
        int prior = 0;
        for (int i = 0; i < count; i++) {
            map.checkpoint(i, cursor, prior);
            int tier = map.tier(i);
            int step = map.spacing[tier];
            cursor.checkTier(tier);
            if (map.displaced(i)) {
                int delta = map.delta(prior++);
                if ((delta & 255) >= cursor.width(step) || (delta >>> 8) >= cursor.depth(step))
                    throw new IOException("Representative outside clipped support");
            }
            cursor.advance(tier);
        }
        cursor.requireComplete();
        return new AdaptiveCoverage(profile, sampled, map);
    }

    /** Two tier bits and one displacement bit per leaf. Up to 256x256 sites per support.
     * Every 64 leaves a derived cursor allows random ordinal access without a flat leaf table. */
    private static final class Supports {
        private static final int SHIFT = 13, CAPACITY = 1 << SHIFT;
        final ExactColumns columns;
        final int count;
        final int[] spacing;
        final byte[] levels;
        final long[] moved;
        final int[] firstX, firstZ, base;
        short[][] offsets = new short[0][];
        int shifted;

        Supports(ExactColumns columns, Profile profile, int count) {
            this.columns = columns;
            this.count = count;
            spacing = new int[]{profile.coarse(), profile.middle(), profile.thalweg(), 1};
            levels = new byte[Math.ceilDiv(count, 4)];
            int groups = Math.ceilDiv(count, 64);
            moved = new long[groups];
            base = new int[groups];
            firstX = new int[groups];
            firstZ = new int[groups];
        }

        static long length(int count, int shifted) {
            return 24L + Math.ceilDiv(count, 4) + 8L * Math.ceilDiv(count, 64) + 2L * shifted;
        }

        long bytes() {
            long b = 128 + columns.bytes() + AdaptiveLeaves.arrayBytes(16)
                + AdaptiveLeaves.arrayBytes(levels.length) + AdaptiveLeaves.arrayBytes(8L * moved.length)
                + 3 * AdaptiveLeaves.arrayBytes(4L * base.length) + AdaptiveLeaves.arrayBytes(8L * offsets.length);
            for (short[] page : offsets) if (page != null) b += AdaptiveLeaves.arrayBytes(2L * page.length);
            return b;
        }

        void append(int delta) {
            int page = shifted >>> SHIFT, slot = shifted & (CAPACITY - 1);
            if (page == offsets.length) offsets = Arrays.copyOf(offsets, Math.max(1, page * 2));
            if (slot == 0) offsets[page] = new short[Math.min(64, count - shifted)];
            else if (slot == offsets[page].length) offsets[page] = Arrays.copyOf(offsets[page], slot * 2);
            offsets[page][slot] = (short) delta;
            shifted++;
        }

        int tier(int i) { return (levels[i >>> 2] >>> ((i & 3) * 2)) & 3; }
        boolean displaced(int i) { return (moved[i >>> 6] & (1L << i)) != 0; }
        int delta(int n) { return Short.toUnsignedInt(offsets[n >>> SHIFT][n & (CAPACITY - 1)]); }

        void checkpoint(int i, Cursor c, int prior) {
            if ((i & 63) != 0) return;
            int group = i >>> 6;
            firstX[group] = c.x;
            firstZ[group] = c.z;
            base[group] = prior;
        }

        Leaf leaf(int i) {
            int group = i >>> 6;
            var c = new Cursor(firstX[group], firstZ[group]);
            for (int at = i & ~63; at < i; at++) c.advance(tier(at));
            return c.leaf(i);
        }

        void writeLegacy(DataOutputStream out) throws IOException {
            var c = new Cursor(columns.bounds().x0(), columns.bounds().z0());
            for (int i = 0; i < count; i++) {
                Leaf leaf = c.leaf(i);
                out.writeInt(leaf.bounds.x0());
                out.writeInt(leaf.bounds.z0());
                out.writeInt(leaf.bounds.x1());
                out.writeInt(leaf.bounds.z1());
                out.writeInt(leaf.spacing);
                out.writeInt(Math.toIntExact(leaf.coverage.owned()));
                out.writeInt(Math.toIntExact(leaf.coverage.sea()));
                out.writeInt(Math.toIntExact(leaf.coverage.foreign()));
                out.writeInt(Math.toIntExact(leaf.coverage.guard()));
                out.writeInt(leaf.x);
                out.writeInt(leaf.z);
                c.advance(tier(i));
            }
        }

        /** Replay depth-first order. A sibling can be further split but cannot absorb
         * an already visited child. Clipping applies at both ends, including negative origins. */
        private final class Cursor {
            final Bounds frame = columns.bounds();
            int x, z, minimum;

            Cursor(int x, int z) { this.x = x; this.z = z; }

            void checkTier(int tier) {
                if (tier < minimum) throw new IllegalArgumentException("Overlapping published supports");
            }

            void requireComplete() {
                if (minimum != spacing.length) throw new IllegalArgumentException("Incomplete published supports");
            }

            int width(int step) { return upper(x, step, frame.x1()) - x; }
            int depth(int step) { return upper(z, step, frame.z1()) - z; }

            Bounds box(int tier) {
                checkTier(tier);
                int step = spacing[tier];
                return new Bounds(x, z, x + width(step), z + depth(step));
            }

            Leaf leaf(int i) {
                int tier = tier(i);
                Bounds box = box(tier);
                int offset = 0;
                if (displaced(i)) {
                    int group = i >>> 6;
                    int prior = base[group] + Long.bitCount(moved[group] & ((1L << i) - 1));
                    offset = delta(prior);
                }
                return new Leaf(box, spacing[tier], columns.coverage(box), x + (offset & 255), z + (offset >>> 8));
            }

            void advance(int tier) {
                for (int level = tier; level >= 0; level--) {
                    int step = spacing[level], parent = level > 0 ? spacing[level - 1] : 0;
                    int right = upper(x, step, frame.x1());
                    if (right < (level == 0 ? frame.x1() : upper(x, parent, frame.x1()))) {
                        x = right;
                        z = Math.max(frame.z0(), z & -step);
                        minimum = level;
                        return;
                    }
                    int bottom = upper(z, step, frame.z1());
                    if (bottom < (level == 0 ? frame.z1() : upper(z, parent, frame.z1()))) {
                        x = level == 0 ? frame.x0() : Math.max(frame.x0(), x & -parent);
                        z = bottom;
                        minimum = level;
                        return;
                    }
                }
                minimum = spacing.length;
            }

            private static int upper(int value, int step, int end) {
                return (int) Math.min(end, (long) (value & -step) + step);
            }
        }
    }

    static AdaptiveCoverage read(FactsInput input, int count) throws IOException {
        var frame = Frame.read(input, count);
        return frame.coverage(new FactsInput.Ints(input, frame.leafInts()));
    }

    /** What the payload says in front of the leaves. */
    record Frame(Bounds bounds, Profile profile, int sampledNodes, int leaves) {
        static final int BYTES = HEADER_INTS * Integer.BYTES;

        static Frame read(FactsInput input, int count) throws IOException {
            var bounds = new Bounds(input.getInt(), input.getInt(), input.getInt(), input.getInt());
            var profile = new Profile(input.getInt(), input.getInt(), input.getInt());
            int sampledNodes = input.getInt();
            if (count > sampledNodes || count > bounds.area()) throw new IllegalArgumentException("invalid adaptive coverage node count");
            return new Frame(bounds, profile, sampledNodes, count);
        }

        int leafInts() { return Math.multiplyExact(leaves, STRIDE); }

        /** Checks the leaves, which are all in place. */
        AdaptiveCoverage coverage(FactsInput.Ints values) { return new AdaptiveCoverage(bounds, profile, sampledNodes, values); }
    }
}
