package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;

/**
 * The prefix is followed by contiguous independent streams, their directory, then a fixed footer.
 * A positional reader can validate all extents before inflating, without revisiting any file byte.
 */
public final class ChunkDirectory {
    public static final int BLOCK_BYTES = 256 << 10;
    static final int PREFIX = 5 * Integer.BYTES;
    static final int ENTRY = 2 * Long.BYTES + 4 * Integer.BYTES;
    static final int FOOTER = Long.BYTES + 3 * Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH;
    private static final int MAGIC = 0x5645433F; // VEC? outside the released artifact envelope
    private static final int CHUNKED_DEFLATE = 3;

    public record Block(long logicalStart, long encodedOffset, int rawLength, int encodedLength, int crc32c) {}

    private final List<Block> blocks;
    private final long length;
    private final int arrays;
    private final int rows;
    private final ArtifactFingerprint logicalHash;

    ChunkDirectory(List<Block> blocks, long length, int arrays, int rows, ArtifactFingerprint logicalHash) {
        this.blocks = List.copyOf(blocks);
        this.length = length;
        this.arrays = arrays;
        this.rows = rows;
        this.logicalHash = logicalHash;
    }

    public List<Block> blocks() { return blocks; }
    public long logicalBytes() { return length; }
    public int factsOffset() { return arrays; }
    public int columnCount() { return rows; }
    public ArtifactFingerprint logicalHash() { return logicalHash; }
    public long directoryBytes() { return (long) blocks.size() * ENTRY; }

    static void writePrefix(DataOutputStream out, ChangeSet.Identity id) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(CHUNKED_DEFLATE);
        out.writeInt(id.algorithm());
        out.writeInt(id.canonicalVersion());
        out.writeInt(id.transportVersion());
    }

    void writeTail(DataOutputStream out) throws IOException {
        for (Block block : blocks) {
            out.writeLong(block.logicalStart);
            out.writeLong(block.encodedOffset);
            out.writeInt(block.rawLength);
            out.writeInt(block.encodedLength);
            out.writeInt(block.crc32c);
            out.writeInt(0); // reserved flags
        }
        out.writeLong(length);
        out.writeInt(arrays);
        out.writeInt(rows);
        out.writeInt(blocks.size());
        out.write(logicalHash.bytes());
    }

    static void readFully(FileChannel file, long at, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            int n = file.read(buffer, at);
            if (n < 0) throw new EOFException("Truncated chunked vectors");
            at += n;
        }
        buffer.flip();
    }

    private static void require(String layer, int actual, int expected) throws IOException {
        if (actual != expected)
            throw new UnsupportedArtifactVersionException("Chunked vectors", layer, actual, expected);
    }

    static ChunkDirectory read(FileChannel file, ChangeSet.Identity id, ArtifactLimits limits,
                               MessageDigest physical) throws IOException {
        long size = file.size();
        if (size < PREFIX + ENTRY + FOOTER || size > limits.maximumEncodedBytes())
            throw new IOException("Invalid chunked file length");
        var prefix = ByteBuffer.allocate(PREFIX);
        readFully(file, 0, prefix);
        physical.update(prefix.array());
        require("format", prefix.getInt(), MAGIC);
        require("codec", prefix.getInt(), CHUNKED_DEFLATE);
        require("algorithm", prefix.getInt(), id.algorithm());
        require("canonical", prefix.getInt(), id.canonicalVersion());
        require("transport", prefix.getInt(), id.transportVersion());

        var footer = ByteBuffer.allocate(FOOTER);
        readFully(file, size - FOOTER, footer);
        long length = footer.getLong();
        int arrays = footer.getInt(), rows = footer.getInt(), count = footer.getInt();
        byte[] hash = new byte[ArtifactFingerprint.BYTE_LENGTH];
        footer.get(hash);
        // Bound before multiplying, allocating or adding an untrusted offset.
        if (length <= 0 || length > limits.maximumInflatedVectorBytes() || arrays <= 0 || arrays >= length
                || rows < 0 || count != Math.ceilDiv(length, BLOCK_BYTES))
            throw new IOException("Invalid chunked logical length or count");
        int bytes = Math.multiplyExact(count, ENTRY);
        long end = size - FOOTER - bytes;
        if (end <= PREFIX) throw new IOException("Truncated chunk directory");
        ByteBuffer entries = ByteBuffer.allocate(bytes);
        readFully(file, end, entries);
        var blocks = new ArrayList<Block>(count);
        long offset = PREFIX;
        for (int i = 0; i < count; i++) {
            long start = (long) i * BLOCK_BYTES;
            if (entries.getLong() != start || entries.getLong() != offset)
                throw new IOException("Non-contiguous chunk offset at block " + i);
            int raw = entries.getInt(), encoded = entries.getInt(), crc = entries.getInt();
            if (raw != Math.min(length - start, BLOCK_BYTES) || encoded <= 0
                    || encoded > RasterContainer.compressedBound(raw) || encoded > end - offset || entries.getInt() != 0)
                throw new IOException("Invalid chunk extent or flags at block " + i);
            blocks.add(new Block(start, offset, raw, encoded, crc));
            offset += encoded;
        }
        if (offset != end) throw new IOException("Trailing chunk data");
        return new ChunkDirectory(blocks, length, arrays, rows, ArtifactFingerprint.ofBytes(hash));
    }
}
