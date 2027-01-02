package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicReferenceArray;

/** A fill owns one row of windows. The tile owns its own row and all the choices until every fill has settled. */
public final class TileWork {
    private static final int MAX_TILES = 4;
    // Room for the choices, stations and dry edges of a tile full of rivers. A tile over it builds its buffers anew.
    static final long TILE_BYTES = 6L << 20;
    private static final long FILL_BYTES = 256L << 10;

    /** One world. An empty slot never waits for another tile to finish. */
    public static final class Pool {
        private final AtomicReferenceArray<Buffers> tiles, fills;

        public Pool(int workers) {
            tiles = new AtomicReferenceArray<>(Math.min(workers, MAX_TILES));
            fills = new AtomicReferenceArray<>(workers);
        }

        public TileWork tile(int side) {
            return new TileWork(this, tiles, side);
        }

        /** Close each slot permanently. A return wins before the store and is cleared, or loses its CAS. */
        public void retire() {
            var closed = new Buffers(-1); // Of no side that anybody asks for.
            for (int i = 0; i < tiles.length(); i++) tiles.set(i, closed);
            for (int i = 0; i < fills.length(); i++) fills.set(i, closed);
        }

        public long idleBytes() {
            return idleBytes(tiles) + idleBytes(fills);
        }

        private static long idleBytes(AtomicReferenceArray<Buffers> slots) {
            long bytes = 0;
            for (int i = 0; i < slots.length(); i++) {
                Buffers idle = slots.get(i);
                if (idle != null) bytes += idle.bytes;
            }
            return bytes;
        }
    }

    // No reference to a cell, lease, island or raster page. Window keys are reader identity tokens.
    private static final class Buffers {
        final int side;
        final TileChannels channels;
        BlockSample sample;
        volatile long bytes;

        Buffers(int side) {
            this.side = side;
            channels = side <= 0 ? null : new TileChannels(side * side);
        }
    }

    private final Pool pool;
    private final AtomicReferenceArray<Buffers> slots;
    private Buffers buffers;
    private BlockSample sample;

    private TileWork(Pool pool, AtomicReferenceArray<Buffers> slots, int side) {
        this.pool = pool;
        this.slots = slots;
        for (int i = 0; i < slots.length(); i++) {
            Buffers idle = slots.get(i);
            if (idle != null && idle.side == side && slots.compareAndSet(i, idle, null)) {
                buffers = idle;
                return;
            }
        }
        buffers = new Buffers(side);
    }

    public TileWork fill() { return new TileWork(pool, pool.fills, 0); }
    public TileChannels channels() { return buffers.channels; }

    public BlockSample scratch() {
        // A resident search can ask one view for several independent scratches.
        sample = buffers.sample;
        if (sample == null) sample = new BlockSample();
        buffers.sample = null;
        return sample;
    }

    public void finish() {
        Buffers idle = buffers;
        if (idle == null) return;
        buffers = null;
        if (sample != null) {
            idle.sample = sample;
            sample = null;
        }
        long bytes = 64;
        if (idle.sample != null) bytes += idle.sample.recycle();
        if (idle.channels != null) {
            idle.channels.reset();
            bytes += idle.channels.bytes();
        }
        if (bytes > (idle.channels == null ? FILL_BYTES : TILE_BYTES)) return;
        idle.bytes = bytes;
        for (int i = 0; i < slots.length(); i++) {
            if (slots.compareAndSet(i, null, idle)) return;
        }
    }
}
