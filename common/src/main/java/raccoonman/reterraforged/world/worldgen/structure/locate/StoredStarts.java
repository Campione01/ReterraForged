package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletionException;

import org.jetbrains.annotations.Nullable;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

/** What starts in a stored chunk, read from its file as {@link net.minecraft.world.level.levelgen.structure.StructureCheck} does. */
final class StoredStarts {
	private static final String STRUCTURES = "structures";
	private static final String STARTS = "starts";

	private StoredStarts() { }

	/**
	 * Search thread; it waits for the file.
	 *
	 * @return the structures that start there, or null when the file does not tell: there is none, or it was written by another version of
	 *         the game, and then only the chunk system can bring it up to date
	 * @throws CompletionException when it cannot be read
	 */
	static @Nullable Set<ResourceLocation> read(ChunkScanAccess storage, ChunkPos chunk) {
		var fields = new CollectFields(new FieldSelector(IntTag.TYPE, SharedConstants.DATA_VERSION_TAG),
			new FieldSelector(STRUCTURES, CompoundTag.TYPE, STARTS));
		HydrologySearch.await(storage.scanChunk(chunk, fields));
		if (!(fields.getResult() instanceof CompoundTag root)
				|| root.getInt(SharedConstants.DATA_VERSION_TAG) != SharedConstants.getCurrentVersion().getDataVersion().getVersion()
				|| !root.getCompound(STRUCTURES).contains(STARTS, Tag.TAG_COMPOUND)) {
			return null;
		}
		CompoundTag starts = root.getCompound(STRUCTURES).getCompound(STARTS);
		Set<ResourceLocation> found = new HashSet<>();
		for (String name : starts.getAllKeys()) {
			CompoundTag start = starts.getCompound(name);
			ResourceLocation structure = ResourceLocation.tryParse(name);
			if (structure != null && !start.isEmpty() && !StructureStart.INVALID_START_ID.equals(start.getString("id"))) found.add(structure);
		}
		return found;
	}
}
