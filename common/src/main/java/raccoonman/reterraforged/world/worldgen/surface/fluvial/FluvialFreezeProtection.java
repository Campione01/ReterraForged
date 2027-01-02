package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Arrays;
import java.util.BitSet;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;

/** One protected generated water block per local column, at its settled surface Y. */
public final class FluvialFreezeProtection {
	public static final String NBT_KEY = "reterraforged:fluvial_no_freeze";
	private static final int ABSENT = Integer.MIN_VALUE;
	private static final int COLUMN_BITS = 8;
	private final int[] heights;

	private FluvialFreezeProtection() {
		this.heights = new int[WaterPlan.COLUMNS];
		Arrays.fill(this.heights, ABSENT);
	}

	private FluvialFreezeProtection(FluvialFreezeProtection original) {
		this.heights = original.heights.clone();
	}

	public interface Slot {
		@Nullable FluvialFreezeProtection reterraforged$freezeProtection();
		void reterraforged$setFreezeProtection(@Nullable FluvialFreezeProtection protection);
	}

	/** Sea water comes from the noise stage, even where the river has no placement plan. */
	static final class Mouth {
		private final BitSet columns = new BitSet(WaterPlan.COLUMNS);

		void record(int localX, int localZ) {
			this.columns.set(WaterPlan.column(localX, localZ));
		}

		void protect(ChunkAccess chunk, int seaTop) {
			ChunkPos origin = chunk.getPos();
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			for (int i = this.columns.nextSetBit(0); i >= 0; i = this.columns.nextSetBit(i + 1)) {
				add(chunk, pos.set(origin.getBlockX(i % WaterPlan.CHUNK_SIZE), seaTop, origin.getBlockZ(i / WaterPlan.CHUNK_SIZE)));
			}
		}
	}

	static void add(ChunkAccess chunk, BlockPos water) {
		chunk = unwrap(chunk);
		if (chunk instanceof Slot slot && withinChunk(chunk, water) && chunk.getBlockState(water).is(Blocks.WATER)) {
			FluvialFreezeProtection protection = slot.reterraforged$freezeProtection();
			if (protection == null) {
				protection = new FluvialFreezeProtection();
				slot.reterraforged$setFreezeProtection(protection);
			}
			protection.heights[column(water)] = water.getY();
			chunk.setUnsaved(true);
		}
	}

	static boolean contains(ChunkAccess chunk, BlockPos water) {
		chunk = unwrap(chunk);
		return chunk instanceof Slot slot && contains(slot.reterraforged$freezeProtection(), chunk, water);
	}

	/** Called when the block at this position is replaced by something other than water. */
	public static void discard(ChunkAccess chunk, BlockPos pos) {
		if (chunk instanceof Slot slot) {
			FluvialFreezeProtection protection = slot.reterraforged$freezeProtection();
			if (contains(protection, chunk, pos)) {
				protection.heights[column(pos)] = ABSENT;
				chunk.setUnsaved(true);
			}
		}
	}

	public static void copy(ChunkAccess source, ChunkAccess destination) {
		if (unwrap(source) instanceof Slot from && destination instanceof Slot to) {
			FluvialFreezeProtection protection = from.reterraforged$freezeProtection();
			if (protection != null) {
				to.reterraforged$setFreezeProtection(new FluvialFreezeProtection(protection));
			}
		}
	}

	public static void write(ChunkAccess chunk, CompoundTag root) {
		var tag = encode(chunk);
		if (tag != null) root.put(NBT_KEY, tag);
	}

	/** Array layout: chunk X/Z, then one signed Y and unsigned local column packed into each int, ordered by column. */
	public static @Nullable IntArrayTag encode(ChunkAccess chunk) {
		chunk = unwrap(chunk);
		if (!(chunk instanceof Slot slot) || slot.reterraforged$freezeProtection() == null) {
			return null;
		}
		int[] heights = slot.reterraforged$freezeProtection().heights;
		int[] encoded = new int[2 + heights.length];
		encoded[0] = chunk.getPos().x;
		encoded[1] = chunk.getPos().z;
		int count = 2;
		for (int column = 0; column < heights.length; column++) {
			int y = heights[column];
			if (y != ABSENT) {
				encoded[count++] = y << COLUMN_BITS | column;
			}
		}
		return count > 2 ? new IntArrayTag(Arrays.copyOf(encoded, count)) : null;
	}

	public static void read(ChunkAccess chunk, CompoundTag root) {
		chunk = unwrap(chunk);
		if (!(chunk instanceof Slot slot) || !root.contains(NBT_KEY, Tag.TAG_INT_ARRAY)) {
			return;
		}
		int[] encoded = root.getIntArray(NBT_KEY);
		ChunkPos chunkPos = chunk.getPos();
		if (encoded.length <= 2 || encoded.length > 2 + WaterPlan.COLUMNS || encoded[0] != chunkPos.x || encoded[1] != chunkPos.z) {
			return;
		}
		FluvialFreezeProtection protection = null;
		int lastColumn = -1;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 2; i < encoded.length; i++) {
			int column = encoded[i] & (WaterPlan.COLUMNS - 1), y = encoded[i] >> COLUMN_BITS;
			if (column <= lastColumn || chunk.isOutsideBuildHeight(y)) {
				return;
			}
			lastColumn = column;
			if (chunk.getBlockState(pos.set(chunkPos.getBlockX(column % WaterPlan.CHUNK_SIZE), y,
					chunkPos.getBlockZ(column / WaterPlan.CHUNK_SIZE))).is(Blocks.WATER)) {
				if (protection == null) {
					protection = new FluvialFreezeProtection();
				}
				protection.heights[column] = y;
			}
		}
		slot.reterraforged$setFreezeProtection(protection);
	}

	private static ChunkAccess unwrap(ChunkAccess chunk) {
		return chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
	}

	private static boolean contains(@Nullable FluvialFreezeProtection protection, ChunkAccess chunk, BlockPos pos) {
		return protection != null && withinChunk(chunk, pos) && protection.heights[column(pos)] == pos.getY();
	}

	private static boolean withinChunk(ChunkAccess chunk, BlockPos pos) {
		ChunkPos owner = chunk.getPos();
		return owner.x == SectionPos.blockToSectionCoord(pos.getX()) && owner.z == SectionPos.blockToSectionCoord(pos.getZ())
			&& !chunk.isOutsideBuildHeight(pos);
	}

	private static int column(BlockPos pos) {
		return WaterPlan.column(SectionPos.sectionRelative(pos.getX()), SectionPos.sectionRelative(pos.getZ()));
	}
}
