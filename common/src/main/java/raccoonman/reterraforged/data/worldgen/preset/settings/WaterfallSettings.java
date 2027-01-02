package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** The tall-fall choice survives switching waterfalls off and back on. */
public class WaterfallSettings {
	public static final String KEY = "waterfalls";
	public static final Codec<WaterfallSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PresetCodecs.offByDefault("enabled").forGetter(o -> o.enabled),
		PresetCodecs.offByDefault("tallFalls").forGetter(o -> o.tallFalls)
	).apply(instance, WaterfallSettings::new));
	public static final MapCodec<WaterfallSettings> FIELD = PresetCodecs.omittedAtDefault(CODEC, KEY,
		WaterfallSettings::new, settings -> !settings.enabled && !settings.tallFalls);

	public boolean enabled;
	public boolean tallFalls;

	public WaterfallSettings() {
		this(false, false);
	}

	public WaterfallSettings(boolean enabled, boolean tallFalls) {
		this.enabled = enabled;
		this.tallFalls = tallFalls;
	}

	public WaterfallSettings copy() {
		return new WaterfallSettings(this.enabled, this.tallFalls);
	}
}
