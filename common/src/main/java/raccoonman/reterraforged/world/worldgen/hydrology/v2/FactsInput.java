package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/** Big-endian cursor over a declared payload. Nested sections consume the same stream in wire order. */
final class FactsInput {
    private final DataInputStream stream;
    private int remaining;

    static FactsInput open(InputStream source, long length) {
        if (length < 0 || length > Integer.MAX_VALUE) throw new IllegalArgumentException("invalid adaptive facts length");
        // Keep read-ahead inside the caller's frame, even if another array follows it.
        var bounded = new LimitedInput(source, (int) length);
        return new FactsInput(new DataInputStream(new BufferedInputStream(bounded)), (int) length);
    }

    private FactsInput(DataInputStream stream, int length) {
        this.stream = stream;
        this.remaining = length;
    }

    int remaining() { return remaining; }
    boolean hasRemaining() { return remaining != 0; }

    private void take(int count) throws EOFException {
        if (count < 0 || count > remaining) throw new EOFException("truncated adaptive facts section");
        remaining -= count;
    }

    FactsInput section(int length) throws EOFException {
        take(length);
        return new FactsInput(stream, length);
    }

    byte get() throws IOException {
        take(Byte.BYTES);
        return stream.readByte();
    }

    int getInt() throws IOException {
        take(Integer.BYTES);
        return stream.readInt();
    }

    long getLong() throws IOException {
        take(Long.BYTES);
        return stream.readLong();
    }

    void getBytes(byte[] target, int offset, int length) throws IOException {
        take(length);
        stream.readFully(target, offset, length);
    }

    double getDouble() throws IOException {
        take(Double.BYTES);
        return stream.readDouble();
    }

    String utf8(int length) throws IOException {
        take(length);
        var reader = new InputStreamReader(new LimitedInput(stream, length), StandardCharsets.UTF_8.newDecoder());
        var text = new StringWriter();
        reader.transferTo(text);
        return text.toString();
    }

    // A declared length is only an upper bound until those bytes have actually arrived.
    static int initialSize(int count) { return Math.min(count, 4096); }

    double[] doubles(int count) throws IOException {
        if ((long) count * Double.BYTES > remaining) throw new EOFException("truncated adaptive facts geometry");
        double[] values = new double[initialSize(count)];
        for (int i = 0; i < count; i++) {
            if (i == values.length) values = Arrays.copyOf(values, Math.min(count, i * 2));
            values[i] = getDouble();
        }
        return values;
    }

    /** Retain decoded integer pages directly. In-memory producers can hand over their existing flat arrays. */
    static final class Ints {
        private static final int SHIFT = 14;
        private static final int PAGE = 1 << SHIFT;
        private final int[][] pages;
        final int length;

        Ints(int[] values) {
            pages = new int[][] {values};
            length = values.length;
        }

        Ints(FactsInput input, int length) throws IOException {
            if ((long) length * Integer.BYTES > input.remaining()) throw new EOFException("truncated adaptive facts integers");
            this.length = length;
            pages = new int[Math.ceilDiv(length, PAGE)][];
            var buffer = ByteBuffer.allocate(Math.min(length, PAGE) * Integer.BYTES);
            for (int p = 0; p < pages.length; p++) {
                int[] page = new int[Math.min(PAGE, length - (p << SHIFT))];
                int bytes = page.length * Integer.BYTES;
                input.take(bytes);
                input.stream.readFully(buffer.array(), 0, bytes);
                buffer.asIntBuffer().get(page);
                pages[p] = page;
            }
        }

        /** Values that put() brings in. A page exists as soon as one of its values has arrived. */
        Ints(int length) {
            this.length = length;
            pages = new int[Math.ceilDiv(length, PAGE)][];
        }

        /** Big-endian values from the index on. Several threads can bring in different values at once. */
        void put(int index, byte[] bytes, int offset, int count) {
            var source = ByteBuffer.wrap(bytes, offset, count * Integer.BYTES).asIntBuffer();
            while (count > 0) {
                int at = index & (PAGE - 1), n = Math.min(count, PAGE - at);
                source.get(page(index >>> SHIFT), at, n);
                index += n;
                count -= n;
            }
        }

        private int[] page(int number) {
            synchronized (pages) {
                if (pages[number] == null) pages[number] = new int[Math.min(PAGE, length - (number << SHIFT))];
                return pages[number];
            }
        }

        int get(int index) {
            return pages.length == 1 ? pages[0][index] : pages[index >>> SHIFT][index & (PAGE - 1)];
        }

        void write(DataOutputStream output, int from, int to) throws IOException {
            for (int i = from; i < to; i++) output.writeInt(get(i));
        }
    }

    /** Exact boundary for buffering and UTF-8 decoding. Never closes the underlying stream. */
    private static final class LimitedInput extends InputStream {
        private final InputStream source;
        private int left;

        LimitedInput(InputStream source, int length) {
            this.source = Objects.requireNonNull(source);
            this.left = length;
        }

        @Override public int read() throws IOException {
            if (left == 0) return -1;
            int value = source.read();
            if (value < 0) throw new EOFException("truncated adaptive facts payload");
            left--;
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) return 0;
            if (left == 0) return -1;
            int count = source.read(bytes, offset, Math.min(left, length));
            if (count < 0) throw new EOFException("truncated adaptive facts payload");
            left -= count;
            return count;
        }
    }
}
