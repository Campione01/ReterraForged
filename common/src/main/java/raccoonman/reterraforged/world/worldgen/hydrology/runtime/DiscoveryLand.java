package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/**
 * A mixed cell asks for every raw LAND bit. Its witnesses also walk into the cells next to it.
 * Only these bits can be reused, never a witness, a refusal or an ownership decision.
 */
final class DiscoveryLand implements TerrainSurfaceSampler {
    private static final int SIDE = CanonicalLandmassResolver.CONNECTION_SPACING, AREA = SIDE * SIDE;
    private static final int PAGES = 8;
    private static final byte LAND = 1, SEA = 2;

    /** One idle batch per source. A concurrent caller owns its scratch until it gives it back. */
    static final class Pool {
        private final AtomicReference<DiscoveryLand> idle = new AtomicReference<>();

        @Nullable DiscoveryLand take(TerrainSurfaceSampler sampler) {
            var raw = sampler instanceof CanonicalLandmassResolver.CheckedTerrain checked ? checked.terrain() : sampler;
            if (!(raw instanceof HeightmapSampler source)
                    || !(InlandTerrainBounds.oceanFor(source.heightmap()) instanceof InlandTerrainBounds)) return null;
            DiscoveryLand land = this.idle.getAndSet(null);
            if (land == null) land = new DiscoveryLand(source.heightmap());
            land.scalar = sampler;
            return land;
        }

        void release(DiscoveryLand land) {
            land.scalar = null;
            land.batch.reset();
            this.idle.compareAndSet(null, land);
        }
    }

    // Within the scope's last MiB: one TerrainBatch, 256 cells and under 24 KiB of coordinates, flags and page keys.
    private final TerrainBatch batch;
    private final Cell[] cells = new Cell[AREA];
    private final float[] xs = new float[AREA], zs = new float[AREA];
    private final int[] slots = new int[AREA];
    private final boolean[] dry = new boolean[AREA];
    private final long[] keys = new long[PAGES * PAGES];
    private final byte[] flags = new byte[PAGES * PAGES * AREA];
    private TerrainSurfaceSampler scalar;

    private DiscoveryLand(Heightmap map) {
        this.batch = map.terrainBatch(AREA);
        Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
        Arrays.fill(this.keys, Long.MIN_VALUE); // No block coordinate divided by SIDE can be Integer.MIN_VALUE.
    }

    private int page(int x, int z) {
        int cx = Math.floorDiv(x, SIDE), cz = Math.floorDiv(z, SIDE);
        int p = (cz & (PAGES - 1)) * PAGES + (cx & (PAGES - 1));
        long key = HydrologyDomainDescriptor.pack(cx, cz);
        if (this.keys[p] != key) {
            Arrays.fill(this.flags, p * AREA, (p + 1) * AREA, (byte) 0);
            this.keys[p] = key;
        }
        return p * AREA;
    }

    /** Aligned origin. Checkpoint each missing lane as in FloodSamples. Commit only the completed batch. */
    void fill(int left, int top, Runnable check) {
        int first = page(left, top), n = 0;
        Runnable checkpoint = this.scalar instanceof CanonicalLandmassResolver.CheckedTerrain c ? c.beforeSample() : null;
        for (int i = 0; i < AREA; i++) {
            if (this.flags[first + i] != 0) continue;
            check.run();
            if (checkpoint != null) checkpoint.run();
            this.cells[n].reset();
            this.xs[n] = left + i % SIDE;
            this.zs[n] = top + i / SIDE;
            this.slots[n++] = first + i;
        }
        if (n == 0) return;
        this.batch.ownership(this.cells, this.xs, this.zs, n, this.dry);
        for (int i = 0; i < n; i++) this.flags[this.slots[i]] = this.dry[i] ? LAND : SEA;
    }

    /** Only Sample.land() is meaningful. Never pass this to a topology flood or the height memo. */
    @Override public void sample(int x, int z, Sample out) {
        int slot = page(x, z) + (z & (SIDE - 1)) * SIDE + (x & (SIDE - 1));
        byte bit = this.flags[slot];
        if (bit == 0) {
            this.scalar.sample(x, z, out);
            this.flags[slot] = bit = out.land() ? LAND : SEA;
        }
        float land = bit == LAND ? 1 : 0;
        out.set(land, land, 0.5F, 0.5F, 0, 0);
    }
}
