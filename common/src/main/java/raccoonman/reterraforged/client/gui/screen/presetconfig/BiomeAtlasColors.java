package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects.GrassColorModifier;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Every biome in the colour of the kind of land it is, as an atlas has it, told by its tags and its climate and so for the biomes of any mod.
 * Biomes of one kind differ a little, always in the same way, and one with leaves or grass of its own takes from their colour. The rough type
 * of the ground stays where nobody knows the biome.
 */
final class BiomeAtlasColors implements BiomeMap.Look {
	private static final float FULL_CIRCLE = 360.0F;
	/** The part of a kind's biomes that their own leaves have in their colour, and how strong and how bright these may be. */
	private static final float OWN_PART = 0.65F, OWN_MIN_SATURATION = 0.14F, OWN_MAX_SATURATION = 0.56F, OWN_MIN_BRIGHTNESS = 0.38F, OWN_MAX_BRIGHTNESS = 0.84F;
	/** The hues of water, in degrees. */
	private static final float WATER_FROM = 195.0F, WATER_TO = 235.0F;
	/** How far the biomes of a kind lie from its colour at most, the hue in degrees. */
	private static final float HUE_SPREAD = 7.0F, SATURATION_SPREAD = 0.04F, BRIGHTNESS_SPREAD = 0.05F;
	private static final int SPREAD_BITS = 10, SPREAD_STEPS = (1 << SPREAD_BITS) - 1;

	/** The kinds of land in the order in which a biome is asked for them. */
	enum Kind {
		SNOWY_FOREST(168, 0.14F, 0.72F),
		SNOW(204, 0.08F, 0.88F),
		BADLANDS(21, 0.56F, 0.71F),
		DESERT(44, 0.31F, 0.85F),
		SAVANNA(57, 0.52F, 0.66F),
		JUNGLE(118, 0.58F, 0.60F),
		SWAMP(84, 0.36F, 0.43F),
		CONIFERS(153, 0.41F, 0.47F),
		MOUNTAIN(132, 0.18F, 0.57F),
		FOREST(104, 0.52F, 0.56F),
		GRASSLAND(93, 0.52F, 0.68F);

		private final Hsb color;

		Kind(float hue, float saturation, float brightness) {
			this.color = new Hsb(hue, saturation, brightness);
		}
	}

	private static final Hsb ICE = new Hsb(202, 0.18F, 0.86F), MYCELIUM = new Hsb(322, 0.16F, 0.54F);
	private static final Set<Kind> WITH_LEAVES_OF_THEIR_OWN = Set.of(Kind.JUNGLE, Kind.CONIFERS, Kind.MOUNTAIN, Kind.FOREST, Kind.GRASSLAND);

	private static final List<TagKey<Biome>> SNOWY = tags("c:is_snowy"), SNOWY_OR_ICY = tags("c:is_snowy", "c:is_icy");
	private static final List<TagKey<Biome>> CONIFEROUS = tags("minecraft:is_taiga", "c:is_tree/coniferous");
	private static final List<TagKey<Biome>> WOODED = tags("minecraft:is_taiga", "minecraft:is_forest", "c:is_tree/coniferous");
	private static final List<TagKey<Biome>> BADLANDS = tags("minecraft:is_badlands", "c:is_badlands"), SANDY = tags("c:is_desert", "c:is_sandy");
	private static final List<TagKey<Biome>> SAVANNA = tags("minecraft:is_savanna", "c:is_savanna"), JUNGLE = tags("minecraft:is_jungle", "c:is_jungle");
	private static final List<TagKey<Biome>> SWAMP = tags("c:is_swamp"), MOUNTAIN = tags("minecraft:is_mountain", "c:is_mountain", "c:is_stony_shores");
	private static final List<TagKey<Biome>> HILL = tags("minecraft:is_hill"), OPEN = tags("c:is_plains", "c:is_floral");
	private static final List<TagKey<Biome>> FOREST = tags("minecraft:is_forest", "c:is_forest"), MUSHROOM = tags("c:is_mushroom");

	/** @param hue in degrees */
	private record Hsb(float hue, float saturation, float brightness) {
		private static Hsb of(int rgb) {
			float[] hsb = Color.RGBtoHSB(rgb >> 16 & 0xFF, rgb >> 8 & 0xFF, rgb & 0xFF, null);
			return new Hsb(hsb[0] * FULL_CIRCLE, hsb[1], hsb[2]);
		}

		private int rgb() {
			return Color.HSBtoRGB(this.hue / FULL_CIRCLE, this.saturation, this.brightness);
		}
	}

