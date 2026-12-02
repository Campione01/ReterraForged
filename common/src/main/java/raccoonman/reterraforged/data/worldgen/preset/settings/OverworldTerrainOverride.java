package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.StringRepresentable;

/** Overrides the automatic policy for a stem using the Overworld noise settings. */
public record OverworldTerrainOverride(Kind kind, boolean exclude) {
	public static final OverworldTerrainOverride DEFAULT = new OverworldTerrainOverride(Kind.MIRROR, false);
	public static final Codec<OverworldTerrainOverride> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Kind.CODEC.optionalFieldOf("kind", Kind.MIRROR).forGetter(OverworldTerrainOverride::kind),
		Codec.BOOL.optionalFieldOf("exclude", false).forGetter(OverworldTerrainOverride::exclude)
	).apply(instance, OverworldTerrainOverride::new));

	public enum Kind implements StringRepresentable {
		MIRROR("mirror"),
		TERRAIN("terrain");

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);
		private final String id;

		Kind(String id) {
			this.id = id;
		}

		@Override
		public String getSerializedName() {
			return this.id;
		}
	}
}
