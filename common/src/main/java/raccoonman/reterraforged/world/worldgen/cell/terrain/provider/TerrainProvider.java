package raccoonman.reterraforged.world.worldgen.cell.terrain.provider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseData;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator.Region;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

public class TerrainProvider {

	/**
	 * The recipes of the terrain regions: the landforms, the mixtures of two of them, and those that mix with nothing.
	 *
	 * @param scaledMixtures whether base and vertical scale of the landforms act in their mixtures too, {@code WorldRules.MIXTURE_SCALES}
	 * @param volcanoes where the volcanoes stand, {@code WorldRules.CENTRED_VOLCANOES}, or null in a world without that rule
	 */
    public static List<CellPopulator> generateTerrain(Seed seed, TerrainSettings settings, RegionConfig config, Levels levels, HolderGetter<Noise> noiseLookup, boolean scaledMixtures, @Nullable VolcanoPopulator.Placement volcanoes) {
        return generateTerrain(seed, settings, config, levels, noiseLookup, scaledMixtures, volcanoes, false);
    }

    public static List<CellPopulator> generateTerrain(Seed seed, TerrainSettings settings, RegionConfig config, Levels levels,
            HolderGetter<Noise> noiseLookup, boolean scaledMixtures, @Nullable VolcanoPopulator.Placement volcanoes, boolean detail) {
        return generateTerrain(seed, settings, config, levels, noiseLookup, scaledMixtures, volcanoes, detail, WorldRules.ORIGINAL);
    }

    public static List<CellPopulator> generateTerrain(Seed seed, TerrainSettings settings, RegionConfig config, Levels levels,
            HolderGetter<Noise> noiseLookup, boolean scaledMixtures, @Nullable VolcanoPopulator.Placement volcanoes,
            boolean detail, int rules) {
    	TerrainSettings.General general = settings.general;
    	float verticalScale = general.globalVerticalScale;
    	boolean fancyMountains = general.fancyMountains;
    	boolean legacyMountainScaling = general.legacyMountainScaling;
    	Seed terrainSeed = seed.offset(general.terrainSeedOffset);
        float global = general.globalHorizontalScale;
        var hills = TerrainDetail.of(detail, global, settings.hills.horizontalScale);
        var badlands = TerrainDetail.of(detail, global, settings.badlands.horizontalScale);
    	
    	Noise ground = PresetNoiseData.getNoise(noiseLookup, PresetTerrainTypeNoise.GROUND);
    	
    	List<TerrainPopulator> mixable = new ArrayList<>();
        mixable.add(Populators.makeSteppe(terrainSeed, ground, settings.steppe, TerrainDetail.of(detail, global, settings.steppe.horizontalScale)));
        mixable.add(Populators.makePlains(terrainSeed, ground, settings.plains, verticalScale, TerrainDetail.of(detail, global, settings.plains.horizontalScale)));
        mixable.add(Populators.makeDales(terrainSeed, ground, settings.dales, TerrainDetail.of(detail, global, settings.dales.horizontalScale)));
        mixable.add(Populators.makeHills1(terrainSeed, ground, settings.hills, verticalScale, hills));
        mixable.add(Populators.makeHills2(terrainSeed, ground, settings.hills, verticalScale, hills));
        mixable.add(Populators.makeTorridonian(terrainSeed, ground, settings.torridonian, TerrainDetail.of(detail, global, settings.torridonian.horizontalScale)));
        mixable.add(Populators.makePlateau(terrainSeed, ground, settings.plateau, verticalScale));
        mixable.add(Populators.makeBadlands(terrainSeed, ground, settings.badlands, badlands));
    	mixable = mixable.stream().filter((populator) -> {
    		return populator.weight() > 0.0F;
    	}).toList();
        
        List<CellPopulator> unmixable = new ArrayList<>();
        unmixable.add(Populators.makeBadlands(terrainSeed, ground, settings.badlands, badlands));
		Collections.addAll(unmixable, Populators.mountainProfiles(terrainSeed, ground, settings.mountains, verticalScale,
			fancyMountains, legacyMountainScaling, 0.65F, TerrainDetail.of(detail, global, settings.mountains.horizontalScale)));
        unmixable.add(VolcanoPopulator.make(terrainSeed, config, levels, settings.volcano, volcanoes, detail, rules));

        List<TerrainPopulator> mixed = combine(mixable, (t1, t2) -> {
			return combine(t1, t2, terrainSeed, levels, config.scale() / 2, scaledMixtures);
        });

        List<CellPopulator> result = new ArrayList<>();
        result.addAll(mixed);
        result.addAll(unmixable);
        Collections.shuffle(result, new Random(terrainSeed.next()));
        return result;
    }
    
