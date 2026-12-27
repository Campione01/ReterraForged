package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.data.worldgen.preset.PresetLevelStems;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.platform.ModLoaderUtil;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/**
 * The biomes that the land of a new world can have, whose they are and where they would stand, before there is a world: read from the
 * registries of the Create World screen by the same code as in a world. A world can know more and less. Biomes that a mod offers only to a
 * running server are missing here, one that the world's biome source leaves out ({@link LandBiomes#within}) is still among these, and what a
 * mod places by a rule of its own ({@link LandBiomes.Kept}) stands in no place here.
 */
final class InstalledBiomes implements BiomeOverview {
	private static final String GAME = ResourceLocation.DEFAULT_NAMESPACE;

	private final LandBiomes land;
	private final HolderGetter<Biome> biomes;
	private final Map<ResourceKey<Biome>, String> owners;
	private final List<Mod> mods;
	private final boolean needsAServer;

	private InstalledBiomes(LandBiomes land, HolderGetter<Biome> biomes, boolean needsAServer) {
		this.land = land;
		this.biomes = biomes;
		this.needsAServer = needsAServer;
		// The list of the land knows whose table a biome comes from, so it goes before the names of the volcanic ones.
		Map<ResourceKey<Biome>, List<LandBiome>> entries = Stream.concat(land.biomes().stream(), land.volcanic().stream())
			.collect(Collectors.groupingBy(LandBiome::biome, () -> new TreeMap<>(Comparator.comparing(biome -> biome.location().toString())), Collectors.toList()));
		this.owners = entries.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> entry.getValue().getFirst().modId()));
		Map<String, List<ResourceKey<Biome>>> byMod = new TreeMap<>(Map.of(GAME, List.of()));
		byMod.putAll(entries.keySet().stream().collect(Collectors.groupingBy(this.owners::get)));
		this.mods = byMod.entrySet().stream().map(mod -> new Mod(mod.getKey(), name(mod.getKey()),
			climates(mod.getValue().stream().flatMap(biome -> entries.get(biome).stream()).toList()), mod.getValue())).toList();
	}

	/** See {@link BiomeOverview#read}. */
	@Nullable
	static InstalledBiomes read(RegistryAccess registries) {
		var type = registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(PresetDimensionTypes.OVERWORLD);
		BiomeOffers offers = LandBiomes.offers(registries, LevelStem.OVERWORLD, type, PresetLevelStems.overworldBiomes(registries));
		if (offers == null) {
			return null;
		}
		LandBiomes land = BiomeHomes.find(registries.registryOrThrow(Registries.BIOME), offers);
		return land.game().isEmpty() ? null : new InstalledBiomes(land, registries.lookupOrThrow(Registries.BIOME), offers.needsAServer());
	}

	/** With the volcanic biomes, which obey the settings of their mod as well. */
	@Override
	public List<Mod> mods() {
		return this.mods;
	}

	@Override
	public Map<String, Double> shares(BiomeSettings settings) {
		return this.shares(settings, WorldRules.CURRENT);
	}

	@Override
	public Map<String, Double> shares(BiomeSettings settings, int rulesVersion) {
		Map<String, Double> shares = ExpectedShares.of(this.land, settings, this.biomes, rulesVersion);
		this.mods.forEach(mod -> shares.putIfAbsent(mod.id(), 0.0));
		return shares;
	}

	@Override
	public Placement placement(Preset preset, Heightmap heightmap) {
		SurfaceBiomes surface = this.biomes(preset);
		boolean solved = heightmap.levels().biomeRules.active() && preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
		return new Placement() {
			@Override
			public ResourceKey<Biome> biome(Cell cell) {
				return key(surface.surfaceBiome(cell, heightmap, 0, 0, solved, null));
			}

			@Override
			public ResourceKey<Biome> biome(Cell cell, BiomeGround.Frame frame, int x, int z) {
				return key(surface.surfaceBiome(cell, heightmap, BiomeGround.preview(cell, heightmap, frame, x, z)));
			}

			private ResourceKey<Biome> key(Holder<Biome> biome) {
				return biome == null ? null : biome.unwrapKey().orElseThrow();
			}
		};
	}

	@Override
	public String modName(ResourceKey<Biome> biome) {
		return name(this.owners.getOrDefault(biome, biome.location().getNamespace()));
	}

	private static String name(String modId) {
		return Objects.requireNonNullElse(ModLoaderUtil.displayName(modId), modId);
	}

	private static Set<BiomeClimate> climates(List<LandBiome> biomes) {
		Set<BiomeClimate> climates = EnumSet.noneOf(BiomeClimate.class);
		for (LandClimate climate : LandClimate.values()) {
			if (biomes.stream().anyMatch(biome -> biome.isAtHomeIn(climate))) {
				climates.add(climate.belt());
			}
		}
		return climates;
	}

	@Override
	public SurfaceBiomes biomes(Preset preset) {
		if (!preset.managesBiomes()) {
			throw new IllegalArgumentException("RTF does not share out the land of a world with this preset");
		}
		return SurfaceBiomes.of(SurfaceBiomes.Snapshot.of(this.land, preset), this.biomes);
	}

	@Override
	public boolean needsAServer() {
		return this.needsAServer;
	}
}
