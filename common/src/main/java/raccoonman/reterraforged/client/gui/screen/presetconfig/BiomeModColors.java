package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;

/**
 * A colour for each biome mod, by its place in the list of the page, and shades of it for the mod's biomes. The colours keep away from the
 * blue of water and stay apart for eyes that do not tell red from green.
 */
final class BiomeModColors {
	private static final int[] FIRST = { 0x429C62, 0xE0982E, 0xB24236, 0x74509C, 0xDE86B4, 0xE8E082, 0x78C6AE };
	private static final float FULL_CIRCLE = 360.0F;
	private static final float HUE_START = 25.0F, GOLDEN_ANGLE = 137.508F;
	private static final float WATER_FROM = 185.0F, WATER_TO = 245.0F, PAST_WATER = 42.0F;
	private static final float DARK_SATURATION = 0.62F, DARK_BRIGHTNESS = 0.64F;
	private static final float LIGHT_SATURATION = 0.44F, LIGHT_BRIGHTNESS = 0.84F;

	/** From the lightest shade to the darkest: what the mod's saturation is multiplied with, and what is added to its brightness. */
	private static final float[] SHADE_SATURATION = { 0.62F, 0.78F, 0.92F, 1.04F, 1.12F, 1.18F };
	private static final float[] SHADE_BRIGHTNESS = { 0.20F, 0.11F, 0.04F, -0.05F, -0.13F, -0.21F };
	/** Biomes that follow each other in the mod's list get shades far apart. */
	private static final int[] SHADE_ORDER = { 0, 3, 5, 1, 4, 2 };
	/** Degrees that the hue is turned by in each further round through the shades. */
	private static final float[] ROUND_HUE = { 0.0F, 5.0F, -5.0F };
	private static final float MIN_SATURATION = 0.18F, MAX_SATURATION = 0.88F;
	private static final float MIN_BRIGHTNESS = 0.28F, MAX_BRIGHTNESS = 0.95F;

	private final Map<String, Integer> mods = new HashMap<>();
	private final Map<ResourceKey<Biome>, BiomeMap.Shade> biomes = new HashMap<>();

	/** @param mods in the order of the page's list */
	BiomeModColors(List<BiomeOverview.Mod> mods) {
		for (int place = 0; place < mods.size(); place++) {
			BiomeOverview.Mod mod = mods.get(place);
			int color = color(place);
			this.mods.put(mod.id(), color);
			float[] base = Color.RGBtoHSB(color >> 16 & 0xFF, color >> 8 & 0xFF, color & 0xFF, null);
			for (int index = 0; index < mod.biomes().size(); index++) {
				this.biomes.put(mod.biomes().get(index), shade(place, base, index));
			}
		}
	}

	/** @return the colour of the mod itself as 0xAARRGGBB */
	int mod(String id) {
		return this.mods.get(id);
	}

	/** @return null without a biome, and for one that is in no mod's list, as those of the sea, the rivers and the beaches are */
	@Nullable
	BiomeMap.Shade biome(@Nullable ResourceKey<Biome> biome) {
		return this.biomes.get(biome);
	}

	private static int color(int place) {
		if (place < FIRST.length) return 0xFF000000 | FIRST[place];
		int number = place + 1;
		float hue = (HUE_START + number * GOLDEN_ANGLE) % FULL_CIRCLE;
		while (hue >= WATER_FROM && hue <= WATER_TO) hue += PAST_WATER;
		return number % 2 == 0 ? Color.HSBtoRGB(hue / FULL_CIRCLE, DARK_SATURATION, DARK_BRIGHTNESS)
			: Color.HSBtoRGB(hue / FULL_CIRCLE, LIGHT_SATURATION, LIGHT_BRIGHTNESS);
	}

	private static BiomeMap.Shade shade(int mod, float[] base, int index) {
		int step = SHADE_ORDER[index % SHADE_ORDER.length];
		float turned = ROUND_HUE[index / SHADE_ORDER.length % ROUND_HUE.length];
		return new BiomeMap.Shade(mod, base[0] + turned / FULL_CIRCLE, Math.clamp(base[1] * SHADE_SATURATION[step], MIN_SATURATION, MAX_SATURATION),
			Math.clamp(base[2] + SHADE_BRIGHTNESS[step], MIN_BRIGHTNESS, MAX_BRIGHTNESS));
	}
}
