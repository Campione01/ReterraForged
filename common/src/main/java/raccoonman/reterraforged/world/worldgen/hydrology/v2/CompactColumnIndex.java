package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.TreeMap;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Face;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * Immutable 32 by 32 lookup pages. The dictionary and the list follow signed (z,x) order,
 * independently of chunk order. Each occupied horizontal page row has one rank checkpoint.
 * The three header counts precede the 32-byte stations and (key, byte offset, byte length)
 * directory. Inside a page, indexes count words, including the 64-bit span offsets.
 */
public final class CompactColumnIndex extends AbstractList<Column> implements BlockFacts.ColumnIndex, RandomAccess {
    private static final int HEADER = 12, ENTRY = 24, STATION = 32;
    private static final int MASK = 8, DIR = 12, FIRST = 4 * DIR;
    private static final int ROW = 3, DETAIL = 10, GROUP = 6, SPAN = 5;
    private static final int MAX_FIXED = FIRST + 4 * MASK + 1024 * (ROW + DETAIL);
    private static final int BARE = 1, SECTION = 2, SECTION_ONLY = 4, MATERIAL_ONLY = 8, SURFACE_LAYER = 16;
    private static final int MIN_DRY = 16;
    private static final int STATION_SHIFT = 12, STATIONS = 1 << STATION_SHIFT;
    private static final int SPAN_SHIFT = 16, WORDS = 1 << SPAN_SHIFT;

    private final Page[] pages;
    private final long[][] dictionary;
    private final int stations, count;
    private final int[] ends, numbers;
    private final byte[] lines;
    private final Material[] materials = Material.values();
    private final WetKind[] kinds = WetKind.values();
    private final int exceptions, densePages, denseRows;
    private final long canonical, largest, length, retained;

    public static CompactColumnIndex build(List<Column> sorted) {
        var dictionary = new Stations();
        var pages = new ArrayList<Page>();
        var strip = new TreeMap<Integer, Bucket>();
        var stats = new Stats();
        int pz = Integer.MIN_VALUE, px = 0;
        long previous = 0;
        Bucket current = null;
        for (Column column : sorted) {
            int x = column.x(), z = column.z();
            long key = MaterialSnapshot.columnOrder(x, z);
            if (stats.count != 0 && key <= previous) {
                throw new IllegalArgumentException("duplicate or unordered compact columns");
            }
            previous = key;
            if (pz != z >> 5) {
                flush(strip, pz, pages);
                current = null;
                pz = z >> 5;
            }
            if (current == null || px != x >> 5) {
                px = x >> 5;
                current = strip.computeIfAbsent(px, ignored -> new Bucket());
            }
            int station = column.section() == null ? -1 : dictionary.station(column);
            boolean plain = ordinary(column);
            current.add(column, station, plain);
            stats.add(column, plain);
        }
        flush(strip, pz, pages);
        return new CompactColumnIndex(pages.toArray(Page[]::new), dictionary, stats, sorted.size(), false);
    }

    private static void flush(TreeMap<Integer, Bucket> strip, int z, ArrayList<Page> pages) {
        for (var entry : strip.entrySet()) {
            long key = MaterialSnapshot.columnOrder(entry.getKey(), z);
            long offset = pages.isEmpty() ? 0 : pages.getLast().end();
            pages.add(entry.getValue().finish(key, offset));
        }
        strip.clear();
    }

    public static boolean ordinary(Column c) {
        if (c == null || !c.sectionOnly() || c.materialOnly() || c.section() == null
            || c.wet() != WetKind.RIVER || c.material() != Material.BED_GRAVEL
            || c.materialDepth() != 1 || c.materialSource() != c.geometrySource()
            || c.bareBedrock() || !c.faces().isEmpty() || c.layers().size() != 1) return false;
        Layer layer = c.layers().getFirst();
        return layer.material() == Material.BED_GRAVEL && layer.source() == c.geometrySource()
            && layer.bottomY() == c.solidTopY() && layer.topY() == c.solidTopY();
    }

