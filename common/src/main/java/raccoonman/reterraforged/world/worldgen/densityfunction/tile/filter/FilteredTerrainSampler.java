package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** Deterministic block-spaced Phacelle and smoothing field, cached by absolute tile key. */
public final class FilteredTerrainSampler {
    private static final int OUTPUT_TILE_SIZE = 32;
    /** Holds a 4,096-block scan row sampled every 8 blocks. */
    public static final int MAX_CACHED_TILES = 128;

    @FunctionalInterface
    public interface RawSampler {
        void sample(Cell cell, float x, float z);
    }

    private final FilterSettings settings;
    private final Levels levels;
    private final RawSampler rawSampler;
    private final int seed;
    private final int radius;
    private final int paddedSize;
    private final int pointSize;
    private final ThreadLocal<Workspace> workspaces;
    private final ThreadLocal<Workspace> pointWorkspaces;
    private final ThreadLocal<Cell[]> fractionalCorners = ThreadLocal.withInitial(() -> {
        Cell[] cells = new Cell[4];
        for (int i = 0; i < cells.length; ++i) cells[i] = new Cell();
        return cells;
    });
    private final Map<Long, CompletableFuture<Cell[]>> cache = new LinkedHashMap<>(16, 0.75F, true);

    public FilteredTerrainSampler(FilterSettings settings, Levels levels, long seed, RawSampler rawSampler) {
        this.settings = settings.copy();
        this.levels = levels;
        this.rawSampler = rawSampler;
        this.seed = Seed.toInt(seed);
        this.radius = Math.max(5, Erosion.requiredRadius(this.settings));
        this.paddedSize = OUTPUT_TILE_SIZE + 2 * this.radius;
        this.pointSize = 2 * this.radius + 1;
        this.workspaces = ThreadLocal.withInitial(() -> new Workspace(this.paddedSize));
        this.pointWorkspaces = ThreadLocal.withInitial(() -> new Workspace(this.pointSize));
    }

    public int requiredRadius() { return this.radius; }

    public int cachedTiles() {
        synchronized (this.cache) { return this.cache.size(); }
    }

    public void close() {
        synchronized (this.cache) { this.cache.clear(); }
    }

