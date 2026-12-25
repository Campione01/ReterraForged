package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.stream.Stream;

import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.PrimitiveCodec;

/** Strict codecs shared by the filter record and its nested records, kept outside FilterSettings to avoid init cycles. */
final class FilterSettingsCodecs {
	private FilterSettingsCodecs() {
	}

	static <A> Codec<A> strictMap(String section, MapCodec<A> codec) {
		MapCodec<A> strict = new MapCodec<>() {
			@Override
			public <T> DataResult<A> decode(DynamicOps<T> ops, MapLike<T> input) {
				var fields = codec.keys(ops).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
				for (var entries = input.entries().iterator(); entries.hasNext();) {
					var entry = entries.next();
					if (!fields.contains(entry.getFirst())) {
						return DataResult.error(() -> "Unknown " + section + " field " + entry.getFirst() + ", expected one of " + fields);
					}
					if (entry.getSecond() == null || Objects.equals(entry.getSecond(), ops.empty())) {
						return DataResult.error(() -> "Expected a value for " + section + " field " + entry.getFirst());
					}
					if (entry.getSecond() instanceof JsonPrimitive value && !value.isNumber()) {
						return DataResult.error(() -> "Expected a number for " + section + "." + entry.getFirst());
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
		};
		return strict.codec();
	}

	static Codec<Float> finiteFloatRange(float minimum, float maximum) {
		return Codec.FLOAT.validate(value -> Float.isFinite(value) && value >= minimum && value <= maximum
			? DataResult.success(value)
			: DataResult.error(() -> "Expected a finite number in [" + minimum + ", " + maximum + "], got " + value));
	}

	// Codec.INT truncates fractional inputs and may overflow before validating the range.
	static Codec<Integer> exactIntRange(int minimum, int maximum) {
		return new PrimitiveCodec<Integer>() {
			@Override
			public <T> DataResult<Integer> read(DynamicOps<T> ops, T input) {
				return ops.getNumberValue(input).flatMap(number -> {
					try {
						return DataResult.success(new BigDecimal(number.toString()).intValueExact());
					} catch (ArithmeticException | NumberFormatException invalid) {
						return DataResult.error(() -> "Expected an integer, got " + number);
					}
				});
			}

			@Override
			public <T> T write(DynamicOps<T> ops, Integer value) {
				return ops.createInt(value);
			}
		}.validate(Codec.checkRange(minimum, maximum));
	}
}
