package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * The final biome at each sample and the picture made from them, immutable after the frame worker finishes.
 */
final class BiomeMap {
	private static final float OTHER_BIOME = 0.84F, OTHER_GROUP = 0.78F;
	/** In place of a group's number, for water, beaches and ground without a biome's colour. */
	private static final int NO_GROUP = -1;

	private final int size;
	/** Null where nobody knows one. */
	private final ResourceKey<Biome>[] biomes;
	private final int[] colors;

	/** Who knows the biomes. One thread asks once for each sample, row by row. */
	@FunctionalInterface
	interface Places {
		default void frame(BiomeGround.Frame frame) {}

		/** @return null where it cannot be said */
		@Nullable
		ResourceKey<Biome> biome(Cell cell, int x, int z);
	}

	/** The colours of the biomes. */
	interface Look {
		/** @return null for no biome, and for one without a colour of its own */
		@Nullable
		Shade shade(@Nullable ResourceKey<Biome> biome);

		/** The Atlas ink for a known key, zero for an unknown one. */
		default int atlasColor(@Nullable ResourceKey<Biome> biome) {
			Shade shade = this.shade(biome);
			return shade == null ? 0 : RenderMode.rgba(shade.hue(), shade.saturation(), shade.brightness());
		}

		/** The colour of a place whose biome has no shade, as {@link #color} gives it. */
		int ground(Cell cell, Levels levels);

		/** How bright a colour is where the ground has this height, from 0 at the water to 1 at the top of the world. No brighter than 1. */
		float brightness(Shade shade, float height);
	}

	/**
	 * The colour of one biome, as {@link java.awt.Color#RGBtoHSB} has it.
	 *
	 * @param group the same number, from 0 on, for biomes that belong together: the line between two groups is darker
	 */
	record Shade(int group, float hue, float saturation, float brightness) {
	}

	private BiomeMap(int size, ResourceKey<Biome>[] biomes, int[] colors) {
		this.size = size;
		this.biomes = biomes;
		this.colors = colors;
	}

	static BiomeMap atlas(CellLookup cells, int size, Levels levels, Places places, Look look, BooleanSupplier current, float step) {
		return atlas(cells, size, levels, places, look, current, step, false);
	}

	static BiomeMap atlas(CellLookup cells, int size, Levels levels, Places places, Look look, BooleanSupplier current, float step, boolean solid) {
		return atlas(cells, size, levels, places, look, current, step, solid, levels.waterY);
	}

	static BiomeMap atlas(CellLookup cells, int size, Levels levels, Places places, Look look, BooleanSupplier current, float step, boolean solid, int oceanSpan) {
		if (cells instanceof BiomeGround.Frame frame) places.frame(frame);
		@SuppressWarnings("unchecked")
		ResourceKey<Biome>[] biomes = new ResourceKey[size * size];
		int[] colors = new int[size * size];
		AtlasRelief relief = new AtlasRelief(size, levels, step, solid, oceanSpan);
		for (int z = 0; z < size; z++) {
			if (!current.getAsBoolean()) throw new CancellationException("Atlas preview superseded");
			for (int x = 0; x < size; x++) {
				int at = z * size + x;
				Cell cell = cells.lookup(x, z);
				ResourceKey<Biome> biome = places.biome(cell, x, z);
				int ink = look.atlasColor(biome);
				biomes[at] = ink == 0 ? null : biome;
				colors[at] = relief.sample(at, cell, ink);
			}
		}
		relief.light(colors, current);
		return new BiomeMap(size, biomes, colors);
	}

	/** @param size of the frame's side in samples; {@code cells} is asked from 0 on */
	static BiomeMap of(CellLookup cells, int size, Levels levels, Places places, Look look) {
		return of(cells, size, levels, places, look, () -> true);
	}

	static BiomeMap of(CellLookup cells, int size, Levels levels, Places places, Look look, BooleanSupplier current) {
		if (cells instanceof BiomeGround.Frame frame) places.frame(frame);
		@SuppressWarnings("unchecked")
		ResourceKey<Biome>[] biomes = new ResourceKey[size * size];
		int[] groups = new int[size * size];
		int[] colors = new int[size * size];
		for (int z = 0; z < size; z++) {
			if (!current.getAsBoolean()) throw new CancellationException("Biome preview superseded");
			for (int x = 0; x < size; x++) {
				int at = z * size + x;
				Cell cell = cells.lookup(x, z);
				biomes[at] = places.biome(cell, x, z);
				groups[at] = NO_GROUP;
				colors[at] = RenderMode.waterOrBeach(cell, levels);
				if (colors[at] != 0) continue;
				Shade shade = look.shade(biomes[at]);
				if (shade == null) {
					colors[at] = look.ground(cell, levels);
					continue;
				}
				groups[at] = shade.group();
				colors[at] = RenderMode.rgba(shade.hue(), shade.saturation(), look.brightness(shade, RenderMode.heightBand(cell, levels)));
			}
		}
		pressBorders(size, biomes, groups, colors);
		return new BiomeMap(size, biomes, colors);
	}

	// Each border belongs to the sample left of it or above it, so that it is never two pixels wide.
	private static void pressBorders(int size, ResourceKey<Biome>[] biomes, int[] groups, int[] colors) {
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				int at = z * size + x;
				if (groups[at] == NO_GROUP) continue;
				float right = x + 1 < size ? border(at, at + 1, biomes, groups) : 1.0F;
				float below = z + 1 < size ? border(at, at + size, biomes, groups) : 1.0F;
				colors[at] = darker(colors[at], Math.min(right, below));
			}
		}
	}

	private static float border(int at, int beside, ResourceKey<Biome>[] biomes, int[] groups) {
		if (groups[beside] == NO_GROUP || biomes[beside] == biomes[at]) return 1.0F;
		return groups[beside] == groups[at] ? OTHER_BIOME : OTHER_GROUP;
	}

	private static int darker(int color, float factor) {
		if (factor == 1.0F) return color;
		int low = Math.round((color & 0xFF) * factor);
		int middle = Math.round((color >> 8 & 0xFF) * factor);
		int high = Math.round((color >> 16 & 0xFF) * factor);
		return color & 0xFF000000 | high << 16 | middle << 8 | low;
	}

	/** @return as {@code NativeImage} stores it, 0xAABBGGRR */
	int color(int x, int z) {
		return this.colors[z * this.size + x];
	}

	@Nullable
	ResourceKey<Biome> biome(int x, int z) {
		return this.biomes[z * this.size + x];
	}

	/** By the name the game shows in the player's language, or by its id where it has none; empty where no biome is known. */
	Component biomeName(int x, int z) {
		ResourceKey<Biome> biome = this.biome(x, z);
		return biome == null ? Component.empty() : name(biome);
	}

	/** The name of a biome, made from its ID where no language has one. */
	static Component name(ResourceKey<Biome> biome) {
		var id = biome.location();
		return Component.translatableWithFallback(Util.makeDescriptionId("biome", id), readable(id.getPath()));
	}

	/** "old_growth_taiga" as "Old Growth Taiga". */
	private static String readable(String path) {
		return Arrays.stream(path.split("[_/]")).filter(word -> !word.isEmpty())
			.map(word -> word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1)).collect(Collectors.joining(" "));
	}
}
