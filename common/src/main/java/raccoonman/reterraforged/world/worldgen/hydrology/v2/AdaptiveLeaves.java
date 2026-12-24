package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Depth-first leaf ordinals. Each tier is world aligned, so the representative and tier determine the clipped box. */
final class AdaptiveLeaves {
    private static final int PAGE_SHIFT = 11, PAGE_SIZE = 1 << PAGE_SHIFT, PAGE_MASK = PAGE_SIZE - 1;
    private static final int MIXED = 1 << 7;
    // Store, tier and enum arrays, and fixed hierarchy metadata including the released locator.
    private static final long FIXED_BYTES = 512;

    private final Bounds frame;
    private final boolean packedSites;
    private final int[] shifts;
    private final Kind[] kinds = Kind.values();
    private final Terminal[] terminals = Terminal.values();
    private final int initialLeaves, maxLeaves;
    private Page[] pages = {};
    private int size;
    private long retained = FIXED_BYTES;
    private long payload;

    AdaptiveLeaves(Bounds frame, Profile profile, int nodeLimit) {
        this(frame, profile, nodeLimit, nodeLimit);
    }

    AdaptiveLeaves(Bounds frame, Profile profile, int initialLimit, int nodeLimit) {
        this.frame = frame;
        this.packedSites = canPackSites(frame);
        this.initialLeaves = maxLeaves(frame, initialLimit);
        this.maxLeaves = maxLeaves(frame, nodeLimit);
        this.shifts = shifts(profile);
    }

    private static int[] shifts(Profile profile) {
        return new int[]{Integer.numberOfTrailingZeros(profile.coarse()),
            Integer.numberOfTrailingZeros(profile.middle()), Integer.numberOfTrailingZeros(profile.thalweg()), 0};
    }

    private static int packedLevels(int[] shifts) { return shifts[0] | shifts[1] << 8 | shifts[2] << 16; }

    private static int packSite(Bounds frame, int x, int z) { return (x - frame.x0()) | ((z - frame.z0()) << 16); }

    private static int maxLeaves(Bounds frame, int nodeLimit) {
        long width = Math.min((long) frame.x1() - frame.x0(), nodeLimit);
        long depth = Math.min((long) frame.z1() - frame.z0(), nodeLimit);
        return (int) Math.min(width * depth, nodeLimit);
    }

    static long arrayBytes(long payload) {
        // Upper allowance for an array header and 16-byte alignment, including uncompressed references.
        return 32 + ((payload + 15) & ~15L);
    }

    private static long directoryBytes(int slots) {
        return slots == 0 ? 0 : arrayBytes(8L * slots);
    }

    // Sampling validates every representative inside its box. Both offsets fit unsigned
    // 16-bit halves up to and including a 65,536-block span, regardless of world origin.
    private static boolean canPackSites(Bounds frame) {
        return (long) frame.x1() - frame.x0() <= 65_536 && (long) frame.z1() - frame.z0() <= 65_536;
    }

    private static long pageBytes(int slots, boolean packed) {
        return 80 + (packed ? 3 : 4) * arrayBytes(4L * slots) + arrayBytes(8L * slots);
    }

    private long slotPayload() { return packedSites ? 20L : 24L; }

    private static int nextDirectorySize(int current, int initial, int maximum) {
        int limit = current < Math.ceilDiv(initial, PAGE_SIZE) ? initial : maximum;
        return Math.min(Math.ceilDiv(limit, PAGE_SIZE), Math.max(1, 2 * current));
    }

    private record Directory(int slots, int previous) {}

    // A clipped first directory may have a non-power-of-two size. Subsequent
    // replacements double that actual size until they reach the final limit.
    private static Directory directory(int initial, int maximum, int leaves) {
        int required = Math.ceilDiv(Math.min(leaves, maximum), PAGE_SIZE);
        int slots = 0, previous = 0;
        while (slots < required) {
            previous = slots;
            slots = nextDirectorySize(slots, initial, maximum);
        }
        return new Directory(slots, previous);
    }

    static long growthOverlap(Bounds frame, int initialLimit, int nodeLimit, int leaves) {
        int initial = maxLeaves(frame, initialLimit), maximum = maxLeaves(frame, nodeLimit);
        int tail = initial & PAGE_MASK;
        long overlap = directoryBytes(directory(initial, maximum, leaves).previous());
        if (Math.min(leaves, maximum) > initial && tail != 0) {
            overlap = Math.max(overlap, pageBytes(tail, canPackSites(frame)) + arrayBytes(8L * tail));
        }
        return overlap;
    }

