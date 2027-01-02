package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Frame-local slopes and shores in world axes, computed before either preview projects the land. */
final class AtlasRelief {
	private static final byte LAND = 0, SEA = 1, RIVER = 2, LAKE = 3, FROZEN_LAKE = 4;
	private static final float CONTOUR = 32.0F;

	private final int size;
	private final Levels levels;
	private final float step, gain, oceanSpan, landSpan;
	private final boolean solid;
	private final float[] heights;
	private final byte[] surfaces;

	AtlasRelief(int size, Levels levels, float step, boolean solid, int oceanSpan) {
		this.size = size;
		this.levels = levels;
		this.step = step;
		this.solid = solid;
		this.oceanSpan = Math.max(1, oceanSpan);
		this.landSpan = Math.max(1, levels.worldHeight - levels.waterY);
		this.gain = levels.unit / (float) Math.sqrt(step);
		this.heights = new float[size * size];
		this.surfaces = new byte[size * size];
	}

	int sample(int at, Cell cell, int ink) {
		float height = (PreviewSurfaceHeight.top(cell, true) - this.levels.water) * this.levels.worldHeight;
		byte surface = surface(cell, height);
		if (surface == LAKE && cell.fluvialLakeLandBiome != null) {
			int top = WaterSurfaceResolver.topBlock(cell.fluvialWaterLevel, this.levels);
			if (FluvialMarks.freezes(cell.fluvialLakeLandBiome.getBaseTemperature(), top)) surface = FROZEN_LAKE;
		} else if (surface == LAKE && cell.temperature <= Temperature.LEVEL_0.max()) {
			surface = FROZEN_LAKE;
		}
		this.heights[at] = height;
		this.surfaces[at] = surface;
		return ground(cell, height, ink, surface, this.oceanSpan);
	}

	static boolean water(Cell cell, float height) {
		return surface(cell, height) != LAND;
	}

	private static byte surface(Cell cell, float height) {
		byte form = cell.fluvialLandform;
		if (form == FluvialLandform.LAKE) return LAKE;
		if (FluvialLandform.holdsWater(form)) return RIVER;
		if (form == FluvialLandform.SEA) return SEA;
		// A dry bank or delta can still carry ocean terrain from before the overlay.
		if (form != FluvialLandform.NONE) return LAND;
		if (cell.terrain.isLake()) return LAKE;
		if (cell.terrain.isRiver()) return RIVER;
		return height < 0 || cell.terrain.isShallowOcean() || cell.terrain.isDeepOcean() ? SEA : LAND;
	}

	/** Unlit ink when only a single cell is available. Height is in blocks above the sea. */
	static int ground(Cell cell, float height, int ink) {
		byte surface = surface(cell, height);
		if (surface == LAKE && cell.temperature <= Temperature.LEVEL_0.max()) surface = FROZEN_LAKE;
		return ground(cell, height, ink, surface, WorldSettings.Properties.DEFAULT_OCEAN_DEPTH);
	}

	private static int ground(Cell cell, float height, int ink, byte surface, float oceanSpan) {
		if (surface == SEA) return sea(-height / oceanSpan, cell.temperature);
		if (surface == LAKE) return AtlasPalette.LAKE.abgr;
		if (surface == FROZEN_LAKE) return AtlasPalette.FROZEN_LAKE.abgr;
		if (surface == RIVER) return river(AtlasPalette.RIVER.abgr, cell.temperature, 1);
		if (ink == 0) ink = AtlasPalette.climate(cell.biome).abgr;
		return cell.fluvialWetland || cell.terrain.isWetland() ? AtlasPalette.WETLAND.tint(ink, 0.22F) : ink;
	}

	/** The same cold gradient on sampled channels and subpixel water marks. */
	static int river(int abgr, float temperature, float share) {
		Temperature cold = Temperature.LEVEL_1;
		float ice = unit((cold.max() - temperature) / (cold.max() - cold.min()));
		int water = AtlasPalette.FROZEN_RIVER.tint(AtlasPalette.RIVER.abgr, ice);
		return abgr & 0xFF000000 | AtlasPalette.mix(abgr, water, unit(share));
	}

	static int depthInk(float depth) {
		float d = unit(depth);
		if (d < 0.20F) return AtlasPalette.SHELF.tint(AtlasPalette.SHALLOWS.abgr, d / 0.20F);
		if (d < 0.55F) return AtlasPalette.MID_SEA.tint(AtlasPalette.SHELF.abgr, (d - 0.20F) / 0.35F);
		return AtlasPalette.DEEP_SEA.tint(AtlasPalette.MID_SEA.abgr, (d - 0.55F) / 0.45F);
	}

	/** Give climate one fifth of the tint, keeping the luminance of the depth ramp. */
	static int sea(float depth, float temperature) {
		int base = depthInk(depth);
		int climate = AtlasPalette.TROPICAL_SEA.tint(AtlasPalette.POLAR_SEA.abgr, unit((temperature + 1) * 0.5F));
		float offset = 0.20F * (luminance(base) - luminance(climate));
		int color = base & 0xFF000000;
		for (int shift = 0; shift < 24; shift += 8) {
			int from = base >>> shift & 255, tint = climate >>> shift & 255;
			color |= Math.round(0.80F * from + 0.20F * tint + offset) << shift;
		}
		return color;
	}

