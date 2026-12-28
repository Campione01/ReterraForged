package raccoonman.reterraforged.world.worldgen.surface;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

/**
 * Writes the ground of a chunk in its surface step without a lock for every block. While the rules dress a column, the sections they write into
 * are held, as the noise step holds them. They are free again before anything else of the step runs, because a section does not let the
 * thread that holds it lock it once more, and extensions and other mods write through the chunk.
 */
public final class SurfaceSections implements AutoCloseable {
	/** Implemented by every chunk (MixinChunkAccess); null outside the surface step. */
	public interface Slot {
		@Nullable
		SurfaceSections reterraforged$surfaceSections();

		void reterraforged$setSurfaceSections(@Nullable SurfaceSections sections);
	}

	private final ProtoChunk chunk;
	private final Slot slot;
	/** By section index, null while the section is free. */
	private final LevelChunkSection[] held;
	@Nullable
	private Heightmap[] heightmaps;
	private boolean inColumn;

	private SurfaceSections(ProtoChunk chunk, Slot slot) {
		this.chunk = chunk;
		this.slot = slot;
		this.held = new LevelChunkSection[chunk.getSectionsCount()];
	}

	/**
	 * Begins the surface step of a chunk; the caller closes the result when the step ends in any way.
	 *
	 * @return null for a chunk whose blocks need more than the chunk's sections and heightmaps, which is then written block by block
	 */
	@Nullable
	public static SurfaceSections open(ChunkAccess chunk) {
		if (chunk.getClass() != ProtoChunk.class || !(chunk instanceof Slot slot) || chunk.isUpgrading()
				|| chunk.getPersistedStatus().isOrAfter(ChunkStatus.INITIALIZE_LIGHT)) {
			return null;
		}
		var sections = new SurfaceSections((ProtoChunk) chunk, slot);
		slot.reterraforged$setSurfaceSections(sections);
		return sections;
	}

	/** The sections of the column that is being dressed; null outside such a column. */
	@Nullable
	public static SurfaceSections ofColumn(ChunkAccess chunk) {
		return chunk instanceof Slot slot && slot.reterraforged$surfaceSections() instanceof SurfaceSections sections && sections.inColumn ? sections : null;
	}

	/**
	 * From here to {@link #endColumn} the step writes with {@link #setBlockState}. Any write through the chunk ends the column first
	 * (MixinSurfaceChunkWrite), and the rest of it goes the game's way.
	 */
	public void beginColumn() {
		if (this.heightmaps == null) {
			this.heightmaps = heightmaps(this.chunk);
		}
		this.inColumn = this.heightmaps != null;
	}

	/** Releases what the column held; without a column it does nothing. */
	public void endColumn() {
		this.inColumn = false;
		RuntimeException failure = null;
		for (int i = 0; i < this.held.length; i++) {
			LevelChunkSection section = this.held[i];
			if (section == null) {
				continue;
			}
			this.held[i] = null;
			try {
				section.release();
			} catch (RuntimeException exception) {
				if (failure == null) {
					failure = exception;
				} else {
					failure.addSuppressed(exception);
				}
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

	/** Does what {@code ProtoChunk.setBlockState} does before a chunk has light. The position lies within the chunk. */
	public BlockState setBlockState(BlockPos pos, BlockState state) {
		int index = this.chunk.getSectionIndex(pos.getY());
		LevelChunkSection section = this.held[index];
		if (section == null) {
			section = this.chunk.getSection(index);
			section.acquire();
			this.held[index] = section;
		}
		if (section.hasOnlyAir() && state.is(Blocks.AIR)) {
			return state;
		}
		int x = SectionPos.sectionRelative(pos.getX());
		int z = SectionPos.sectionRelative(pos.getZ());
		int y = SectionPos.sectionRelative(pos.getY());
		// This column already has primed heightmaps. Identical stone changes no height or section
		// count, has no fluid tick, and cannot own a freeze mark (only a water block can).
		if (state == Blocks.STONE.defaultBlockState() && section.getBlockState(x, y, z) == state) {
			return state;
		}
		BlockState replaced = section.setBlockState(x, y, z, state, false);
		if (!state.is(Blocks.WATER)) {
			FluvialFreezeProtection.discard(this.chunk, pos);
		}
		for (Heightmap heightmap : this.heightmaps) {
			heightmap.update(x, pos.getY(), z, state);
		}
		return replaced;
	}

	@Override
	public void close() {
		this.slot.reterraforged$setSurfaceSections(null);
		this.endColumn();
	}

	/** The heightmaps that a block changes; null if the chunk lacks one, which its own write then makes. */
	@Nullable
	private static Heightmap[] heightmaps(ProtoChunk chunk) {
		var types = chunk.getPersistedStatus().heightmapsAfter();
		var heightmaps = new Heightmap[types.size()];
		int count = 0;
		for (var type : types) {
			if (!chunk.hasPrimedHeightmap(type)) {
				return null;
			}
			heightmaps[count++] = chunk.getOrCreateHeightmapUnprimed(type);
		}
		return heightmaps;
	}
}
