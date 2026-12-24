package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.locks.StampedLock;

/** One native transfer can publish adjacent sectors. Cache hits read the original words without decoding a whole line. */
final class AdaptivePackedArcWindow implements CompactAdaptiveGraph.ArcWindow {
    private static final VarHandle WORD = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final int MAX_STRIPES = 16, MAX_GROUP = 4, WORD_BYTES = 12;
    private final AdaptiveArcStorage.Packed storage;
    private final int shift, mask, sectorBytes, sectors, groupMask, groupShift, stripeShift;
    private final Stripe[] stripes;
    private final byte[] transfer;
    private final long bytes, payload;
    private volatile int lastTransferEnd = -1;
    private boolean routesReady;

    /** The resident flood projection stores each variable-width field least significant byte first. */
    static int littleEndianWord(byte[] data, int at) {
        return Integer.reverseBytes((int) WORD.get(data, at));
    }

    static int sectorShift(int pageShift, int recordShift) {
        return Math.min(pageShift, Math.max(8, recordShift));
    }

    private static int stripeCount(int slots) { return Math.min(MAX_STRIPES, Math.max(1, slots / 4)); }

    static long bytes(int slots, int shift) {
        int stripes = stripeCount(slots), lines = slots / stripes;
        return 256 + AdaptiveLeaves.arrayBytes(8L * stripes)
            + AdaptiveLeaves.arrayBytes((WORD_BYTES * (long) Math.min(MAX_GROUP, slots)) << shift)
            + stripes * (256 + AdaptiveLeaves.arrayBytes(4L * lines) + AdaptiveLeaves.arrayBytes(Math.max(1, lines / 4))
                + AdaptiveLeaves.arrayBytes((WORD_BYTES * (long) lines) << shift));
    }

    AdaptivePackedArcWindow(AdaptiveArcStorage.Packed storage, int edges, int slots, int shift, SolveControl control) {
        this.storage = storage;
        this.shift = shift;
        mask = (1 << shift) - 1;
        sectorBytes = WORD_BYTES << shift;
        sectors = edges >>> shift;
        int group = Math.min(MAX_GROUP, slots);
        groupMask = group - 1;
        groupShift = Integer.numberOfTrailingZeros(group);
        stripes = new Stripe[stripeCount(slots)];
        stripeShift = Integer.numberOfTrailingZeros(stripes.length);
        transfer = new byte[group * sectorBytes];
        int lines = slots / stripes.length;
        bytes = bytes(slots, shift);
        payload = (long) slots * (sectorBytes + 4L) + transfer.length + stripes.length * Math.max(1, lines / 4);
        for (int i = 0; i < stripes.length; i++) {
            control.check();
            stripes[i] = new Stripe(lines);
        }
    }

    @Override public long retainedBytes() { return bytes; }
    @Override public long payloadBytes() { return payload; }
    @Override public int word(int edge, int column) { return (int) read(edge, column, -1); }
    @Override public long pair(int edge, int first, int second) { return read(edge, first, second); }

    // Only a fully projected graph can lend these bytes. The original stripe lock gives a single
    // solve exclusive ownership; an overlapping solve continues with its normal terminal seeds.
    boolean fitsRoutes(int edges) {
        return Math.ceilDiv(edges, Byte.SIZE) <= (long) stripes.length * stripes[0].data.length;
    }

    boolean fitsSaddles(int groups) {
        return 2L * groups <= (long) stripes.length * stripes[0].data.length;
    }

    // The first plane belongs to the next flood. Each group in the second has just one writer.
    void saddleBits(int groups, int group, int bits) {
        int size = stripes[0].data.length, at = groups + group;
        stripes[at / size].data[at % size] = (byte) bits;
    }

    int saddleBits(int groups, int group) { return routeBits(groups + group); }

    long borrowRoutes() { return stripes[0].lock.tryWriteLock(); }
    void returnRoutes(long stamp) { stripes[0].lock.unlockWrite(stamp); }
    boolean routesReady() { return routesReady; }
    void resetRoutes() { routesReady = false; }

