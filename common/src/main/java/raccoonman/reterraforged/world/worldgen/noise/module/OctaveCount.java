package raccoonman.reterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;

/** Read the count before a noise constructor indexes its signals or allocates weights. */
public final class OctaveCount {
	public static final MapCodec<Integer> FIELD = Codec.INT.validate(count -> count < 0
		? DataResult.error(() -> "octaves must not be negative, got " + count)
		: DataResult.success(count)).fieldOf("octaves");

	private OctaveCount() {}
}
