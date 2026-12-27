package raccoonman.reterraforged.world.worldgen;

import java.util.concurrent.atomic.AtomicReference;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.FilterBorders;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PackedErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.feature.ScreeMaterials;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;
import raccoonman.reterraforged.world.worldgen.util.Seed;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

public class GeneratorContext {
    private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private final long worldSeed;
	@Nullable
	public volatile WorldGenTracker generationTracker;
    public Seed seed;
    public Levels levels;
    public Preset preset;
    public HolderGetter<Noise> noiseLookup;
    public TileGenerator generator;
    @Nullable
    public TileCache cache;
    public WorldLookup lookup;
    @Nullable
    private RockBeds rockBeds;
    @Nullable
    private ScreeMaterials screeMaterials;

    // The constructor and factories without an overlay parameter generate with the overlay a server level of this process registered
    // for an equal preset and seed (FluvialOverlayRegistry), so add-ons get the world's REALISTIC terrain unchanged; with REALISTIC off
    // they never look. The overloads with the parameter use exactly what they are given: null there means no overlay.
    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache) {
        this(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, cache, registered(preset, seed));
    }

	public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache) {
		this(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, cache, registered(preset, seed));
	}

    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache, @Nullable FluvialOverlay overlay) {
        this(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, cache, overlay, false);
    }

	public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache, @Nullable FluvialOverlay overlay) {
		this(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, cache, overlay, false);
	}

    private GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int tileBorder, int batchCount, @Nullable TileCache cache,
            @Nullable FluvialOverlay overlay, boolean farView) {
        this.preset = preset;
        this.noiseLookup = noiseLookup;
		this.worldSeed = seed;
		this.seed = new Seed((int) seed);
		this.levels = new Levels(preset);
        this.generator = new TileGenerator(Heightmap.make(this), new WorldFilters(this, PackedErosion.factory(this, null)),
            tileSize, tileBorder, batchCount, overlay, farView);
        if (overlay != null && SurfaceErosion.isOn(preset)) this.generator.markShores();
        this.cache = cache;
        this.lookup = new WorldLookup(this);
    }

    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue) {
    	return makeCached(preset, noiseLookup, seed, tileSize, batchCount, queue, registered(preset, seed));
    }

	public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int batchCount, boolean queue) {
		return makeCached(preset, noiseLookup, seed, tileSize, batchCount, queue, registered(preset, seed));
	}

    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
        return makeCached(preset, noiseLookup, seed, tileSize, batchCount, queue, overlay, false);
    }

	public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
		return makeCached(preset, noiseLookup, seed, tileSize, batchCount, queue, overlay, false);
	}

    private static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int batchCount, boolean queue,
            @Nullable FluvialOverlay overlay, boolean farView) {
        int tileBorder = FilterBorders.chunks(preset.filters());
        GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, null, overlay, farView);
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

	public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int tileBorder, int batchCount) {
		return makeUncached(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, registered(preset, seed));
	}

    public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int tileBorder, int batchCount, @Nullable FluvialOverlay overlay) {
    	return new GeneratorContext(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, null, overlay);
    }

	public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int tileBorder, int batchCount, @Nullable FluvialOverlay overlay) {
		return new GeneratorContext(preset, noiseLookup, seed, tileSize, tileBorder, batchCount, null, overlay);
	}

    // Prediction uses the background pool and can abandon an interrupted REALISTIC terrain query.
    public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue) {
    	return makeBackground(preset, noiseLookup, seed, tileSize, batchCount, queue, registered(preset, seed));
    }

	public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int batchCount, boolean queue) {
		return makeBackground(preset, noiseLookup, seed, tileSize, batchCount, queue, registered(preset, seed));
	}

    public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, int seed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
		return makeBackground(preset, noiseLookup, (long) seed, tileSize, batchCount, queue, overlay);
	}

	public static GeneratorContext makeBackground(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int batchCount, boolean queue, @Nullable FluvialOverlay overlay) {
		GeneratorContext ctx = makeCached(preset, noiseLookup, seed, tileSize, batchCount, queue, overlay, true);
		ctx.generator.setExecutor(ThreadPools.BACKGROUND);
		return ctx;
	}

	/** The world identity, before terrain noise takes its low word. */
	public long worldSeed() {
		return this.worldSeed;
	}

	@Nullable
	private static FluvialOverlay registered(Preset preset, long seed) {
		return preset.rivers().hydrologyMode == HydrologyMode.REALISTIC ? FluvialOverlayRegistry.global().lookup(preset, seed) : null;
	}

    // The registry is not even loaded with REALISTIC off.
    @Nullable
    private static FluvialOverlay registered(Preset preset, int seed) {
    	return preset.rivers().hydrologyMode == HydrologyMode.REALISTIC ? FluvialOverlayRegistry.global().lookup(preset, seed) : null;
    }

    /**
     * The beds the rock of this world lies in, made once with the preset's values of the first call; null where {@link RockBeds#isOn} answers
     * no. Any thread may ask.
     */
    @Nullable
    public RockBeds rockBeds() {
        if (!RockBeds.isOn(this.preset)) {
            return null;
        }
        RockBeds beds = this.rockBeds;
        if (beds == null) {
            // Two threads may both make them, and theirs are equal.
            this.rockBeds = beds = new RockBeds(this.seed.root(), this.preset);
        }
        return beds;
    }

    /** What the scree of this world is made of, made once; null in a world of older rules, where it is gravel alone. Any thread may ask. */
    @Nullable
    public ScreeMaterials screeMaterials() {
        if (this.preset.rulesVersion() < WorldRules.SCREE_MATERIALS) {
            return null;
        }
        ScreeMaterials materials = this.screeMaterials;
        if (materials == null) {
            // Two threads may both make them, and theirs are equal.
            this.screeMaterials = materials = new ScreeMaterials(this.generator.getHeightmap().climate().randomSeed());
        }
        return materials;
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
		this.featurePlacements.set(null);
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

	private final AtomicReference<DynamicFeaturePlacement> featurePlacements = new AtomicReference<>();

	public DynamicFeaturePlacement featurePlacements() {
		var plans = this.featurePlacements.get();
		if (plans != null) return plans;
		var created = new DynamicFeaturePlacement();
		var existing = this.featurePlacements.compareAndExchange(null, created);
		return existing == null ? created : existing;
	}
}
