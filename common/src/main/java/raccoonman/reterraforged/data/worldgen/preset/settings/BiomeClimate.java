package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;

import net.minecraft.util.StringRepresentable;

/** The five climates of the land, from the coldest to the hottest. */
public enum BiomeClimate implements StringRepresentable {
	SNOW("snow"),
	COLD("cold"),
	TEMPERATE("temperate"),
	WARM("warm"),
	HOT_AND_DRY("hot_and_dry");

	public static final Codec<BiomeClimate> CODEC = StringRepresentable.fromEnum(BiomeClimate::values);

	private final String serializedName;

	BiomeClimate(String serializedName) {
		this.serializedName = serializedName;
	}

	@Override
	public String getSerializedName() {
		return this.serializedName;
	}
}
