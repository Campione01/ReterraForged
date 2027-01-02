package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.JsonOps;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.data.worldgen.preset.PresetLevelStems;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.platform.ModLoaderUtil;
import raccoonman.reterraforged.world.worldgen.biome.RTFMultiNoiseBiomeSource;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Entry;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Kind;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Route;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;

/** Accumulates a superset of every answer, including the chain consulted when no managed draw wins. Used only by the editor. */
final class BiomeAuditSources {
	private static final Set<String> BASE_MODS = Set.of(ResourceLocation.DEFAULT_NAMESPACE, "neoforge", RTFCommon.MOD_ID);
	private static final ResourceLocation OVERWORLD = LevelStem.OVERWORLD.location();

	private final Map<ResourceKey<Biome>, Evidence> biomes = new TreeMap<>(Comparator.comparing(key -> key.location().toString()));
	private final List<Replacement> replacements = new ArrayList<>();
	private boolean fixed;
	private boolean undergroundRegions;
	@Nullable
	private String unresolved;

	private BiomeAuditSources(Registry<Biome> registry) {
		registry.holders().forEach(holder -> this.evidence(holder.key()).tags(holder));
	}

	/** The absence of known libraries alone says nothing about another mod's downstream hooks. An unavailable loader leaves the bound open. */
	static Set<String> loadedMods() {
		try {
			Class<?> list = Members.type("net.neoforged.fml.ModList");
			Object loader = Members.call(list, null, "get");
			Set<String> ids = new HashSet<>();
			for (Object info : (List<?>) Members.call(list, loader, "getMods")) {
				ids.add((String) Members.call(info.getClass(), info, "getModId"));
			}
			return Set.copyOf(ids);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
			return Set.of();
		}
	}

	static BiomeAuditSources collect(RegistryAccess registries, Preset preset, @Nullable BiomeOverview overview, Set<String> mods) {
		var audit = new BiomeAuditSources(registries.registryOrThrow(Registries.BIOME));
		audit.unresolved = mods.equals(BASE_MODS) ? null : "external_mod";
		if (overview != null && overview.needsAServer()) audit.unresolved = "server_rules";
		try {
			audit.otherDimensions(registries);
		} catch (RuntimeException | LinkageError failure) {
			RTFCommon.LOGGER.debug("Could not enumerate the other dimensions for the preset audit", failure);
		}
		try {
			audit.overworld(registries, preset);
		} catch (RuntimeException | LinkageError failure) {
			audit.unresolved = "incomplete_source";
			RTFCommon.LOGGER.warn("Could not bound the Overworld biome source for the preset audit", failure);
		}
		return audit;
	}

	private Evidence evidence(ResourceKey<Biome> id) {
		return this.biomes.computeIfAbsent(id, Evidence::new);
	}

	/** World creation can supply the normal dimensions before a level-stem registry exists. Explicit stems take precedence. */
	private void otherDimensions(RegistryAccess registries) {
		Map<ResourceKey<LevelStem>, LevelStem> dimensions = new TreeMap<>(Comparator.comparing(ResourceKey::location));
		registries.registry(Registries.WORLD_PRESET).flatMap(presets -> presets.getOptional(WorldPresets.NORMAL))
			.ifPresent(preset -> dimensions.putAll(preset.createWorldDimensions().dimensions()));
		registries.registry(Registries.LEVEL_STEM).ifPresent(stems -> stems.entrySet().forEach(entry -> dimensions.put(entry.getKey(), entry.getValue())));
		dimensions.remove(LevelStem.OVERWORLD);
		dimensions.forEach((dimension, stem) -> {
			try {
				// Biolith can populate a source on its first query. Keep that state out of the world's source.
				BiomeSource source = stem.generator().getBiomeSource();
				var ops = registries.createSerializationContext(JsonOps.INSTANCE);
				BiomeSource copy = source.getClass() == FixedBiomeSource.class ? source :
					BiomeSource.CODEC.encodeStart(ops, source).flatMap(json -> BiomeSource.CODEC.parse(ops, json)).getOrThrow();
				for (Holder<Biome> holder : copy.possibleBiomes()) {
					holder.unwrapKey().ifPresent(key -> this.evidence(key).dimension(dimension.location(), holder));
				}
			} catch (RuntimeException | LinkageError failure) {
				RTFCommon.LOGGER.debug("Unavailable dimension in the preset audit: {}", dimension.location(), failure);
			}
		});
	}

