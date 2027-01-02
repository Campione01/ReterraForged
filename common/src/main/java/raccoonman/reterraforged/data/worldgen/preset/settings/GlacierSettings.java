package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** Valley glaciers. The mountain control changes ice formation only, leaving terrain heights alone. */
public class GlacierSettings {
	public static final String KEY = "glaciers";
	public static final int MIN_COUNT = 1;
	public static final int MAX_COUNT = 4;
	public static final float MIN_MOUNTAINS = 0.2F;
	public static final float MAX_MOUNTAINS = 1.5F;
	private static final float DEFAULT_REACH = 0.5F;
	private static final float DEFAULT_THICKNESS = 0.5F;
	private static final float DEFAULT_COLD = 0.5F;
	private static final float DEFAULT_CREVASSES = 0.5F;
	private static final float DEFAULT_MOUNTAINS = 0.7F;

	private static final Codec<Float> FRACTION = PresetCodecs.finite(0.0F, 1.0F);
	public static final Codec<GlacierSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PresetCodecs.offByDefault("enabled").forGetter(o -> o.enabled),
		PresetCodecs.omittedAtDefault(PresetCodecs.exactInt(MIN_COUNT, MAX_COUNT), "count", MIN_COUNT).forGetter(o -> o.count),
		PresetCodecs.omittedAtDefault(FRACTION, "reach", DEFAULT_REACH).forGetter(o -> o.reach),
		PresetCodecs.omittedAtDefault(FRACTION, "thickness", DEFAULT_THICKNESS).forGetter(o -> o.thickness),
		PresetCodecs.omittedAtDefault(FRACTION, "cold", DEFAULT_COLD).forGetter(o -> o.cold),
		PresetCodecs.omittedAtDefault(FRACTION, "crevasses", DEFAULT_CREVASSES).forGetter(o -> o.crevasses),
		PresetCodecs.omittedAtDefault(PresetCodecs.finite(MIN_MOUNTAINS, MAX_MOUNTAINS), "mountains", DEFAULT_MOUNTAINS).forGetter(o -> o.mountains),
		PresetCodecs.offByDefault("tunnels").forGetter(o -> o.tunnels),
		PresetCodecs.offByDefault("meltwater").forGetter(o -> o.meltwater)
	).apply(instance, GlacierSettings::new));
	public static final MapCodec<GlacierSettings> FIELD = PresetCodecs.omittedAtDefault(CODEC, KEY,
		GlacierSettings::new, GlacierSettings::isDefault);

	public boolean enabled;
	/** Maximum number of glaciers in a selected square. */
	public int count;
	public float reach;
	public float thickness;
	public float cold;
	public float crevasses;
	public float mountains;
	public boolean tunnels;
	public boolean meltwater;

	public GlacierSettings() {
		this(false, MIN_COUNT, DEFAULT_REACH, DEFAULT_THICKNESS, DEFAULT_COLD, DEFAULT_CREVASSES, DEFAULT_MOUNTAINS, false, false);
	}

	public GlacierSettings(boolean enabled, int count, float reach, float thickness, float cold, float crevasses,
			float mountains, boolean tunnels, boolean meltwater) {
		this.enabled = enabled;
		this.count = count;
		this.reach = reach;
		this.thickness = thickness;
		this.cold = cold;
		this.crevasses = crevasses;
		this.mountains = mountains;
		this.tunnels = tunnels;
		this.meltwater = meltwater;
	}

	public GlacierSettings copy() {
		return new GlacierSettings(this.enabled, this.count, this.reach, this.thickness, this.cold, this.crevasses,
			this.mountains, this.tunnels, this.meltwater);
	}

	private boolean isDefault() {
		return !this.enabled && this.count == MIN_COUNT && this.reach == DEFAULT_REACH && this.thickness == DEFAULT_THICKNESS
			&& this.cold == DEFAULT_COLD && this.crevasses == DEFAULT_CREVASSES && this.mountains == DEFAULT_MOUNTAINS
			&& !this.tunnels && !this.meltwater;
	}
}
