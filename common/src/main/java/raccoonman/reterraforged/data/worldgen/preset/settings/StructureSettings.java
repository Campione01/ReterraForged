package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;

import com.google.common.collect.ImmutableMap;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.structure.StructureSet;

public class StructureSettings {
	public static final Codec<StructureSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.unboundedMap(ResourceKey.codec(Registries.STRUCTURE_SET), StructureSetEntry.CODEC).fieldOf("structures").forGetter((s) -> s.entries),
		PresetCodecs.offByDefault("fitVillageSlope").forGetter(s -> s.fitVillageSlope)
	).apply(instance, StructureSettings::new));
	
	public Map<ResourceKey<StructureSet>, StructureSetEntry> entries;
	public boolean fitVillageSlope;
	
	// ResourceKey hashes by identity, so a hash map would save the structures in a different order on every run.
	public StructureSettings(Map<ResourceKey<StructureSet>, StructureSetEntry> entries) {
		this(entries, false);
	}

	private StructureSettings(Map<ResourceKey<StructureSet>, StructureSetEntry> entries, boolean fitVillageSlope) {
		this.entries = new LinkedHashMap<>(entries);
		this.fitVillageSlope = fitVillageSlope;
	}
	
	public StructureSettings() {
		this(ImmutableMap.of());
	}
	
	public StructureSettings copy() {
		Map<ResourceKey<StructureSet>, StructureSetEntry> entries = new LinkedHashMap<>();
		for(Entry<ResourceKey<StructureSet>, StructureSetEntry> entry : this.entries.entrySet()) {
			entries.put(entry.getKey(), entry.getValue().copy());
		}
		return new StructureSettings(entries, this.fitVillageSlope);
	}
	
	public static class StructureSetEntry {
		public static final Codec<StructureSetEntry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("spacing").forGetter((s) -> s.spacing),
			Codec.INT.fieldOf("separation").forGetter((s) -> s.separation),
			Codec.INT.fieldOf("salt").forGetter((s) -> s.salt),
			Codec.BOOL.fieldOf("disabled").forGetter((s) -> s.disabled)
		).apply(instance, StructureSetEntry::new));
		
		public int spacing;
		public int separation;
		public int salt;
		public boolean disabled;
		
		public StructureSetEntry(int spacing, int separation, int salt, boolean disabled) {
			this.spacing = spacing;
			this.separation = separation;
			this.salt = salt;
			this.disabled = disabled;
		}
		
		public StructureSetEntry copy() {
			return new StructureSetEntry(this.spacing, this.separation, this.salt, this.disabled);
		}
	}
}
