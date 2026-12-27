package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings.ModSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/** The six mods of the page's design with their numbers of biomes and shares, handed out in another order than the page shows. */
final class SixBiomeMods implements BiomeOverview {
	static final String NATURES_SPIRIT = "Nature's Spirit";
	static final String BIOMES_WEVE_GONE = "Biomes We've Gone";
	static final String REGIONS_UNEXPLORED = "Regions Unexplored";
	static final String MINECRAFT = "Minecraft";
	static final String YOUKAIS_HOMECOMING = "Youkai's Homecoming";
	static final String SAMURAI_DYNASTY = "Samurai Dynasty";

	private final Map<Mod, Double> parts = new LinkedHashMap<>();

	private SixBiomeMods() {
	}

	static SixBiomeMods all() {
		SixBiomeMods overview = minecraftAlone();
		overview.add("samurai_dynasty", SAMURAI_DYNASTY, EnumSet.of(BiomeClimate.TEMPERATE), 2, 0.004D);
		overview.add("youkaishomecoming", YOUKAIS_HOMECOMING, EnumSet.of(BiomeClimate.COLD, BiomeClimate.TEMPERATE), 4, 0.016D);
		overview.add("regions_unexplored", REGIONS_UNEXPLORED, EnumSet.allOf(BiomeClimate.class), 44, 0.22D);
		overview.add("biomeswevegone", BIOMES_WEVE_GONE, EnumSet.allOf(BiomeClimate.class), 49, 0.26D);
		overview.add("natures_spirit", NATURES_SPIRIT, EnumSet.allOf(BiomeClimate.class), 49, 0.30D);
		return overview;
	}

	static SixBiomeMods minecraftAlone() {
		SixBiomeMods overview = new SixBiomeMods();
		overview.add("minecraft", MINECRAFT, EnumSet.allOf(BiomeClimate.class), 35, 0.20D);
		return overview;
	}

	/** The six, and as many small ones as it takes. */
	static SixBiomeMods with(int mods) {
		SixBiomeMods overview = all();
		for (int number = overview.parts.size(); number < mods; number++) {
			overview.add("small_" + number, "Small " + number, EnumSet.of(BiomeClimate.WARM), 1, 0.001D);
		}
		return overview;
	}

	private void add(String id, String name, Set<BiomeClimate> climates, int biomes, double part) {
		List<ResourceKey<Biome>> keys = new ArrayList<>();
		for (int number = 0; number < biomes; number++) {
			keys.add(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(id, "biome_" + number)));
		}
		this.parts.put(new Mod(id, name, climates, keys), part);
	}

	@Override
	public List<Mod> mods() {
		return List.copyOf(this.parts.keySet());
	}

	@Override
	public Map<String, Double> shares(BiomeSettings settings) {
		Map<String, Double> shares = new LinkedHashMap<>();
		this.parts.forEach((mod, part) -> {
			ModSettings own = settings.mods.getOrDefault(mod.id(), new ModSettings());
			long climates = mod.climates().stream().filter(own.climates::contains).count();
			shares.put(mod.id(), own.enabled ? part * own.sharePercent * climates / mod.climates().size() : 0.0D);
		});
		double all = shares.values().stream().mapToDouble(Double::doubleValue).sum();
		shares.replaceAll((id, share) -> all == 0.0D ? 0.0D : share / all);
		return shares;
	}

	@Override
	public Placement placement(Preset preset, Heightmap heightmap) {
		throw new UnsupportedOperationException("The rows ask for no map");
	}

	@Override
	public String modName(ResourceKey<Biome> biome) {
		return this.parts.keySet().stream().filter(mod -> mod.id().equals(biome.location().getNamespace())).findFirst().orElseThrow().name();
	}

	@Override
	public SurfaceBiomes biomes(Preset preset) {
		throw new UnsupportedOperationException("The rows ask for no land");
	}

	@Override
	public boolean needsAServer() {
		return false;
	}
}
