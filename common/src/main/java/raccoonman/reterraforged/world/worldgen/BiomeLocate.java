package raccoonman.reterraforged.world.worldgen;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;

/**
 * The search of {@code /locate biome} beside the server thread ({@link LocateSearches}). It reads the world only through
 * {@link BiomeSource#getNoiseBiome}, as worldgen workers do for every structure start, and never asks for a chunk or for hydrology: where
 * that is not decided yet, it looks at RTF's land without rivers.
 */
public final class BiomeLocate {
	private BiomeLocate() { }

	/**
	 * @param found the nearest match, or null when there is none
	 * @param unsettled whether hydrology that is not decided yet may still change this: at the match or, without one, at a place that
	 *                  a river, a lake or a wetland could make a match
	 * @param elapsed how long the search itself took
	 */
	public record Answer(@Nullable Pair<BlockPos, Holder<Biome>> found, boolean unsettled, Duration elapsed) { }

	/**
	 * @param wanted the biomes as they were when the command ran, whatever a later {@code /reload} makes of their tag
	 * @param radius how far the search goes along each axis, in blocks
	 * @param horizontalStep between two columns, in blocks
	 * @param verticalStep between two heights of a column, in blocks
	 */
	public record Question(ServerLevel level, BlockPos origin, Set<Holder<Biome>> wanted, int radius, int horizontalStep, int verticalStep) { }

	/** The search for a question. Server thread; the search itself runs on the thread of {@link LocateSearches}. */
	public static LocateSearches.Search<Answer> search(Question question) {
		ServerLevel level = question.level();
		BiomeSource biomes = level.getChunkSource().getGenerator().getBiomeSource();
		Climate.Sampler climate = level.getChunkSource().randomState().sampler();
		return cancelled -> {
			try (var scope = HydrologySearch.openBiomeLocate(level, cancelled)) {
				return nearest(biomes, climate, level, question);
			}
		};
	}

	/**
	 * Looks at the places of {@link BiomeSource#findClosestBiome3d} in the same order, and the first match wins. That method itself is
	 * not used: a mod may replace it with a loop that gives up at the first undecided place, or wrap it for the server thread.
	 */
	static Answer nearest(BiomeSource biomes, Climate.Sampler climate, LevelHeightAccessor level, Question question) {
		long start = System.nanoTime();
		BlockPos origin = question.origin();
		int step = question.horizontalStep();
		int[] heights = Mth.outFromOrigin(origin.getY(), level.getMinBuildHeight() + 1, level.getMaxBuildHeight(), question.verticalStep())
			.toArray();
		int rings = Math.floorDiv(question.radius(), step);
		boolean skipped = false;
		for (BlockPos offset : BlockPos.spiralAround(BlockPos.ZERO, rings, Direction.EAST, Direction.SOUTH)) {
			HydrologySearch.checkTime();
			var column = new Column(biomes, climate, origin.getX() + offset.getX() * step, origin.getZ() + offset.getZ() * step);
			Pair<BlockPos, Holder<Biome>> found;
			boolean decided = true;
			try {
				found = column.match(question.wanted(), heights);
			} catch (HydrologySearch.Unavailable undecided) {
				decided = false;
				try (var land = HydrologySearch.readLand()) {
					found = column.match(question.wanted(), heights);
					if (found == null && !skipped) skipped = column.waterMatches(question.wanted(), level.getMaxBuildHeight() - 1);
				}
			}
			if (found != null) return new Answer(found, !decided, Duration.ofNanos(System.nanoTime() - start));
		}
		return new Answer(null, skipped, Duration.ofNanos(System.nanoTime() - start));
	}

	/** The climates of water on land: rivers and lakes, which hydrology adds, and RTF's own wetlands, which it takes away. */
	private enum Water {
		RIVER_OR_LAKE(FluvialMarks.RIVER_EROSION, FluvialMarks.RIVER_WEIRDNESS),
		WETLAND(Erosion.LEVEL_6.mid(), Weirdness.VALLEY.mid());

		private static final List<Water> ALL = List.of(values());
		final float erosion;
		final float weirdness;

		Water(float erosion, float weirdness) {
			this.erosion = erosion;
			this.weirdness = weirdness;
		}
	}

	private record Column(BiomeSource biomes, Climate.Sampler climate, int x, int z) {
		/** A glance passes over what cannot match. A match counts as the world will have it. */
		@Nullable Pair<BlockPos, Holder<Biome>> match(Set<Holder<Biome>> wanted, int[] heights) {
			try (var glance = HydrologySearch.glance()) {
				while (this.first(wanted, heights) == null) {
					var next = HydrologySearch.alternatives();
					if (next == null || !next.advance()) return null;
				}
			}
			return this.first(wanted, heights);
		}

		private @Nullable Pair<BlockPos, Holder<Biome>> first(Set<Holder<Biome>> wanted, int[] heights) {
			for (int y : heights) {
				Holder<Biome> biome = this.biome(y);
				if (wanted.contains(biome)) return Pair.of(new BlockPos(this.x, y, this.z), biome);
			}
			return null;
		}

		/** Whether water would make this column a match, once it has been read as land. No cave biome is as high as {@code top}. */
		boolean waterMatches(Set<Holder<Biome>> wanted, int top) {
			for (Water water : Water.ALL) {
				HydrologySearch.setClimate(water.erosion, water.weirdness);
				if (wanted.contains(this.biome(top))) return true;
			}
			return false;
		}

		private Holder<Biome> biome(int y) {
			return this.biomes.getNoiseBiome(QuartPos.fromBlock(this.x), QuartPos.fromBlock(y), QuartPos.fromBlock(this.z), this.climate);
		}
	}
}