    static long minimumBytes(Bounds frame, int nodeLimit, int leafCount) {
        return projectedBytes(frame, nodeLimit, nodeLimit, leafCount, 0);
    }

    static long projectedBytes(Bounds frame, int initialLimit, int nodeLimit, int leaves, int exceptionalTerminalPages) {
        int initial = maxLeaves(frame, initialLimit), maximum = maxLeaves(frame, nodeLimit);
        int slots = directory(initial, maximum, leaves).slots();
        long capacity = Math.min(leaves <= initial ? initial : maximum, (long) Math.ceilDiv(leaves, PAGE_SIZE) * PAGE_SIZE);
        int tail = (int) (capacity % PAGE_SIZE);
        boolean packed = canPackSites(frame);
        // A non-native source can require signed zero or nonzero discharge at an outlet.
        return FIXED_BYTES + directoryBytes(slots)
            + (capacity / PAGE_SIZE) * pageBytes(PAGE_SIZE, packed) + (tail == 0 ? 0 : pageBytes(tail, packed))
            + (long) exceptionalTerminalPages * arrayBytes(8L * PAGE_SIZE);
    }

    int size() { return size; }
    long retainedBytes() { return retained; }
    long payloadBytes() { return payload; }
    int shiftForLevel(int level) { return shifts[level]; }
    int level(int node) { return facts(node) & 3; }
    int spacing(int node) { return 1 << shifts[level(node)]; }

    private Page page(int node) { return pages[Objects.checkIndex(node, size) >>> PAGE_SHIFT]; }
    private int facts(int node) { return page(node).facts[node & PAGE_MASK]; }
    int siteX(int node) { return siteX(page(node), node & PAGE_MASK); }
    int siteZ(int node) { return siteZ(page(node), node & PAGE_MASK); }
    private int siteX(Page page, int at) {
        int word = page.xOrPacked[at];
        return packedSites ? frame.x0() + (word & 0xffff) : word;
    }
    private int siteZ(Page page, int at) {
        return packedSites ? frame.z0() + (page.xOrPacked[at] >>> 16) : page.z[at];
    }
    float baseElevation(int node) { return page(node).height[node & PAGE_MASK]; }
    double baseRunoff(int node) { return page(node).runoff(node & PAGE_MASK); }
    Terminal terminal(int node) { return terminals[(facts(node) >>> 4) & 7]; }

    long outletId(int node) {
        Page page = page(node);
        int at = node & PAGE_MASK;
        return ((page.facts[at] >>> 4) & 7) == 0 ? Round6Contracts.NO_KEY : page.runoffOrOutlet[at];
    }

    int x0(int node) { return Math.max(frame.x0(), siteX(node) & -spacing(node)); }
    int z0(int node) { return Math.max(frame.z0(), siteZ(node) & -spacing(node)); }
    int x1(int node) { return upper(frame.x1(), siteX(node), spacing(node)); }
    int z1(int node) { return upper(frame.z1(), siteZ(node), spacing(node)); }

    private static int upper(int frameMax, int coordinate, int spacing) {
        return (int) Math.min(frameMax, (long) (coordinate & -spacing) + spacing);
    }

    int owned(int node) { return count(facts(node), Kind.OWNED); }
    int sea(int node) { return count(facts(node), Kind.SEA); }
    int foreign(int node) { return count(facts(node), Kind.FOREIGN); }
    int guard(int node) { return count(facts(node), Kind.GUARD); }

    private static int count(int facts, Kind kind) {
        if ((facts & MIXED) != 0) return (facts >>> (8 + 6 * kind.ordinal())) & 63;
        return ((facts >>> 2) & 3) == kind.ordinal() ? facts >>> 8 : 0;
    }

    Leaf get(int node) {
        Page page = page(node);
        int at = node & PAGE_MASK, facts = page.facts[at], step = 1 << shifts[facts & 3];
        int x = siteX(page, at), z = siteZ(page, at);
        Bounds box = new Bounds(Math.max(frame.x0(), x & -step), Math.max(frame.z0(), z & -step),
            upper(frame.x1(), x, step), upper(frame.z1(), z, step));
        var area = new Coverage(count(facts, Kind.OWNED), count(facts, Kind.SEA),
            count(facts, Kind.FOREIGN), count(facts, Kind.GUARD));
        Terminal terminal = terminals[(facts >>> 4) & 7];
        var site = new Site(x, z, new Sample(page.height[at], page.runoff(at)), kinds[(facts >>> 2) & 3],
            terminal, terminal == Terminal.NONE ? Round6Contracts.NO_KEY : page.runoffOrOutlet[at]);
        return new Leaf(box, step, area, site);
    }

