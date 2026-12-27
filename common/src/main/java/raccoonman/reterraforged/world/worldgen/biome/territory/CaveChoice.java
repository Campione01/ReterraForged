package raccoonman.reterraforged.world.worldgen.biome.territory;

import static raccoonman.reterraforged.world.worldgen.biome.territory.LandChoice.fraction;
import static raccoonman.reterraforged.world.worldgen.biome.territory.LandChoice.mixed;

import java.util.List;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Snapshot;

/**
 * Which cave biome a place in the ground has, if any. The world is cut into squares, and some of them have cave biomes, one above the other
 * in layers. They keep away from the ground above them. Which ones can be in a square follows from how well they fit its climate, and which
 * of these lies in a layer from the luck of the square. The deep dark has more squares than the others at the bottom of the world, under the land
 * that it lies under in the game.
 * <p>
 * An object never changes, and every answer follows from the numbers asked with.
 */
final class CaveChoice {
	/** None so near below the ground, and in the next blocks fewer squares the higher they are. */
	private static final int SHELL_BLOCKS = 29, FADE_BLOCKS = 24;
	/** What the climate calls a depth of 1. */
	private static final float BLOCKS_PER_DEPTH = 128;
	/** Rows from the first depth on are those of the bottom of the world; their biomes come in from the second on. */
	private static final long BOTTOM = Climate.quantizeCoord(0.9F), DEEP = Climate.quantizeCoord(1.1F);
	/**
	 * Below this height the deep dark has so many times the squares of the others where the climate is its own. With their part alone a third of
	 * what the game has would be left of it where ancient cities look for it.
	 */
	private static final int BOTTOM_Y = 0, DEEP_DARK_SQUARES = 3;
	/** What a random number is drawn for, so that one says nothing about the other. */
	private static final long FOR_COVERAGE = 0x3CB2F11B1A5D39E7L, FOR_LAYERS = 0x61F0CE12D47A958BL;

	private final Snapshot.Caves rule;
	/** Those that can be anywhere, and with the ones of the bottom. */
	private final List<Candidate> shallow, deep;
	/** Null in a world without it. */
	@Nullable
	private final Candidate deepDark;

	private record Candidate(Holder<Biome> biome, List<Climate.ParameterPoint> ranges) {
		/** Whether the climate is one of its own, whatever the depth. */
		private boolean isAtHomeIn(Climate.TargetPoint climate) {
			for (Climate.ParameterPoint range : this.ranges) {
				if (range.temperature().distance(climate.temperature()) == 0 && range.humidity().distance(climate.humidity()) == 0
						&& range.continentalness().distance(climate.continentalness()) == 0 && range.erosion().distance(climate.erosion()) == 0
						&& range.weirdness().distance(climate.weirdness()) == 0) {
					return true;
				}
			}
			return false;
		}

		private long distance(Climate.TargetPoint climate, long depth) {
			long nearest = Long.MAX_VALUE;
			for (Climate.ParameterPoint range : this.ranges) {
				nearest = Math.min(nearest, square(range.temperature().distance(climate.temperature())) + square(range.humidity().distance(climate.humidity()))
					+ square(range.continentalness().distance(climate.continentalness())) + square(range.erosion().distance(climate.erosion()))
					+ square(range.depth().distance(depth)) + square(range.weirdness().distance(climate.weirdness())) + square(range.offset()));
			}
			return nearest;
		}
	}

	/** @param biomes knows every biome of the list */
	CaveChoice(List<LandBiomes.Cave> caves, Snapshot.Caves rule, HolderGetter<Biome> biomes) {
		this.rule = rule;
		this.deep = caves.stream().map(cave -> new Candidate(biomes.getOrThrow(cave.biome()), cave.ranges())).toList();
		this.shallow = this.deep.stream().filter(cave -> !cave.biome.is(Biomes.DEEP_DARK))
			.map(cave -> new Candidate(cave.biome, cave.ranges.stream().filter(range -> range.depth().min() < BOTTOM).toList())).filter(cave -> !cave.ranges.isEmpty()).toList();
		this.deepDark = this.deep.stream().filter(cave -> cave.biome.is(Biomes.DEEP_DARK)).findFirst().orElse(null);
	}