    private static boolean dry(Column c) {
        if (c.wet() != WetKind.DRY || !c.overridesPlacement() || c.section() != null
            || c.bareBedrock() || !c.faces().isEmpty() || c.layers().size() > 1) return false;
        if (c.layers().isEmpty()) return true;
        Layer layer = c.layers().getFirst();
        return layer.material() == c.material() && layer.source() == c.materialSource()
            && layer.topY() == c.solidTopY() && layer.bottomY() == (long) c.solidTopY() - c.materialDepth() + 1;
    }

    private static int flags(Column c) {
        return c.wet().code << 8 | c.material().code << 16 | (c.bareBedrock() ? BARE : 0)
            | (c.section() == null ? 0 : SECTION) | (c.sectionOnly() ? SECTION_ONLY : 0)
            | (c.materialOnly() ? MATERIAL_ONLY : 0) | (dry(c) && !c.layers().isEmpty() ? SURFACE_LAYER : 0);
    }

    private static final class Stats {
        int count, exceptions, nextStation;
        long canonical;

        void add(Column c, boolean plain) {
            count = Math.incrementExact(count);
            if (!plain) exceptions++;
            canonical = Math.addExact(canonical, 47L + (c.section() == null ? 0 : 24)
                + 18L * c.faces().size() + 17L * c.layers().size());
        }
    }

    public long encodedBytes() { return length; }
    public long canonicalBytes() { return canonical; }
    public long bytes() { return retained; }
    public int pageCount() { return pages.length; }
    public int stationCount() { return stations; }
    public int exceptionCount() { return exceptions; }
    public int densePageCount() { return densePages; }
    public int denseColumns() { return denseRows; }
    public long largestPageBytes() { return largest; }
    public long pageKey(int index) { return pages[index].key; }
    public long pageOffset(int index) { return directoryEnd(stations, pages.length) + pages[index].offset; }
    public long pageLength(int index) { return pages[index].bytes(); }

    private static long directoryEnd(int stations, int pages) {
        return HEADER + (long) STATION * stations + (long) ENTRY * pages;
    }

    private static long array(long bytes) { return BlockCompositionAssembly.Lease.array(bytes); }

    private CompactColumnIndex(Page[] pages, Stations source, Stats stats, int count, boolean verify) {
        this.pages = pages;
        this.stations = source.size;
        this.dictionary = source.finish();
        this.count = count;
        long charge = 192 + array(8L * pages.length) + array(8L * dictionary.length)
            + array(8L * materials.length) + array(8L * kinds.length);
        for (long[] segment : dictionary) charge += array(8L * segment.length);
        int occupied = 0, dense = 0, cells = 0;
        long max = 0;
        for (Page page : pages) {
            int before = cells;
            for (int d = 0; d < FIRST; d += DIR) cells = Math.addExact(cells, page.fixed[d + 10] & 65535);
            if (cells != before) dense++;
            for (int z = 0; z < 32; z++) if (page.mask(z) != 0) occupied = Math.incrementExact(occupied);
            max = Math.max(max, page.bytes());
            charge += 64 + array(4L * page.fixed.length) + array(8L * page.spans.length);
            for (int[] segment : page.spans) charge += array(4L * segment.length);
        }
        largest = max;
        densePages = dense;
        denseRows = cells;
        length = Math.addExact(directoryEnd(stations, pages.length), pages.length == 0 ? 0 : pages[pages.length - 1].end());
        ends = new int[occupied];
        numbers = new int[occupied];
        lines = new byte[occupied];
        retained = charge + 2 * array(4L * occupied) + array(occupied);
        int line = 0, rows = 0;
        for (int start = 0, end; start < pages.length; start = end) {
            end = start + 1;
            while (end < pages.length && BlockWindow.z(pages[end].key) == BlockWindow.z(pages[start].key)) end++;
            long[] cursor = verify ? new long[end - start] : null;
            for (int z = 0; z < 32; z++) {
                for (int p = start; p < end; p++) {
                    Page page = pages[p];
                    int mask = page.mask(z);
                    if (mask == 0) continue;
                    rows = Math.addExact(rows, Integer.bitCount(mask));
                    ends[line] = rows;
                    numbers[line] = p;
                    lines[line++] = (byte) z;
                    if (verify) {
                        for (; mask != 0; mask &= mask - 1) {
                            int x = Integer.numberOfTrailingZeros(mask);
                            cursor[p - start] = validateRow(page, x, z, cursor[p - start], stats);
                        }
                    }
                }
            }
            if (verify) for (int p = start; p < end; p++) {
                require(cursor[p - start] == pages[p].spanWords, "unreferenced compact spans");
            }
        }
        require(rows == count && stats.count == count, "compact column count mismatch");
        require(!verify || stats.nextStation == stations, "unreferenced compact station");
        canonical = stats.canonical;
        exceptions = stats.exceptions;
    }

