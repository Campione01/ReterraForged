package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import com.mojang.serialization.Codec;
import net.minecraft.util.StringRepresentable;

public enum FluvialQuality implements StringRepresentable {
	DRAFT(3), FAST(6), BALANCED(12), DETAILED(24);

	public static final Codec<FluvialQuality> CODEC = StringRepresentable.fromEnum(FluvialQuality::values);
	private final int nodeBudget;

	FluvialQuality(int mebinodes) {
		this.nodeBudget = mebinodes << 20;
	}

	public int nodeBudget() {
		return this.nodeBudget;
	}

	@Override
	public String getSerializedName() {
		return name();
	}
}
