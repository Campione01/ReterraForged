package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.math.BigDecimal;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.gson.JsonPrimitive;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.PrimitiveCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Erosion;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Phacelle;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Smoothing;

final class FilterSettingsCodecs {
	private static final MapCodec<Phacelle> PHACELLE = RecordCodecBuilder.mapCodec(instance -> instance.group(
		finite(0.01F, 4.0F).fieldOf("scale").forGetter(o -> o.scale),
		finite(0.001F, 200.0F).fieldOf("strengthMultiplier").forGetter(o -> o.strengthMultiplier),
		finite(0.001F, 1.0F).fieldOf("gullySharpness").forGetter(o -> o.gullySharpness),
		exactInt(1, 8).fieldOf("octaves").forGetter(o -> o.octaves),
		finite(0.01F, 5.0F).fieldOf("lacunarity").forGetter(o -> o.lacunarity),
		finite(0.01F, 1.0F).fieldOf("gain").forGetter(o -> o.gain),
		finite(0.01F, 5.0F).fieldOf("phacelleScale").forGetter(o -> o.phacelleScale),
		finite(0.0F, 1.0F).fieldOf("phacelleOffset").forGetter(o -> o.phacelleOffset),
		finite(0.0F, 1.0F).fieldOf("phacelleNormalization").forGetter(o -> o.phacelleNormalization),
		finite(0.1F, 5.0F).fieldOf("slopeOnset").forGetter(o -> o.slopeOnset),
		finite(0.0F, 5.0F).fieldOf("slopeOnsetLength").forGetter(o -> o.slopeOnsetLength),
		finite(0.01F, 5.0F).fieldOf("slopeOnsetPower").forGetter(o -> o.slopeOnsetPower),
		finite(0.01F, 200.0F).fieldOf("roundingMin").forGetter(o -> o.roundingMin),
		finite(0.01F, 200.0F).fieldOf("roundingMax").forGetter(o -> o.roundingMax)
	).apply(instance, Phacelle::new));

	// The Phacelle tile border is sized for at most five passes of radius five.
	private static final Codec<Smoothing> BOUNDED_SMOOTHING = RecordCodecBuilder.create(instance -> instance.group(
		exactInt(0, 5).fieldOf("iterations").forGetter(o -> o.iterations),
		finite(0, 5).fieldOf("smoothingRadius").forGetter(o -> o.smoothingRadius),
		finite(0, 1).fieldOf("smoothingRate").forGetter(o -> o.smoothingRate)
	).apply(instance, Smoothing::new));

	private FilterSettingsCodecs() {
	}

	static Codec<FilterSettings> filters() {
		MapCodec<FilterSettings> droplets = RecordCodecBuilder.mapCodec(instance -> instance.group(
			Erosion.DROPLETS.codec().fieldOf("erosion").forGetter(o -> o.erosion),
			Smoothing.CODEC.fieldOf("smoothing").forGetter(o -> o.smoothing)
		).apply(instance, FilterSettings::new));
		MapCodec<FilterSettings> slope = RecordCodecBuilder.mapCodec(instance -> instance.group(
			phacelle().fieldOf("erosion").forGetter(o -> o.erosion),
			BOUNDED_SMOOTHING.fieldOf("smoothing").forGetter(o -> o.smoothing)
		).apply(instance, FilterSettings::new));
		var dropKeys = keys(Erosion.DROPLETS);
		return new MapCodec<FilterSettings>() {
			@Override
			public <T> DataResult<FilterSettings> decode(DynamicOps<T> ops, MapLike<T> input) {
				return isPhacelle(ops, input.get("erosion"), dropKeys)
					.flatMap(local -> (local ? slope : droplets).decode(ops, input));
			}

			@Override
			public <T> RecordBuilder<T> encode(FilterSettings value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
				return (value.erosion.isPhacelle() ? slope : droplets).encode(value, ops, prefix);
			}

			@Override
			public <T> Stream<T> keys(DynamicOps<T> ops) {
				return droplets.keys(ops);
			}
		}.codec();
	}

