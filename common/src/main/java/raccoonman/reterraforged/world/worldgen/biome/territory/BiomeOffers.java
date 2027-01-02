package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.platform.ModLoaderUtil;

/** What the game, its datapacks and the other mods say about the biomes of one dimension, before anything is decided. */
final class BiomeOffers {
	/** Before the server adds TerraBlender's positive regions to the source, their non-deferred rows are already known. */
	void addRegionBiomes(Registry<Biome> biomes, Set<Holder<Biome>> possible) {
		for (Layout layout : this.layouts) {
			if (layout.region == null) continue;
			for (var row : layout.rows) biomes.getHolder(row.biome()).ifPresent(possible::add);
		}
	}

	/** The rows of the game's own table. */
	private final List<BiomeTable.Row> base;
	private final List<Layout> layouts = new ArrayList<>();
	private final List<BiomeReplacer> replacers = new ArrayList<>();
	private final Set<ResourceKey<Biome>> removed = new HashSet<>();
	private final List<LandBiomes.Kept> kept = new ArrayList<>();
	private final List<String> leftAlone = new ArrayList<>();
	private boolean needsAServer;

	BiomeOffers(List<BiomeTable.Row> base) {
		this.base = base;
	}

	/**
	 * A part of the world that a library gives to one mod.
	 *
	 * @param library whose region it is; what two libraries call a weight cannot be compared
	 * @param weight how much of the world it gets beside the others of the library; more than 0
	 */
	record Region(String library, ResourceLocation name, int weight) {
	}

	/**
	 * A table of a mod's own.
	 *
	 * @param region the only one that has it; null for everywhere
	 * @param rows without those that leave a place to the game
	 */
	private record Layout(@Nullable String modId, @Nullable Region region, List<BiomeTable.Row> rows) {
	}

	/**
	 * Each library knows its dimensions in a way of its own.
	 *
	 * @param base the table the dimension's biome source was built with; null without one
	 * @return null where a library is installed that RTF cannot read: the biomes that come through it would vanish from the land
	 */
	@Nullable
	static BiomeOffers read(RegistryAccess registries, ResourceKey<LevelStem> dimension, Holder<DimensionType> type, @Nullable Climate.ParameterList<Holder<Biome>> base) {
		return read(registries, dimension, type, base, null);
	}

	@Nullable
	static BiomeOffers read(RegistryAccess registries, ResourceKey<LevelStem> dimension, Holder<DimensionType> type, @Nullable Climate.ParameterList<Holder<Biome>> base,
			@Nullable BiomeAuditSources audit) {
		List<Library> libraries = new ArrayList<>();
		libraries.add(new Library(OptionalHooks.TERRABLENDER, "TerraBlender", OptionalHooks::terraBlenderRegions,
			part -> TerraBlenderBiomes.read(registries.registryOrThrow(Registries.BIOME), type, part)));
		// Its biomes would come twice if RTF read them and could not answer in the source that puts them into the world.
		libraries.add(new Library(OptionalHooks.LITHOSTITCHED, "Lithostitched", () -> OptionalHooks.lithostitchedInjectors() && OptionalHooks.lithostitchedBiomeSource(),
			part -> LithostitchedBiomes.read(registries, dimension, part)));
		if (type.is(BuiltinDimensionTypes.OVERWORLD)) {
			libraries.add(new Library(OptionalHooks.BIOLITH, "Biolith", OptionalHooks::biolithPlacements, BiolithBiomes::read));
		}
		BiomeOffers offers = new BiomeOffers(base == null ? List.of() : BiomeTable.rows(base));
		List<String> unreadable = new ArrayList<>();
		for (Library library : libraries) {
			if (ModLoaderUtil.isLoaded(library.modId)) {
				int before = offers.size();
				String failure = library.isKnown.getAsBoolean() ? offers.addAll(library.reader, library.modId, audit) : "its code has changed";
				if (failure != null) {
					unreadable.add(library.name + " (" + failure + ")");
				}
				offers.needsAServer |= !library.modId.equals(OptionalHooks.TERRABLENDER) && offers.size() > before;
			}
		}
		if (!unreadable.isEmpty()) {
			RTFCommon.LOGGER.warn("The biomes of {} are placed without RTF's biome management until RTF is updated, because it cannot read the biomes of {}",
				dimension.location(), String.join(", ", unreadable));
			return null;
		}
		if (!offers.leftAlone.isEmpty()) {
			RTFCommon.LOGGER.info("Biome placements that stay with the mods that make them: {}", String.join(", ", offers.leftAlone));
		}
		return offers;
	}

	/** @param isKnown whether its classes are as {@code reader} expects them */
	private record Library(String modId, String name, BooleanSupplier isKnown, Reader reader) {
	}

	@FunctionalInterface
	interface Reader {
		void read(BiomeOffers offers) throws ReflectiveOperationException;
	}

	/** Adds one of the many things that a library offers. If its code fails nothing of it is added, and the log says so in one line. */
	void add(String source, Reader reader) {
		String failure = this.addAll(reader, "", null);
		if (failure != null) {
			RTFCommon.LOGGER.warn("Biomes are managed without those of {}: {}", source, failure);
			this.needsAServer = true;
		}
	}

