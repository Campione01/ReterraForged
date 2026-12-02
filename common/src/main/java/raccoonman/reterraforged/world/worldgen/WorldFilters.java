package raccoonman.reterraforged.world.worldgen;

import java.util.function.IntFunction;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.BeachDetect;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Filterable;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.NoiseCorrection;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Smoothing;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Steepness;

public class WorldFilters {
    private Smoothing smoothing;
    private Steepness steepness;
    private BeachDetect beach;
    private NoiseCorrection corrections;
    private FilterSettings settings;
    private WorldErosion<Erosion> erosion;
    private final float erosionStart;
    private int erosionIterations;
    private int smoothingIterations;
    
    public WorldFilters(GeneratorContext context) {
        IntFunction<Erosion> factory = Erosion.factory(context);
        this.settings = context.preset.filters();
        this.beach = BeachDetect.make(context);
        this.smoothing = Smoothing.make(context.preset.filters().smoothing, context.levels);
        this.steepness = Steepness.make(1, 10.0F, context.levels);
        this.corrections = new NoiseCorrection(context.levels);
        this.erosion = new WorldErosion<>(factory, (e, size) -> e.getSize() == size);
        this.erosionStart = context.levels.ground;
        this.erosionIterations = context.preset.filters().erosion.dropletsPerChunk;
        this.smoothingIterations = context.preset.filters().smoothing.iterations;
    }
    
    public FilterSettings getSettings() {
        return this.settings;
    }
    
    // Drops the erosion tables; a later tile rebuilds them.
    public void close() {
        this.erosion.clear();
    }
    
    public void apply(Tile tile, boolean optionalFilters) {
        this.apply(tile, optionalFilters, null);
    }

    public void apply(Tile tile, boolean optionalFilters, Runnable finishTerrain) {
        int regionX = tile.getX();
        int regionZ = tile.getZ();
        
        if (optionalFilters) {
            this.applyOptionalFilters(tile, regionX, regionZ);
        }
        if (finishTerrain != null) {
            finishTerrain.run();
        }
        this.applyRequiredFilters(tile, regionX, regionZ);
        if(optionalFilters) {
        	this.applyCorrections(tile, regionX, regionZ);
        }
    }
    
    // Steepness and beach again, after a fluvial overlay changed heights. Both are functions of the heights, so cells whose
    // neighbourhood did not change come out as before.
    public void reapplyRequiredFilters(Tile tile) {
        this.applyRequiredFilters(tile, tile.getX(), tile.getZ());
    }

    private void applyRequiredFilters(Filterable map, int seedX, int seedZ) {
        this.steepness.apply(map, seedX, seedZ, 1);
        this.beach.apply(map, seedX, seedZ, 1);
    }
    
    private void applyOptionalFilters(Tile map, int seedX, int seedZ) {
        if (this.erosionIterations > 0 && this.canErode(map)) {
            Erosion erosion = this.erosion.get(map.getBlockSize().total());
            erosion.apply(map, seedX, seedZ, this.erosionIterations);
        }
        this.smoothing.apply(map, seedX, seedZ, this.smoothingIterations);
    }

    private boolean canErode(Tile map) {
        // Erosion's height modifier is zero for both erosion and deposition below ground.
        for (Cell cell : map.getBacking()) {
            if (!(cell.height < this.erosionStart)) return true;
        }
        return false;
    }
    
    public void applyCorrections(Filterable map, int seedX, int seedZ) {
        this.corrections.apply(map, seedX, seedZ, 1);
    }
}
