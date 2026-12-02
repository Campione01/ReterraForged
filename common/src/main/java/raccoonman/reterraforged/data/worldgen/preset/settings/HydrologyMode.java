package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;

import net.minecraft.util.StringRepresentable;

public enum HydrologyMode implements StringRepresentable {
	FLAT,
	REALISTIC;

	public static final Codec<HydrologyMode> CODEC = StringRepresentable.fromEnum(HydrologyMode::values);

	@Override
	public String getSerializedName() {
		return this.name();
	}
}
