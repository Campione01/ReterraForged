package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.PrimitiveCodec;

final class FluvialSettingCodecs {
	static final Codec<Boolean> BOOLEAN = new PrimitiveCodec<>() {
		@Override
		public <T> DataResult<Boolean> read(DynamicOps<T> ops, T input) {
			if (input instanceof JsonElement && !(input instanceof JsonPrimitive primitive && primitive.isBoolean())) {
				return DataResult.error(() -> "Expected a boolean fluvial setting, got " + input);
			}
			return ops.getBooleanValue(input);
		}

		@Override
		public <T> T write(DynamicOps<T> ops, Boolean value) {
			return ops.createBoolean(value);
		}
	};

	static final Codec<Integer> EXACT_INT = new PrimitiveCodec<>() {
		@Override
		public <T> DataResult<Integer> read(DynamicOps<T> ops, T input) {
			return readDecimal(ops, input).flatMap(number -> {
				try {
					return DataResult.success(number.intValueExact());
				} catch (ArithmeticException invalid) {
					return DataResult.error(() -> "Expected an exact signed 32-bit integer, got " + number);
				}
			});
		}

		@Override
		public <T> T write(DynamicOps<T> ops, Integer value) {
			return ops.createInt(value);
		}
	};

	private FluvialSettingCodecs() {
	}

	static Codec<Integer> intRange(int minimum, int maximum) {
		return EXACT_INT.validate(Codec.checkRange(minimum, maximum));
	}

	static Codec<Double> doubleRange(double minimum, double maximum) {
		var checkDecimalRange = Codec.checkRange(BigDecimal.valueOf(minimum), BigDecimal.valueOf(maximum));
		return new PrimitiveCodec<Double>() {
			@Override
			public <T> DataResult<Double> read(DynamicOps<T> ops, T input) {
				return readDecimal(ops, input).flatMap(checkDecimalRange).map(BigDecimal::doubleValue);
			}

			@Override
			public <T> T write(DynamicOps<T> ops, Double value) {
				return ops.createDouble(value);
			}
		}.validate(Codec.checkRange(minimum, maximum));
	}

	private static <T> DataResult<BigDecimal> readDecimal(DynamicOps<T> ops, T input) {
		if (input instanceof JsonElement && !(input instanceof JsonPrimitive primitive && primitive.isNumber())) {
			return DataResult.error(() -> "Expected a numeric fluvial setting, got " + input);
		}
		return ops.getNumberValue(input).flatMap(number -> {
			try {
				if (number instanceof Float) {
					return DataResult.success(BigDecimal.valueOf(number.doubleValue()));
				}
				return DataResult.success(new BigDecimal(number.toString()));
			} catch (NumberFormatException invalid) {
				return DataResult.error(() -> "Expected a finite decimal fluvial setting, got " + number);
			}
		});
	}

	/** Accept sparse input while keeping the released preset fields in the encoder's output. */
	static <A> MapCodec<A> existingField(Codec<A> codec, String name, A defaultValue) {
		return MapCodec.of(codec.fieldOf(name), codec.optionalFieldOf(name, defaultValue));
	}

	static <A> Codec<A> strictMap(MapCodec<A> codec) {
		return strictMap(codec, null);
	}

	static <A> Codec<A> strictMap(MapCodec<A> codec, @Nullable String decodeOnlyIgnoredField) {
		return new MapCodec<A>() {
			@Override
			public <T> DataResult<A> decode(DynamicOps<T> ops, MapLike<T> input) {
				var fields = codec.keys(ops).collect(Collectors.toCollection(LinkedHashSet::new));
				T ignored = decodeOnlyIgnoredField == null ? null : ops.createString(decodeOnlyIgnoredField);
				T empty = ops.empty();
				// JsonOps map lookup treats a present null as absent. Inspect raw entries first.
				for (var entries = input.entries().iterator(); entries.hasNext();) {
					var entry = entries.next();
					if (ignored != null && ignored.equals(entry.getFirst())) continue;
					if (!fields.contains(entry.getFirst())) {
						return DataResult.error(() -> "Unknown fluvial field " + entry.getFirst() + ", expected one of " + fields);
					}
					if (entry.getSecond() == null || Objects.equals(entry.getSecond(), empty)) {
						return DataResult.error(() -> "Expected a value for fluvial field " + entry.getFirst());
					}
				}
				return codec.decode(ops, input);
			}

			@Override
			public <T> RecordBuilder<T> encode(A value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
				return codec.encode(value, ops, prefix);
			}

			@Override
			public <T> Stream<T> keys(DynamicOps<T> ops) {
				return codec.keys(ops);
			}
		}.codec();
	}
}
