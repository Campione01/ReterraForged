package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32C;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkDirectory.BLOCK_BYTES;

/** One encoded buffer and one decoded block. The spare byte detects excess output at the zlib boundary. */
final class VerifiedBlockReader extends InputStream {
    private final FileChannel file;
    private final ChunkDirectory directory;
    private final BooleanSupplier cancelled;
    private final MessageDigest physical;
    private final MessageDigest logical = ArtifactFingerprint.sha256();
    private final byte[] encoded = new byte[ChunkedDeflateCodec.MAX_ENCODED];
    private final byte[] raw = new byte[BLOCK_BYTES + 1];
    private int next, at, limit;

    VerifiedBlockReader(FileChannel file, ChunkDirectory directory, BooleanSupplier cancelled, MessageDigest physical) {
        this.file = file;
        this.directory = directory;
        this.cancelled = cancelled;
        this.physical = physical;
    }

    private void load(int index) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Chunked vector read cancelled");
        var block = directory.blocks().get(index);
        ChunkDirectory.readFully(file, block.encodedOffset(), ByteBuffer.wrap(encoded, 0, block.encodedLength()));
        var zlib = new Inflater();
        try {
            zlib.setInput(encoded, 0, block.encodedLength());
            int n = zlib.inflate(raw, 0, block.rawLength() + 1);
            if (!zlib.finished() || zlib.getRemaining() != 0 || n != block.rawLength())
                throw new IOException("Wrong DEFLATE length or termination at block " + index);
        } catch (DataFormatException invalid) {
            throw new IOException("Invalid DEFLATE at block " + index, invalid);
        } finally {
            zlib.end();
        }
        var crc = new CRC32C();
        crc.update(raw, 0, block.rawLength());
        if ((int) crc.getValue() != block.crc32c()) throw new IOException("CRC32C mismatch at block " + index);
        at = 0;
        limit = block.rawLength();
    }

    private boolean ready() throws IOException {
        if (at < limit) return true;
        if (next == directory.blocks().size()) return false;
        load(next);
        physical.update(encoded, 0, directory.blocks().get(next).encodedLength());
        logical.update(raw, 0, limit);
        next++;
        return true;
    }

    @Override public int read() throws IOException {
        return ready() ? Byte.toUnsignedInt(raw[at++]) : -1;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) return 0;
        if (!ready()) return -1;
        int n = Math.min(len, limit - at);
        System.arraycopy(raw, at, b, off, n);
        at += n;
        return n;
    }

    void verify(ArtifactFingerprint expected) throws IOException {
        if (at != limit || next != directory.blocks().size())
            throw new IOException("Unconsumed chunked vectors");
        if (!directory.logicalHash().equals(ArtifactFingerprint.ofBytes(logical.digest())))
            throw new IOException("Chunked logical SHA-256 mismatch");
        // All fields, including reserved flags, were validated. Append their unique big-endian encoding.
        directory.writeTail(new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), physical)));
        if (!expected.equals(ArtifactFingerprint.ofBytes(physical.digest())))
            throw new IOException("Chunked file SHA-256 mismatch");
    }

    /** For a previously verified immutable file, skip unrelated blocks even for a long continuation. */
    static void copy(FileChannel file, ChunkDirectory directory, long start, long bytes, OutputStream out,
                     BooleanSupplier cancelled) throws IOException {
        if (start < 0 || bytes < 0 || start > directory.logicalBytes() - bytes)
            throw new IOException("Range outside chunked vectors");
        var reader = new VerifiedBlockReader(file, directory, cancelled, ArtifactFingerprint.sha256());
        while (bytes > 0) {
            reader.load((int) (start / BLOCK_BYTES));
            int offset = (int) (start % BLOCK_BYTES);
            int n = (int) Math.min(bytes, reader.limit - offset);
            out.write(reader.raw, offset, n);
            start += n;
            bytes -= n;
        }
    }
}