	/** Adds everything that a reader finds, or nothing. @return why it is nothing; null when all is added */
	@Nullable
	String addAll(Reader reader, String library, @Nullable BiomeAuditSources audit) {
		// In an audit a point already present in the game is still evidence of an injection. Defer de-duplication until after recording it.
		BiomeOffers part = new BiomeOffers(audit == null ? this.base : List.of());
		try {
			reader.read(part);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
			return (failure instanceof InvocationTargetException call ? call.getCause() : failure).toString();
		}
		if (audit == null) {
			this.layouts.addAll(part.layouts);
		} else {
			for (Layout layout : part.layouts) {
				audit.layout(library, layout.modId, layout.region, part.share(layout), layout.rows);
				if (layout.modId == null) this.points(layout.rows);
				else this.layouts.add(layout);
			}
			part.replacers.forEach(replacer -> audit.replacement(library, replacer));
			part.removed.forEach(biome -> audit.removed(library, biome));
			part.kept.forEach(placement -> audit.kept(library, placement));
		}
		this.replacers.addAll(part.replacers);
		this.removed.addAll(part.removed);
		this.kept.addAll(part.kept);
		this.leftAlone.addAll(part.leftAlone);
		this.needsAServer |= part.needsAServer;
		return null;
	}

	/** Rows that come into the game's own table. */
	void points(List<BiomeTable.Row> rows) {
		// The libraries write them into that table as well, once a world starts.
		Set<BiomeTable.Row> known = new HashSet<>(this.base);
		this.layouts.add(new Layout(null, null, rows.stream().filter(row -> !known.contains(row)).toList()));
	}

	/**
	 * A table of a mod's own.
	 *
	 * @param region the only one that has it; null for everywhere
	 * @param rows without those that leave a place to the game, so there may be none
	 */
	void table(String modId, @Nullable Region region, List<BiomeTable.Row> rows) {
		this.layouts.add(new Layout(modId, region, rows));
	}

	/**
	 * A biome that stands in for one of its own targets there changes nothing.
	 *
	 * @param shares by target, as in {@link BiomeReplacer}
	 */
	void replace(@Nullable String modId, Map<ResourceKey<Biome>, Double> shares, ResourceKey<Biome> biome, Climate.ParameterPoint limits) {
		shares.entrySet().stream().filter(target -> !target.getKey().equals(biome) && target.getValue() > 0)
			.sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceKey::location)))
			.forEach(target -> this.replacers.add(new BiomeReplacer(modId, target.getKey(), target.getValue(), biome, limits)));
	}

	/** This biome never appears: a mod takes it out, or always puts another in its place. */
	void remove(ResourceKey<Biome> biome) {
		this.removed.add(biome);
	}

	/** Names something that puts biomes into the world by rules of its own; it goes on doing so with those it {@link #keep keeps}. */
	void leaveAlone(String placement) {
		this.leftAlone.add(placement);
	}

	void keep(ResourceKey<Biome> biome, @Nullable ResourceKey<Biome> target, Climate.ParameterPoint range) {
		this.kept.add(new LandBiomes.Kept(biome, target, range));
	}

	List<LandBiomes.Kept> kept() {
		return this.kept;
	}

	/** The rows of the game's own table, in its order. */
	List<BiomeTable.Row> game() {
		return this.base;
	}

	/** Evidence for a draw in an estimate, including placements that only take effect on the server. */
	boolean places(ResourceKey<Biome> biome) {
		return this.base.stream().anyMatch(row -> biome.equals(row.biome()))
			|| this.layouts.stream().anyMatch(layout -> layout.rows.stream().anyMatch(row -> biome.equals(row.biome())))
			|| this.replacers.stream().anyMatch(rule -> biome.equals(rule.biome()))
			|| this.kept.stream().anyMatch(rule -> biome.equals(rule.biome()));
	}

	boolean isRemoved(ResourceKey<Biome> biome) {
		return this.removed.contains(biome);
	}

	/** All tables, the game's own first; what replaces biomes stands where those do. The order is the same for the same mods. */
	List<BiomeTable> tables() {
		List<BiomeTable> layouts = this.layouts.stream().map(layout -> new BiomeTable(layout.modId, this.share(layout), layout.rows)).toList();
		List<BiomeTable> all = new ArrayList<>();
		all.add(new BiomeTable(null, 1, this.base));
		all.addAll(layouts);
		Map<ResourceKey<Biome>, List<BiomeTable.Row>> ofTheGame = this.base.stream().collect(Collectors.groupingBy(BiomeTable.Row::biome));
		for (BiomeReplacer replacer : this.replacers) {
			List<BiomeTable.Row> targets = ofTheGame.get(replacer.target());
			if (targets != null) {
				all.add(replaced(replacer, 1, targets));
				continue;
			}
			// A biome that only mods have is replaced in their tables.
			for (BiomeTable layout : layouts) {
				all.add(replaced(replacer, layout.share(), layout.rows().stream().filter(row -> row.biome().equals(replacer.target())).toList()));
			}
		}
		return all;
	}

	/** @param share of the table that has the targets */
	private static BiomeTable replaced(BiomeReplacer replacer, double share, List<BiomeTable.Row> targets) {
		return new BiomeTable(replacer.modId(), share * replacer.share(), targets.stream()
			.map(row -> new BiomeTable.Row(row.range(), replacer.biome()).within(replacer.limits())).filter(Objects::nonNull).toList());
	}

	/** Of all that the same library gives to the same mod. */
	private double share(Layout layout) {
		if (layout.region == null) {
			return 1;
		}
		int all = this.layouts.stream().filter(other -> other.modId != null && other.modId.equals(layout.modId)).map(Layout::region)
			.filter(region -> region != null && region.library.equals(layout.region.library)).distinct().mapToInt(Region::weight).sum();
		return (double) layout.region.weight / all;
	}

	/** See {@link BiomeOverview#needsAServer}: all but TerraBlender change a biome source only when a server starts, and so does whatever RTF could not read. */
	boolean needsAServer() {
		return this.needsAServer;
	}

	private int size() {
		return this.layouts.stream().mapToInt(layout -> layout.rows.size()).sum() + this.replacers.size() + this.removed.size() + this.kept.size() + this.leftAlone.size();
	}
}