	/** Additional profiles use an independent seed. The original recipes still set weights and shuffle order. */
	public static List<Region> mountainRegions(List<CellPopulator> recipes, Seed seed, TerrainSettings settings, Noise ground) {
		return mountainRegions(recipes, seed, settings, ground, false);
	}

	public static List<Region> mountainRegions(List<CellPopulator> recipes, Seed seed, TerrainSettings settings, Noise ground, boolean detail) {
		var general = settings.general;
		float variation = Math.clamp(general.regionalMountainVariation, 0.0F, 1.0F);
		if (!general.extendedRelief || variation == 0.0F) return List.of();
		var extra = seed.offset(general.terrainSeedOffset + 713);
		// Regional variation alone must not turn on new detail.
		var bands = TerrainDetail.of(detail, general.globalHorizontalScale, settings.mountains.horizontalScale);
		var low = Populators.mountainProfiles(extra, ground, RegionalMountainPopulator.profile(settings.mountains, -variation),
			general.globalVerticalScale, general.fancyMountains, general.legacyMountainScaling, 0.65F + 0.20F * variation, bands);
		var high = Populators.mountainProfiles(extra, ground, RegionalMountainPopulator.profile(settings.mountains, variation),
			general.globalVerticalScale, general.fancyMountains, general.legacyMountainScaling, 0.65F - 0.25F * variation, bands);
		var regions = new ArrayList<Region>(low.length);
		for (var node : recipes) {
			if (node instanceof TerrainPopulator center) {
				for (int i = 0; i < low.length; i++) {
					if (center.type() == low[i].type()) regions.add(new Region(low[i], center, high[i]));
				}
			}
		}
		return regions;
	}

    private static TerrainPopulator combine(TerrainPopulator tp1, TerrainPopulator tp2, Seed seed, Levels levels, int scale, boolean scaled) {
        Terrain type = TerrainType.registerComposite(tp1.type(), tp2.type());
        Noise selector = Noises.perlin(seed.next(), scale, 1);
        selector = Noises.warpPerlin(selector, seed.next(), scale / 2, 2, scale / 2.0F);

		// The base of a mixture stays a constant and both landforms bring theirs into the one blend: a blend of the bases would read
		// the selector once more per column, and the bounds of the census know only a constant ground.
		float lift1 = scaled ? levels.ground * (tp1.baseScale() - 1.0F) : 0.0F;
		float lift2 = scaled ? levels.ground * (tp2.baseScale() - 1.0F) : 0.0F;
		Noise height1 = scaled ? shaped(tp1.height(), tp1.heightScale(), lift1) : tp1.height();
		Noise height2 = scaled ? shaped(tp2.height(), tp2.heightScale(), lift2) : tp2.height();
        Noise height = Noises.blend(selector, height1, height2, 0.5F, 0.25F);
        height = Noises.max(height, Math.min(lift1, lift2));

        Noise erosion = Noises.blend(selector, tp1.erosion(), tp2.erosion(), 0.5F, 0.25F);
        Noise weirdness = Noises.threshold(selector, tp1.weirdness(), tp2.weirdness(), 0.5F);

        float weight = (tp1.weight() + tp2.weight()) / 2.0F;
        return new TerrainPopulator(type, Noises.constant(levels.ground), height, erosion, weirdness, weight);
    }
    
	/** At a scale of 1.0 and no lift the very same noise. */
	private static Noise shaped(Noise height, float scale, float lift) {
		Noise shaped = scale == 1.0F ? height : Noises.mul(height, scale);
		return lift == 0.0F ? shaped : Noises.add(shaped, lift);
	}

    private static <T> List<T> combine(List<T> input, BiFunction<T, T, T> operator) {
        int length = input.size();
        for (int i = 1; i < input.size(); ++i) {
            length += input.size() - i;
        }
        List<T> result = new ArrayList<T>(length);
        for (int j = 0; j < length; ++j) {
            result.add(null);
        }
        int j = 0;
        int k = input.size();
        while (j < input.size()) {
            T t1 = input.get(j);
            result.set(j, t1);
            for (int l = j + 1; l < input.size(); ++l, ++k) {
                T t2 = input.get(l);
                T t3 = operator.apply(t1, t2);
                result.set(k, t3);
            }
            ++j;
        }
        return result;
    }
}