    private static int chunk(int x, int z) { return ((z & 16) >>> 3) | ((x & 16) >>> 4); }
    private static int bit(int x, int z) { return ((z & 15) << 4) | (x & 15); }
    private static int rank(int[] data, int first, int bit) {
        int word = bit >>> 5;
        int rank = Integer.bitCount(data[first + word] & ((1 << bit) - 1));
        for (int i = 0; i < word; i++) rank += Integer.bitCount(data[first + i]);
        return rank;
    }

    private record Page(long key, long offset, int[] fixed, int[][] spans, long spanWords) {
        long bytes() { return 4L * (fixed.length + spanWords); }
        long end() { return Math.addExact(offset, bytes()); }
        int word(long at) { return spans[(int) (at >>> SPAN_SHIFT)][(int) at & (WORDS - 1)]; }

        int mask(int z) {
            int left = chunk(0, z) * DIR + ((z & 15) >>> 1);
            int shift = (z & 1) << 4;
            return ((fixed[left] >>> shift) & 65535) | (fixed[left + DIR] >>> shift << 16);
        }

        // Missing is zero. A complemented position addresses a grouped dry solid height.
        int position(int x, int z) {
            int d = chunk(x, z) * DIR, index = bit(x, z), word = index >>> 5;
            if ((fixed[d + word] & 1 << index) == 0) return 0;
            int first = fixed[d + 8], groups = fixed[d + 10];
            int row = rank(fixed, d, index);
            if (groups != 0) {
                int dry = rank(fixed, first, index);
                if ((fixed[first + word] & 1 << index) != 0) return ~(first + MASK + dry);
                first += MASK + (groups & 65535) + GROUP * (groups >>> 16);
                row -= dry;
            }
            return first + ROW * row;
        }

