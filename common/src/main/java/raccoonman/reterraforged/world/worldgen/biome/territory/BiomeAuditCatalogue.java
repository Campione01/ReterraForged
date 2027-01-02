package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/** Evidence for a single visit to the editor. A search can establish presence independently of these bounds. */
public record BiomeAuditCatalogue(List<Entry> entries) {
	public BiomeAuditCatalogue {
		entries = List.copyOf(entries);
	}

	/** Read on a worker after the world's registries and tags are bound. No source, registry or mutable setting escapes into the result. */
	public static BiomeAuditCatalogue read(RegistryAccess registries, Preset preset, @Nullable BiomeOverview overview) {
		return BiomeAuditSources.collect(registries, preset, overview, BiomeAuditSources.loadedMods()).catalogue();
	}

	/** Only a complete upper bound permits EXCLUDED or OTHER_DIMENSION. CANDIDATE need never win a draw. */
	public enum Kind {
		CANDIDATE, EXCLUDED, OTHER_DIMENSION, UNKNOWN
	}

	/** The provider of a managed biome may differ from its namespace. Each rule retains its own provider as well. */
	public record Entry(ResourceKey<Biome> id, String provider, String modName, Kind kind, String reason, boolean subsurface,
			List<ResourceLocation> dimensions, List<ResourceLocation> tags, List<Route> routes) {
		public Entry {
			dimensions = List.copyOf(dimensions);
			tags = List.copyOf(tags);
			routes = List.copyOf(routes);
		}
	}

	/**
	 * One input to the decision, including rules that were subsequently disabled or removed.
	 * Weight is the region's integer weight (zero without a region). Share is the relative table or replacement share, or the managed draw multiplier.
	 * The six ranges and offset keep the game's quantized units. A replacement carries the ID it replaces.
	 */
	public record Route(String code, String provider, String library, @Nullable ResourceLocation region, int weight, double share,
			@Nullable ResourceKey<Biome> parent, List<Climate.ParameterPoint> ranges) {
		public Route {
			ranges = List.copyOf(ranges);
		}
	}
}
