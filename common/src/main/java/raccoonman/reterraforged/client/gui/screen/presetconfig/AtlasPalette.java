package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;

/** Atlas inks in RGB, converted once to the ABGR used by both preview textures. */
enum AtlasPalette {
	SNOWY_FOREST(0xA2BDBA),
	SNOW(0xCED9DE),
	ICE(0xBDD3DE),
	BADLANDS(0xBA876B),
	DESERT(0xD6C79A),
	SAVANNA(0xB0B376),
	JUNGLE(0x538559),
	SWAMP(0x6B8565),
	CONIFERS(0x5E8772),
	MOUNTAIN(0xA39B8F),
	COLD_ROCK(0x939E9B),
	FOREST(0x6E9965),
	GRASSLAND(0x9AB880),
	MYCELIUM(0x947E91),
	NETHER(0xA66A5A),
	END(0x667D80),
	END_HIGHLANDS(0xC4BE9B),

	ROCK(0x7C7A76),
	SHALLOWS(0xBEDBE3),
	SHELF(0x92BDD1),
	MID_SEA(0x6292B5),
	DEEP_SEA(0x3F6B91),
	POLAR_SEA(0x98B4C4),
	TROPICAL_SEA(0x75B8BE),
	COAST(0x4B7582),
	SURF(0xD4E7EC),
	WETLAND(0x5D8F82),
	RIVER(0x4282B8),
	FROZEN_RIVER(0x9BC4DE),
	LAKE(0x6AA8D4),
	FROZEN_LAKE(0xB4D6E8),
	LAKE_EDGE(0x4C82AD),
	FROZEN_LAKE_EDGE(0x8AB2CC);

	final int rgb;
	final int abgr;

	AtlasPalette(int rgb) {
		this.rgb = rgb;
		this.abgr = Integer.reverseBytes(rgb << 8 | 0xFF);
	}

	/** A source that cannot supply an ID still has a climate. Stay in the same family of inks. */
	static AtlasPalette climate(BiomeType type) {
		return switch (type) {
			case TROPICAL_RAINFOREST -> JUNGLE;
			case SAVANNA -> SAVANNA;
			case DESERT -> DESERT;
			case TEMPERATE_RAINFOREST, TEMPERATE_FOREST -> FOREST;
			case GRASSLAND, STEPPE -> GRASSLAND;
			case COLD_STEPPE, TAIGA -> CONIFERS;
			case TUNDRA -> SNOW;
			case ALPINE -> MOUNTAIN;
		};
	}

	// From dry to wet, each row from polar to hot. All inks are within the muted climate gamut.
	private static final float[] TEMPERATURE = { -0.8F, -0.3F, 0.05F, 0.4F, 0.8F };
	private static final float[] HUMIDITY = { -0.75F, -0.25F, 0.05F, 0.35F, 0.75F };
	private static final AtlasPalette[][] CLIMATE = {
		{ SNOW, COLD_ROCK, MOUNTAIN, SAVANNA, DESERT },
		{ SNOW, COLD_ROCK, GRASSLAND, SAVANNA, DESERT },
		{ SNOW, CONIFERS, GRASSLAND, GRASSLAND, SAVANNA },
		{ SNOWY_FOREST, CONIFERS, FOREST, FOREST, JUNGLE },
		{ SNOWY_FOREST, CONIFERS, SWAMP, JUNGLE, JUNGLE }
	};

	static int climate(float temperature, float humidity) {
		float x = index(TEMPERATURE, temperature), y = index(HUMIDITY, humidity);
		int left = Math.min(3, (int) x), low = Math.min(3, (int) y);
		return mix(row(low, left, x - left), row(low + 1, left, x - left), y - low);
	}

	private static float index(float[] knots, float value) {
		for (int i = 1; i < knots.length; i++) {
			if (value <= knots[i]) return i - 1 + Math.max(0, (value - knots[i - 1]) / (knots[i] - knots[i - 1]));
		}
		return knots.length - 1;
	}

	private static int row(int y, int x, float t) {
		return mix(CLIMATE[y][x].rgb, CLIMATE[y][x + 1].rgb, t);
	}

	static int mix(int from, int to, float amount) {
		int result = 0;
		for (int shift = 0; shift < 24; shift += 8) {
			int a = from >>> shift & 255, b = to >>> shift & 255;
			result |= Math.round(a + (b - a) * amount) << shift;
		}
		return result;
	}

	/** Mix an opaque ink into a pixel without changing its coverage. */
	int tint(int abgr, float amount) {
		int color = abgr & 0xFF000000;
		for (int shift = 0; shift < 24; shift += 8) {
			int from = abgr >>> shift & 0xFF;
			int to = this.abgr >>> shift & 0xFF;
			color |= Math.round(from + (to - from) * amount) << shift;
		}
		return color;
	}
}
