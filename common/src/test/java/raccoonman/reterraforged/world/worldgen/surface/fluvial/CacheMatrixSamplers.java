package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.data.worldgen.TerrainProvider;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.ToFloatFunction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.ClampToNearestUnit;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/** Row 7 and row 8 have different climate flags and different behaviour at +16. Keep their results separate. */
final class CacheMatrixSamplers {
	private static final Field[] FIELDS = Field.values();
	private static final CubicSpline<float[], ToFloatFunction<float[]>> FACTOR = TerrainProvider.overworldFactor(
		axis(Field.CONTINENT), axis(Field.EROSION), axis(Field.WEIRDNESS), ToFloatFunction.IDENTITY.comap((float[] values) -> {
			double ridge = values[Field.WEIRDNESS.ordinal()];
			return (float) (-3 * (Math.abs(Math.abs(ridge) - 2.0 / 3) - 1.0 / 3));
		}), false);

	private static ToFloatFunction<float[]> axis(Field field) {
		return ToFloatFunction.IDENTITY.comap(values -> values[field.ordinal()]);
	}

	interface Output {
		void put(String metric, int x, int z, Object value);
	}

	static void read(GeneratorContext context, ChunkPos pos, Tile.Chunk local, Climate.ParameterList<ResourceKey<Biome>> table,
			Output out, Runnable restoreState) {
		// A fresh remembered cell per noise chunk and state. All wrapped fields of one chunk share it.
		var cache = new CellSampler.Cache2d();
		DensityFunction[] direct = new DensityFunction[FIELDS.length], wrapped = new DensityFunction[FIELDS.length];
		for (Field field : FIELDS) {
			var sampler = new CellSampler(() -> context.lookup, field);
			direct[field.ordinal()] = sampler;
			wrapped[field.ordinal()] = sampler.new CacheChunk(local, cache, pos.x, pos.z);
		}
		grid(context, pos, direct, "direct.", table, out);
		restoreState.run();
		grid(context, pos, wrapped, "chunk.", table, out);
		restoreState.run();
	}

	private static void grid(GeneratorContext context, ChunkPos pos, DensityFunction[] functions, String path,
			Climate.ParameterList<ResourceKey<Biome>> table, Output out) {
		var shape = context.preset.world().properties;
		var clamp = new ClampToNearestUnit(functions[Field.HEIGHT.ordinal()], shape.terrainScaler());
		for (int dz = 0; dz <= 16; dz += 4) {
			for (int dx = 0; dx <= 16; dx += 4) {
				int x = pos.getMinBlockX() + dx, z = pos.getMinBlockZ() + dz;
				var point = new SinglePointContext(x, 64, z);
				float[] values = new float[FIELDS.length];
				for (Field field : FIELDS) {
					float value = (float) functions[field.ordinal()].compute(point);
					values[field.ordinal()] = value;
					out.put(path + field.name(), x, z, value);
				}
				double clamped = clamp.compute(point);
				out.put(path + "unitY", x, z, (int) (clamped * shape.terrainScaler()));
				// Downstream projections, not a patched NoiseChunk, biome source, aquifer or structure start.
				double offset = (NoiseRouterData.GLOBAL_OFFSET - 0.5F) + 2 * clamped;
				if (path.equals("direct.")) {
					// PresetNoiseRouterData.climateDepth in RTF mode at Y=64, vanilla overworld table.
					var target = Climate.target(values[Field.TEMPERATURE.ordinal()], values[Field.MOISTURE.ordinal()],
						values[Field.CONTINENT.ordinal()], values[Field.EROSION.ordinal()], (float) (0.5 + offset - 0.205),
						values[Field.WEIRDNESS.ordinal()]);
					out.put("biome64Model", x, z, table.findValue(target).location());
				} else {
					out.put("preliminaryModel", x, z, preliminary(shape.worldHeight, -shape.worldDepth, offset, FACTOR.apply(values)));
				}
			}
		}
	}

	// Unblended factor spline, RTF offset/gradient, noiseGradientDensity, slideOverworld and the vanilla 8-block scan.
	// This models an isolated query at each grid point; an actual aquifer may never ask for that point.
	private static int preliminary(int top, int bottom, double offset, float factor) {
		for (int y = top; y >= bottom; y -= 8) {
			double product = (1 - y / 128.0 + offset) * factor;
			double initial = Math.clamp((product < 0 ? product : 4 * product) - 90.0 / 128, -64.0, 64.0);
			double slide = Math.min(1, (y - bottom) / 24.0);
			if (15.0 / 128 + slide * (initial - 15.0 / 128) > 0.390625) return y;
		}
		return Integer.MAX_VALUE;
	}
}
