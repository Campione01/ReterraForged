package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Quantizer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * Numeric consumption is distinct from prefetch and finiteness queries. The ordinary
 * tile still supplies the base outside this set. Commit the resolved integer surface
 * through the existing placement representation, after material contacts have drained.
 */
public final class PublicationColumns implements AutoCloseable {
    private static final String PART = "publication-consumed";
    private static final int SHIFT = 10, SLOTS = 1 << SHIFT, MASK = SLOTS - 1, FIRST = 16;
    private static final long BASE = 80;
    private static final long SORT_BYTES = Lease.array(256L * Integer.BYTES);
    private static final long REPORT_BYTES = Lease.array(32L * Integer.BYTES) + Lease.array(4096);
    private final Lease lease;
    private final SolveControl reindexControl;
    private Page[] pages;
    private long retained;
    private int size, lastSlot = -1, bucketMask;
    private boolean indexed = true;

    // While measuring, heads and links form one-based hash chains. The material
    // pass reuses both arrays for the two permutations of a stable radix sort.
    private static final class Page {
        final long[] keys, values;
        int[] heads, links;

        Page(int slots) {
            keys = new long[slots];
            values = new long[slots];
            heads = new int[slots];
            links = new int[slots];
        }

        static long bytes(int slots) {
            return 64L + 2 * Lease.array(8L * slots) + 2 * Lease.array(4L * slots);
        }
    }

    /** Peak of the consumed part alone. Only the first page is replaced. Subsequent
     * directory doublings overlap both directories and the first page of the new half. */
    public static long storageBound(long columns) {
        if (columns < 0) throw new IllegalArgumentException("negative publication column count");
        if (columns == 0) return BASE;
        // Even on a larger domain the store has signed-int slots.
        int count = (int) Math.min(columns, Integer.MAX_VALUE);
        int pages = Math.ceilDiv(count, SLOTS);
        int capacity = Math.max(1, Integer.highestOneBit(pages - 1) << 1);
        int slots = pages > 1 ? SLOTS : Math.max(FIRST, Integer.highestOneBit(count - 1) << 1);
        long directory = Lease.array(8L * capacity);
        long retained = BASE + directory + pages * Page.bytes(slots);
        long peak = retained + Math.max(SORT_BYTES, REPORT_BYTES);
        if (pages == 1) return slots == FIRST ? peak : Math.max(peak, retained + Page.bytes(slots / 2));
        int prior = capacity / 2;
        long growth = BASE + directory + Lease.array(8L * prior) + (prior + 1) * Page.bytes(SLOTS);
        return Math.max(peak, growth);
    }

    /** Extra writer during merge, while the input material is still live. Both
     * bounds describe the entire encodable union, including the original spans. */
    public static long mergeBound(long rows, long bodyBytes) {
        if (rows < 0 || bodyBytes < 0) throw new IllegalArgumentException("negative publication merge bound");
        // As in BlockCompositionAssembly.project, every row needs at least 47 bytes
        // of the signed-int frame. Sections, faces and layers use the rest of the body.
        long body = Math.min(bodyBytes, Integer.MAX_VALUE);
        return BlockFacts.packedBound((int) Math.min(rows, body / 47), body);
    }

    public PublicationColumns(Lease lease) {
        this(lease, SolveControl.NONE);
    }

