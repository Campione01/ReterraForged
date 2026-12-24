package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkDirectory.BLOCK_BYTES;

/** A batch borrows the caller's workers. Only the coordinator advances the file and logical digest. */
final class ChunkedDeflateCodec extends OutputStream {
    static final int MAX_ENCODED = Math.toIntExact(RasterContainer.compressedBound(BLOCK_BYTES));
    private static final int MAX_SLOTS = 6;

    private static final class Slot {
        final byte[] raw = new byte[BLOCK_BYTES];
        final byte[] encoded = new byte[MAX_ENCODED];
        int length, compressed, crc;

        void compress() {
            var checksum = new CRC32C();
            checksum.update(raw, 0, length);
            crc = (int) checksum.getValue();
            var zlib = new Deflater(Deflater.BEST_SPEED);
            try {
                zlib.setInput(raw, 0, length);
                zlib.finish();
                compressed = zlib.deflate(encoded);
                if (!zlib.finished()) throw new IllegalStateException("Exceeded DEFLATE block bound");
            } finally {
                zlib.end();
            }
        }
    }

    private final DataOutputStream out;
    private final ArtifactLimits limits;
    private final HydrologyParallelism workers;
    private final BooleanSupplier cancelled;
    private final Slot[] slots;
    private final List<ChunkDirectory.Block> blocks = new ArrayList<>();
    private final MessageDigest logical = ArtifactFingerprint.sha256();
    private int used;
    private long position;
    private long offset = ChunkDirectory.PREFIX;

    ChunkedDeflateCodec(DataOutputStream out, ArtifactLimits limits, HydrologyParallelism workers,
                        BooleanSupplier cancelled) {
        this.out = out;
        this.limits = limits;
        this.workers = workers;
        this.cancelled = cancelled;
        this.slots = new Slot[Math.min(MAX_SLOTS, workers.workers())];
    }

    private Slot current() {
        if (slots[used] == null) slots[used] = new Slot();
        return slots[used];
    }

    @Override public void write(int b) throws IOException {
        var slot = current();
        slot.raw[slot.length++] = (byte) b;
        if (slot.length == BLOCK_BYTES) completeSlot();
    }

    @Override public void write(byte[] b, int off, int len) throws IOException {
        Objects.checkFromIndexSize(off, len, b.length);
        while (len > 0) {
            var slot = current();
            int n = Math.min(len, BLOCK_BYTES - slot.length);
            System.arraycopy(b, off, slot.raw, slot.length, n);
            off += n;
            len -= n;
            slot.length += n;
            if (slot.length == BLOCK_BYTES) completeSlot();
        }
    }

    private void completeSlot() throws IOException {
        used++;
        if (used == slots.length) drain();
    }

    private void drain() throws IOException {
        if (used == 0) return;
        workers.forEach(0, used, cancelled, (from, to) -> {
            for (int i = from; i < to; i++) slots[i].compress();
        });
        for (int i = 0; i < used; i++) {
            Slot slot = slots[i];
            long end = offset + slot.compressed;
            long tail = ChunkDirectory.FOOTER + (blocks.size() + 1L) * ChunkDirectory.ENTRY;
            if (end > limits.maximumEncodedBytes() - tail || position + slot.length > limits.maximumInflatedVectorBytes())
                throw new IOException("Chunked vectors exceed artifact limits");
            blocks.add(new ChunkDirectory.Block(position, offset, slot.length, slot.compressed, slot.crc));
            logical.update(slot.raw, 0, slot.length);
            out.write(slot.encoded, 0, slot.compressed);
            offset = end;
            position += slot.length;
            slot.length = 0;
        }
        used = 0;
    }

    void finish(int arrays, CompactFactsCodec.Section facts) throws IOException {
        if (slots[used] != null && slots[used].length > 0) used++;
        drain();
        if (position - arrays != facts.encodedBytes()) throw new IOException("Wrong compact stream length");
        var directory = new ChunkDirectory(blocks, position, arrays, facts.columns().index().size(),
            ArtifactFingerprint.ofBytes(logical.digest()));
        directory.writeTail(out);
    }
}
