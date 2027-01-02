package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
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
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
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
 * registries of the Create World screen by the same code as in a world. The list still names every installed offer. Where the source
 * is known the preview draws only from its possible biomes, as the server does. Server-only rules remain unresolved.
 */
final class InstalledBiomes implements BiomeOverview {
	private static final String GAME = ResourceLocation.DEFAULT_NAMESPACE;

	private final LandBiomes land;
	private final HolderGetter<Biome> biomes;
	private final Map<ResourceKey<Biome>, String> owners;
	private final List<Mod> mods;
	private final boolean needsAServer;

	private InstalledBiomes(LandBiomes installed, LandBiomes land, HolderGetter<Biome> biomes, boolean needsAServer) {
		this.land = land;
		this.biomes = biomes;
		this.needsAServer = needsAServer;
		// The list of the land knows whose table a biome comes from, so it goes before the names of the volcanic ones.
		Map<ResourceKey<Biome>, List<LandBiome>> entries = Stream.concat(installed.biomes().stream(), installed.volcanic().stream())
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
		BiomeSource source = PresetLevelStems.overworldBiomes(registries);
		BiomeOffers offers = LandBiomes.offers(registries, LevelStem.OVERWORLD, type, source);
		if (offers == null) {
			return null;
		}
		LandBiomes land = BiomeHomes.find(registries.registryOrThrow(Registries.BIOME), offers);
		if (land.game().isEmpty()) return null;
		var possible = possible(registries, source, offers);
		var preview = possible == null ? estimate(land, source, offers) : land.within(possible);
		return new InstalledBiomes(land, preview, registries.lookupOrThrow(Registries.BIOME), possible == null);
	}

	/** Only the volcanic list can include biomes by name alone. A server rule for another biome gives them no place. */
	private static LandBiomes estimate(LandBiomes land, BiomeSource source, BiomeOffers offers) {
		if (land.volcanic().isEmpty()) return land;
		var volcanic = land.volcanic().stream().filter(biome -> offers.places(biome.biome())
			|| source.possibleBiomes().stream().anyMatch(holder -> holder.is(biome.biome()))).toList();
		return new LandBiomes(land.biomes(), volcanic, land.game(), land.otherSurface(), land.kept(), land.caves());
	}

	@Nullable
	private static Set<Holder<Biome>> possible(RegistryAccess registries, BiomeSource source, BiomeOffers offers) {
		if (offers.needsAServer() || source.getClass() != MultiNoiseBiomeSource.class || !BiomeAuditSources.originalSource(registries, source)) return null;
		var possible = new HashSet<>(source.possibleBiomes());
		if (possible.isEmpty() || possible.stream().anyMatch(holder -> holder.unwrapKey().isEmpty())) return null;
		offers.addRegionBiomes(registries.registryOrThrow(Registries.BIOME), possible);
		return possible;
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
				return key(surface.surfaceBiome(cell, heightmap, BiomeGround.preview(cell, heightmap, frame, x, z),
					false, frame.worldX(x), frame.worldZ(z)));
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
