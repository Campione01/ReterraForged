package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import net.minecraft.util.StringRepresentable;

public enum IslandGenerationMode implements StringRepresentable {
	LEGACY,
	ENHANCED;

	public static final Codec<IslandGenerationMode> CODEC = StringRepresentable.fromEnum(IslandGenerationMode::values);

	@Override
	public String getSerializedName() {
		return this.name();
	}
}