	static boolean originalSource(RegistryAccess registries, BiomeSource source) {
		return registries.registry(Registries.LEVEL_STEM).flatMap(stems -> stems.getOptional(LevelStem.OVERWORLD))
			.map(stem -> stem.generator().getBiomeSource().getClass() == source.getClass()).orElse(true);
	}

	private void overworld(RegistryAccess registries, Preset preset) {
		BiomeSource source = PresetLevelStems.overworldBiomes(registries);
		this.fixed = source.getClass() == FixedBiomeSource.class;
		Climate.ParameterList<Holder<Biome>> base = source instanceof RTFMultiNoiseBiomeSource table ? table.reterraforged$parameters() : null;
		if (!originalSource(registries, source) || !this.fixed && (source.getClass() != MultiNoiseBiomeSource.class || base == null)) this.unresolved = "opaque_source";
		Set<Holder<Biome>> possible = source.possibleBiomes();
		if (possible.isEmpty() || this.fixed && possible.size() != 1) this.unresolved = "incomplete_source";
		for (Holder<Biome> holder : possible) {
			ResourceKey<Biome> key = holder.unwrapKey().orElse(null);
			if (key == null) {
				this.unresolved = "incomplete_source";
				continue;
			}
			Evidence evidence = this.evidence(key);
			evidence.dimension(OVERWORLD, holder);
			evidence.candidate = this.fixed ? "fixed_source" : "source";
			if (base == null) evidence.routes.add(new Route(evidence.candidate, evidence.provider(), ResourceLocation.DEFAULT_NAMESPACE, null, 0, 1, null, List.of()));
		}

		boolean regions = TBCompat.isEnabled();
		this.undergroundRegions = regions && TBCompat.hasUndergroundBiomeCompatTarget();
		if (base != null) {
			List<BiomeTable.Row> rows = BiomeTable.rows(base);
			if (rows.isEmpty() || rows.size() != base.values().size()) this.unresolved = "incomplete_source";
			// A positive region can defer to vanilla at any point. Always retain the whole original table.
			this.table(regions ? "fallback" : "source", ResourceLocation.DEFAULT_NAMESPACE, null, null, 1, rows);
		}
		boolean server = ModLoaderUtil.isLoaded(OptionalHooks.LITHOSTITCHED) || ModLoaderUtil.isLoaded(OptionalHooks.BIOLITH);
		if (this.fixed && !regions && !server) return;
		if (this.unresolved == null && (regions || server)) this.unresolved = "external_mod";

		BiomeOffers offers;
		synchronized (LandBiomes.class) {
			var type = registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(PresetDimensionTypes.OVERWORLD);
			offers = BiomeOffers.read(registries, LevelStem.OVERWORLD, type, base, this);
		}
		if (offers == null) {
			this.inheritReplacements();
			this.unresolved = "unreadable_provider";
			return;
		}
		if (offers.needsAServer()) this.unresolved = "server_rules";
		LandBiomes land = BiomeHomes.find(registries.registryOrThrow(Registries.BIOME), offers);
		this.management(preset, land);
	}

	void layout(String library, @Nullable String mod, @Nullable BiomeOffers.Region region, double share, List<BiomeTable.Row> rows) {
		this.table(region == null ? "injection" : "region", library, mod, region, share, rows);
	}

