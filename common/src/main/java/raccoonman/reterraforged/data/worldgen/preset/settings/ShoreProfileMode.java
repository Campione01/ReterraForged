package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import net.minecraft.util.StringRepresentable;

public enum ShoreProfileMode implements StringRepresentable {
	COASTAL("coastal"),
	LEGACY_DEPTH("legacy_depth"),
	OFF("off");

	public static final Codec<ShoreProfileMode> CODEC = StringRepresentable.fromEnum(ShoreProfileMode::values);

	private final String serializedName;

	ShoreProfileMode(String serializedName) {
		this.serializedName = serializedName;
	}

	@Override
	public String getSerializedName() {
		return this.serializedName;
	}
}
