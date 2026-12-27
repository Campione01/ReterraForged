package raccoonman.reterraforged.world.worldgen.surface;

import java.util.Arrays;
import java.util.Random;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/**
 * The rock of a world as one pile of beds that lies at heights of the world: thick walls with thin seams, between them packets of thin beds. The
 * pile is tilted and folded, so a bed runs on from one mountain to the next. It never changes after it was made, and any thread may use it.
 */
public final class RockBeds {
	/** The pile in blocks, a power of two. It repeats after that; beds so far apart are never seen side by side. */
	private static final int PILE_BLOCKS = 4096;
	/** The waves have the lengths and heights below at this region size. Longer ones are higher too, but less steep. */
	private static final float USUAL_REGION_BLOCKS = 600;
	/** The least size the editor offers. */
	private static final int LEAST_REGION_BLOCKS = 50;
	private static final int TILT_LENGTH_BLOCKS = 2400, FOLD_LENGTH_BLOCKS = 420, ROUGHNESS_LENGTH_BLOCKS = 40;
	private static final int TILT_BLOCKS = 900, FOLD_BLOCKS = 70, ROUGHNESS_BLOCKS = 5;
	private static final int NOISE_SEED = 729;

	private final BlockState[] pile;
	private final Noise tilt, fold, roughness;
	private final float tiltBlocks, foldBlocks;

	/** The beds of a world with this seed and preset, for which {@link #isOn} answers yes. Whoever has a {@link GeneratorContext} asks that. */
	public RockBeds(int seed, Preset preset) {
		var settings = preset.miscellaneous();
		float size = Math.max(LEAST_REGION_BLOCKS, settings.strataRegionSize) / USUAL_REGION_BLOCKS, height = (float) Math.sqrt(size);
		this.pile = pile(new Random(seed), settings.oreCompatibleStoneOnly);
		this.tilt = Noises.perlin(NOISE_SEED + seed, Math.round(TILT_LENGTH_BLOCKS * size), 2);
		this.fold = Noises.perlin(NOISE_SEED + 1 + seed, Math.round(FOLD_LENGTH_BLOCKS * size), 2);
		this.roughness = Noises.perlin(NOISE_SEED + 2 + seed, ROUGHNESS_LENGTH_BLOCKS, 2);
		this.tiltBlocks = TILT_BLOCKS * height;
		this.foldBlocks = FOLD_BLOCKS * height;
	}

	/** Whether the rock of a world with this preset, never null, lies in beds: a new one that has layers at all. */
	public static boolean isOn(Preset preset) {
		return preset.rulesVersion() >= WorldRules.ROCK_BEDS && StrataRule.isOn(preset);
	}

	/**
	 * The stone of a place, whether there is ground or not: what generation puts there below the soil, and on bare rock up to the top. Where the
	 * preset wants bare rock to be plain stone, that comes first. Deepslate, ores and the materials of rivers are not in it.
	 *
	 * @param context the world's own on the server, one made from its preset and seed on a client; null for a world without RTF terrain
	 * @param pos world block position; not null, not kept
	 * @return null where the rock does not lie in beds: a world of older rules, or one without layers
	 */
	@Nullable
	public static BlockState stoneAt(@Nullable GeneratorContext context, BlockPos pos) {
		RockBeds beds = context == null ? null : context.rockBeds();
		return beds == null ? null : beds.at(beds.shift(pos.getX(), pos.getZ()) + pos.getY());
	}

	/** How many blocks the pile lies lower in this column than in the pile itself. With a world height added it is a place for {@link #at}. */
	public int shift(int blockX, int blockZ) {
		return Math.round(this.tilt.compute(blockX, blockZ, 0) * this.tiltBlocks + this.fold.compute(blockX, blockZ, 0) * this.foldBlocks
			+ this.roughness.compute(blockX, blockZ, 0) * ROUGHNESS_BLOCKS);
	}

	/** The stone at a block of the pile, which goes on without end in both directions. Never null. */
	public BlockState at(int block) {
		return this.pile[block & PILE_BLOCKS - 1];
	}

	private static BlockState[] pile(Random random, boolean oreCompatibleOnly) {
		var pile = new BlockState[PILE_BLOCKS];
		boolean walls = true;
		for (int top = 0; top < PILE_BLOCKS; walls = !walls) {
			Block thick = random.nextInt(3) == 0 ? Blocks.ANDESITE : Blocks.STONE;
			Block thin = seam(random, thick, oreCompatibleOnly);
			Block rare = switch (random.nextInt(oreCompatibleOnly ? 3 : 5)) {
				case 0 -> Blocks.GRANITE;
				case 1, 2 -> Blocks.DIORITE;
				default -> Blocks.CALCITE;
			};
			int end = top + (walls ? 50 + random.nextInt(70) : 20 + random.nextInt(35));
			while (top < end) {
				top = lay(pile, top, thick, walls ? 18 + random.nextInt(28) : 2 + random.nextInt(6));
				top = lay(pile, top, thin, walls ? 1 + random.nextInt(3) : 2 + random.nextInt(5));
				if (!walls && random.nextInt(4) == 0) top = lay(pile, top, rare, 1 + random.nextInt(3));
			}
		}
		return pile;
	}

	private static Block seam(Random random, Block thick, boolean oreCompatibleOnly) {
		if (oreCompatibleOnly) return thick == Blocks.STONE ? Blocks.ANDESITE : Blocks.STONE;
		if (random.nextInt(3) < 2) return Blocks.TUFF;
		return thick == Blocks.ANDESITE ? Blocks.STONE : Blocks.ANDESITE;
	}

	/** Returns where the next bed begins. */
	private static int lay(BlockState[] pile, int from, Block block, int blocks) {
		int to = from + blocks;
		if (from < pile.length) Arrays.fill(pile, from, Math.min(to, pile.length), block.defaultBlockState());
		return to;
	}
}
