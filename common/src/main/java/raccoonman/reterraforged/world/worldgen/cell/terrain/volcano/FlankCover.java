package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain.Surface;

/** The winning dry column, with the weights and thickness of the ground calculation. */
final class FlankCover {
    private FlankCover() {}

    static ConeTerrain at(ConeTerrain.Palette palette, Flank grid, int i, float a, float b,
            float dx, float dz, float rise, float change, float lava) {
        float age = grid.weathering(i, a, b);
        // Only a net deposit without exposed lava can be a fan or scree.
        int mark = change > 0 && lava <= 0 ? grid.deposit(i, a, b) : 0;
        return switch (Flank.ground(mark, change, lava)) {
            case FAN -> palette.at(rise, age, change, Surface.FAN);
            case SCREE -> palette.at(rise, age, change, Surface.SCREE);
            case ROCK -> palette.at(rise, age, change, Surface.ROCK);
            case ASH -> palette.at(rise, age, change, Surface.ASH);
            case LAVA -> flow(palette, grid, i, a, b, dx, dz, rise, change, lava, age);
        };
    }

    private static ConeTerrain flow(ConeTerrain.Palette palette, Flank grid, int i, float a, float b,
            float dx, float dz, float rise, float change, float lava, float age) {
        float inward = (grid.recent(i, a, b) - .4F) * grid.step();
        if (inward < -2) return palette.cooled(rise, age, change, lava);

        // The gradient across the four bracketing nodes is normal to the cooled margin.
        // Either weathering or the edge of the last eruption can expose the older bed.
        int side = grid.side(), j = i + side + 1;
        float[] rock = grid.rock();
        float nw = rock[j], ne = rock[j + 1], sw = rock[j + side], se = rock[j + side + 1];
        float nx = (1 - b) * (ne - nw) + b * (se - sw);
        float nz = (1 - a) * (sw - nw) + a * (se - ne);
        float fall = Math.max(.1F, (float) Math.sqrt(nx * nx + nz * nz));
        float inside = Math.min(inward, (lava - .55F) * grid.step() / fall);
        return palette.tongue(rise, age, change, lava, inside, grid.vent().x() + Math.round(dx),
            grid.vent().z() + Math.round(dz), dx, dz, nx, nz);
    }
}
