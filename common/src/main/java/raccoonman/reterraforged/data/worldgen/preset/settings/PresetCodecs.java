package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.function.Supplier;
import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;

final class PresetCodecs {
	private PresetCodecs() {
	}

	static <A> MapCodec<A> strictOptionalField(Codec<A> codec, String name, A defaultValue) {
		return strictOptionalFieldFrom(codec, name, () -> defaultValue);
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