    int routeBits(int group) {
        int size = stripes[0].data.length;
        return stripes[group / size].data[group % size] & 255;
    }

    /** Each receiver edge leaves exactly one slot. A partial selection is never a path certificate. */
    void rememberRoutes(int[] receivers, int edges, SolveControl control) {
        routesReady = false;
        int bytes = Math.ceilDiv(edges, Byte.SIZE);
        int size = stripes[0].data.length;
        for (int i = 0; bytes > 0; i++, bytes -= size) {
            control.check();
            Arrays.fill(stripes[i].data, 0, Math.min(size, bytes), (byte) 0);
        }
        for (int slot = 0; slot < receivers.length; slot++) {
            if ((slot & 1023) == 0) control.check();
            int edge = receivers[slot];
            if (edge < 0) continue;
            int group = edge >>> 3;
            stripes[group / size].data[group % size] |= (byte) (1 << (edge & 7));
        }
        routesReady = true;
    }

    private long read(int edge, int first, int second) {
        int sector = edge >>> shift;
        int group = sector >>> groupShift;
        int hash = group ^ (group >>> 10);
        Stripe stripe = stripes[hash & (stripes.length - 1)];
        return stripe.read(sector, (hash >>> stripeShift) << groupShift, WORD_BYTES * (edge & mask), first, second);
    }

    private final class Stripe {
        final StampedLock lock = new StampedLock();
        final int ways;
        final int[] tags;
        final byte[] nextWay, data;

        Stripe(int lines) {
            ways = Math.min(4, lines);
            tags = new int[lines];
            Arrays.fill(tags, -1);
            nextWay = new byte[lines / ways];
            data = new byte[lines * sectorBytes];
        }

        private int set(int sector, int groupHash) { return (groupHash + (sector & groupMask)) & (nextWay.length - 1); }

        private int find(int sector, int set) {
            int start = set * ways;
            for (int i = start; i < start + ways; i++) if (tags[i] == sector) return i;
            return -1;
        }

        private long words(int line, int within, int first, int second) {
            int start = line * sectorBytes + within;
            int a = (int) WORD.get(data, start + 4 * first);
            return second < 0 ? a : ((long) a << 32) | Integer.toUnsignedLong((int) WORD.get(data, start + 4 * second));
        }

        long read(int sector, int groupHash, int within, int first, int second) {
            int set = set(sector, groupHash);
            long stamp = lock.tryOptimisticRead();
            if (stamp != 0) {
                int line = find(sector, set);
                if (line >= 0) {
                    long value = words(line, within, first, second);
                    if (lock.validate(stamp)) return value;
                }
            }
            stamp = lock.writeLock();
            try {
                int line = find(sector, set);
                if (line < 0) line = fill(sector, groupHash);
                return words(line, within, first, second);
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        private int fill(int sector, int groupHash) {
            int base = sector & ~groupMask, end = Math.min(sectors, base + groupMask + 1);
            int low = sector, high = sector;
            boolean warm = sector == lastTransferEnd;
            for (int n = base; n < end; n++) {
                if (find(n, set(n, groupHash)) >= 0) warm = true;
                else {
                    low = Math.min(low, n);
                    high = Math.max(high, n);
                }
            }
            if (!warm) low = high = sector;
            int result = -1;
            synchronized (transfer) {
                storage.readPacked(low << shift, (high - low + 1) << shift, transfer);
                lastTransferEnd = high + 1;
                for (int n = low; n <= high; n++) {
                    int set = set(n, groupHash), line = find(n, set);
                    if (line < 0) {
                        int way = nextWay[set];
                        line = set * ways + way;
                        nextWay[set] = (byte) ((way + 1) & (ways - 1));
                        System.arraycopy(transfer, (n - low) * sectorBytes, data, line * sectorBytes, sectorBytes);
                        tags[line] = n;
                    }
                    if (n == sector) result = line;
                }
            }
            return result;
        }
    }
}