    void append(int level, Bounds box, Coverage area, Site site, LongConsumer beforeGrowth) {
        int at = size & PAGE_MASK;
        Page page = at == 0 ? addPage(beforeGrowth) : pages[size >>> PAGE_SHIFT];
        if (at == page.facts.length) page = extendTail(page, beforeGrowth);
        int facts = facts(level, (int) box.area(), area, site.kind(), site.terminal().ordinal());
        // A native terminal has +0.0 runoff. Preserve arbitrary source values, including
        // -0.0, in a separate column only on pages that actually need it.
        long runoff = Double.doubleToRawLongBits(site.base().runoff());
        if (site.terminal() != Terminal.NONE && runoff != 0L) {
            if (page.terminalRunoff == null) {
                int slots = page.facts.length;
                beforeGrowth.accept(arrayBytes(8L * slots));
                page.terminalRunoff = new double[slots];
                retained += arrayBytes(8L * slots);
                payload += 8L * slots;
            }
            page.terminalRunoff[at] = site.base().runoff();
        }
        page.runoffOrOutlet[at] = site.terminal() == Terminal.NONE ? runoff : site.outletId();
        if (packedSites) {
            page.xOrPacked[at] = packSite(frame, site.x(), site.z());
        } else {
            page.xOrPacked[at] = site.x();
            page.z[at] = site.z();
        }
        page.facts[at] = facts;
        page.height[at] = site.base().elevation();
        size++;
    }

    private static int facts(int level, int columns, Coverage area, Kind kind, int terminal) {
        int facts = level | (kind.ordinal() << 2) | (terminal << 4);
        if (area.area(kind) == columns) return facts | columns << 8;
        // Every mixed coarse/middle cell splits. A mixed thalweg spans at most 8x8, so each count fits six bits.
        return facts | MIXED | ((int) area.owned() << 8) | ((int) area.sea() << 14)
            | ((int) area.foreign() << 20) | ((int) area.guard() << 26);
    }

    private Page addPage(LongConsumer beforeGrowth) {
        int pageIndex = size >>> PAGE_SHIFT;
        int limit = size < initialLeaves ? initialLeaves : maxLeaves;
        int slots = Math.min(PAGE_SIZE, limit - size);
        int nextDirectory = pages.length;
        if (pageIndex == pages.length) {
            nextDirectory = nextDirectorySize(pages.length, initialLeaves, maxLeaves);
        }
        boolean grow = pages.length != nextDirectory;
        long bytes = pageBytes(slots, packedSites);
        beforeGrowth.accept(bytes + (grow ? directoryBytes(nextDirectory) : 0));
        if (grow) {
            retained += directoryBytes(nextDirectory) - directoryBytes(pages.length);
            pages = Arrays.copyOf(pages, nextDirectory);
        }
        Page page = new Page(slots, packedSites);
        pages[pageIndex] = page;
        retained += bytes;
        payload += slotPayload() * slots;
        return page;
    }

    /** A custom initial limit can end inside a page. Keep its ordinals and size until the next leaf needs space. */
    private Page extendTail(Page old, LongConsumer beforeGrowth) {
        int index = size >>> PAGE_SHIFT;
        int slots = Math.min(PAGE_SIZE, maxLeaves - (index << PAGE_SHIFT));
        int prior = old.facts.length;
        long replacement = pageBytes(slots, packedSites), previous = pageBytes(prior, packedSites);
        if (old.terminalRunoff != null) {
            replacement += arrayBytes(8L * slots);
            previous += arrayBytes(8L * prior);
        }
        beforeGrowth.accept(replacement);
        Page grown = new Page(old, slots);
        pages[index] = grown;
        retained += replacement - previous;
        payload += (slotPayload() + (old.terminalRunoff == null ? 0L : 8L)) * (slots - prior);
        return grown;
    }

    FrozenView frozenView() { return new FrozenView(this); }

    /**
     * The frozen columns alone, for a leaf count and ordinals that are known before any leaf is written. Workers may put
     * different ordinals at the same time. The owner seals the columns once every ordinal is written.
     */
    static final class Columns {
        private static final int UNSETTLED = 7;
        private final Bounds frame;
        private final int size, stride, levels;
        private final int[][] columns;

