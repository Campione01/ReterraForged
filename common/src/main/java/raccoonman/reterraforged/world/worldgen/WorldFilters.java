package raccoonman.reterraforged.world.worldgen;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.BeachDetect;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Filterable;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.NoiseCorrection;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Steepness;

/** Height-changing filters live in Heightmap's shared absolute-coordinate terrain field. */
public class WorldFilters {
    private final Steepness steepness;
    private final BeachDetect beach;
    private final NoiseCorrection corrections;
    private final FilterSettings settings;

    public WorldFilters(GeneratorContext context) {
        this.settings = context.preset.filters();
        this.beach = BeachDetect.make(context);
        this.steepness = Steepness.make(1, 10.0F, context.levels);
        this.corrections = new NoiseCorrection(context.levels);
    }

    public FilterSettings getSettings() {
        return this.settings;
    }

    public void close() {
    }

    public void apply(Tile tile, boolean optionalFilters) {
        this.apply(tile, optionalFilters, null);
    }

    public void apply(Tile tile, boolean optionalFilters, Runnable finishTerrain) {
        if (finishTerrain != null) finishTerrain.run();
        this.applyRequiredFilters(tile);
        if (optionalFilters) this.applyCorrections(tile);
    }

    // Steepness and beach run again after a fluvial overlay changes heights.
    public void reapplyRequiredFilters(Tile tile) {
        this.applyRequiredFilters(tile);
    }

    private void applyRequiredFilters(Filterable map) {
        this.steepness.apply(map, 0, 0, 1);
        this.beach.apply(map, 0, 0, 1);
    }

    public void applyCorrections(Filterable map, int seedX, int seedZ) {
        this.corrections.apply(map, seedX, seedZ, 1);
    }

    private void applyCorrections(Filterable map) {
        this.applyCorrections(map, 0, 0);
    }
}
