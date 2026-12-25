package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings.Bounds;

/**
 * How RTF shares the land out among the biome mods. These are settings only; whether they apply to a world says
 * {@link Preset#managesBiomes()}. Every value is written only where it differs from its default, and the group only with such a value.
 */
public class BiomeSettings {
	/** The group's key in the preset. */
	public static final String KEY = "biomes";
	/** The size of climate belts, territories and leading biomes. 100 is the share of the continent RTF chooses. */
	public static final Bounds SIZE_PERCENT = new Bounds("sizePercent", 50, 200, 100);

	private static final Codec<String> MOD_ID = Codec.STRING.validate(id -> !id.isEmpty() && ResourceLocation.isValidNamespace(id)
		? DataResult.success(id) : DataResult.error(() -> "Not a mod id: " + id));

	private static final Codec<BiomeSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PresetCodecs.omittedAtDefault(Codec.BOOL, "enabled", true).forGetter((o) -> o.enabled),
		PresetCodecs.omittedAtDefault(SIZE_PERCENT).forGetter((o) -> o.sizePercent),
		PresetCodecs.omittedAtDefault(Codec.unboundedMap(MOD_ID, ModSettings.CODEC), "mods", Map.of()).forGetter(BiomeSettings::changedMods)
	).apply(instance, BiomeSettings::new));

	static final MapCodec<BiomeSettings> FIELD = MapCodec.of(
		CODEC.optionalFieldOf(KEY).comap(settings -> settings.isDefault() ? Optional.empty() : Optional.of(settings)),
		PresetCodecs.strictOptionalFieldFrom(CODEC, KEY, BiomeSettings::new)
	);

	public boolean enabled;
	public int sizePercent;
	/** By mod id. A mod that is missing here has the defaults; one that is not installed keeps its entry. */
	public final Map<String, ModSettings> mods = new TreeMap<>();

	public BiomeSettings() {
		this(true, SIZE_PERCENT.initial(), Map.of());
	}

	public BiomeSettings(boolean enabled, int sizePercent, Map<String, ModSettings> mods) {
		this.enabled = enabled;
		this.sizePercent = sizePercent;
		mods.forEach((id, settings) -> this.mods.put(id, settings.copy()));
	}

	public BiomeSettings copy() {
		return new BiomeSettings(this.enabled, this.sizePercent, this.mods);
	}

	private boolean isDefault() {
		return this.enabled && this.sizePercent == SIZE_PERCENT.initial() && this.changedMods().isEmpty();
	}

	private Map<String, ModSettings> changedMods() {
		Map<String, ModSettings> changed = new TreeMap<>(this.mods);
		changed.values().removeIf(ModSettings::isDefault);
		return changed;
	}

	/** What one mod gets. */
	public static class ModSettings {
		/** The weight of the mod's biomes in the draw of the territories, relative to the biomes of a mod at 100. */
		public static final Bounds SHARE_PERCENT = new Bounds("sharePercent", 10, 300, 100);

		private static final Set<BiomeClimate> ALL_CLIMATES = Set.of(BiomeClimate.values());
		// Written as switches, and only those that are off.
		private static final Codec<Set<BiomeClimate>> CLIMATES = Codec.unboundedMap(BiomeClimate.CODEC, Codec.BOOL).xmap(switches -> {
			Set<BiomeClimate> on = EnumSet.allOf(BiomeClimate.class);
			on.removeIf(climate -> !switches.getOrDefault(climate, true));
			return on;
		}, on -> {
			Map<BiomeClimate, Boolean> switches = new EnumMap<>(BiomeClimate.class);
			for (BiomeClimate climate : BiomeClimate.values()) {
				if (!on.contains(climate)) switches.put(climate, false);
			}
			return switches;
		});

		private static final Codec<ModSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			PresetCodecs.omittedAtDefault(Codec.BOOL, "enabled", true).forGetter((o) -> o.enabled),
			PresetCodecs.omittedAtDefault(SHARE_PERCENT).forGetter((o) -> o.sharePercent),
			PresetCodecs.omittedAtDefault(CLIMATES, "climates", ALL_CLIMATES).forGetter((o) -> o.climates)
		).apply(instance, ModSettings::new));

		public boolean enabled;
		public int sharePercent;
		/** The climates in which the mod's biomes may stand. */
		public final Set<BiomeClimate> climates = EnumSet.noneOf(BiomeClimate.class);

		public ModSettings() {
			this(true, SHARE_PERCENT.initial(), ALL_CLIMATES);
		}

		public ModSettings(boolean enabled, int sharePercent, Collection<BiomeClimate> climates) {
			this.enabled = enabled;
			this.sharePercent = sharePercent;
			this.climates.addAll(climates);
		}

		public ModSettings copy() {
			return new ModSettings(this.enabled, this.sharePercent, this.climates);
		}

		private boolean isDefault() {
			return this.enabled && this.sharePercent == SHARE_PERCENT.initial() && this.climates.equals(ALL_CLIMATES);
		}
	}
}