	/** Whether a place lies so far below the ground of its column that a cave biome can be there. */
	static boolean isFarBelow(int blockY, int groundY) {
		return (long) groundY - blockY > SHELL_BLOCKS;
	}

	boolean contains(Holder<Biome> biome) {
		return this.deep.stream().anyMatch(cave -> cave.biome.value() == biome.value());
	}

	/**
	 * @param seed of the world
	 * @param groundY the block height of the ground in the column, under water the bed
	 * @param climate that of the column; its depth is ignored
	 * @return null where the place has the biome of the land or the sea above it
	 */
	@Nullable
	Holder<Biome> biome(long seed, int blockX, int blockY, int blockZ, int groundY, Climate.TargetPoint climate) {
		if (!isFarBelow(blockY, groundY)) {
			return null;
		}
		long below = (long) groundY - blockY;
		long square = this.square(seed, blockX, blockZ);
		double luck = luckPerMille(square);
		long depth = Climate.quantizeCoord(below / BLOCKS_PER_DEPTH);
		if (blockY < BOTTOM_Y && depth >= DEEP && this.canBeDeepDark(luck) && this.deepDark.isAtHomeIn(climate)) {
			return this.deepDark.biome;
		}
		float covered = Math.min((float) (below - SHELL_BLOCKS) / FADE_BLOCKS, 1);
		if (luck >= this.rule.coveragePerMille() * covered) {
			return null;
		}
		List<Candidate> candidates = depth < DEEP ? this.shallow : this.deep;
		if (candidates.isEmpty()) {
			return null;
		}
		int layer = this.rule.layered() ? Math.floorDiv(blockY, this.rule.layerBlocks()) : 0;
		// Rounded up: with the game's biomes alone there are two to choose from, and the one that fits less well has to come in as well.
		int fitting = 1 + Math.ceilDiv((Snapshot.PER_MILLE - this.rule.climateInfluencePerMille()) * (candidates.size() - 1), Snapshot.PER_MILLE);
		int lowest = Math.floorMod(mixed(square, FOR_LAYERS), candidates.size());
		return byFit(candidates, climate, depth, Math.floorMod(layer + lowest, fitting));
	}

	/** Every biome that {@link #biome} can give in the column, whatever the height of its ground and its climate; others can be among them. */
	void addPossible(long seed, int blockX, int blockZ, Consumer<Holder<Biome>> biomes) {
		double luck = luckPerMille(this.square(seed, blockX, blockZ));
		if (luck < this.rule.coveragePerMille()) {
			this.deep.forEach(cave -> biomes.accept(cave.biome));
		} else if (this.canBeDeepDark(luck)) {
			biomes.accept(this.deepDark.biome);
		}
	}

	private boolean canBeDeepDark(double luck) {
		return this.deepDark != null && luck < this.rule.coveragePerMille() * DEEP_DARK_SQUARES;
	}

	private static double luckPerMille(long square) {
		return fraction(mixed(square, FOR_COVERAGE)) * Snapshot.PER_MILLE;
	}

	/** @param rank 0 for the one that fits best; of two that fit equally well the first in the list comes first */
	private static Holder<Biome> byFit(List<Candidate> candidates, Climate.TargetPoint climate, long depth, int rank) {
		int[] best = new int[rank + 1];
		long[] distances = new long[rank + 1];
		for (int i = 0; i < candidates.size(); i++) {
			long distance = candidates.get(i).distance(climate, depth);
			int at = Math.min(i, rank);
			if (i > rank && distance >= distances[rank]) {
				continue;
			}
			while (at > 0 && distance < distances[at - 1]) {
				best[at] = best[at - 1];
				distances[at] = distances[at - 1];
				at--;
			}
			best[at] = i;
			distances[at] = distance;
		}
		return candidates.get(best[rank]).biome;
	}

	private long square(long seed, int blockX, int blockZ) {
		return mixed(mixed(seed, Math.floorDiv(blockX, this.rule.squareBlocks())), Math.floorDiv(blockZ, this.rule.squareBlocks()));
	}

	private static long square(long value) {
		return value * value;
	}
}