    public void apply(Cell output, float x, float z) {
        int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z);
        if (x == blockX && z == blockZ) {
            output.copyFrom(this.cell(blockX, blockZ));
            return;
        }
        this.rawSampler.sample(output, x, z);
        Cell a = this.cell(blockX, blockZ);
        Cell b = this.cell(blockX + 1, blockZ);
        Cell c = this.cell(blockX, blockZ + 1);
        Cell d = this.cell(blockX + 1, blockZ + 1);
        float fx = x - blockX, fz = z - blockZ;
        output.height = bilerp(a.height, b.height, c.height, d.height, fx, fz);
        output.heightErosion = bilerp(a.heightErosion, b.heightErosion, c.heightErosion, d.heightErosion, fx, fz);
        output.sediment = bilerp(a.sediment, b.sediment, c.sediment, d.sediment, fx, fz);
    }

    /** Computes a zoomed sample from its exact dependency halo, without building unused output tiles. */
    public void applySparse(Cell output, float x, float z) {
        int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z);
        if (x != blockX || z != blockZ) {
            this.rawSampler.sample(output, x, z);
            Cell[] corners = this.fractionalCorners.get();
            this.applySparse(corners[0], blockX, blockZ);
            this.applySparse(corners[1], blockX + 1, blockZ);
            this.applySparse(corners[2], blockX, blockZ + 1);
            this.applySparse(corners[3], blockX + 1, blockZ + 1);
            float fx = x - blockX, fz = z - blockZ;
            output.height = bilerp(corners[0].height, corners[1].height, corners[2].height, corners[3].height, fx, fz);
            output.heightErosion = bilerp(corners[0].heightErosion, corners[1].heightErosion, corners[2].heightErosion, corners[3].heightErosion, fx, fz);
            output.sediment = bilerp(corners[0].sediment, corners[1].sediment, corners[2].sediment, corners[3].sediment, fx, fz);
            return;
        }
        Workspace workspace = this.pointWorkspaces.get();
        int originX = blockX - this.radius;
        int originZ = blockZ - this.radius;
        workspace.originX = originX;
        workspace.originZ = originZ;
        for (int dz = 0; dz < this.pointSize; ++dz) {
            for (int dx = 0; dx < this.pointSize; ++dx) {
                Cell cell = workspace.cells[dz * this.pointSize + dx].reset();
                this.rawSampler.sample(cell, originX + dx, originZ + dz);
            }
        }
        if (workspace.erosion == null) {
            workspace.erosion = new Erosion(this.seed + 12768, this.pointSize,
                Modifier.range(this.levels.ground, this.levels.ground(15)), this.levels, this.settings.erosion);
        }
        int smoothingRadius = NoiseUtil.round(this.settings.smoothing.smoothingRadius + 0.5F);
        int smoothingMargin = smoothingRadius * this.settings.smoothing.iterations;
        workspace.erosion.applyForTarget(workspace, originX, originZ, this.radius, this.radius, smoothingMargin);
        Smoothing.make(this.settings.smoothing, this.levels).applyForTarget(
            workspace, this.radius, this.radius, this.settings.smoothing.iterations);
        output.copyFrom(workspace.cells[this.radius * this.pointSize + this.radius]);
    }

    private Cell cell(int x, int z) {
        int tileX = Math.floorDiv(x, OUTPUT_TILE_SIZE), tileZ = Math.floorDiv(z, OUTPUT_TILE_SIZE);
        long key = (long) tileX << 32 | (tileZ & 0xffffffffL);
        CompletableFuture<Cell[]> future;
        boolean creator = false;
        synchronized (this.cache) {
            future = this.cache.get(key);
            if (future == null) {
                future = new CompletableFuture<>();
                this.cache.put(key, future);
                creator = true;
            }
        }
        if (creator) {
            try {
                future.complete(this.build(tileX, tileZ));
            } catch (RuntimeException | Error failure) {
                future.completeExceptionally(failure);
                synchronized (this.cache) { this.cache.remove(key, future); }
                throw failure;
            } finally {
                this.trimCache();
            }
        }
        Cell[] values = future.join();
        return values[Math.floorMod(z, OUTPUT_TILE_SIZE) * OUTPUT_TILE_SIZE + Math.floorMod(x, OUTPUT_TILE_SIZE)];
    }

    private void trimCache() {
        synchronized (this.cache) {
            while (this.cache.size() > MAX_CACHED_TILES) {
                boolean removed = false;
                for (Iterator<Map.Entry<Long, CompletableFuture<Cell[]>>> iterator = this.cache.entrySet().iterator(); iterator.hasNext();) {
                    if (iterator.next().getValue().isDone()) {
                        iterator.remove();
                        removed = true;
                        break;
                    }
                }
                if (!removed) return;
            }
        }
    }

    private Cell[] build(int tileX, int tileZ) {
        Workspace workspace = this.workspaces.get();
        int originX = tileX * OUTPUT_TILE_SIZE - this.radius;
        int originZ = tileZ * OUTPUT_TILE_SIZE - this.radius;
        workspace.originX = originX;
        workspace.originZ = originZ;
        for (int z = 0; z < this.paddedSize; ++z) {
            for (int x = 0; x < this.paddedSize; ++x) {
                Cell cell = workspace.cells[z * this.paddedSize + x].reset();
                this.rawSampler.sample(cell, originX + x, originZ + z);
            }
        }
        if (workspace.erosion == null) {
            workspace.erosion = new Erosion(this.seed + 12768, this.paddedSize,
                Modifier.range(this.levels.ground, this.levels.ground(15)), this.levels, this.settings.erosion);
        }
        workspace.erosion.apply(workspace, originX, originZ, 1);
        Smoothing.make(this.settings.smoothing, this.levels).apply(workspace, originX, originZ, this.settings.smoothing.iterations);

        Cell[] interior = new Cell[OUTPUT_TILE_SIZE * OUTPUT_TILE_SIZE];
        for (int z = 0; z < OUTPUT_TILE_SIZE; ++z) {
            for (int x = 0; x < OUTPUT_TILE_SIZE; ++x) {
                Cell copy = new Cell();
                copy.copyFrom(workspace.cells[(z + this.radius) * this.paddedSize + x + this.radius]);
                interior[z * OUTPUT_TILE_SIZE + x] = copy;
            }
        }
        return interior;
    }

    private static float bilerp(float a, float b, float c, float d, float x, float z) {
        float north = a + (b - a) * x, south = c + (d - c) * x;
        return north + (south - north) * z;
    }

    private static final class Workspace implements Filterable {
        private final Cell[] cells;
        private final Size blockSize;
        private int originX, originZ;
        private Erosion erosion;

        private Workspace(int size) {
            this.blockSize = Size.make(size, 0);
            this.cells = new Cell[size * size];
            for (int i = 0; i < this.cells.length; ++i) this.cells[i] = new Cell();
        }

        @Override public int getBlockX() { return this.originX; }
        @Override public int getBlockZ() { return this.originZ; }
        @Override public Size getBlockSize() { return this.blockSize; }
        @Override public Cell[] getBacking() { return this.cells; }
        @Override public Cell getCellRaw(int x, int z) {
            return x < 0 || z < 0 || x >= this.blockSize.total() || z >= this.blockSize.total()
                ? Cell.empty() : this.cells[z * this.blockSize.total() + x];
        }
    }
}
