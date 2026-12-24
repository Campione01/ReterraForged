package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.world.level.block.SnowLayerBlock;

/**
 * Snow that lies in layers of different height, off by default. A saved preset leaves the group out while every value stands at its
 * default, and no hydrology identity contains it: snow lies on the finished ground.
 */
public class SnowLayerSettings {
	/** The group's key in the miscellaneous settings. */
	public static final String KEY = "snowLayers";
	/** The most layers a column can get. Shallower snow shrinks to this height, it is not cut off. */
	public static final Bounds MAX_LAYERS = new Bounds("maxLayers", 2, SnowLayerBlock.MAX_HEIGHT, SnowLayerBlock.MAX_HEIGHT);
	/** From trough to crest, at eight layers a block. 0 leaves the plain steps of the ground. */
	public static final Bounds WAVE_HEIGHT_LAYERS = new Bounds("waveHeightLayers", 0, SnowLayerBlock.MAX_HEIGHT, 3);
	/** The mean distance from crest to crest. */
	public static final Bounds WAVE_WIDTH_BLOCKS = new Bounds("waveWidthBlocks", 8, 64, 24);
	/** Steeper ground keeps a single layer. */
	public static final Bounds MAX_SLOPE_DEGREES = new Bounds("maxSlopeDegrees", 10, 90, 50);

	private static final Codec<SnowLayerSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PresetCodecs.strictOptionalField(Codec.BOOL, "enabled", false).forGetter((o) -> o.enabled),
		MAX_LAYERS.field().forGetter((o) -> o.maxLayers),
		WAVE_HEIGHT_LAYERS.field().forGetter((o) -> o.waveHeightLayers),
		WAVE_WIDTH_BLOCKS.field().forGetter((o) -> o.waveWidthBlocks),
		MAX_SLOPE_DEGREES.field().forGetter((o) -> o.maxSlopeDegrees)
	).apply(instance, SnowLayerSettings::new));

	static final MapCodec<SnowLayerSettings> FIELD = MapCodec.of(
		CODEC.optionalFieldOf(KEY).comap(settings -> settings.isDefault() ? Optional.empty() : Optional.of(settings)),
		PresetCodecs.strictOptionalFieldFrom(CODEC, KEY, SnowLayerSettings::new)
	);

	public boolean enabled;
	public int maxLayers;
	public int waveHeightLayers;
	public int waveWidthBlocks;
	public int maxSlopeDegrees;

	public SnowLayerSettings() {
		this(false, MAX_LAYERS.initial, WAVE_HEIGHT_LAYERS.initial, WAVE_WIDTH_BLOCKS.initial, MAX_SLOPE_DEGREES.initial);
	}

	public SnowLayerSettings(boolean enabled, int maxLayers, int waveHeightLayers, int waveWidthBlocks, int maxSlopeDegrees) {
		this.enabled = enabled;
		this.maxLayers = maxLayers;
		this.waveHeightLayers = waveHeightLayers;
		this.waveWidthBlocks = waveWidthBlocks;
		this.maxSlopeDegrees = maxSlopeDegrees;
	}

	public SnowLayerSettings copy() {
		return new SnowLayerSettings(this.enabled, this.maxLayers, this.waveHeightLayers, this.waveWidthBlocks, this.maxSlopeDegrees);
	}

	private boolean isDefault() {
		return !this.enabled && this.maxLayers == MAX_LAYERS.initial && this.waveHeightLayers == WAVE_HEIGHT_LAYERS.initial
			&& this.waveWidthBlocks == WAVE_WIDTH_BLOCKS.initial && this.maxSlopeDegrees == MAX_SLOPE_DEGREES.initial;
	}

	/** One whole-number value: its key, the ends of its slider, which a preset file may not exceed either, and its default. */
	public record Bounds(String key, int min, int max, int initial) {
		private MapCodec<Integer> field() {
			return PresetCodecs.strictOptionalField(Codec.intRange(this.min, this.max), this.key, this.initial);
		}
	}
}
