package raccoonman.reterraforged.world.worldgen.feature;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Fragments of the cooled skin. Slabs roll independently of the coarse eruption grid. */
final class FlowSlabs {
    private FlowSlabs() {}

    static BlockState cap(ConeTerrain cone, int x, int z, float rise) {
        int seed = cone.seed() + 157;
        int grit = NoiseUtil.hash2D(seed, x, z);
        if (cone.surface() == Surface.MARGIN) {
            double clay = ValueNoise.at(seed + 1, x * .35, z * .35) + ((grit & 255) - 128) * .002;
            return (clay > .53 ? Blocks.COARSE_DIRT : clay > .24 ? Blocks.GRAVEL : Blocks.TUFF).defaultBlockState();
        }
        boolean lip = cone.surface() == Surface.LEVEE;
        if ((grit & 31) == 0 && rise > .44F) {
            return ((grit & 256) == 0 ? Blocks.COBBLED_DEEPSLATE : Blocks.GRAVEL).defaultBlockState();
        }
        if ((grit & 127) == 1 || ((grit & 31) != 2 && slab(cone, x, z, lip, grit))) {
            return Blocks.BLACKSTONE.defaultBlockState();
        }
        double smooth = ValueNoise.at(seed + 2, (x + .31 * z) / 4, (z - .31 * x) / 4);
        return (smooth + (grit & 15) * .01 < .37 ? Blocks.SMOOTH_BASALT : Blocks.BASALT).defaultBlockState();
    }

    // The furthest corner is less than 15 blocks from the centre, which sits at least
    // one block inside a square of 14. A second neighbour cannot reach this block.
    private static boolean slab(ConeTerrain cone, int x, int z, boolean lip, int grit) {
        int cx = Math.floorDiv(x, 14), cz = Math.floorDiv(z, 14);
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                int hash = NoiseUtil.hash2D(cone.seed() + 158, i, j);
                float dx = x - (i * 14 + 1) - (hash & 255) * (12F / 256);
                float dz = z - (j * 14 + 1) - ((hash >>> 8) & 255) * (12F / 256);
                float length = 2.5F + ((hash >>> 16) & 255) * (lip ? .045F : .038F);
                float along = dx * cone.east() + dz * cone.south();
                if (Math.abs(along) >= length) continue;
                float across = dz * cone.east() - dx * cone.south() + along * (((hash >> 28) - 3.5F) * .036F);
                float width = (lip ? 1.42F : .83F) + ((hash >>> 24) & 15) * .076F;
                float edge = width - .42F * Math.abs(along) / length + ((grit >>> 8 & 255) - 128) * .003F;
                if (Math.abs(across) < edge) return true;
            }
        }
        return false;
    }
}
