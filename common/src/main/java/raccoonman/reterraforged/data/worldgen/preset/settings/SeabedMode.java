package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import net.minecraft.util.StringRepresentable;

public enum SeabedMode implements StringRepresentable {
	UNCLAMPED("unclamped"),
	LEGACY_ZERO("legacy_zero");

	public static final Codec<SeabedMode> CODEC = StringRepresentable.fromEnum(SeabedMode::values);

	private final String serializedName;

	SeabedMode(String serializedName) {
		this.serializedName = serializedName;
	}

	@Override
	public String getSerializedName() {
		return this.serializedName;
	}
}