	private static float luminance(int abgr) {
		return 0.2126F * (abgr & 255) + 0.7152F * (abgr >>> 8 & 255) + 0.0722F * (abgr >>> 16 & 255);
	}

	void light(int[] colors, BooleanSupplier current) {
		for (int z = 0; z < this.size; z++) {
			if (!current.getAsBoolean()) throw new CancellationException("Atlas lighting superseded");
			for (int x = 0; x < this.size; x++) {
				int at = z * this.size + x;
				byte surface = this.surfaces[at];
				if (surface == RIVER) continue;
				if (surface == LAKE || surface == FROZEN_LAKE) {
					if (this.beside(at, x, z, LAND)) colors[at] = surface == LAKE ? AtlasPalette.LAKE_EDGE.abgr : AtlasPalette.FROZEN_LAKE_EDGE.abgr;
					continue;
				}
				float fx = this.rise(at, x, 1, 1), fz = this.rise(at, z, this.size, 1);
				float dx = this.gain * (0.55F * 140 * fx + 0.45F * 50 * this.rise(at, x, 1, 3));
				float dz = this.gain * (0.55F * 140 * fz + 0.45F * 50 * this.rise(at, z, this.size, 3));
				float directional = 0.707F * (dx + dz) / (float) Math.sqrt(dx * dx + dz * dz + 1.8F);
				float rise = (float) Math.sqrt(fx * fx + fz * fz);
				float height = this.heights[at];
				if (surface == SEA) {
					float distance = Math.min(Math.abs(height + 0.25F * this.oceanSpan), Math.abs(height + 0.55F * this.oceanSpan));
					float light = Math.clamp(1.0F + directional * 0.10F, 0.90F, 1.09F);
					int sea = lit(colors[at], light * (1.0F - 0.03F * line(distance, rise)), 0);
					colors[at] = this.beside(at, x, z, LAND) ? AtlasPalette.SURF.tint(sea, 0.12F) : sea;
				} else {
					float contour = contour(height, rise, rise / this.step);
					int land = land(colors[at], height / this.landSpan, directional, contour, this.solid);
					colors[at] = this.beside(at, x, z, SEA) ? AtlasPalette.COAST.tint(land, 0.30F) : land;
				}
			}
		}
	}

	private boolean beside(int at, int x, int z, byte surface) {
		return x > 0 && this.surfaces[at - 1] == surface || x + 1 < this.size && this.surfaces[at + 1] == surface
			|| z > 0 && this.surfaces[at - this.size] == surface || z + 1 < this.size && this.surfaces[at + this.size] == surface;
	}

	// Shorten the central difference at an outside edge instead of wrapping to the far side of the tile.
	private float rise(int at, int position, int stride, int radius) {
		int back = Math.min(position, radius), forward = Math.min(this.size - 1 - position, radius);
		return back + forward == 0 ? 0 : (this.heights[at + forward * stride] - this.heights[at - back * stride]) / (back + forward);
	}

	static float contour(float height, float rise, float slope) {
		float level = CONTOUR * Math.round(height / CONTOUR);
		return level <= 0 ? 0 : line(Math.abs(height - level), rise) * unit((0.85F - slope) / 0.55F);
	}

	private static float line(float distance, float rise) {
		return rise <= 0 ? 0 : unit(1.0F - distance / rise);
	}

	static int land(int ink, float inlandElev, float directional, float contour, boolean solid) {
		float light = solid ? Math.clamp(1.0F + directional * 0.10F, 0.90F, 1.10F) : Math.clamp(1.0F + directional * 0.22F, 0.76F, 1.20F);
		float lift = solid ? 0.94F + 0.12F * unit(inlandElev) : 0.96F + 0.10F * unit(inlandElev);
		return lit(ink, light * lift * (1.0F - 0.035F * contour), directional);
	}

	private static int lit(int ink, float factor, float directional) {
		float sun = Math.max(0, directional), shade = Math.max(0, -directional);
		int red = soft((ink & 255) * factor * (1.0F + 0.025F * sun - 0.022F * shade));
		int green = soft((ink >>> 8 & 255) * factor * (1.0F + 0.012F * sun - 0.006F * shade));
		int blue = soft((ink >>> 16 & 255) * factor * (1.0F - 0.010F * sun + 0.028F * shade));
		return ink & 0xFF000000 | blue << 16 | green << 8 | red;
	}

	private static int soft(float channel) {
		return Math.round(channel > 226 ? 226 + 29 * (channel - 226) / (channel - 226 + 29) : channel);
	}

	static int side(int abgr) {
		int rock = AtlasPalette.ROCK.abgr;
		int red = Math.round((abgr & 255) * 0.74F * 0.65F + (rock & 255) * 0.35F);
		int green = Math.round((abgr >>> 8 & 255) * 0.77F * 0.65F + (rock >>> 8 & 255) * 0.35F);
		int blue = Math.round((abgr >>> 16 & 255) * 0.83F * 0.65F + (rock >>> 16 & 255) * 0.35F);
		return abgr & 0xFF000000 | blue << 16 | green << 8 | red;
	}

	private static float unit(float value) {
		return Math.clamp(value, 0.0F, 1.0F);
	}
}