	private void table(String code, String library, @Nullable String mod, @Nullable BiomeOffers.Region region, double share, List<BiomeTable.Row> rows) {
		var byBiome = rows.stream().collect(Collectors.groupingBy(BiomeTable.Row::biome, Collectors.mapping(BiomeTable.Row::range, Collectors.toList())));
		byBiome.forEach((key, ranges) -> {
			Evidence evidence = this.biomes.get(key);
			if (evidence == null) return;
			String owner = mod == null ? key.location().getNamespace() : mod;
			evidence.owner(owner);
			evidence.offer(new Route(code, owner, library, region == null ? null : region.name(), region == null ? 0 : region.weight(),
				share, null, ranges.stream().sorted(BiomeHomes.BY_RANGE).toList()));
		});
	}

	void removed(String library, ResourceKey<Biome> biome) {
		Evidence evidence = this.biomes.get(biome);
		if (evidence != null) evidence.routes.add(new Route("removed", biome.location().getNamespace(), library, null, 0, 0, null, List.of()));
	}

	void kept(String library, LandBiomes.Kept placement) {
		this.unresolved = "server_rules";
		Evidence evidence = this.biomes.get(placement.biome());
		if (evidence != null) evidence.offer(new Route("kept", placement.biome().location().getNamespace(), library, null, 0, 1,
			placement.target(), List.of(placement.range())));
	}

	private record Replacement(String library, BiomeReplacer rule) {
	}

	void replacement(String library, BiomeReplacer rule) {
		this.replacements.add(new Replacement(library, rule));
	}

	/** The other libraries may supply the parent later. Keep the requested limits even when there is no known intersection. */
	private void inheritReplacements() {
		for (Replacement replacement : this.replacements) {
			BiomeReplacer rule = replacement.rule;
			Evidence child = this.biomes.get(rule.biome());
			if (child == null) continue;
			String owner = Objects.requireNonNullElse(rule.modId(), rule.biome().location().getNamespace());
			child.owner(owner);
			child.offer(new Route("replacement", owner, replacement.library, null, 0, rule.share(), rule.target(), List.of(rule.limits())));
			Evidence parent = this.biomes.get(rule.target());
			if (parent == null) continue;
			for (Route route : parent.routes) {
				if (route.parent() != null || route.ranges().isEmpty() || route.code().equals("kept")) continue;
				var inherited = route.ranges().stream().map(range -> new BiomeTable.Row(range, rule.biome()).within(rule.limits()))
					.filter(Objects::nonNull).map(BiomeTable.Row::range).toList();
				if (!inherited.isEmpty()) child.routes.add(new Route("inherited", owner, replacement.library, route.region(), route.weight(),
					rule.share() * route.share(), rule.target(), inherited));
			}
		}
	}

	void management(Preset preset, LandBiomes land) {
		this.inheritReplacements();
		boolean managed = preset.managesBiomes() && !land.game().isEmpty();
		var snapshot = SurfaceBiomes.Snapshot.of(land, preset);
		var settings = snapshot.settings();
		for (LandBiome biome : land.biomes()) this.draw(biome, settings, managed, false, true);
		for (LandBiome biome : land.volcanic()) this.draw(biome, settings, managed, true, snapshot.volcanoUsagePerMille() > 0);
		for (LandBiomes.Cave cave : land.caves()) {
			Evidence evidence = this.evidence(cave.biome());
			evidence.subsurface = true;
			evidence.managed("cave", managed && snapshot.caves() != null && snapshot.caves().coveragePerMille() > 0 ? null : "cave_disabled", 1, cave.ranges());
		}
		land.game().stream().filter(row -> !row.land() && row.biome() != null).map(LandBiomes.GameRow::biome).distinct()
			.forEach(key -> this.evidence(key).managed("water_or_coast", managed ? null : "management_off", 1, List.of()));
	}

	private void draw(LandBiome biome, BiomeSettings settings, boolean managed, boolean volcano, boolean enabled) {
		Evidence evidence = this.evidence(biome.biome());
		evidence.owner(biome.modId());
		BiomeSettings.ModSettings mod = settings.mods.get(biome.modId());
		String blocked = null;
		if (!managed) blocked = "management_off";
		else if (!enabled) blocked = "volcano_disabled";
		else if (mod != null && !mod.enabled) blocked = volcano ? "volcano_disabled" : "land_disabled";
		else if (mod != null && (mod.climates.isEmpty() || (volcano || !biome.grounds().isEmpty())
				&& biome.homes().stream().noneMatch(climate -> mod.climates.contains(climate.belt())))) blocked = "climates_disabled";
		evidence.managed(volcano ? "volcano" : "managed_land", blocked, mod == null ? 1 : mod.sharePercent / 100.0, List.of());
	}

