package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.zip.CRC32C;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** Packed, node-ordered transaction logs. Only the floor log is cold until rollback. */
public final class EpochRollbackPages {
    public interface Provider {
        /** Reserve the whole segment, or return null to keep this epoch in memory. */
        Segment openRollback(long bytes);
    }

    /** Positional transfers consume the entire buffer. Recovery reads must ignore solve cancellation. */
    public interface Segment extends AutoCloseable {
        void write(long offset, ByteBuffer data);
        void read(long offset, ByteBuffer data);
        @Override void close();
    }

    private static final int PAGE = 16_384;
    private static final int FLOOR_BYTES = 3 * Integer.BYTES + Byte.BYTES;
    private static final int HEADER = 3 * Integer.BYTES; // page, payload length, CRC32C
    private static final int FRAME = HEADER + FLOOR_BYTES * PAGE;
    // Keep small, repeatedly overwritten floor logs in the bank. The largest power-of-two
    // run fitting in 8 MiB, including one tail page and the transfer frame, is 32 pages.
    static final int HOT = Integer.highestOneBit((8 << 20) / FRAME - 2);

    /** The four logs can all fill up, including when a segment is declined. The frame can
     * also overlap every page retained from a previous in-memory epoch during acquisition. */
    static long maximumBytes(int nodes) {
        long pages = Math.ceilDiv(nodes, PAGE);
        long logs = 3 * sparseDirectory(pages) + floorDirectory(pages);
        logs += (nodes / PAGE) * fullBankPage(PAGE);
        if (nodes % PAGE != 0) logs += fullBankPage(nodes % PAGE);
        // One heap frame, codec + two NIO views + CRC, and the provider's lease and channel.
        if (nodes >= (HOT + 1) * PAGE) logs += arrayBytes(FRAME) + 512 + 4096;
        return logs;
    }

    // All four holders and directories stay reachable even after clear().
    private static long sparseDirectory(long pages) {
        return 32L + arrayBytes(pages * Long.BYTES);
    }

    private static long floorDirectory(long pages) {
        return 64L + arrayBytes(pages * Long.BYTES);
    }

    private static long sparsePageBytes(int length) {
        return 32L + 2 * arrayBytes(4L * length);
    }

    private static long floorPageBytes(int length) {
        return 48L + 3 * arrayBytes(4L * length) + arrayBytes(length);
    }

    private static long fullBankPage(int length) {
        return 3 * sparsePageBytes(length) + floorPageBytes(length);
    }

    private record SparsePage(int[] nodes, float[] values) {
        SparsePage(int length) { this(new int[length], new float[length]); }
    }

    static final class SparseLayer {
        private final SparsePage[] pages;
        private final float empty;
        private int count;

        SparseLayer(int nodes, float empty) {
            pages = new SparsePage[Math.ceilDiv(nodes, PAGE)];
            this.empty = empty;
        }

        void save(float[] layer, SolveControl control) {
            int used = 0;
            if (layer != null) {
                int bits = Float.floatToRawIntBits(empty);
                SparsePage page = null;
                for (int i = 0; i < layer.length; i++) {
                    if (Float.floatToRawIntBits(layer[i]) == bits) continue;
                    int slot = used % PAGE;
                    if (slot == 0) {
                        if (used != 0) control.check();
                        int index = used / PAGE;
                        page = pages[index];
                        if (page == null) pages[index] = page = new SparsePage(Math.min(PAGE, layer.length - used));
                    }
                    page.nodes[slot] = i;
                    page.values[slot] = layer[i];
                    used++;
                }
            }
            count = used;
            Arrays.fill(pages, Math.ceilDiv(count, PAGE), pages.length, null);
        }

        float at(int node) {
            if (count == 0) return empty;
            int lo = 0, hi = (count - 1) / PAGE;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (pages[mid].nodes[PAGE - 1] < node) lo = mid + 1;
                else hi = mid;
            }
            SparsePage page = pages[lo];
            int slot = Arrays.binarySearch(page.nodes, 0, Math.min(PAGE, count - lo * PAGE), node);
            return slot < 0 ? empty : page.values[slot];
        }

        void restore(float[] layer) {
            Arrays.fill(layer, empty);
            for (int i = 0, left = count; left > 0; i++, left -= PAGE) {
                SparsePage page = pages[i];
                int limit = Math.min(PAGE, left);
                for (int j = 0; j < limit; j++) layer[page.nodes[j]] = page.values[j];
            }
        }

        long retainedBytes() {
            long bytes = sparseDirectory(pages.length);
            for (SparsePage page : pages) {
                if (page != null) bytes += sparsePageBytes(page.nodes.length);
            }
            return bytes;
        }