	private final Registry<Biome> biomes;
	// Both previews ask, each on a thread of its own.
	private final Map<ResourceKey<Biome>, BiomeMap.Shade> shades = new ConcurrentHashMap<>();
	@Nullable
	private final AtlasClimate climate;
	@Nullable
	private volatile Map<ResourceKey<Biome>, Integer> atlas;

	/** @param biomes with their tags */
	BiomeAtlasColors(Registry<Biome> biomes) {
		this(biomes, null);
	}

	BiomeAtlasColors(Registry<Biome> biomes, @Nullable AtlasClimate climate) {
		this.biomes = biomes;
		this.climate = climate;
	}

	@Override
	@Nullable
	public BiomeMap.Shade shade(@Nullable ResourceKey<Biome> biome) {
		return biome == null ? null : this.shades.computeIfAbsent(biome, key -> shade(key, this.biomes.getHolderOrThrow(key)));
	}

	@Override
	public int atlasColor(@Nullable ResourceKey<Biome> biome) {
		if (biome == null) return 0;
		var cache = this.atlas;
		if (cache == null) cache = this.startAtlas();
		return cache.computeIfAbsent(biome, key -> this.biomes.getHolder(key).map(holder -> this.ink(key, holder)).orElse(0));
	}

	private synchronized Map<ResourceKey<Biome>, Integer> startAtlas() {
		if (this.atlas == null) this.atlas = new ConcurrentHashMap<>();
		return this.atlas;
	}

	private int ink(ResourceKey<Biome> key, Holder<Biome> biome) {
		Kind kind = kind(biome);
		AtlasClimate.Point point = (this.climate == null ? AtlasClimate.empty() : this.climate).point(key, biome.value());
		var family = AtlasPalette.valueOf(kind.name());
		if (kind == Kind.SNOW && named(biome, "ice", "frozen")) family = AtlasPalette.ICE;
		if (kind == Kind.MOUNTAIN && point.temperature() < 0) family = AtlasPalette.COLD_ROCK;
		if (kind == Kind.GRASSLAND && is(biome, MUSHROOM)) family = AtlasPalette.MYCELIUM;
		int ink = AtlasPalette.mix(family.rgb, AtlasPalette.climate(point.temperature(), point.humidity()), 0.35F);
		float maxSaturation = 0.42F;
		if (biome.is(net.minecraft.tags.BiomeTags.IS_NETHER)) {
			ink = AtlasPalette.NETHER.rgb;
			maxSaturation = 0.40F;
		} else if (biome.is(net.minecraft.tags.BiomeTags.IS_END)) {
			ink = named(biome, "highlands", "midlands") ? AtlasPalette.END_HIGHLANDS.rgb : AtlasPalette.END.rgb;
			maxSaturation = 0.40F;
		} else {
			var effects = biome.value().getSpecialEffects();
			var override = effects.getFoliageColorOverride().or(effects::getGrassColorOverride);
			if (override.isPresent()) {
				Hsb leaves = Hsb.of(override.get());
				float hue = landHue(leaves.hue());
				int calm = new Hsb(hue, Math.clamp(leaves.saturation(), 0.12F, 0.38F), Math.clamp(leaves.brightness(), 0.46F, 0.80F)).rgb();
				ink = AtlasPalette.mix(ink, calm, 0.35F);
			}
		}
		Hsb color = Hsb.of(ink);
		int random = Mth.murmurHash3Mixer(key.location().toString().hashCode());
		boolean snow = kind == Kind.SNOW || kind == Kind.SNOWY_FOREST;
		float hue = color.hue() + 4.0F * spread(random, 0);
		return RenderMode.rgba((snow ? hue : landHue(hue)) / FULL_CIRCLE,
			Math.clamp(color.saturation() + 0.025F * spread(random, 1), snow ? 0.07F : 0.10F, maxSaturation),
			Math.clamp(color.brightness() + 0.03F * spread(random, 2), 0.46F, 0.86F));
	}

	private static float landHue(float hue) {
		if (hue < 190.0F || hue > 235.0F) return hue;
		return hue < 212.5F ? 189.0F : 236.0F;
	}

	@Override
	public int ground(Cell cell, Levels levels) {
		return RenderMode.BIOME_TYPE.getColor(cell, levels);
	}

	/** Low land has the colour itself; the height adds as much as in the other views. */
	@Override
	public float brightness(BiomeMap.Shade shade, float height) {
		return Math.min(1.0F, shade.brightness() + RenderMode.HEIGHT_STRENGTH * height);
	}

