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

    /** Full writer bound before the union is known. Each rank page fits within the
     * corresponding full row-offset page, which fixed-width insertions do not need. */
    public static long mergeBound(long rows, long bodyBytes) {
        if (rows < 0 || bodyBytes < 0) throw new IllegalArgumentException("negative publication merge bound");
        // As in BlockCompositionAssembly.project, every row needs at least 47 bytes
        // of the signed-int frame. Sections, faces and layers use the rest of the body.
        long body = Math.min(bodyBytes, Integer.MAX_VALUE);
        return BlockFacts.packedBound((int) Math.min(rows, body / 47), body);
    }

    /** Incremental live bytes for a resident dressed input. The caller still owns
     * the original pages. No sort, diagnostics, or reservation headroom included. */
    public static long pageMergeBytes(int materialRows, int unionRows) {
        if (materialRows <= 0 || unionRows < materialRows) throw new IllegalArgumentException("Invalid merge counts");
        return PageMerge.directoryBytes(unionRows)
            + PageMerge.placementBytes(unionRows - materialRows);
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

    private int find(long key, int hash) {
        if (!indexed) reindex();
        if (size != 0) {
            int bucket = hash & bucketMask;
            int link = pages[bucket >>> SHIFT].heads[bucket & MASK];
            while (link != 0) {
                int slot = link - 1, at = slot & MASK;
                Page page = pages[slot >>> SHIFT];
                if (page.keys[at] == key) return slot;
                link = page.links[at];
            }
        }
        return -1;
    }

    public boolean recorded(int x, int z) {
        long key = BlockWindow.key(x, z);
        return find(key, hash(key)) >= 0;
    }

    public void consume(int x, int z, double blocks) {
        if (retained == 0) throw new IllegalStateException("Closed publication columns");
        long key = BlockWindow.key(x, z), bits = Double.doubleToRawLongBits(blocks);
        int hash = hash(key), slot = find(key, hash);
        if (slot >= 0) {
            pages[slot >>> SHIFT].values[slot & MASK] = bits;
            return;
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

    /** One range on the coordinator, which checks the control itself, or all ranges of the lanes. */
    private void ranges(MergeLanes lanes, MergeLanes.Range body) {
        if (lanes == null) body.run(0, 0, size);
        else lanes.ranges(size, body);
    }

    private void order(SolveControl control, MergeLanes lanes) {
        // A repeated finish, even after cancellation, always starts from the
        // original dense slots. A later consume rebuilds the hash chains on demand.
        indexed = false;
        int ranges = lanes == null ? 1 : MergeLanes.RANGES;
        long[] differing = new long[ranges];
        boolean[] descending = new boolean[ranges];
        ranges(lanes, (range, from, to) -> {
            long previous = key(Math.max(0, from - 1)), bits = 0;
            boolean falls = false;
            for (int i = from; i < to; i++) {
                if (lanes == null && (i & 8191) == 0) control.check();
                long current = key(i);
                bits |= current ^ previous;
                falls |= previous > current;
                previous = current;
                pages[i >>> SHIFT].heads[i & MASK] = i;
            }
            differing[range] = bits;
            descending[range] = falls;
        });
        long varying = 0;
        boolean ordered = true;
        for (int range = 0; range < ranges; range++) {
            varying |= differing[range];
            ordered &= !descending[range];
        }
        if (ordered) return;

        long bytes = SORT_BYTES;
        lease.reserveRequired(PART, bytes);
        int[] counts;
        try {
            counts = lanes == null ? new int[256] : lanes.counts();
            lease.allocated(PART, bytes);
        } catch (RuntimeException | Error failure) {
            lease.releaseReserved(PART, bytes);
            throw failure;
        }
        try {
            for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) {
                if (((varying >>> shift) & 255) == 0) continue;
                Arrays.fill(counts, 0);
                int digit = shift;
                ranges(lanes, (range, from, to) -> {
                    for (int i = from; i < to; i++) {
                        if (lanes == null && (i & 8191) == 0) control.check();
                        // One range holds every column, so their order does not matter to it.
                        counts[range << 8 | (int) (key(lanes == null ? i : slot(i)) >>> digit) & 255]++;
                    }
                });
                // BlockWindow already biases x. Only the high byte of z is signed.
                int sign = shift == 56 ? 128 : 0;
                int start = 0;
                for (int b = 0; b < 256; b++) {
                    for (int range = 0; range < ranges; range++) {
                        int at = range << 8 | b ^ sign, length = counts[at];
                        counts[at] = start;
                        start += length;
                    }
                }
                ranges(lanes, (range, from, to) -> {
                    for (int i = from; i < to; i++) {
                        if (lanes == null && (i & 8191) == 0) control.check();
                        int slot = slot(i);
                        int dest = counts[range << 8 | (int) (key(slot) >>> digit) & 255]++;
                        pages[dest >>> SHIFT].links[dest & MASK] = slot;
                    }
                });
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

    /** As unionSize. The unused permutation gets the first accepted row at or behind each column, as a complement for an addition. */
    private int markedUnionSize(List<Column> rows, MergeLanes lanes) {
        var index = (BlockFacts.ColumnIndex) rows;
        int[] additions = new int[MergeLanes.RANGES];
        lanes.ranges(size, (range, from, to) -> {
            int j = firstRow(index, rows.size(), key(slot(from))), found = 0;
            for (int i = from; i < to; i++) {
                long key = key(slot(i));
                while (j < rows.size() && BlockWindow.key(index.x(j), index.z(j)) < key) j++;
                boolean accepted = j < rows.size() && BlockWindow.key(index.x(j), index.z(j)) == key;
                pages[i >>> SHIFT].links[i & MASK] = accepted ? j : ~j;
                if (!accepted) found++;
            }
            additions[range] = found;
        });
        int extra = 0;
        for (int found : additions) extra += found;
        return Math.addExact(rows.size(), extra);
    }

    private static int firstRow(BlockFacts.ColumnIndex index, int count, long key) {
        int from = 0, to = count;
        while (from < to) {
            int middle = (from + to) >>> 1;
            if (BlockWindow.key(index.x(middle), index.z(middle)) < key) from = middle + 1;
            else to = middle;
        }
        return from;
    }

    public BlockFacts finish(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control) {
        return finish(facts, reader, quantizer, control, null, 0);
    }

    /** Scratch of a finish on workers. */
    public static long laneBytes(int lanes) { return MergeLanes.bytes(lanes); }

    /** The same result with its sort, its union and its reader samples on the workers of these rows. The caller has accounted
     * for laneBytes(lanes). Null rows keep everything on the coordinator. */
    public BlockFacts finish(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control,
                             RowParallel rows, int lanes) {
        if (size == 0) return facts;
        // The workers read the accepted rows at random, which only the resident table allows.
        var workers = rows == null || !facts.canShareMaterial() ? null : new MergeLanes(rows, lanes);
        return merge(facts, reader, quantizer, control, false, workers);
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
        return merge(input, reader, quantizer, control, true, null);
    }

    private BlockFacts merge(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control,
                             boolean descriptions, MergeLanes lanes) {
        order(control, lanes);
        int count = lanes == null ? unionSize(facts.columns(), control) : markedUnionSize(facts.columns(), lanes);
        boolean report = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
        // Descriptions still need dressing. Only the final resident material table can
        // be shared: external assembly views are released by the survey at SETTLE.
        boolean share = !descriptions && facts.canShareMaterial();
        // As with Packer.finish, emit only material rows. SolveBackends attaches the
        // canonical unattached runs separately, after the final placement pass.
        var material = share && facts.unattachedBounds() != null ? BlockFacts.of(facts.columns()) : facts;
        try (var shared = share ? new PageMerge(material, count, lease, GeometryRows.enabled(reader.header().read)) : null;
             var output = share ? null : new BlockFacts.Packer(count, lease, "block-material")) {
            if (lanes != null) mergeRuns(facts, reader, quantizer, control, shared, lanes, report);
            else mergeRows(facts, reader, quantizer, control, descriptions, shared, output, report);
            // Keep the old table funded on cancellation, including during reporting.
            // A successful shared result inherits that lease; settled() transfers it once.
            if (report) reportChunks(control);
            if (report && lanes != null) System.err.println("RTF_MERGE_LANES additions=" + lanes.ready());
            if (share) return shared.finish();
            BlockFacts merged = output.finish();
            if (!descriptions && !facts.columns().isEmpty()) lease.retire("block-material", facts.columnBytes());
            return merged;
        }
    }

    private void mergeRows(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control, boolean descriptions,
                           PageMerge shared, BlockFacts.Packer output, boolean report) {
        boolean share = shared != null;
        int i = 0;
        var sample = new BlockSample();
        var index = (BlockFacts.ColumnIndex) facts.columns();
        for (int j = 0; j < facts.columns().size(); j++) {
            if ((j & 8191) == 0) control.check();
            long key = BlockWindow.key(index.x(j), index.z(j));
            while (i < size && key(slot(i)) < key) {
                control.check();
                Column extra = placement(i++, reader, sample, quantizer, report);
                if (share) shared.insert(extra);
                else output.add(extra);
            }
            boolean overlap = i < size && key(slot(i)) == key;
            boolean promote = overlap && !index.overridesPlacement(j);
            // An overlap never changes geometry, material or accepted levels.
            // The report consumes the classification in the original sorted slot.
            if (overlap) {
                if (report) overlap(i, facts, j, promote);
                i++;
            }
            if (share) {
                shared.keep(j, promote);
            } else if (descriptions || promote) {
                Column row = facts.columns().get(j);
                if (descriptions) row = SurfaceMaterial.description(row);
                output.add(promote ? placed(row) : row);
            } else {
                output.copy(facts, j);
            }
        }
        while (i < size) {
            control.check();
            Column extra = placement(i++, reader, sample, quantizer, report);
            if (share) shared.insert(extra);
            else output.add(extra);
        }
    }

    /** The merge of the ranks that markedUnionSize left. Rows between two columns stay without being read. */
    private void mergeRuns(BlockFacts facts, FluvialReader reader, Quantizer quantizer, SolveControl control,
                           PageMerge shared, MergeLanes lanes, boolean report) {
        var sample = new BlockSample();
        var index = (BlockFacts.ColumnIndex) facts.columns();
        var view = new Sorted();
        int rows = facts.columns().size(), row = 0, check = 0;
        for (int i = 0; ; i++) {
            int rank = i < size ? pages[i >>> SHIFT].links[i & MASK] : ~rows;
            int next = rank < 0 ? ~rank : rank;
            while (true) {
                if (row == check && row < rows) {
                    control.check();
                    check += 8192;
                }
                if (row == next) break;
                int end = Math.min(next, check);
                shared.keep(row, end);
                row = end;
            }
            if (i == size) return;
            if (rank < 0) {
                control.check();
                shared.insert(lanes.levels(view, i, size, reader, quantizer)
                    ? addition(i, lanes.solidTopY(), lanes.waterTopY(), lanes.wet(), report)
                    : placement(i, reader, sample, quantizer, report));
            } else {
                boolean promote = !index.overridesPlacement(row);
                if (report) overlap(i, facts, row, promote);
                shared.keep(row++, promote);
            }
        }
    }

    /** Only the report reads this. */
    private void overlap(int position, BlockFacts facts, int row, boolean promoted) {
        int change = 0;
        if (promoted) change = facts.columns().get(row).wet() == WetKind.DRY ? PROMOTED_DRY : PROMOTED_WET;
        pages[position >>> SHIFT].links[position & MASK] = change;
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
        int water = wet == WetKind.DRY ? NO_Y : quantizer.waterTopY(sample.water);
        return addition(position, quantizer.solidTopY(sample.height), water, wet, report);
    }

    private Column addition(int position, int solid, int water, WetKind wet, boolean report) {
        if (report) pages[position >>> SHIFT].links[position & MASK] = wet == WetKind.DRY ? ADDED_DRY : ADDED_WET;
        long key = key(slot(position));
        return new Column(BlockWindow.x(key), BlockWindow.z(key), solid, water, wet, Material.BASE,
            0, NO_KEY, false, NO_KEY, null, List.of());
    }

    /** The sorted columns for the workers. The coordinator changes a mark only once it has passed the column. */
    private final class Sorted implements MergeLanes.Columns {
        @Override public boolean addition(int position) { return pages[position >>> SHIFT].links[position & MASK] < 0; }
        @Override public long key(int position) { return PublicationColumns.this.key(slot(position)); }
        @Override public double blocks(int position) {
            int slot = slot(position);
            return Double.longBitsToDouble(pages[slot >>> SHIFT].values[slot & MASK]);
        }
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
                    String line = DiagnosticLine.join("RTF_FROZEN_CHUNK ", cx, " ", cz, " ", addedDry, " ", addedWet,
                        " ", promotedDry, " ", promotedWet, "\n");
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
