package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.SavedData;

/** The persisted index is an observation, never authority for selection or reference counts. */
final class LocateSavedData extends SavedData {
	static final int VERSION = 1;
	static final String FILE_NAME = "rtf_structure_locate";
	static final Factory<LocateSavedData> FACTORY = new Factory<>(LocateSavedData::new, LocateSavedData::read, null);
	private static final int MAX_HINTS = 4096;

	private record Key(ResourceKey<Structure> structure, ChunkPos chunk) { }

	private final Map<Key, StructureLocateService.Target> hints = new LinkedHashMap<>();
	private String scope = "";
	private long generation;

	static LocateSavedData read(CompoundTag nbt, HolderLookup.Provider registries) {
		LocateSavedData data = new LocateSavedData();
		if (nbt.getInt("version") != VERSION) return data;
		data.scope = nbt.getString("scope");
		data.generation = nbt.getLong("generation");
		ListTag entries = nbt.getList("starts", Tag.TAG_COMPOUND);
		if (entries.size() > MAX_HINTS) return data;
		for (int index = 0; index < entries.size(); index++) {
			CompoundTag entry = entries.getCompound(index);
			ResourceLocation name = ResourceLocation.tryParse(entry.getString("structure"));
			if (name == null || !entry.contains("chunk", Tag.TAG_LONG) || !entry.contains("position", Tag.TAG_LONG)) continue;
			ResourceKey<Structure> key = ResourceKey.create(Registries.STRUCTURE, name);
			ChunkPos chunk = new ChunkPos(entry.getLong("chunk"));
			data.hints.put(new Key(key, chunk), new StructureLocateService.Target(key, chunk, BlockPos.of(entry.getLong("position"))));
		}
		return data;
	}

	long open(String scope) {
		if (!scope.equals(this.scope)) this.hints.clear();
		this.scope = scope;
		this.generation++;
		this.setDirty();
		return this.generation;
	}

	long invalidate() {
		this.hints.clear();
		this.generation++;
		this.setDirty();
		return this.generation;
	}

	boolean hasHint(ChunkPos chunk, ResourceKey<Structure> key) {
		return this.hints.containsKey(new Key(key, chunk));
	}

	void remember(StructureLocateService.Target target) {
		Key key = new Key(target.structure(), target.chunk());
		if (target.equals(this.hints.put(key, target))) return;
		if (this.hints.size() > MAX_HINTS) this.hints.remove(this.hints.keySet().iterator().next());
		this.setDirty();
	}

	@Override
	public CompoundTag save(CompoundTag nbt, HolderLookup.Provider registries) {
		nbt.putInt("version", VERSION);
		nbt.putString("scope", this.scope);
		nbt.putLong("generation", this.generation);
		ListTag entries = new ListTag();
		for (var target : this.hints.values()) {
			CompoundTag entry = new CompoundTag();
			entry.putString("structure", target.structure().location().toString());
			entry.putLong("chunk", target.chunk().toLong());
			entry.putLong("position", target.position().asLong());
			entries.add(entry);
		}
		nbt.put("starts", entries);
		return nbt;
	}
}