    public PublicationColumns(Lease lease, SolveControl control) {
        this.lease = lease;
        this.reindexControl = control;
        lease.reserveRequired(PART, BASE);
        try {
            lease.allocated(PART, BASE);
            retained = BASE;
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, BASE);
            throw failure;
        }
    }

    public void consume(int x, int z, double blocks) {
        if (retained == 0) throw new IllegalStateException("Closed publication columns");
        if (!indexed) reindex();
        long key = BlockWindow.key(x, z), bits = Double.doubleToRawLongBits(blocks);
        int hash = hash(key);
        if (size != 0) {
            int bucket = hash & bucketMask;
            int link = pages[bucket >>> SHIFT].heads[bucket & MASK];
            while (link != 0) {
                int slot = link - 1, at = slot & MASK;
                Page page = pages[slot >>> SHIFT];
                if (page.keys[at] == key) {
                    page.values[at] = bits;
                    return;
                }
                link = page.links[at];
            }
        }
        int next = Math.incrementExact(size);
        if (size > lastSlot) grow();
        Page page = pages[size >>> SHIFT];
        page.keys[size & MASK] = key;
        page.values[size & MASK] = bits;
        link(size, hash);
        size = next;
    }

    private static int hash(long key) {
        long mixed = (key ^ (key >>> 33)) * 0xff51afd7ed558ccdL;
        mixed = (mixed ^ (mixed >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return (int) (mixed ^ (mixed >>> 33));
    }

    private void link(int slot, int hash) {
        int bucket = hash & bucketMask;
        Page page = pages[bucket >>> SHIFT];
        pages[slot >>> SHIFT].links[slot & MASK] = page.heads[bucket & MASK];
        page.heads[bucket & MASK] = slot + 1;
    }

    private void reindex() {
        indexed = false;
        for (int p = 0; p <= (bucketMask >>> SHIFT); p++) {
            if (((p << SHIFT) & 8191) == 0) reindexControl.check();
            Arrays.fill(pages[p].heads, 0);
        }
        for (int i = 0; i < size; i++) {
            if ((i & 8191) == 0) reindexControl.check();
            link(i, hash(key(i)));
        }
        indexed = true;
    }

    // Grow a small first page up to SLOTS. After that only the directory moves.
    // The largest complete power of two supplies between one and two rows per bucket.
    private void grow() {
        int p = size >>> SHIFT;
        int slots = p == 0 ? Math.max(FIRST, size * 2) : SLOTS;
        int prior = pages == null ? 0 : pages.length;
        int capacity = p == prior ? Math.max(1, prior * 2) : prior;
        long grant = Page.bytes(slots), old = p == 0 && size != 0 ? Page.bytes(size) : 0;
        if (capacity != prior) {
            grant += Lease.array(8L * capacity);
            if (prior != 0) old += Lease.array(8L * prior);
        }
        lease.reserveRequired(PART, grant);
        Page[] directory;
        Page data;
        try {
            directory = prior == 0 ? new Page[capacity] : capacity == prior ? pages : Arrays.copyOf(pages, capacity);
            data = new Page(slots);
            if (p == 0 && size != 0) {
                System.arraycopy(pages[0].keys, 0, data.keys, 0, size);
                System.arraycopy(pages[0].values, 0, data.values, 0, size);
            }
            lease.allocated(PART, grant);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, grant);
            throw failure;
        }
        directory[p] = data;
        pages = directory;
        retained += grant - old;
        if (old != 0) lease.retire(PART, old);
        lastSlot = (p << SHIFT) | (slots - 1);
        if (Integer.bitCount(p + 1) == 1) {
            bucketMask = lastSlot;
            reindex();
        }
    }

    @Override public void close() {
        if (retained == 0) return;
        long bytes = retained;
        pages = null;
        retained = size = 0;
        lease.retire(PART, bytes);
    }

    private long key(int slot) { return pages[slot >>> SHIFT].keys[slot & MASK]; }
    private int slot(int i) { return pages[i >>> SHIFT].heads[i & MASK]; }

    private void order(SolveControl control) {
        // A repeated finish, even after cancellation, always starts from the
        // original dense slots. A later consume rebuilds the hash chains on demand.
        indexed = false;
        long previous = key(0), varying = 0;
        boolean ordered = true;
        for (int i = 0; i < size; i++) {
            if ((i & 8191) == 0) control.check();
            long current = key(i);
            varying |= current ^ previous;
            ordered &= previous <= current;
            previous = current;
            pages[i >>> SHIFT].heads[i & MASK] = i;
        }
        if (ordered) return;

        long bytes = SORT_BYTES;
        lease.reserveRequired(PART, bytes);
        int[] counts;
        try {
            counts = new int[256];
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
        try {
            for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) {
                if (((varying >>> shift) & 255) == 0) continue;
                Arrays.fill(counts, 0);
                for (int i = 0; i < size; i++) {
                    if ((i & 8191) == 0) control.check();
                    counts[(int) (key(i) >>> shift) & 255]++;
                }
                // BlockWindow already biases x. Only the high byte of z is signed.
                int sign = shift == 56 ? 128 : 0;
                int start = 0;
                for (int b = 0; b < counts.length; b++) {
                    int length = counts[b ^ sign];
                    counts[b ^ sign] = start;
                    start += length;
                }
                for (int i = 0; i < size; i++) {
                    if ((i & 8191) == 0) control.check();
                    int slot = slot(i);
                    int dest = counts[(int) (key(slot) >>> shift) & 255]++;
                    pages[dest >>> SHIFT].links[dest & MASK] = slot;
                }
                for (int p = 0; p <= (lastSlot >>> SHIFT); p++) {
                    Page page = pages[p];
                    int[] swap = page.heads;
                    page.heads = page.links;
                    page.links = swap;
                }
            }
        } finally {
            lease.retire(PART, bytes);
        }
    }

    // Count the union using only packed keys. No binary searches or detached
    // copies of material spans are needed before the ordered writer opens.
    private int unionSize(List<Column> rows, SolveControl control) {
        var index = (BlockFacts.ColumnIndex) rows;
        int extra = size;
        for (int j = 0, i = 0; j < rows.size() && i < size; j++) {
            if ((j & 8191) == 0) control.check();
            long row = BlockWindow.key(index.x(j), index.z(j));
            while (i < size && key(slot(i)) < row) {
                if ((i & 8191) == 0) control.check();
                i++;
            }
            if (i < size && key(slot(i)) == row) {
                extra--;
                i++;
            }
        }
        return Math.addExact(rows.size(), extra);
    }

    public BlockFacts finish(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control) {
        if (size == 0) return facts;
        return merge(facts, reader, quantizer, control, false);
    }

    /** Descriptions never ask for more bases. Any actual edit requires the complete material
     * pass first, because new reads can extend the union and earlier contacts must stay visible. */
    public BlockFacts descriptions(BlockFacts input, FluvialReader reader, Quantizer quantizer, SolveControl control) {
        if (size == 0) return null;
        var index = (BlockFacts.ColumnIndex) input.columns();
        for (int j = 0; j < input.columns().size(); j++) {
            if ((j & 8191) == 0) control.check();
            if (index.overridesPlacement(j)) return null;
        }
        return merge(input, reader, quantizer, control, true);
    }

    private BlockFacts merge(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control,
                             boolean descriptions) {
        order(control);
        int count = unionSize(facts.columns(), control);
        boolean report = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
        BlockFacts merged;
        try (var output = new BlockFacts.Packer(count, lease, "block-material")) {
            int i = 0;
            var sample = new BlockSample();
            var index = (BlockFacts.ColumnIndex) facts.columns();
            for (int j = 0; j < facts.columns().size(); j++) {
                if ((j & 8191) == 0) control.check();
                long key = BlockWindow.key(index.x(j), index.z(j));
                while (i < size && key(slot(i)) < key) {
                    control.check();
                    output.add(placement(i++, reader, sample, quantizer, report));
                }
                boolean overlap = i < size && key(slot(i)) == key;
                if (descriptions || overlap && !index.overridesPlacement(j)) {
                    Column row = facts.columns().get(j);
                    if (descriptions) row = SurfaceMaterial.description(row);
                    // The accepted row owns its levels, geometry and material. Promote
                    // descriptive rows only when the reader needs to reproduce them.
                    if (overlap) {
                        if (report) pages[i >>> SHIFT].links[i & MASK] = row.wet() == WetKind.DRY ? PROMOTED_DRY : PROMOTED_WET;
                        row = placed(row);
                        i++;
                    }
                    output.add(row);
                    continue;
                }
                if (overlap) {
                    if (report) pages[i >>> SHIFT].links[i & MASK] = 0;
                    i++;
                }
                output.copy(facts, j);
            }
            while (i < size) {
                control.check();
                output.add(placement(i++, reader, sample, quantizer, report));
            }
            merged = output.finish();
        }
        if (report) {
            try {
                reportChunks(control);
            } catch (RuntimeException | Error failure) {
                lease.retire("block-material", merged.columnBytes());
                throw failure;
            }
        }
        if (!descriptions && !facts.columns().isEmpty()) lease.retire("block-material", facts.columnBytes());
        return merged;
    }

    private Column placement(int position, FluvialReader reader, BlockSample sample, Quantizer quantizer, boolean report) {
        int i = slot(position);
        long key = key(i);
        int x = BlockWindow.x(key), z = BlockWindow.z(key);
        long bits = pages[i >>> SHIFT].values[i & MASK];
        reader.sampleWithoutBlockOverrides(x, z, Double.longBitsToDouble(bits), sample);
        if (!sample.owned || !Double.isFinite(sample.height)) {
            throw new IllegalStateException("Invalid resolved publication column at " + x + ", " + z);
        }
        WetKind wet = BlockCompositionAssembly.wetKind(sample);
        if (report) pages[position >>> SHIFT].links[position & MASK] = wet == WetKind.DRY ? ADDED_DRY : ADDED_WET;
        int water = wet == WetKind.DRY ? NO_Y : quantizer.waterTopY(sample.water);
        return new Column(x, z, quantizer.solidTopY(sample.height), water, wet, Material.BASE,
            0, NO_KEY, false, NO_KEY, null, List.of());
    }

    private static Column placed(Column row) {
        return new Column(row.x(), row.z(), row.solidTopY(), row.waterTopY(), row.wet(), row.material(),
            row.materialDepth(), row.materialSource(), row.bareBedrock(), row.geometrySource(),
            row.section(), row.faces(), row.layers(), false, false);
    }

    private static final int ADDED_DRY = 1, ADDED_WET = 2, PROMOTED_DRY = 3, PROMOTED_WET = 4;

    // The unused permutation holds one classification per sorted position.
    // Merge at most sixteen x-ordered rows to emit each changed chunk once.
    private void reportChunks(SolveControl control) {
        long bytes = REPORT_BYTES;
        lease.reserveRequired(PART, bytes);
        int[] ranges;
        byte[] lines;
        try {
            ranges = new int[32];
            lines = new byte[4096];
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
        try {
            int used = 0;
            for (int i = 0; i < size; ) {
                int cz = BlockWindow.z(key(slot(i))) >> 4;
                int rows = 0;
                do {
                    int z = BlockWindow.z(key(slot(i)));
                    ranges[rows] = i;
                    do {
                        if ((i & 8191) == 0) control.check();
                        i++;
                    } while (i < size && BlockWindow.z(key(slot(i))) == z);
                    ranges[16 + rows++] = i;
                } while (i < size && (BlockWindow.z(key(slot(i))) >> 4) == cz);

                while (true) {
                    int cx = Integer.MAX_VALUE;
                    for (int r = 0; r < rows; r++) {
                        if (ranges[r] < ranges[16 + r]) cx = Math.min(cx, BlockWindow.x(key(slot(ranges[r]))) >> 4);
                    }
                    if (cx == Integer.MAX_VALUE) break;
                    int addedDry = 0, addedWet = 0, promotedDry = 0, promotedWet = 0;
                    for (int r = 0; r < rows; r++) {
                        while (ranges[r] < ranges[16 + r] && (BlockWindow.x(key(slot(ranges[r]))) >> 4) == cx) {
                            int at = ranges[r]++;
                            switch (pages[at >>> SHIFT].links[at & MASK]) {
                                case ADDED_DRY -> addedDry++;
                                case ADDED_WET -> addedWet++;
                                case PROMOTED_DRY -> promotedDry++;
                                case PROMOTED_WET -> promotedWet++;
                            }
                        }
                    }
                    if (addedDry + addedWet + promotedDry + promotedWet == 0) continue;
                    String line = "RTF_FROZEN_CHUNK " + cx + " " + cz + " " + addedDry + " " + addedWet
                        + " " + promotedDry + " " + promotedWet + "\n";
                    if (used + line.length() > lines.length) {
                        System.err.write(lines, 0, used);
                        used = 0;
                    }
                    for (int j = 0; j < line.length(); j++) lines[used++] = (byte) line.charAt(j);
                }
            }
            if (used != 0) System.err.write(lines, 0, used);
        } finally {
            lease.retire(PART, bytes);
        }
    }
}
