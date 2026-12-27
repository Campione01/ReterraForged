package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Optional;
import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelSimulatedReader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
import net.minecraft.world.level.material.FluidState;
import raccoonman.reterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants.Patch;

/** Let the biome's placers describe a complete tree in air. Neither a clipped crown nor a soil edit reaches the chunk. */
final class RiverTreesShape extends DetachedLevel implements LevelSimulatedReader, FoliagePlacer.FoliageSetter {
	private static final Direction[] SIDES = Direction.values();
	private final Long2ObjectLinkedOpenHashMap<BlockState> blocks = new Long2ObjectLinkedOpenHashMap<>();
	private final Patch patch;
	private final BlockPos origin;
	private boolean blocked;

	RiverTreesShape(Patch patch, BlockPos origin) {
		super(patch.level);
		this.patch = patch;
		this.origin = origin;
		this.blocks.defaultReturnValue(Blocks.AIR.defaultBlockState());
	}

	void grow(TreeConfiguration tree, RandomSource random) {
		int height = tree.trunkPlacer.getTreeHeight(random);
		int crown = tree.foliagePlacer.foliageHeight(random, height, tree);
		int radius = tree.foliagePlacer.foliageRadius(random, height - crown);
		var tips = tree.trunkPlacer.placeTrunk(this, this::trunk, random, height, origin, tree);
		for (var tip : tips) {
			if (tip.doubleTrunk()) blocked = true;
			if (blocked) return;
			tree.foliagePlacer.createFoliage(this, this, random, tree, height, tip, crown, radius);
		}
	}

	void copy(FeatureTemplate template, Mirror mirror, Rotation rotation) {
		template.forEachBlock(mirror, rotation, block -> {
			if (blocked) return;
			var state = block.state();
			if (state.is(BlockTags.LOGS)) trunk(origin.offset(block.pos()), state);
			else if (state.is(BlockTags.LEAVES)) set(origin.offset(block.pos()), state);
		});
	}

	private void trunk(BlockPos pos, BlockState state) {
		if (pos.getY() < origin.getY() && !state.is(BlockTags.LOGS)) return;
		if (!state.is(BlockTags.LOGS) || pos.getY() <= origin.getY() && !pos.equals(origin)) blocked = true;
		add(pos, state);
	}

	@Override
	public void set(BlockPos pos, BlockState state) {
		if (!state.is(BlockTags.LEAVES)) blocked = true;
		if (state.hasProperty(LeavesBlock.DISTANCE)) state = state.setValue(LeavesBlock.DISTANCE, LeavesBlock.DECAY_DISTANCE);
		add(pos, state);
	}

	private void add(BlockPos pos, BlockState state) {
		if (blocked) return;
		int x = pos.getX(), z = pos.getZ();
		if (state.hasBlockEntity() || !state.getFluidState().isEmpty() || !patch.in(x, z) || !patch.clear(x, pos.getY(), z)) {
			blocked = true;
			return;
		}
		blocks.put(pos.asLong(), state);
	}

	boolean place() {
		if (blocked || !blocks.get(origin.asLong()).is(BlockTags.LOGS)
			|| !blocks.get(origin.above().asLong()).is(BlockTags.LOGS) || !supportLeaves()) return false;
		for (var it = blocks.keySet().iterator(); it.hasNext();) {
			long pos = it.nextLong();
			if (!patch.put(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos), blocks.get(pos))) {
				throw new IllegalStateException("Tree footprint changed at " + BlockPos.of(pos));
			}
		}
		return true;
	}

	// The usual tree feature updates its neighbours. Compute the same six-face distances inside our own footprint.
	private boolean supportLeaves() {
		var queue = new LongArrayFIFOQueue();
		for (var it = blocks.keySet().iterator(); it.hasNext();) {
			long pos = it.nextLong();
			if (blocks.get(pos).is(BlockTags.LOGS)) queue.enqueue(pos);
		}
		while (!queue.isEmpty()) {
			long pos = queue.dequeueLong();
			var state = blocks.get(pos);
			int distance = state.is(BlockTags.LOGS) ? 1 : state.getValue(LeavesBlock.DISTANCE) + 1;
			if (distance >= LeavesBlock.DECAY_DISTANCE) continue;
			for (Direction side : SIDES) {
				long next = BlockPos.offset(pos, side);
				var leaf = blocks.get(next);
				if (!leaf.hasProperty(LeavesBlock.DISTANCE) || leaf.getValue(LeavesBlock.DISTANCE) <= distance) continue;
				blocks.put(next, leaf.setValue(LeavesBlock.DISTANCE, distance));
				queue.enqueue(next);
			}
		}
		boolean crown = false;
		for (var it = blocks.keySet().iterator(); it.hasNext();) {
			var leaf = blocks.get(it.nextLong());
			if (!leaf.is(BlockTags.LEAVES)) continue;
			if (leaf.hasProperty(LeavesBlock.DISTANCE) && leaf.getValue(LeavesBlock.DISTANCE) >= LeavesBlock.DECAY_DISTANCE) it.remove();
			else crown = true;
		}
		return crown;
	}

	@Override
	public boolean isSet(BlockPos pos) {
		return blocks.get(pos.asLong()).is(BlockTags.LEAVES);
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		return blocks.get(pos.asLong());
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		return this.getBlockState(pos).getFluidState();
	}

	@Override
	public boolean isStateAtPosition(BlockPos pos, Predicate<BlockState> test) {
		return test.test(blocks.get(pos.asLong()));
	}

	@Override
	public boolean isFluidAtPosition(BlockPos pos, Predicate<FluidState> test) {
		return test.test(blocks.get(pos.asLong()).getFluidState());
	}

	@Override
	public <T extends BlockEntity> Optional<T> getBlockEntity(BlockPos pos, BlockEntityType<T> type) {
		return Optional.empty();
	}

	@Override
	public BlockPos getHeightmapPos(Heightmap.Types type, BlockPos pos) {
		return pos.atY(origin.getY());
	}
}