	private static Codec<Erosion> phacelle() {
		return PHACELLE.codec().xmap(settings -> {
			var erosion = new Erosion();
			erosion.phacelle = settings;
			return erosion;
		}, erosion -> erosion.phacelle);
	}

	static Codec<Erosion> erosion(MapCodec<Erosion> legacy) {
		var droplets = legacy.codec();
		var slope = phacelle();
		var dropKeys = keys(legacy);
		return new Codec<>() {
			@Override
			public <T> DataResult<Pair<Erosion, T>> decode(DynamicOps<T> ops, T input) {
				return isPhacelle(ops, input, dropKeys).flatMap(local -> (local ? slope : droplets).decode(ops, input));
			}

			@Override
			public <T> DataResult<T> encode(Erosion value, DynamicOps<T> ops, T prefix) {
				return (value.isPhacelle() ? slope : droplets).encode(value, ops, prefix);
			}
		};
	}

	private static final Set<String> SLOPE_KEYS = keys(PHACELLE);

	private static <T> DataResult<Boolean> isPhacelle(DynamicOps<T> ops, T input, Set<String> dropKeys) {
		if (input == null) return DataResult.error(() -> "Missing filters.erosion");
		// Compressed records identify the method by slot count instead of field names.
		if (ops.compressMaps()) {
			return ops.getStream(input).flatMap(values -> {
				long count = values.count();
				if (count == dropKeys.size()) return DataResult.success(false);
				if (count == SLOPE_KEYS.size()) return DataResult.success(true);
				return DataResult.error(() -> "Unexpected filters.erosion field count " + count);
			});
		}
		return ops.getMap(input).flatMap(fields -> {
			boolean drop = false, slope = false;
			String unknown = null;
			for (var it = fields.entries().iterator(); it.hasNext();) {
				String key = ops.getStringValue(it.next().getFirst()).result().orElse("");
				if (dropKeys.contains(key)) drop = true;
				else if (SLOPE_KEYS.contains(key)) slope = true;
				else if (unknown == null) unknown = key;
			}
			if (drop && slope) return DataResult.error(() -> "filters.erosion mixes droplet and Phacelle fields");
			if (unknown != null) {
				String field = unknown;
				return DataResult.error(() -> "Unknown filters.erosion field " + field);
			}
			if (!drop && !slope) return DataResult.error(() -> "Missing droplet or Phacelle fields in filters.erosion");
			return DataResult.success(slope);
		});
	}

	private static Set<String> keys(MapCodec<?> codec) {
		return codec.keys(JsonOps.INSTANCE).map(key -> key.getAsString()).collect(Collectors.toUnmodifiableSet());
	}

	private static <T> DataResult<Number> number(DynamicOps<T> ops, T input) {
		if (input instanceof JsonPrimitive value && !value.isNumber()) {
			return DataResult.error(() -> "Expected a number, got " + value);
		}
		return ops.getNumberValue(input);
	}

	private static Codec<Float> finite(float min, float max) {
		return new PrimitiveCodec<Float>() {
			@Override
			public <T> DataResult<Float> read(DynamicOps<T> ops, T input) {
				return number(ops, input).map(Number::floatValue);
			}

			@Override
			public <T> T write(DynamicOps<T> ops, Float value) {
				return ops.createFloat(value);
			}
		}.validate(value -> Float.isFinite(value) && value >= min && value <= max
			? DataResult.success(value)
			: DataResult.error(() -> "Expected a finite number in [" + min + ", " + max + "], got " + value));
	}

	private static Codec<Integer> exactInt(int min, int max) {
		return new PrimitiveCodec<Integer>() {
			@Override
			public <T> DataResult<Integer> read(DynamicOps<T> ops, T input) {
				return number(ops, input).flatMap(value -> {
					try {
						return DataResult.success(new BigDecimal(value.toString()).intValueExact());
					} catch (ArithmeticException | NumberFormatException invalid) {
						return DataResult.error(() -> "Expected an integer, got " + value);
					}
				});
			}

			@Override
			public <T> T write(DynamicOps<T> ops, Integer value) {
				return ops.createInt(value);
			}
		}.validate(Codec.checkRange(min, max));
	}
}
