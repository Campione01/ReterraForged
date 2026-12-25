package raccoonman.reterraforged.world.worldgen.biome;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

/** FTF 90555745 clearance, measured against the local, post-hydrology terrain rather than clamped compatibility depth. */
final class UndergroundBiomeSurfaceProtection {
    private static final int SHELL = 2 * QuartPos.SIZE + 16;
    private static final int VERTICAL_OFFSET = 5;
    private static final int TRANSITION = 24;
    private final GeneratorContext context;
    private final CellSampler height;

    UndergroundBiomeSurfaceProtection(GeneratorContext context) {
        this.context = context;
        this.height = new CellSampler(() -> context.lookup, CellSampler.Field.HEIGHT);
    }

    int minimumSurfaceY(int x, int z) {
        // A 4x4 quart always fits in one chunk. Never request a tile or extra cold terrain columns
        // for spawn/structure queries; reuse the height sample already read by the noise router.
        Tile tile = this.context.cache == null || StrongholdRingLookup.placing() ? null
            : this.context.cache.provideAtChunkIfPresent(x >> 4, z >> 4);
        float value;
        if (tile == null) {
            value = (float) this.height.compute(new DensityFunction.SinglePointContext(x, 0, z));
        } else {
            int endX = x + QuartPos.SIZE - 1, endZ = z + QuartPos.SIZE - 1;
            value = Math.min(Math.min(tile.lookup(x, z).height, tile.lookup(endX, z).height),
                Math.min(tile.lookup(x, endZ).height, tile.lookup(endX, endZ).height));
        }
        // Levels.worldHeight is the terrain scaler (capped at 256), not the build limit.
        return Math.min(this.context.preset.world().properties.worldHeight - 1, this.context.levels.scale(value));
    }

    static float coverageFactor(int clearance) {
        return Math.clamp((clearance - SHELL - VERTICAL_OFFSET) / (float) TRANSITION, 0F, 1F);
    }
}