        Columns(Bounds frame, Profile profile, int size) {
            this.frame = frame;
            this.size = size;
            stride = canPackSites(frame) ? 2 : 3;
            levels = packedLevels(shifts(profile));
            columns = new int[Math.multiplyExact(Math.ceilDiv(size, PAGE_SIZE), stride)][];
            for (int i = 0; i < columns.length; i++) {
                columns[i] = new int[Math.min(PAGE_SIZE, size - (i / stride << PAGE_SHIFT))];
            }
        }

        /** The site has no terminal when settled. Otherwise its kind stands and {@link #settle} names the terminal. */
        void put(int node, int level, int boxColumns, Coverage area, int x, int z, Kind kind, boolean settled) {
            int page = (node >>> PAGE_SHIFT) * stride, at = node & PAGE_MASK;
            if (stride == 2) {
                columns[page][at] = packSite(frame, x, z);
            } else {
                columns[page][at] = x;
                columns[page + 2][at] = z;
            }
            columns[page + 1][at] = facts(level, boxColumns, area, kind, settled ? Terminal.NONE.ordinal() : UNSETTLED);
        }

        /** Owner only. Visits the unsettled leaves in ordinal order and stores their terminals. False once one is null. */
        boolean settle(SolveControl control, Settlement visitor) {
            var view = seal();
            var kinds = Kind.values();
            for (int first = 0; first < size; first += PAGE_SIZE) {
                control.check();
                int[] facts = columns[(first >>> PAGE_SHIFT) * stride + 1];
                for (int at = 0; at < facts.length; at++) {
                    if (((facts[at] >>> 4) & 7) != UNSETTLED) continue;
                    var terminal = visitor.terminal(view.leaf(first + at), kinds[(facts[at] >>> 2) & 3]);
                    if (terminal == null) return false;
                    facts[at] = facts[at] & ~(7 << 4) | terminal.ordinal() << 4;
                }
            }
            return true;
        }

        FrozenView seal() { return new FrozenView(frame, size, stride, levels, columns); }
    }

    @FunctionalInterface
    interface Settlement { Terminal terminal(AdaptiveCoverage.Leaf leaf, Kind kind); }

    /** The hierarchy is sealed before solve. Only these columns outlive the graph. */
    static final class FrozenView {
        private static final int LEAF_BYTES = AdaptiveCoverage.STRIDE * Integer.BYTES, WRITTEN_LEAVES = 1024;
        private final Bounds frame;
        private final int size, stride, levels;
        private final int[][] columns;
        private final long borrowed;

        private FrozenView(AdaptiveLeaves source) {
            this(source.frame, source.size, source.packedSites ? 2 : 3,
                packedLevels(source.shifts), borrow(source));
        }

        private FrozenView(Bounds frame, int size, int stride, int levels, int[][] columns) {
            this.frame = frame;
            this.size = size;
            this.stride = stride;
            this.levels = levels;
            this.columns = columns;
            long bytes = 0;
            for (int[] column : columns) bytes += arrayBytes(4L * column.length);
            borrowed = bytes;
        }

        private static int[][] borrow(AdaptiveLeaves source) {
            int pages = Math.ceilDiv(source.size, PAGE_SIZE), stride = source.packedSites ? 2 : 3;
            var columns = new int[Math.multiplyExact(pages, stride)][];
            for (int i = 0; i < pages; i++) {
                Page page = source.pages[i];
                columns[i * stride] = page.xOrPacked;
                columns[i * stride + 1] = page.facts;
                if (stride == 3) columns[i * stride + 2] = page.z;
            }
            return columns;
        }

        static long viewBytes(int leaves, Bounds frame, int tailCapacity, boolean graphLive) {
            int pages = Math.ceilDiv(leaves, PAGE_SIZE);
            if (leaves < 0 || tailCapacity > PAGE_SIZE || (leaves == 0 ? tailCapacity != 0
                    : tailCapacity < ((leaves - 1) & PAGE_MASK) + 1)) {
                throw new IllegalArgumentException("invalid frozen leaf occupancy");
            }
            if (pages == 0) return 0;
            int columns = canPackSites(frame) ? 2 : 3;
            long directory = Math.addExact(64L, arrayBytes(8L * columns * pages));
            if (graphLive) return directory;
            long full = Math.multiplyExact(pages - 1L, arrayBytes(4L * PAGE_SIZE));
            long retained = Math.addExact(full, arrayBytes(4L * tailCapacity));
            return Math.addExact(directory, Math.multiplyExact(columns, retained));
        }