	BiomeAuditCatalogue catalogue() {
		return new BiomeAuditCatalogue(this.biomes.values().stream().map(this::decide).toList());
	}

	private Entry decide(Evidence evidence) {
		Kind kind;
		String reason;
		boolean unknownRegion = this.undergroundRegions && evidence.subsurface && !evidence.draw;
		boolean unknownChain = this.unresolved != null && !this.unresolved.equals("external_mod") && !evidence.draw && !"fixed_source".equals(evidence.candidate);
		if (evidence.candidate != null && !unknownRegion && !unknownChain) {
			kind = Kind.CANDIDATE;
			reason = evidence.candidate;
		} else if (!unknownRegion && "external_mod".equals(this.unresolved) && evidence.candidate == null
				&& !evidence.dimensions.isEmpty() && !evidence.dimensions.contains(OVERWORLD)) {
			kind = Kind.OTHER_DIMENSION;
			reason = "other_dimension";
		} else if (unknownRegion || this.unresolved != null) {
			kind = Kind.UNKNOWN;
			reason = unknownRegion ? "seed_dependent_region" : this.unresolved;
		} else if (!evidence.dimensions.isEmpty()) {
			kind = Kind.OTHER_DIMENSION;
			reason = "other_dimension";
		} else {
			kind = Kind.EXCLUDED;
			reason = this.fixed ? "fixed_other_biome" : "outside_source_union";
		}
		String owner = evidence.provider();
		String name = Objects.requireNonNullElse(ModLoaderUtil.displayName(owner), owner);
		return new Entry(evidence.id, owner, name, kind, reason, evidence.subsurface, List.copyOf(evidence.dimensions), List.copyOf(evidence.tags), evidence.routes);
	}

	private static final class Evidence {
		private final ResourceKey<Biome> id;
		private final Set<ResourceLocation> dimensions = new TreeSet<>(), tags = new TreeSet<>();
		private final List<Route> routes = new ArrayList<>();
		private boolean draw, subsurface;
		@Nullable
		private String owner, candidate;

		private Evidence(ResourceKey<Biome> id) {
			this.id = id;
			this.subsurface = id.equals(Biomes.LUSH_CAVES) || id.equals(Biomes.DRIPSTONE_CAVES) || id.equals(Biomes.DEEP_DARK);
		}

		private void tags(Holder<Biome> holder) {
			holder.tags().forEach(tag -> {
				this.tags.add(tag.location());
				this.subsurface |= BiomeHomes.UNDERGROUND.contains(tag);
			});
		}

		private void dimension(ResourceLocation dimension, Holder<Biome> holder) {
			this.dimensions.add(dimension);
			this.tags(holder);
		}

		private String provider() {
			return Objects.requireNonNullElse(this.owner, this.id.location().getNamespace());
		}

		private void owner(String mod) {
			if (this.owner == null || this.id.location().getNamespace().equals(mod)) this.owner = mod;
		}

		private void offer(Route route) {
			this.routes.add(route);
			this.dimensions.add(OVERWORLD);
			this.candidate = route.code();
		}

		/** The server intersects all managed draws with the live source. A closed source cannot gain a biome from the volcanic list alone. */
		private void managed(String code, @Nullable String blocked, double share, List<Climate.ParameterPoint> ranges) {
			if (blocked == null && this.candidate == null) blocked = "outside_source";
			this.routes.add(new Route(blocked == null ? code : blocked, this.provider(), RTFCommon.MOD_ID, null, 0, share, null, ranges));
			if (blocked == null) {
				this.candidate = code;
				this.draw = !code.equals("water_or_coast");
			}
		}
	}
}
