package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.PrimitiveCodec;

final class PresetCodecs {
	private PresetCodecs() {
	}

	private static <T> DataResult<Number> number(DynamicOps<T> ops, T input) {
		if (input instanceof JsonPrimitive value && !value.isNumber()) {
			return DataResult.error(() -> "Expected a number, got " + value);
		}
		return ops.getNumberValue(input);
	}

	static Codec<Float> finite(float min, float max) {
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

	static Codec<Integer> exactInt(int min, int max) {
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

	private static final Codec<Boolean> SWITCH = new PrimitiveCodec<>() {
		@Override
		public <T> DataResult<Boolean> read(DynamicOps<T> ops, T input) {
			if (input instanceof JsonPrimitive value && !value.isBoolean()) {
				return DataResult.error(() -> "Expected a switch, got " + value);
			}
			return ops.getBooleanValue(input);
		}

		@Override
		public <T> T write(DynamicOps<T> ops, Boolean value) {
			return ops.createBoolean(value);
		}
	};

	static MapCodec<Boolean> offByDefault(String name) {
		return omittedAtDefault(SWITCH, name, false);
	}

	static <A> MapCodec<A> strictOptionalField(Codec<A> codec, String name, A defaultValue) {
		return strictOptionalFieldFrom(codec, name, () -> defaultValue);
	}

	/** Reads like {@link #strictOptionalField}, and writes only a value that differs from the default. */
	static <A> MapCodec<A> omittedAtDefault(Codec<A> codec, String name, A defaultValue) {
		return omittedAtDefault(codec, name, () -> defaultValue, defaultValue::equals);
	}

	/** Absent mutable groups get a fresh instance, including when two presets come from the same input. */
	static <A> MapCodec<A> omittedAtDefault(Codec<A> codec, String name, Supplier<A> defaultValue, Predicate<A> isDefault) {
		return MapCodec.of(
			codec.optionalFieldOf(name).comap(value -> isDefault.test(value) ? Optional.empty() : Optional.of(value)),
			strictOptionalFieldFrom(codec, name, defaultValue)
		);
	}

	static MapCodec<Integer> omittedAtDefault(SnowLayerSettings.Bounds bounds) {
		return omittedAtDefault(Codec.intRange(bounds.min(), bounds.max()), bounds.key(), bounds.initial());
	}

	static <A> MapCodec<A> strictOptionalFieldFrom(Codec<A> codec, String name, Supplier<A> defaultValue) {
		return new MapCodec<>() {
			@Override
			public <T> DataResult<A> decode(DynamicOps<T> ops, MapLike<T> input) {
				T value = input.get(name);
				if (value != null) {
					return codec.parse(ops, value);
				}
				// JsonOps can mask a present null from get while keeping its entry.
				T key = ops.createString(name);
				if (input.entries().anyMatch(entry -> key.equals(entry.getFirst()))) {
					return DataResult.error(() -> name + " must be a value");
				}
				return DataResult.success(defaultValue.get());
			}

			@Override
			public <T> RecordBuilder<T> encode(A input, DynamicOps<T> ops, RecordBuilder<T> prefix) {
				return prefix.add(name, codec.encodeStart(ops, input));
			}

			@Override
			public <T> Stream<T> keys(DynamicOps<T> ops) {
				return Stream.of(ops.createString(name));
			}

			@Override
			public String toString() {
				return "StrictOptionalField[" + name + ": " + codec + "]";
			}
		};
	}
}
