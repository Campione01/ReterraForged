package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/**
 * What the player's page for the biome mods shows: who has which land biomes, how much of the land each mod can expect, and which biome
 * stands where. Holds nothing that changes, so every method may be asked on any thread. Nothing here is null unless it says so.
 */
public interface BiomeOverview {
	/**
	 * Asks the game and every mod through its library, by the same code as a new world. Not for the render thread: with many mods it takes some
	 * tenths of a second.
	 *
	 * @param registries of the Create World screen with all layers of world generation, its tags bound
	 * @return null where a world with these registries would leave its biomes to the biome source: that has no table of climates, or a
	 *     library through which other mods place biomes cannot be read, which the log says
	 */
	@Nullable
	static BiomeOverview read(RegistryAccess registries) {
		return InstalledBiomes.read(registries);
	}

	/** Every installed mod with biomes on land, and the game itself as "minecraft". The order means nothing. */
	List<Mod> mods();

	/**
	 * The part of all land each mod can expect with these settings, by mod id: from 0 to 1, together 1, and 0 for a mod that is switched
	 * off, except the game, which has what no mod takes. Every mod of {@link #mods()} is in it. The page asks on the render thread at each
	 * step of a slider.
	 */
	Map<String, Double> shares(BiomeSettings settings);

	/** A single editor can show several presets with the same registry of biomes. */
	default Map<String, Double> shares(BiomeSettings settings, int rulesVersion) {
		return this.shares(settings);
	}

	/**
	 * The biomes of a world with this preset. Copies what it needs of the preset, as the editor goes on changing it.
	 *
	 * @param heightmap of the preview that the cells come from; only it knows which ground belongs to a volcano
	 * @return for as long as that preview's context is open
	 * @throws IllegalArgumentException unless {@link Preset#managesBiomes()}
	 */
	Placement placement(Preset preset, Heightmap heightmap);

	/** The display name of the mod a biome comes from, also for biomes of the sea and the rivers; its id where it has no name. */
	String modName(ResourceKey<Biome> biome);

	/**
	 * @param id the mod's id, as {@link BiomeSettings#mods} has it
	 * @param name its display name, or the id where it has none
	 * @param climates where it has biomes at all, whatever the settings say
	 * @param biomes its biomes on land, ordered by their full names
	 */
	record Mod(String id, String name, Set<BiomeClimate> climates, List<ResourceKey<Biome>> biomes) {
		public Mod {
			climates = Set.copyOf(climates);
			biomes = List.copyOf(biomes);
		}
	}

	@FunctionalInterface
	interface Placement {
		/**
		 * The biome on the surface at this cell of a preview tile. At sea, on the coast and in rivers it is the one the game has there.
		 *
		 * @return null where a mod takes the game's biome out of the world and nobody has another one: at sea, on the coast, in a river, and on
		 *     land that no mod may have
		 */
		@Nullable
		ResourceKey<Biome> biome(Cell cell);

		/** With the other samples of the same frame available for the ground at a border. */
		@Nullable
		default ResourceKey<Biome> biome(Cell cell, BiomeGround.Frame frame, int x, int z) {
			return this.biome(cell);
		}
	}

	/**
	 * Who decides about the land in a world with this preset. Copies what it needs of the preset.
	 *
	 * @throws IllegalArgumentException unless {@link Preset#managesBiomes()}
	 */
	SurfaceBiomes biomes(Preset preset);

	/**
	 * Whether a mod changes the answers of the overworld's biome source in a way that only a running server knows. Then nobody can say before
	 * there is one what stands outside the land that RTF shares out.
	 */
	boolean needsAServer();
}
