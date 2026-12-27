package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packed;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packer;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.COLUMN_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.COLUMN_FIXED;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.PAGE_BYTES;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.PAGE_ROWS;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.PAGE_VIEW;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.ROW_MASK;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.ROW_SHIFT;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.references;

/**
 * Merge already dressed rows with the resolved, sorted additions from PublicationColumns.
 * Keep the immutable material pages; new storage is a rank directory plus inserted rows.
 * Promotion only clears the two description bits. No duplicate body and no destructive
 * consumption: cancellation leaves the entire original available for a retry.
 */
final class PageMerge implements AutoCloseable {
    private final BlockFacts input;
    private final Lease lease;
    private final Packer inserted;
    private final PlacementRows levels;
    private final Page[] pages;
    private final int total;
    private long directory, previous;
    private int size, old, added;
    private boolean closed;

    /** The input's existing "block-material" lease must pass to the result at finish, not be retired twice. */
    PageMerge(BlockFacts input, int unionSize, Lease lease) {
        this(input, unionSize, lease, false);
    }

    PageMerge(BlockFacts input, int unionSize, Lease lease, boolean geometryOnly) {
        if (!input.columns.mergeable() || unionSize < input.columns.size())
            throw new IllegalArgumentException("Expected the resident, dressed input of a single publication");
        this.input = input;
        this.total = unionSize;
        this.lease = lease;
        int groups = Math.ceilDiv(total, PAGE_ROWS);
        long initial = COLUMN_FIXED + references(groups);
        lease.reserveRequired("block-material", initial);
        pages = new Page[groups];
        lease.allocated("block-material", initial);
        directory = initial;
        try {
            int extra = unionSize - input.columns.size();
            levels = geometryOnly && extra > 0 ? PlacementRows.open(extra, lease) : null;
            inserted = levels == null ? new Packer(extra, lease, "block-material", true) : null;
        } catch (RuntimeException | Error failure) {
            lease.retire("block-material", directory);
            throw failure;
        }
    }

    static long directoryBytes(int rows) {
        int n = Math.ceilDiv(rows, PAGE_ROWS);
        return COLUMN_FIXED + references(n) + n * Page.charge();
    }

    /** Exact incremental Packer charge for PublicationColumns.placement() only. */
    static long placementBytes(int rows) {
        if (rows == 0) return 0;
        int groups = Math.ceilDiv(rows, PAGE_ROWS);
        int pages = Math.toIntExact(Math.ceilDiv((long) COLUMN_BYTES * rows, PAGE_BYTES));
        int first = (int) Math.min(PAGE_BYTES, 128L * rows);
        return COLUMN_FIXED + 3 * references(groups) + references(pages)
            + PAGE_VIEW + Lease.array(first) + (pages - 1L) * (PAGE_VIEW + Lease.array(PAGE_BYTES));
    }

    private void next(long key, boolean add, boolean promote) {
        if (closed || size >= total || (size > 0 && previous >= key))
            throw new IllegalArgumentException("Unordered or excess merged column");
        Page page = page(size);
        int word = (size & ROW_MASK) >>> 6;
        if ((size & 63) == 0) page.prefix[word] = added;
        if (add) page.additions[word] |= 1L << size;
        if (promote) page.promotions[word] |= 1L << size;
        previous = key;
        size++;
    }

    /** The page of a row. The first row of a page creates it. */
    private Page page(int row) {
        int group = row >>> ROW_SHIFT;
        if ((row & ROW_MASK) == 0) {
            long charge = Page.charge();
            lease.reserveRequired("block-material", charge);
            pages[group] = new Page();
            lease.allocated("block-material", charge);
            directory += charge;
        }
        return pages[group];
    }

    void insert(Column row) {
        next(row.key(), true, false);
        if (levels != null) levels.put(added, row);
        else inserted.add(row);
        added++;
    }

    /** Consume the next accepted material row exactly once, preserving all its spans. */
    void keep(int row, boolean promote) {
        if (row != old) throw new IllegalArgumentException("Out of order material merge");
        next(input.columns.key(row), false, promote && !input.columns.overridesPlacement(row));
        old++;
    }

    /** As keep of every row from this one up to the end, without a promotion. The keys of the input ascend already. */
    void keep(int row, int end) {
        if (row != old || end < row || end > input.columns.size()) throw new IllegalArgumentException("Out of order material merge");
        if (row == end) return;
        int stop = size + end - row;
        if (closed || stop > total || stop < 0 || size > 0 && previous >= input.columns.key(row))
            throw new IllegalArgumentException("Unordered or excess merged column");
        while (size < stop) {
            Page page = page(size);
            int last = Math.min(stop - 1, size | ROW_MASK);
            for (int word = Math.ceilDiv(size & ROW_MASK, Long.SIZE); word <= (last & ROW_MASK) >>> 6; word++) page.prefix[word] = added;
            size = last + 1;
        }
        previous = input.columns.key(end - 1);
        old = end;
    }