        static long maximumBytes(int leaves, Bounds frame, boolean graphLive) {
            return viewBytes(leaves, frame, leaves == 0 ? 0 : PAGE_SIZE, graphLive);
        }

        int size() { return size; }
        long directoryBytes() { return 64 + arrayBytes(8L * columns.length); }
        long bytes() { return directoryBytes() + borrowed; }

        private int offset(int node) { return (node >>> PAGE_SHIFT) * stride; }
        private int x(int page, int at) {
            int word = columns[page][at];
            return stride == 2 ? frame.x0() + (word & 0xffff) : word;
        }
        private int z(int page, int at) {
            return stride == 2 ? frame.z0() + (columns[page][at] >>> 16) : columns[page + 2][at];
        }
        private int step(int facts) { return 1 << ((levels >>> (8 * (facts & 3))) & 255); }

        int ownedAtAnchor(int node, double x, double z) {
            int page = offset(node), at = node & PAGE_MASK;
            return x(page, at) == x && z(page, at) == z ? count(columns[page + 1][at], Kind.OWNED) : -1;
        }

        AdaptiveCoverage.Leaf leaf(int node) {
            int page = offset(node), at = node & PAGE_MASK, facts = columns[page + 1][at];
            int x = x(page, at), z = z(page, at), spacing = step(facts);
            var box = new Bounds(Math.max(frame.x0(), x & -spacing), Math.max(frame.z0(), z & -spacing),
                upper(frame.x1(), x, spacing), upper(frame.z1(), z, spacing));
            return new AdaptiveCoverage.Leaf(box, spacing, new Coverage(count(facts, Kind.OWNED), count(facts, Kind.SEA),
                count(facts, Kind.FOREIGN), count(facts, Kind.GUARD)), x, z);
        }

        /** The canonical rows of these leaves, in blocks that are larger than the buffer of a stream. */
        void write(java.io.DataOutputStream output, int first, int last) throws java.io.IOException {
            var block = ByteBuffer.allocate(LEAF_BYTES * Math.min(WRITTEN_LEAVES, last - first));
            for (int node = first; node < last; node++) {
                int page = offset(node), at = node & PAGE_MASK, facts = columns[page + 1][at];
                int x = x(page, at), z = z(page, at), spacing = step(facts);
                block.putInt(Math.max(frame.x0(), x & -spacing));
                block.putInt(Math.max(frame.z0(), z & -spacing));
                block.putInt(upper(frame.x1(), x, spacing));
                block.putInt(upper(frame.z1(), z, spacing));
                block.putInt(spacing);
                block.putInt(count(facts, Kind.OWNED));
                block.putInt(count(facts, Kind.SEA));
                block.putInt(count(facts, Kind.FOREIGN));
                block.putInt(count(facts, Kind.GUARD));
                block.putInt(x);
                block.putInt(z);
                if (!block.hasRemaining() || node + 1 == last) {
                    output.write(block.array(), 0, block.position());
                    block.clear();
                }
            }
        }
    }

    private static final class Page {
        final int[] xOrPacked, z, facts;
        final float[] height;
        final long[] runoffOrOutlet;
        double[] terminalRunoff;

        Page(int slots, boolean packed) {
            xOrPacked = new int[slots];
            z = packed ? null : new int[slots];
            facts = new int[slots];
            height = new float[slots];
            runoffOrOutlet = new long[slots];
        }

        Page(Page previous, int slots) {
            xOrPacked = Arrays.copyOf(previous.xOrPacked, slots);
            z = previous.z == null ? null : Arrays.copyOf(previous.z, slots);
            facts = Arrays.copyOf(previous.facts, slots);
            height = Arrays.copyOf(previous.height, slots);
            runoffOrOutlet = Arrays.copyOf(previous.runoffOrOutlet, slots);
            if (previous.terminalRunoff != null) terminalRunoff = Arrays.copyOf(previous.terminalRunoff, slots);
        }

        double runoff(int at) {
            if (((facts[at] >>> 4) & 7) == 0) return Double.longBitsToDouble(runoffOrOutlet[at]);
            return terminalRunoff == null ? 0.0 : terminalRunoff[at];
        }
    }
}
