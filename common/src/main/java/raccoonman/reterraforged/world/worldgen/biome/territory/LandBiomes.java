package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.biome.RTFMultiNoiseBiomeSource;

/**
 * The biomes of the game and of every mod for the land of one dimension, each with its mod and the places where it belongs, and what else
 * has to be known about that dimension's biomes to place them. Every list has the same order on every machine with the same mods.
 *
 * @param biomes the biomes of the land, by their full names; seas, coasts, rivers and caves are not among them
 * @param volcanic those that show the ground of a volcano, by their full names; one of them can be among the others as well
 * @param game the game's own table on the surface, by range and then by name; empty for a dimension without one
 * @param otherSurface the biomes that have a place on the surface but not on land, by their full names
 * @param kept what other mods place by rules of their own, by the full names
 * @param caves the biomes that the tables put into caves, by their full names
 */
public record LandBiomes(List<LandBiome> biomes, List<LandBiome> volcanic, List<GameRow> game, List<ResourceKey<Biome>> otherSurface, List<Kept> kept, List<Cave> caves) {
	/**
	 * A row of the game's own table.
	 *
	 * @param range in the whole numbers of {@link Climate#quantizeCoord}: 10,000 is 1
	 * @param biome null where the dimension's biome source does not have it or a mod takes it out of the world
	 * @param land whether it is a biome of the land, also when a mod takes it out of the world
	 */
	public record GameRow(Climate.ParameterPoint range, @Nullable ResourceKey<Biome> biome, boolean land) {
	}

	/**
	 * A biome that a mod places by a rule of its own, which only that mod can answer.
	 *
	 * @param target the biome inside which it does so, on the surface or, for a cave biome, wherever the biome source has it; null for any
	 * @param range the climate outside which it never does, as in {@link GameRow}
	 */
	public record Kept(ResourceKey<Biome> biome, @Nullable ResourceKey<Biome> target, Climate.ParameterPoint range) {
	}

	/** @param ranges the climates that fit it best, depth included, in the tables of the game and of all mods; never none, as in {@link GameRow} */
	public record Cave(ResourceKey<Biome> biome, List<Climate.ParameterPoint> ranges) {
	}

	/**
	 * Collects them on the logical server, once per world: datapacks and tags are bound by then, and the other mods have said what they
	 * want. A region or an injector whose code fails is left out, with one line in the log. The page for the biome mods does the same before
	 * there is a world. One call at a time, as the libraries that are asked do not expect two.
	 *
	 * @param dimension the one to collect for, and {@code type} its type
	 * @param built the source that the dimension's generator was built with, not one that a mod has put around it
	 * @return null where a library through which other mods place biomes is installed and cannot be read; one warning in the log names it
	 */
	@Nullable
	public static synchronized LandBiomes read(RegistryAccess registries, ResourceKey<LevelStem> dimension, Holder<DimensionType> type, BiomeSource built) {
		BiomeOffers offers = offers(registries, dimension, type, built);
		return offers == null ? null : BiomeHomes.find(registries.registryOrThrow(Registries.BIOME), offers);
	}

	/**
	 * What a biome source can give. The game asks a source beforehand for all the biomes it has, so that no other one may come out of it.
	 *
	 * @param possible all biomes of the source that the dimension's generator has now
	 */
	public LandBiomes within(Set<Holder<Biome>> possible) {
		Set<ResourceKey<Biome>> known = new HashSet<>();
		possible.forEach(biome -> biome.unwrapKey().ifPresent(known::add));
		Set<String> missing = new TreeSet<>();
		LandBiomes within = new LandBiomes(
			this.biomes.stream().filter(biome -> isKnown(known, biome.biome(), missing)).toList(),
			this.volcanic.stream().filter(biome -> isKnown(known, biome.biome(), missing)).toList(),
			this.game.stream().map(row -> row.biome() == null || known.contains(row.biome()) ? row : new GameRow(row.range(), null, row.land())).toList(),
			this.otherSurface, this.kept, this.caves.stream().filter(cave -> isKnown(known, cave.biome(), missing)).toList());
		if (!missing.isEmpty()) {
			RTFCommon.LOGGER.info("Biomes that this dimension's biome source does not have and that get no place: {}", String.join(", ", missing));
		}
		return within;
	}

	private static boolean isKnown(Set<ResourceKey<Biome>> known, ResourceKey<Biome> biome, Set<String> missing) {
		if (known.contains(biome)) {
			return true;
		}
		missing.add(biome.location().toString());
		return false;
	}

	/** What {@link #read} makes them of, with the same parameters; null where that gives null. */
	@Nullable
	static synchronized BiomeOffers offers(RegistryAccess registries, ResourceKey<LevelStem> dimension, Holder<DimensionType> type, BiomeSource built) {
		Climate.ParameterList<Holder<Biome>> base = built instanceof RTFMultiNoiseBiomeSource source ? source.reterraforged$parameters() : null;
		return BiomeOffers.read(registries, dimension, type, base);
	}
}