    BlockFacts finish() {
        if (closed || size != total || old != input.columns.size())
            throw new IllegalStateException("Incomplete material merge");
        var extra = levels == null ? inserted.finish() : BlockFacts.of(levels);
        try {
            var result = input.withRows(new Rows(input.columns, extra.columns, pages, directory));
            closed = true;
            return result;
        } catch (RuntimeException | Error failure) {
            if (levels == null && extra.columnBytes() != 0) lease.retire("block-material", extra.columnBytes());
            throw failure;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (levels != null) lease.retire("block-material", levels.bytes);
        else inserted.close();
        lease.retire("block-material", directory);
    }

    /** Each 64-row word stores the total insertion rank before that word. */
    private static final class Page {
        private static final int WORDS = PAGE_ROWS >>> 6;
        final long[] additions = new long[WORDS], promotions = new long[WORDS];
        final int[] prefix = new int[WORDS];
        static long charge() { return 48 + 2 * Lease.array(8L * WORDS) + Lease.array(4L * WORDS); }
    }

    static final class Rows extends BlockFacts.LogicalRows {
        private final Packed input, inserted;
        private final Page[] pages;

        Rows(Packed input, Packed inserted, Page[] pages, long directory) {
            super(Math.addExact(input.size(), inserted.size()), Math.addExact(input.length, inserted.length),
                Math.addExact(directory, Math.addExact(input.bytes, inserted.bytes)), null,
                input.geometryOnly && (inserted.isEmpty() || inserted instanceof PlacementRows));
            this.input = input;
            this.inserted = inserted;
            this.pages = pages;
        }

        // A negative value is the complemented insertion ordinal.
        private int ordinal(int i) {
            Page page = pages[Objects.checkIndex(i, size()) >>> ROW_SHIFT];
            int word = (i & ROW_MASK) >>> 6;
            long bit = 1L << i, additions = page.additions[word];
            int before = page.prefix[word] + Long.bitCount(additions & (bit - 1));
            return (additions & bit) == 0 ? i - before : ~before;
        }

        private boolean promoted(int i) {
            return (pages[i >>> ROW_SHIFT].promotions[(i & ROW_MASK) >>> 6] & (1L << i)) != 0;
        }

        @Override long key(int i) {
            int j = ordinal(i);
            return j < 0 ? inserted.key(~j) : input.key(j);
        }

        @Override public boolean overridesPlacement(int i) {
            int j = ordinal(i);
            return j < 0 ? inserted.overridesPlacement(~j) : promoted(i) || input.overridesPlacement(j);
        }

        private Column placed(int i, Column c) {
            if (!promoted(i)) return c;
            return new Column(c.x(), c.z(), c.solidTopY(), c.waterTopY(), c.wet(), c.material(), c.materialDepth(),
                c.materialSource(), c.bareBedrock(), c.geometrySource(), c.section(), c.faces(), c.layers(), false, false);
        }

        @Override public Column get(int i) {
            int j = ordinal(i);
            return j < 0 ? inserted.get(~j) : placed(i, input.get(j));
        }

        boolean sameFields(int i, Column row) {
            int j = ordinal(i);
            if (j >= 0) return StoredRowMatch.same(input, j, row, promoted(i));
            return inserted instanceof PlacementRows levels ? levels.sameFields(~j, row) : StoredRowMatch.same(inserted, ~j, row, false);
        }

        private int words() { return Math.ceilDiv(size(), Long.SIZE); }

        /** Inserted rows before a 64-row word, or all of them behind the last one. */
        private int rank(int word) {
            return word == words() ? inserted.size() : pages[word / Page.WORDS].prefix[word % Page.WORDS];
        }

        /** Canonical offset of the first row of a word, or the length behind the last one. */
        private long offset(int word) {
            int added = rank(word);
            return input.boundary((int) Math.min(size(), (long) word * Long.SIZE) - added) + inserted.boundary(added);
        }

        /** The last word that starts at or before a canonical offset. */
        private int wordAt(long offset) {
            int lo = 0, hi = words();
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                if (offset(mid) <= offset) lo = mid;
                else hi = mid;
            }
            return lo;
        }

        /** Emit the legacy byte stream without expanding millions of unchanged columns.
         * Each event splices an insertion run or changes just the two survey flag bits.
         * The words stand alone, so a range starts and ends at the words around it. */
        @Override void write(DataOutputStream out, AdaptiveFacts.Range range) throws IOException {
            int from = wordAt(range.first(length)), to = wordAt(range.last(length) - 1) + 1;
            range.skip(offset(from));
            var rows = new RowStream(out);
            int added = rank(from), row = from * Long.SIZE - added;
            for (int index = from; index < to; index++) {
                Page page = pages[index / Page.WORDS];
                int word = index % Page.WORDS, first = index * Long.SIZE;
                long additions = page.additions[word];
                long events = additions | page.promotions[word];
                while (events != 0) {
                    int bit = Long.numberOfTrailingZeros(events);
                    int next = first + bit - added;
                    input.emit(rows, row, next);
                    if ((additions & (1L << bit)) != 0) {
                        int run = Long.numberOfTrailingZeros(~(additions >>> bit));
                        inserted.emit(rows, added, added + run);
                        added += run;
                        row = next;
                        events &= bit + run == Long.SIZE ? 0L : -1L << (bit + run);
                    } else {
                        input.emitPlaced(rows, next);
                        row = next + 1;
                        events &= events - 1;
                    }
                }
            }
            input.emit(rows, row, (int) Math.min(size(), (long) to * Long.SIZE) - added);
            rows.flush();
            range.skip(length - offset(to));
        }

        @Override Column find(int x, int z) {
            int row = row(MaterialSnapshot.columnOrder(x, z));
            return row < 0 ? null : detached(row);
        }

        @Override Column detached(int i) {
            int j = ordinal(i);
            return j < 0 ? inserted.detached(~j) : placed(i, input.detached(j));
        }

        @Override boolean addressable() { return true; }
    }
}
