package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import com.mojang.serialization.Codec;
import net.minecraft.util.StringRepresentable;

public enum FluvialWorldPolicy implements StringRepresentable {
	FOLLOWS_EXPLORATION(1, "follows_exploration"),
	PRECOMPUTED_SET_ONLY(2, "precomputed_set_only");

	public static final Codec<FluvialWorldPolicy> CODEC = StringRepresentable.fromEnum(FluvialWorldPolicy::values);

	private final int storedId;
	private final String serializedName;

	FluvialWorldPolicy(int storedId, String serializedName) {
		this.storedId = storedId;
		this.serializedName = serializedName;
	}

	@Override
	public String getSerializedName() {
		return this.serializedName;
	}

	public int storedId() {
		return this.storedId;
	}

	public static FluvialWorldPolicy fromStoredId(int id) {
		return switch (id) {
			case 1 -> FOLLOWS_EXPLORATION;
			case 2 -> PRECOMPUTED_SET_ONLY;
			default -> throw new IllegalArgumentException("Unknown fluvial world policy " + id);
		};
	}
}
