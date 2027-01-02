package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;

public final class VolcanoSettings {
    private VolcanoSettings() {}

    public static VolcanoField create(GeneratorContext ctx, Continent continent, @Nullable RegionalPipes pipes,
                                      CellPopulator substrate) {
        var preset = ctx.preset;
        var world = preset.world();
        var settings = preset.terrain().stratovolcano;
        float r = Math.clamp(world.continent.continentScale * .64f, 800f, 3200f) * settings.footprintScale;
        var shape = new VolcanoField.Shape(r, settings.heightScale, settings.chance, settings.oceanicChance,
            settings.activeCraterChance, settings.radialErosion, settings.parasiticCones, settings.remnantRangeChance,
            preset.subOctaveDetailEnabled());
        return new VolcanoField(ctx.seed.root() + 91357, shape, WorldHeight.ground(world.properties),
            ctx.levels, world.controlPoints, continent, pipes, substrate);
    }
}