        void clear() {
            count = 0;
            Arrays.fill(pages, null);
        }
    }

    private record FloorPage(int[] nodes, int[] sources, int[] heights, byte[] ages) {
        FloorPage(int length) { this(new int[length], new int[length], new int[length], new byte[length]); }
    }

    private final FloorPage[] pages;
    private Segment segment;
    private Codec codec;
    private int count;

    EpochRollbackPages(int nodes) {
        pages = new FloorPage[Math.ceilDiv(nodes, PAGE)];
    }

    void save(FloorRecord record, SolveControl control) {
        count = 0;
        int n = record == null ? 0 : record.floorZ.length;
        int kept = 0;
        for (int i = 0; i < n;) {
            while (i < n && record.step(i) == 0) i++;
            if (i == n) break;
            if (count != 0) control.check();
            // The first cold page is also the write buffer and any partial tail.
            int index = count / PAGE;
            int slot = segment == null ? index : HOT;
            FloorPage page = pages[slot];
            if (page == null) pages[slot] = page = new FloorPage(Math.min(PAGE, n - count));
            int size = 0;
            while (i < n && size < PAGE) {
                int age = record.step(i);
                if (age != 0) {
                    page.nodes[size] = i;
                    page.sources[size] = record.floorSource[i];
                    page.heights[size] = Float.floatToRawIntBits(record.floorZ[i]);
                    page.ages[size++] = (byte) age;
                }
                i++;
            }
            kept = slot + 1;
            count += size;
            if (index < HOT || size < PAGE) continue;
            if (index == HOT && control instanceof Provider provider) {
                control.check();
                segment = provider.openRollback((long) (n / PAGE - HOT) * FRAME);
                if (segment != null) codec = new Codec();
            }
            if (segment != null) {
                codec.write(segment, index - HOT + 1, page);
                control.check();
            }
        }
        Arrays.fill(pages, kept, pages.length, null);
    }

    void restore(FloorRecord record) {
        if (record == null) return;
        // A pending interrupt must not close a FileChannel before it restores the entering floors.
        boolean interrupted = segment != null && Thread.interrupted();
        try {
            int next = 0;
            for (int i = 0, left = count; left > 0; i++, left -= PAGE) {
                FloorPage page;
                if (i < HOT || segment == null) {
                    page = pages[i];
                } else if (left < PAGE) {
                    page = pages[HOT];
                } else {
                    // The first page has already been restored. The last partial page is still live.
                    page = pages[0];
                    codec.read(segment, i - HOT + 1, page);
                }
                int limit = Math.min(PAGE, left);
                for (int j = 0; j < limit; j++) {
                    int node = page.nodes[j];
                    clearGap(record, next, node);
                    record.put(node, Float.intBitsToFloat(page.heights[j]), page.sources[j], Byte.toUnsignedInt(page.ages[j]));
                    next = node + 1;
                }
            }
            clearGap(record, next, record.floorZ.length);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void clearGap(FloorRecord record, int from, int to) {
        for (int i = from; i < to; i++) if (record.step(i) != 0) record.put(i, 0f, 0, 0);
    }

    /** A leased disk page does not retain a Java FloorPage of its own. Count the frame array
     * while open, without crediting the maximum's allowances for the codec and provider. */
    long retainedBytes() {
        long bytes = floorDirectory(pages.length);
        if (codec != null) bytes += arrayBytes(FRAME);
        for (FloorPage page : pages) if (page != null) bytes += floorPageBytes(page.nodes.length);
        return bytes;
    }

    void clear() {
        count = 0;
        Arrays.fill(pages, null);
    }

    void close() {
        Segment active = segment;
        segment = null;
        codec = null;
        if (active != null) active.close();
    }

    private static final class Codec {
        private final ByteBuffer frame = ByteBuffer.allocate(FRAME).order(ByteOrder.nativeOrder());
        private final IntBuffer words = frame.position(HEADER).asIntBuffer();
        private final CRC32C crc = new CRC32C();

        private int checksum() {
            crc.reset();
            crc.update(frame.array(), HEADER, FRAME - HEADER);
            return (int) crc.getValue();
        }

        void write(Segment segment, int page, FloorPage source) {
            words.clear().put(source.nodes).put(source.sources).put(source.heights);
            frame.clear().position(FRAME - PAGE).put(source.ages);
            frame.rewind().putInt(page).putInt(FRAME - HEADER).putInt(checksum());
            segment.write((long) (page - 1) * FRAME, frame.rewind());
            if (frame.position() != FRAME) throw new IllegalStateException("short rollback write");
        }

        void read(Segment segment, int page, FloorPage target) {
            segment.read((long) (page - 1) * FRAME, frame.clear());
            if (frame.position() != FRAME || frame.rewind().getInt() != page
                    || frame.getInt() != FRAME - HEADER || frame.getInt() != checksum()) {
                throw new IllegalStateException("invalid rollback page " + page);
            }
            words.clear().get(target.nodes).get(target.sources).get(target.heights);
            frame.position(FRAME - PAGE).get(target.ages);
        }
    }
}
