package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.regex.Pattern;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

/** Search-only negative evidence from the Anvil location table and native start publication. */
public final class LocateChunkPresence {
	private static final int REGION_SHIFT = 5;
	private static final int REGION_CHUNKS = 1 << (REGION_SHIFT * 2);
	private static final int REGION_MASK = (1 << REGION_SHIFT) - 1;
	private static final int HEADER_BYTES = REGION_CHUNKS * Integer.BYTES;
	private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca", Pattern.CASE_INSENSITIVE);

	private final Map<Long, AtomicLongArray> started = new ConcurrentHashMap<>();
	@Nullable private volatile Map<Long, BitSet> stored;

	public interface Host {
		@Nullable LocateChunkPresence reterraforged$locateChunkPresence();
	}

	public static LocateChunkPresence open(Path regionDirectory, Executor io) {
		LocateChunkPresence presence = new LocateChunkPresence();
		io.execute(() -> presence.stored = readLocations(regionDirectory));
		return presence;
	}

	/** A natural start notification makes the chunk ineligible for the cold rejection, even if it later unloads. */
	public void onStartsAvailable(ChunkPos chunk) {
		int index = index(chunk);
		var words = this.started.computeIfAbsent(region(chunk), key -> new AtomicLongArray(REGION_CHUNKS / Long.SIZE));
		int word = index / Long.SIZE;
		long bit = 1L << (index % Long.SIZE);
		if ((words.get(word) & bit) == 0) words.getAndUpdate(word, value -> value | bit);
	}

	public static boolean rejectsNewCandidate(ServerLevel level, ChunkPos chunk, StructurePlacement placement) {
		if (!(level instanceof Host host)) return false;
		LocateChunkPresence presence = host.reterraforged$locateChunkPresence();
		if (presence == null || !presence.isAbsent(chunk)
				|| ((LocateChunkAccess) level.getChunkSource()).reterraforged$readyLocateStarts(chunk) != null) return false;
		var state = level.getChunkSource().getGeneratorState();
		if (HydrologySearch.active(level)) return !placement.isStructureChunk(state, chunk.x, chunk.z);
		try (var scope = HydrologySearch.openLocate(level, LevelStructureLocateService::deferHydrologyRequest)) {
			return !placement.isStructureChunk(state, chunk.x, chunk.z);
		} catch (HydrologySearch.Unavailable | HydrologySearch.Limit pending) {
			// The existing ring-position guard cannot decide an exclusion against an unfinished ring.
			return false;
		}
	}

	boolean isAbsent(ChunkPos chunk) {
		Map<Long, BitSet> snapshot = this.stored;
		if (snapshot == null) return false;
		long key = region(chunk);
		int index = index(chunk);
		BitSet existing = snapshot.get(key);
		if (existing != null && existing.get(index)) return false;
		var words = this.started.get(key);
		return words == null || (words.get(index / Long.SIZE) & (1L << (index % Long.SIZE))) == 0;
	}

	private static long region(ChunkPos chunk) {
		return ChunkPos.asLong(chunk.x >> REGION_SHIFT, chunk.z >> REGION_SHIFT);
	}

	private static int index(ChunkPos chunk) {
		return (chunk.x & REGION_MASK) + ((chunk.z & REGION_MASK) << REGION_SHIFT);
	}

	@Nullable
	private static Map<Long, BitSet> readLocations(Path directory) {
		Map<Long, BitSet> result = new HashMap<>();
		try (var files = Files.newDirectoryStream(directory)) {
			for (Path file : files) {
				var match = REGION_FILE.matcher(file.getFileName().toString());
				if (!match.matches()) continue;
				int x = Integer.parseInt(match.group(1));
				int z = Integer.parseInt(match.group(2));
				result.put(ChunkPos.asLong(x, z), locations(file));
			}
		} catch (NoSuchFileException absentDirectory) {
			return Map.of();
		} catch (IOException | DirectoryIteratorException | NumberFormatException unavailable) {
			return null;
		}
		return Map.copyOf(result);
	}

	private static BitSet locations(Path file) {
		BitSet occupied = new BitSet(REGION_CHUNKS);
		try (var input = Files.newInputStream(file)) {
			byte[] bytes = input.readNBytes(HEADER_BYTES);
			if (bytes.length == HEADER_BYTES) {
				var offsets = ByteBuffer.wrap(bytes).asIntBuffer();
				for (int index = 0; index < REGION_CHUNKS; index++) if (offsets.get() != 0) occupied.set(index);
				return occupied;
			}
		} catch (IOException unavailable) {
			// Missing or unreadable data cannot prove the absence of an existing start.
		}
		occupied.set(0, REGION_CHUNKS);
		return occupied;
	}
}
