package raccoonman.reterraforged.world.worldgen;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.util.Seed;

public class GeneratorContext {
    private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
    public Seed seed;
    public Levels levels;
    public Preset preset;
    public HolderGetter<Noise> noiseLookup;
    public TileGenerator generator;
    @Nullable
    public TileCache cache;
    public WorldLookup lookup;
    /** Exact world seed for identity matching; terrain's legacy noise seed remains the low 32 bits. */
    final long worldSeed;
    
    // The constructor and factories without an overlay parameter generate with the overlay a server level of this process registered
    // for an equal preset and seed (FluvialOverlayRegistry), so add-ons get the world's REALISTIC terrain unchanged; with REALISTIC off
    // they never look. The overloads with the parameter use exactly what they are given: null there means no overlay.
    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache) {
        this(preset, noiseLookup, (long) seed, tileSize, tileBorder, batchCount, cache, registered(preset, seed), false);
    }

    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache, @Nullable FluvialOverlay overlay) {
        this(preset, noiseLookup, (long) seed, tileSize, tileBorder, batchCount, cache, overlay, false);
    }

    /** Creates a context whose overlay identity is matched against the complete Minecraft world seed. */
    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache) {
        this(preset, noiseLookup, worldSeed, tileSize, tileBorder, batchCount, cache, registered(preset, worldSeed), false);
    }

    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache, @Nullable FluvialOverlay overlay) {
        this(preset, noiseLookup, worldSeed, tileSize, tileBorder, batchCount, cache, overlay, false);
    }

    private GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache,
            @Nullable FluvialOverlay overlay, boolean farView) {
        this.preset = preset;
        this.noiseLookup = noiseLookup;
        this.worldSeed = worldSeed;
        // Terrain and region streams use the low word. Phacelle and hydrology use worldSeed separately.
        this.seed = new Seed((int) worldSeed);
        this.levels = new Levels(preset.world().properties.terrainScaler(), preset.world().properties.seaLevel);
        this.generator = new TileGenerator(Heightmap.make(this), new WorldFilters(this), tileSize, tileBorder, batchCount, overlay, farView);
        this.cache = cache;
        this.lookup = new WorldLookup(this);
    }

    /** The exact world seed supplied by Minecraft, before legacy terrain-noise truncation. */
    public long worldSeed() {
        return this.worldSeed;
    }

    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue) {
        return makeCached(preset, noiseLookup, seed, tileSize, batchCount, queue, registered(preset, seed));
    }

    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
        return makeCached(preset, noiseLookup, (long) seed, tileSize, batchCount, queue, overlay, false);
    }

    /** Matches registered REALISTIC overlays by the full world seed. */
    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int batchCount, boolean queue) {
        return makeCached(preset, noiseLookup, worldSeed, tileSize, batchCount, queue, registered(preset, worldSeed), false);
    }

    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
        return makeCached(preset, noiseLookup, worldSeed, tileSize, batchCount, queue, overlay, false);
    }

    private static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int batchCount, boolean queue,
            @Nullable FluvialOverlay overlay, boolean farView) {
        int tileBorder = Math.max(1, (Erosion.requiredRadius(preset.filters()) + 15) / 16);
        GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed, tileSize, tileBorder, batchCount, null, overlay, farView);
        try {
            ctx.cache = new TileCache(tileSize, queue, ctx.generator);
            ctx.lookup = new WorldLookup(ctx);
            return ctx;
        } catch (RuntimeException | Error failure) {
            closeQuietly(ctx);
            throw failure;
        }
    }
    
    public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount) {
        return makeUncached(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, registered(preset, seed));
    }

    public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount, @Nullable FluvialOverlay overlay) {
        return new GeneratorContext(preset, noiseLookup, (long) seed, tileSize, tileBorder, batchCount, null, overlay);
    }

    /** Matches registered REALISTIC overlays by the full world seed. */
    public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int tileBorder, int batchCount) {
        return makeUncached(preset, noiseLookup, worldSeed, tileSize, tileBorder, batchCount, registered(preset, worldSeed));
    }

    public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int tileBorder, int batchCount, @Nullable FluvialOverlay overlay) {
        return new GeneratorContext(preset, noiseLookup, worldSeed, tileSize, tileBorder, batchCount, null, overlay);
    }

    // Prediction uses the background pool and can abandon an interrupted REALISTIC terrain query.
    public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue) {
        return makeBackground(preset, noiseLookup, seed, tileSize, batchCount, queue, registered(preset, seed));
    }

    public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
        GeneratorContext ctx = makeCached(preset, noiseLookup, (long) seed, tileSize, batchCount, queue, overlay, true);
        ctx.generator.setExecutor(ThreadPools.BACKGROUND);
        return ctx;
    }

    /** Matches registered REALISTIC overlays by the full world seed. */
    public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int batchCount, boolean queue) {
        return makeBackground(preset, noiseLookup, worldSeed, tileSize, batchCount, queue, registered(preset, worldSeed));
    }

    public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, long worldSeed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
        GeneratorContext ctx = makeCached(preset, noiseLookup, worldSeed, tileSize, batchCount, queue, overlay, true);
        ctx.generator.setExecutor(ThreadPools.BACKGROUND);
        return ctx;
    }

    // The legacy int API keeps its established low-32-bit overlay lookup. New world paths use the exact-long overload.
    @Nullable
    private static FluvialOverlay registered(Preset preset, int seed) {
        return preset.rivers().hydrologyMode == HydrologyMode.REALISTIC ? FluvialOverlayRegistry.global().lookup(preset, seed) : null;
    }

    @Nullable
    private static FluvialOverlay registered(Preset preset, long worldSeed) {
        return preset.rivers().hydrologyMode == HydrologyMode.REALISTIC ? FluvialOverlayRegistry.global().lookup(preset, worldSeed) : null;
    }

    // The REALISTIC overlay this context generates with; null when REALISTIC is off.
    @Nullable
    public FluvialOverlay fluvialOverlay() {
    	return this.generator.getFluvialOverlay();
    }

    // Ends the cache polls and frees the tiles, river maps and erosion tables, and lets the fluvial overlay drop its caches.
    // The context keeps answering lookups afterwards:
    // it then keeps nothing for good, and callers that ask for one tile again and again share one tile.
    public void close() {
    	try {
    		TileCache cache = this.cache;
    		if(cache != null) {
    			cache.close();
    		}
    	} finally {
    		this.generator.close();
    	}
    }

    // For a level that is closing: a context that cannot be released must not stop the server from closing its other levels.
    public static void closeQuietly(@Nullable GeneratorContext context) {
    	if(context == null) {
    		return;
    	}
    	try {
    		context.close();
    	} catch (Throwable failure) {
    		LOGGER.error("Could not release a generator context; its caches are left to the garbage collector", failure);
    	}
    }
}