	private static BiomeMap.Shade shade(ResourceKey<Biome> key, Holder<Biome> biome) {
		Kind kind = kind(biome);
		Hsb color = kind.color;
		if (kind == Kind.SNOW && named(biome, "ice", "frozen")) color = ICE;
		if (kind == Kind.GRASSLAND && is(biome, MUSHROOM)) color = MYCELIUM;
		if (WITH_LEAVES_OF_THEIR_OWN.contains(kind)) color = withOwnLeaves(color, biome.value());
		int random = Mth.murmurHash3Mixer(key.location().toString().hashCode());
		return new BiomeMap.Shade(kind.ordinal(), (color.hue() + HUE_SPREAD * spread(random, 0)) / FULL_CIRCLE,
			Math.clamp(color.saturation() + SATURATION_SPREAD * spread(random, 1), 0.0F, 1.0F), Math.clamp(color.brightness() + BRIGHTNESS_SPREAD * spread(random, 2), 0.0F, 1.0F));
	}

	/** One of three numbers from -1 to 1 that a hash holds. */
	private static float spread(int random, int which) {
		return 2.0F * (random >>> which * SPREAD_BITS & SPREAD_STEPS) / SPREAD_STEPS - 1.0F;
	}

	static Kind kind(Holder<Biome> biome) {
		float temperature = biome.value().getBaseTemperature();
		boolean rain = biome.value().hasPrecipitation();
		boolean freezing = temperature <= 0.15F && rain;
		if ((freezing || is(biome, SNOWY)) && is(biome, WOODED)) return Kind.SNOWY_FOREST;
		if (freezing || is(biome, SNOWY_OR_ICY)) return Kind.SNOW;
		if (is(biome, BADLANDS)) return Kind.BADLANDS;
		if (is(biome, SANDY) || temperature >= 1.5F && !rain && !is(biome, SAVANNA) || named(biome, "desert", "dune")) return Kind.DESERT;
		if (is(biome, SAVANNA) || temperature >= 1.1F && !rain) return Kind.SAVANNA;
		if (is(biome, JUNGLE)) return Kind.JUNGLE;
		if (is(biome, SWAMP) || biome.value().getSpecialEffects().getGrassColorModifier() == GrassColorModifier.SWAMP) return Kind.SWAMP;
		if (is(biome, CONIFEROUS)) return Kind.CONIFERS;
		boolean cold = temperature <= 0.35F;
		if ((is(biome, MOUNTAIN) || cold && is(biome, HILL)) && !is(biome, OPEN)) return Kind.MOUNTAIN;
		if (is(biome, FOREST)) return Kind.FOREST;
		return cold ? Kind.CONIFERS : Kind.GRASSLAND;
	}

	private static Hsb withOwnLeaves(Hsb kind, Biome biome) {
		var effects = biome.getSpecialEffects();
		Optional<Integer> own = effects.getFoliageColorOverride().or(effects::getGrassColorOverride);
		if (own.isEmpty()) return kind;
		Hsb leaves = Hsb.of(own.get());
		int calm = new Hsb(leaves.hue(),Math.clamp(leaves.saturation(), OWN_MIN_SATURATION, OWN_MAX_SATURATION), Math.clamp(leaves.brightness(), OWN_MIN_BRIGHTNESS, OWN_MAX_BRIGHTNESS)).rgb();
		// Not the hues are mixed: between two of them can lie a third that neither has.
		int base = kind.rgb();
		Hsb mixed = Hsb.of(mixed(calm, base, 16) << 16 | mixed(calm, base, 8) << 8 | mixed(calm, base, 0));
		// With room for what the biomes of a kind differ by.
		float from = WATER_FROM - HUE_SPREAD, to = WATER_TO + HUE_SPREAD, hue = mixed.hue();
		if (hue <= from || hue >= to) return mixed;
		return new Hsb(hue - from < to - hue ? from : to, mixed.saturation(), mixed.brightness());
	}

	private static int mixed(int own, int kind, int shift) {
		return Math.round((own >> shift & 0xFF) * OWN_PART + (kind >> shift & 0xFF) * (1.0F - OWN_PART));
	}

	private static boolean is(Holder<Biome> biome, List<TagKey<Biome>> anyOf) {
		for (TagKey<Biome> tag : anyOf) {
			if (biome.is(tag)) return true;
		}
		return false;
	}

	private static boolean named(Holder<Biome> biome, String... parts) {
		String path = biome.unwrapKey().map(key -> key.location().getPath()).orElse("");
		for (String part : parts) {
			if (path.contains(part)) return true;
		}
		return false;
	}

	private static List<TagKey<Biome>> tags(String... names) {
		return Arrays.stream(names).map(name -> TagKey.create(Registries.BIOME, ResourceLocation.parse(name))).toList();
	}
}