        int group(int d, int solid) {
            int size = fixed[d + 10], first = fixed[d + 8] + MASK;
            int rank = solid - first;
            first += size & 65535;
            int lo = 0, hi = size >>> 16;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if ((fixed[first + mid * GROUP] >>> 16) <= rank) lo = mid + 1;
                else hi = mid;
            }
            return first + lo * GROUP;
        }
    }

    @Override public int size() { return count; }

    private int line(int index) {
        int at = Arrays.binarySearch(ends, Objects.checkIndex(index, count) + 1);
        return at < 0 ? ~at : at;
    }

    private int x(int line, int index) {
        Page page = pages[numbers[line]];
        int rank = index - (line == 0 ? 0 : ends[line - 1]);
        int bit = Integer.expand(1 << rank, page.mask(lines[line]));
        return BlockWindow.x(page.key) << 5 | Integer.numberOfTrailingZeros(bit);
    }

    @Override public int x(int index) { return x(line(index), index); }

    @Override public int z(int index) {
        int line = line(index);
        return BlockWindow.z(pages[numbers[line]].key) << 5 | lines[line];
    }

    @Override public boolean overridesPlacement(int index) {
        int line = line(index);
        Page page = pages[numbers[line]];
        int at = page.position(x(line, index), lines[line]);
        if (at < 0) return true;
        int tag = page.fixed[at];
        return tag < 0 && (page.fixed[~tag] & (SECTION_ONLY | MATERIAL_ONLY)) == 0;
    }

    @Override public Column get(int index) {
        int line = line(index);
        Page page = pages[numbers[line]];
        int x = x(line, index), z = BlockWindow.z(page.key) << 5 | lines[line];
        return decode(page, page.position(x, z), x, z);
    }

    public Column column(int x, int z) {
        long key = MaterialSnapshot.columnOrder(x >> 5, z >> 5);
        int lo = 0, hi = pages.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            Page page = pages[mid];
            if (page.key < key) lo = mid + 1;
            else if (page.key > key) hi = mid;
            else {
                int at = page.position(x, z);
                return at == 0 ? null : decode(page, at, x, z);
            }
        }
        return null;
    }

    private Material material(int code) {
        for (Material value : materials) if (value.code == code) return value;
        throw new IllegalArgumentException("invalid compact material code");
    }

    private WetKind wet(int code) {
        for (WetKind value : kinds) if (value.code == code) return value;
        throw new IllegalArgumentException("invalid compact wet kind");
    }

    private static long pair(int top, int bottom) { return (long) top << 32 | Integer.toUnsignedLong(bottom); }
    private static long wide(int[] data, int at) { return pair(data[at], data[at + 1]); }
    private static void put(int[] data, int at, long value) {
        data[at] = (int) (value >>> 32);
        data[at + 1] = (int) value;
    }

    private Section section(int id) {
        long[] data = dictionary[id >>> STATION_SHIFT];
        int i = (id & (STATIONS - 1)) * 4;
        return new Section((int) (data[i] >> 32), (int) data[i], Double.longBitsToDouble(data[i + 1]),
            Double.longBitsToDouble(data[i + 2]));
    }

    private long source(int id) {
        return dictionary[id >>> STATION_SHIFT][(id & (STATIONS - 1)) * 4 + 3];
    }

    private Column decode(Page page, int pos, int x, int z) {
        int[] a = page.fixed;
        if (pos < 0) {
            int group = page.group(chunk(x, z) * DIR, ~pos);
            int solid = a[~pos], code = a[group], depth = a[group + 1];
            Material material = material(code & 255);
            long source = wide(a, group + 2);
            List<Layer> layers = (code & 256) == 0 ? List.of()
                : List.of(new Layer(material, source, solid - depth + 1, solid));
            return new Column(x, z, solid, NO_Y, WetKind.DRY, material, depth, source, false,
                wide(a, group + 4), null, List.of(), layers);
        }
        int tag = a[pos], solid = a[pos + 1], water = a[pos + 2];
        if (tag >= 0) {
            long source = source(tag);
            var layer = new Layer(Material.BED_GRAVEL, source, solid, solid);
            return new Column(x, z, solid, water, WetKind.RIVER, Material.BED_GRAVEL, 1, source, false,
                source, section(tag), List.of(), List.of(layer), true, false);
        }
        int at = ~tag, flags = a[at], depth = a[at + 1];
        long source = wide(a, at + 2), geometry = wide(a, at + 4);
        Section section = null;
        if ((flags & SECTION) != 0) {
            int id = Math.toIntExact(geometry);
            geometry = source(id);
            section = section(id);
        }
        int nf = a[at + 6], nl = a[at + 7];
        long start = wide(a, at + 8);
        List<Face> faces = nf == 0 ? List.of() : new ArrayList<>(nf);
        List<Layer> layers = nl == 0 ? List.of() : new ArrayList<>(nl);
        for (int i = 0; i < nf; i++, start += SPAN) {
            int code = page.word(start);
            faces.add(new Face(code >>> 8, page.word(start + 1), page.word(start + 2), material(code & 255),
                pair(page.word(start + 3), page.word(start + 4))));
        }
        for (int i = 0; i < nl; i++, start += SPAN) {
            layers.add(new Layer(material(page.word(start)), pair(page.word(start + 3), page.word(start + 4)),
                page.word(start + 1), page.word(start + 2)));
        }
        Material material = material(flags >>> 16);
        if ((flags & SURFACE_LAYER) != 0) layers = List.of(new Layer(material, source, solid - depth + 1, solid));
        return new Column(x, z, solid, water, wet((flags >>> 8) & 255), material, depth, source, (flags & BARE) != 0,
            geometry, section, faces, layers, (flags & SECTION_ONLY) != 0, (flags & MATERIAL_ONLY) != 0);
    }

    // Variable-length faces and layers may span arbitrarily many transport blocks. The
    // final segment alone can be short. Directory growth follows actual received data.
    private static final class Spans {
        int[][] data = new int[0][];
        long words;

        private void ensure(int segment) {
            if (segment == data.length) data = Arrays.copyOf(data, Math.max(1, 2 * segment));
        }

        private void append(int value) {
            int segment = Math.toIntExact(words >>> SPAN_SHIFT), i = (int) words & (WORDS - 1);
            ensure(segment);
            if (i == 0) data[segment] = new int[64];
            else if (i == data[segment].length) data[segment] = Arrays.copyOf(data[segment], i * 2);
            data[segment][i] = value;
            words++;
        }

        void add(int code, int bottom, int top, long source) {
            append(code);
            append(bottom);
            append(top);
            append((int) (source >>> 32));
            append((int) source);
        }

        int[][] finish() {
            int count = Math.toIntExact(Math.ceilDiv(words, WORDS));
            int tail = (int) words & (WORDS - 1);
            if (tail != 0 && data[count - 1].length != tail) data[count - 1] = Arrays.copyOf(data[count - 1], tail);
            return data.length == count ? data : Arrays.copyOf(data, count);
        }

        void read(DataInputStream in, ByteBuffer buffer, long length) throws IOException {
            require(length % SPAN == 0 && length <= SPAN * 2048L * Integer.MAX_VALUE, "invalid compact span length");
            for (int segment = 0; words < length; segment++) {
                int count = (int) Math.min(WORDS, length - words);
                in.readFully(buffer.array(), 0, 4 * count);
                ensure(segment);
                data[segment] = new int[count];
                buffer.asIntBuffer().get(data[segment]);
                words += count;
            }
        }
    }

    private static final class Bucket {
        final Chunk[] chunks = new Chunk[4];
        final Spans spans = new Spans();

        void add(Column column, int station, boolean plain) {
            int c = chunk(column.x(), column.z());
            if (chunks[c] == null) chunks[c] = new Chunk();
            chunks[c].add(column, station, plain, spans);
        }

        Page finish(long key, long offset) {
            int size = FIRST;
            for (Chunk chunk : chunks) if (chunk != null) size += chunk.length();
            int[] data = new int[size];
            int at = FIRST;
            for (int c = 0; c < 4; c++) {
                int d = c * DIR;
                data[d + 8] = at;
                if (chunks[c] != null) at = chunks[c].write(data, d, at);
                data[d + 11] = at;
            }
            return new Page(key, offset, data, spans.finish(), spans.words);
        }
    }

    /** One strip of primitive rows is live while stations and spans are assigned in input order.
     * Within each chunk the input is already in ascending bit order. */
    private static final class Chunk {
        final int[] mask = new int[MASK], eligible = new int[MASK];
        int[] rows = new int[24];
        int used, count, candidates, runs, previous = -1, details;

        void add(Column c, int station, boolean plain, Spans spans) {
            int p = used;
            used += plain ? ROW : DETAIL + 2;
            if (used > rows.length) rows = Arrays.copyOf(rows, rows.length * 2);
            int bit = bit(c.x(), c.z());
            mask[bit >>> 5] |= 1 << bit;
            count++;
            rows[p + 1] = c.solidTopY();
            rows[p + 2] = c.waterTopY();
            if (plain) {
                rows[p] = station;
                return;
            }
            details++;
            int flags = flags(c);
            rows[p] = ~flags;
            rows[p + 3] = c.materialDepth();
            put(rows, p + 4, c.materialSource());
            put(rows, p + 6, station < 0 ? c.geometrySource() : station);
            rows[p + 8] = c.faces().size();
            rows[p + 9] = (flags & SURFACE_LAYER) == 0 ? c.layers().size() : 0;
            put(rows, p + 10, spans.words);
            if (dry(c)) {
                candidates++;
                eligible[bit >>> 5] |= 1 << bit;
                if (previous < 0 || !same(previous, p)) runs++;
                previous = p;
            } else {
                for (Face face : c.faces()) {
                    spans.add(face.side() << 8 | face.material().code, face.bottomY(), face.topY(), face.source());
                }
                for (Layer layer : c.layers()) spans.add(layer.material().code, layer.bottomY(), layer.topY(), layer.source());
            }
        }

        private boolean same(int p, int q) {
            return rows[p] == rows[q] && Arrays.equals(rows, p + 3, p + 8, rows, q + 3, q + 8);
        }

        // Even with a different source on each row the dense cost is at most 8 + 7*n
        // words, versus 13*n in the sparse form. Small patches stay sparse.
        int length() {
            int sparse = ROW * count + DETAIL * details;
            return candidates < MIN_DRY ? sparse : sparse - (ROW + DETAIL - 1) * candidates + MASK + GROUP * runs;
        }

        int write(int[] out, int d, int at) {
            System.arraycopy(mask, 0, out, d, MASK);
            out[d + 9] = count;
            int dry = candidates < MIN_DRY ? 0 : candidates;
            int first = at + MASK, groups = first + dry;
            if (dry != 0) {
                out[d + 10] = runs << 16 | dry;
                System.arraycopy(eligible, 0, out, at, MASK);
                at = groups + GROUP * runs;
            }
            int extra = at + ROW * (count - dry);
            int p = 0, last = -1, n = 0, group = groups - GROUP;
            for (int word = 0; word < MASK; word++) {
                for (int bits = mask[word]; bits != 0; bits &= bits - 1) {
                    int tag = rows[p];
                    if (dry != 0 && (eligible[word] & Integer.lowestOneBit(bits)) != 0) {
                        out[first + n++] = rows[p + 1];
                        if (last < 0 || !same(last, p)) {
                            group += GROUP;
                            System.arraycopy(rows, p + 3, out, group + 1, GROUP - 1);
                        }
                        out[group] = n << 16 | (~tag >>> 16) | ((~tag & SURFACE_LAYER) != 0 ? 256 : 0);
                        last = p;
                    } else {
                        if (tag < 0) {
                            out[at] = ~extra;
                            out[extra] = ~tag;
                            System.arraycopy(rows, p + 3, out, extra + 1, DETAIL - 1);
                            extra += DETAIL;
                        } else out[at] = tag;
                        out[at + 1] = rows[p + 1];
                        out[at + 2] = rows[p + 2];
                        at += ROW;
                    }
                    p += tag < 0 ? DETAIL + 2 : ROW;
                }
            }
            return extra;
        }
    }

    /** The temporary hash table contains ids only. Equality covers all four station words,
     * including both signs of zero. It is released before the ordered list is indexed. */
    private static final class Stations {
        long[][] data = new long[4][];
        AdaptiveIntPages slots = new AdaptiveIntPages(256);
        int size;

        private static long hash(long a, long b, long c, long d) {
            long h = ((a * 31 + b) * 31 + c) * 31 + d;
            h = (h ^ (h >>> 33)) * 0xff51afd7ed558ccdL;
            h = (h ^ (h >>> 33)) * 0xc4ceb9fe1a85ec53L;
            return h ^ (h >>> 33);
        }

        private void grow() {
            slots = new AdaptiveIntPages(slots.length * 2);
            long mask = slots.length - 1;
            for (int id = 0; id < size; id++) {
                long[] row = data[id >>> STATION_SHIFT];
                int i = (id & (STATIONS - 1)) * 4;
                long p = hash(row[i], row[i + 1], row[i + 2], row[i + 3]) & mask;
                while (slots.get(p) != 0) p = (p + 1) & mask;
                slots.set(p, id + 1);
            }
        }

        int station(Column column) {
            Section s = column.section();
            return intern(pair(s.bankY(), s.valleyFloorY()), Double.doubleToRawLongBits(s.leftExtent()),
                Double.doubleToRawLongBits(s.rightExtent()), column.geometrySource());
        }

        int intern(long a, long b, long c, long d) {
            if ((size + 1L) * 3 > slots.length * 2) grow();
            long mask = slots.length - 1, p = hash(a, b, c, d) & mask;
            while (slots.get(p) != 0) {
                int id = slots.get(p) - 1, i = (id & (STATIONS - 1)) * 4;
                long[] row = data[id >>> STATION_SHIFT];
                if (row[i] == a && row[i + 1] == b && row[i + 2] == c && row[i + 3] == d) return id;
                p = (p + 1) & mask;
            }
            int id = size++, segment = id >>> STATION_SHIFT, i = (id & (STATIONS - 1)) * 4;
            if (segment == data.length) data = Arrays.copyOf(data, segment * 2);
            if (i == 0) data[segment] = new long[4 * STATIONS];
            long[] row = data[segment];
            row[i] = a;
            row[i + 1] = b;
            row[i + 2] = c;
            row[i + 3] = d;
            slots.set(p, id + 1);
            return id;
        }

        long[][] finish() {
            slots = null;
            int count = Math.ceilDiv(size, STATIONS), tail = size & (STATIONS - 1);
            if (tail != 0) data[count - 1] = Arrays.copyOf(data[count - 1], tail * 4);
            return Arrays.copyOf(data, count);
        }
    }

    public void write(DataOutputStream out) throws IOException {
        out.writeInt(count);
        out.writeInt(stations);
        out.writeInt(pages.length);
        var buffer = ByteBuffer.allocate(4 * WORDS);
        for (long[] block : dictionary) {
            buffer.asLongBuffer().put(block);
            out.write(buffer.array(), 0, 8 * block.length);
        }
        for (int p = 0; p < pages.length; p++) {
            out.writeLong(pageKey(p));
            out.writeLong(pageOffset(p));
            out.writeLong(pageLength(p));
        }
        for (Page page : pages) {
            write(out, buffer, page.fixed);
            for (int[] segment : page.spans) write(out, buffer, segment);
        }
    }

    private static void write(DataOutputStream out, ByteBuffer buffer, int[] words) throws IOException {
        buffer.asIntBuffer().put(words);
        out.write(buffer.array(), 0, 4 * words.length);
    }

    private record Entry(long key, long offset, long length) {}

    /** Reads exactly the declared range, without buffering ahead into the next section.
     * Only fixed-size blocks are allocated from unconfirmed counts. */
    public static CompactColumnIndex read(DataInputStream in, long length) throws IOException {
        require(length >= HEADER && (length & 3) == 0, "invalid compact column length");
        int count = in.readInt(), stations = in.readInt(), pages = in.readInt();
        long base = directoryEnd(stations, pages);
        require(count >= 0 && stations >= 0 && stations <= count && pages >= 0 && pages <= count
            && count <= 1024L * pages && base + 4L * (FIRST * (long) pages + count) <= length,
            "invalid compact column counts");
        var dictionary = new Stations();
        for (int id = 0; id < stations; id++) {
            int unique = dictionary.intern(in.readLong(), in.readLong(), in.readLong(), in.readLong());
            require(unique == id, "duplicate compact station");
        }
        var entries = new ArrayList<Entry>();
        long offset = base, previous = 0;
        for (int i = 0; i < pages; i++) {
            long key = in.readLong(), at = in.readLong(), bytes = in.readLong();
            int x = BlockWindow.x(key), z = BlockWindow.z(key);
            require((i == 0 || key > previous) && x == (x << 5 >> 5) && z == (z << 5 >> 5)
                && at == offset && bytes >= 4L * FIRST && (bytes & 3) == 0 && bytes <= length - offset,
                "invalid compact page directory");
            entries.add(new Entry(key, offset - base, bytes));
            previous = key;
            offset += bytes;
        }
        require(offset == length, "invalid compact page extent");
        Page[] data = new Page[pages];
        var buffer = ByteBuffer.allocate(4 * WORDS);
        long rows = 0;
        for (int p = 0; p < pages; p++) {
            Entry entry = entries.get(p);
            in.readFully(buffer.array(), 0, FIRST * 4);
            int words = buffer.getInt((FIRST - 1) * 4);
            require(words >= FIRST && words <= MAX_FIXED && 4L * words <= entry.length, "invalid compact fixed end");
            in.readFully(buffer.array(), FIRST * 4, (words - FIRST) * 4);
            int[] fixed = new int[words];
            buffer.asIntBuffer().get(fixed);
            rows += validateFixed(fixed, entry.length / 4 - words);
            require(rows <= count, "too many compact rows");
            var spans = new Spans();
            spans.read(in, buffer, entry.length / 4 - words);
            data[p] = new Page(entry.key, entry.offset, fixed, spans.finish(), spans.words);
        }
        require(rows == count, "missing compact rows");
        try {
            return new CompactColumnIndex(data, dictionary, new Stats(), count, true);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("compact column field overflow", e);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    private static int popcount(int[] data, int at) {
        int count = 0;
        for (int i = 0; i < MASK; i++) count += Integer.bitCount(data[at + i]);
        return count;
    }

    // Prove all fixed offsets and counts before following any tag. The marked rows must
    // partition the chunk body, and only explicitly referenced spans may follow it.
    private static int validateFixed(int[] a, long spanWords) {
        int first = FIRST, rows = 0;
        long total = 0;
        for (int d = 0; d < FIRST; d += DIR) {
            int count = popcount(a, d), dry = a[d + 10] & 65535, runs = a[d + 10] >>> 16, end = a[d + 11];
            require(a[d + 8] == first && count == a[d + 9] && end >= first && end <= a.length
                && dry <= count && runs <= dry && (dry == 0 || dry >= MIN_DRY && runs > 0),
                "invalid compact chunk directory");
            rows += count;
            if (dry != 0) {
                require(first + MASK + dry + GROUP * runs <= end && popcount(a, first) == dry,
                    "invalid compact dry mask size");
                for (int i = 0; i < MASK; i++) {
                    require((a[first + i] & ~a[d + i]) == 0, "compact dry mask outside chunk");
                }
                first += MASK + dry;
                int last = 0;
                for (int i = 0; i < runs; i++, first += GROUP) {
                    int code = a[first], next = code >>> 16;
                    require(next > last && next <= dry && (code & 0xfe00) == 0, "invalid compact dry run");
                    if (i != 0) {
                        require(((code ^ a[first - GROUP]) & 65535) != 0
                            || !Arrays.equals(a, first - GROUP + 1, first, a, first + 1, first + GROUP),
                            "split compact dry run");
                    }
                    last = next;
                }
                require(last == dry, "incomplete compact dry runs");
            }
            int limit = first + ROW * (count - dry), extra = limit, candidates = 0;
            require(limit <= end, "invalid compact row count");
            for (int at = first; at < limit; at += ROW) {
                if (a[at] >= 0) continue;
                require(~a[at] == extra && extra + DETAIL <= end, "invalid compact exception pointer");
                int flags = a[extra], nf = a[extra + 6], nl = a[extra + 7];
                require(nf >= 0 && nl >= 0 && ((flags & SURFACE_LAYER) == 0 || nf == 0 && nl == 0),
                    "invalid compact span counts");
                total += SPAN * (nf + (long) nl);
                if (nf == 0 && nl == 0 && (flags & (65535 ^ SURFACE_LAYER)) == WetKind.DRY.code << 8) candidates++;
                extra += DETAIL;
            }
            require(extra == end && (dry == 0 ? candidates < MIN_DRY : candidates == 0),
                "noncanonical compact chunk body");
            first = end;
        }
        require(rows > 0 && total == spanWords, "invalid compact page body");
        return rows;
    }

    private long validateRow(Page page, int x, int z, long cursor, Stats stats) {
        int pos = page.position(x, z);
        int[] a = page.fixed;
        boolean plain = pos > 0 && a[pos] >= 0;
        int flags = 0;
        if (plain) validateStation(a[pos], stats);
        else if (pos > 0) {
            int at = ~a[pos];
            flags = a[at];
            if ((flags & SECTION) != 0) validateStation(wide(a, at + 4), stats);
            require(wide(a, at + 8) == cursor, "invalid compact span offset");
            cursor += SPAN * (a[at + 6] + (long) a[at + 7]);
            require(cursor <= page.spanWords, "compact spans exceed page");
        }
        Column c = decode(page, pos, x, z);
        require(ordinary(c) == plain && (pos < 0 ? dry(c) : plain || flags(c) == flags),
            "noncanonical compact column");
        stats.add(c, plain);
        return cursor;
    }

    private void validateStation(long id, Stats stats) {
        require(id >= 0 && id < stations && id <= stats.nextStation, "invalid compact station order");
        if (id == stats.nextStation) stats.nextStation++;
    }
}
