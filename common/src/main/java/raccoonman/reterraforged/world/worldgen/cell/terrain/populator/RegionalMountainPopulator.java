package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import java.util.Objects;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Selects a reproducible mountain profile per terrain region and blends it at region edges. */
public final class RegionalMountainPopulator implements CellPopulator {
    private final CellPopulator[] variants;
    private final CellPopulator edgeReference;
    private final float maxHeight;

    public RegionalMountainPopulator(CellPopulator[] variants, CellPopulator edgeReference) {
        this(variants, edgeReference, Float.POSITIVE_INFINITY);
    }

    /**
     * Creates a regional mountain selector whose normalized height cannot exceed the world's upper terrain bound.
     * The two-argument constructor remains unbounded for small, isolated populator tests and legacy callers.
     */
    public RegionalMountainPopulator(CellPopulator[] variants, CellPopulator edgeReference, float maxHeight) {
        if (variants == null || variants.length == 0) {
            throw new IllegalArgumentException("At least one mountain variant is required");
        }
        this.variants = variants.clone();
        for (CellPopulator variant : this.variants) {
            Objects.requireNonNull(variant, "mountain variant");
        }
        this.edgeReference = Objects.requireNonNull(edgeReference, "edge reference");
        if (Float.isNaN(maxHeight) || maxHeight < 0.0F) {
            throw new IllegalArgumentException("maxHeight must be non-negative");
        }
        this.maxHeight = maxHeight;
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        CellPopulator selected = this.variants[index(cell.terrainRegionId, this.variants.length)];
        float alpha = NoiseUtil.clamp(cell.terrainRegionEdge, 0.0F, 1.0F);
        if (alpha >= 1.0F) {
            selected.apply(cell, x, z);
            this.clampHeight(cell);
            return;
        }
        if (alpha <= 0.0F) {
            this.edgeReference.apply(cell, x, z);
            this.clampHeight(cell);
            return;
        }

        this.edgeReference.apply(cell, x, z);
        this.clampHeight(cell);
        float edgeHeight = cell.height;
        float edgeErosion = cell.erosion;
        float edgeWeirdness = cell.weirdness;
        selected.apply(cell, x, z);
        this.clampHeight(cell);
        cell.height = NoiseUtil.lerp(edgeHeight, cell.height, alpha);
        cell.erosion = NoiseUtil.lerp(edgeErosion, cell.erosion, alpha);
        cell.weirdness = NoiseUtil.lerp(edgeWeirdness, cell.weirdness, alpha);
        this.clampHeight(cell);
    }

    private void clampHeight(Cell cell) {
        cell.height = NoiseUtil.clamp(cell.height, 0.0F, this.maxHeight);
    }

    public static TerrainSettings.Terrain profile(
            TerrainSettings.Terrain center, float spread) {
        return new TerrainSettings.Terrain(center.weight,
            center.baseScale * (1.0F + 0.15F * spread), center.verticalScale * (1.0F + 0.20F * spread),
            center.horizontalScale * (1.0F - 0.35F * spread));
    }

    /** The terrain mosaic already blends its edges via RegionLerper or RegionCrossFade. */
    public record Region(TerrainPopulator low, TerrainPopulator center, TerrainPopulator high)
            implements CellPopulator, WeightedPopulator {
        @Override
        public float weight() {
            return this.center.weight();
        }

        @Override
        public void apply(Cell cell, float x, float z) {
            TerrainPopulator profile = switch (index(cell.terrainRegionId, 3)) {
                case 0 -> this.low;
                case 1 -> this.center;
                default -> this.high;
            };
            profile.apply(cell, x, z);
        }
    }

    static int index(float regionId, int variantCount) {
        if (variantCount < 1) {
            throw new IllegalArgumentException("variantCount must be positive");
        }
        int bits = Float.floatToIntBits(regionId);
        bits = ((bits >>> 16) ^ bits) * 0x45d9f3b;
        bits = ((bits >>> 16) ^ bits) * 0x45d9f3b;
        bits = (bits >>> 16) ^ bits;
        return (bits & 0x7fffffff) % variantCount;
    }
}
