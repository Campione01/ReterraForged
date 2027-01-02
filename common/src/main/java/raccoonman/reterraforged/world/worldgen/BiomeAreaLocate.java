package raccoonman.reterraforged.world.worldgen;

import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.BiomeAreaSamples;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;

/** A sparse horizontal search. Every candidate is checked at quart resolution in all three dimensions. */
final class BiomeAreaLocate implements LocateSearches.Search<BiomeAreaLocate.Answer> {
	static final int DEFAULT_SIDE_BLOCKS = 12, MAX_SIDE_BLOCKS = 64;
	static final int TIMEOUT_SECONDS = 60;
	private static final int RADIUS_BLOCKS = 6400, STEP_BLOCKS = 32;
	private static final Answer TIMEOUT = new Answer(null, false, true);

	record Question(ServerLevel level, BlockPos origin, Set<ResourceKey<Biome>> wanted, int sideBlocks) {
		Question {
			if (sideBlocks < 1 || sideBlocks > MAX_SIDE_BLOCKS) throw new IllegalArgumentException("Biome area side out of bounds");
			wanted = Set.copyOf(wanted);
		}
	}

	record Hit(ResourceKey<Biome> id, BlockPos position) {}
	record Answer(@Nullable Hit hit, boolean unsettled, boolean timedOut) {}

	private final Question question;
	private final BiomeResolver source;
	private final Climate.Sampler climate;
	private final @Nullable GeneratorContext context;
	private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);

	BiomeAreaLocate(Question question, BiomeResolver source, RandomState state) {
		this.question = question;
		this.source = source;
		this.climate = state.sampler();
		this.context = (Object) state instanceof RTFRandomState rtf ? rtf.generatorContext() : null;
	}

	@Override
	public @Nullable Answer expired() {
		return System.nanoTime() - this.deadline >= 0 ? TIMEOUT : null;
	}

	@Override
	public Answer run(BooleanSupplier cancelled) {
		var overlay = this.context == null ? null : this.context.fluvialOverlay();
		// The generated reading supplies filtered tiles only for published water. It never asks for a solve.
		try (var scope = HydrologySearch.openStructureLocate(this.question.level(), overlay, () -> cancelled.getAsBoolean() || this.expired() != null)) {
			return find(this.question, this.question.level(), this.source, this.climate, this.context == null ? null : this.context.cache,
				RADIUS_BLOCKS);
		} catch (HydrologySearch.Limit ended) {
			return TIMEOUT;
		}
	}

	static Answer find(Question question, LevelHeightAccessor level, BiomeResolver source, Climate.Sampler climate,
			@Nullable TileCache tiles, int radiusBlocks) {
		int low = QuartPos.fromBlock(level.getMinBuildHeight());
		int high = QuartPos.fromBlock(level.getMaxBuildHeight() - 1);
		int start = Math.clamp(QuartPos.fromBlock(question.origin().getY()), low, high);
		int[] heights = Mth.outFromOrigin(start, low, high, 1).toArray();
		int side = Math.ceilDiv(question.sideBlocks(), QuartPos.toBlock(1));
		int step = QuartPos.fromBlock(STEP_BLOCKS);
		var scan = new Scan(source, climate, tiles, question.wanted());
		for (var offset : BlockPos.spiralAround(BlockPos.ZERO, radiusBlocks / STEP_BLOCKS, Direction.EAST, Direction.SOUTH)) {
			HydrologySearch.checkTime();
			int x = QuartPos.fromBlock(question.origin().getX()) + offset.getX() * step;
			int z = QuartPos.fromBlock(question.origin().getZ()) + offset.getZ() * step;
			if (!inside(x, side) || !inside(z, side)) continue;
			try {
				if (tiles != null && !offset.equals(BlockPos.ZERO) && !scan.samples.ready(x, z) && !scan.lead(x, z, heights)) continue;
				for (int y : heights) {
					scan.provisional = false;
					var id = scan.sample(x, y, z);
					if (id != null && scan.wanted.contains(id) && scan.square(x, y, z, side, id)) {
						HydrologySearch.checkTime();
						var position = new BlockPos(QuartPos.toBlock(x), QuartPos.toBlock(y), QuartPos.toBlock(z));
						return new Answer(new Hit(id, position), scan.provisional, false);
					}
				}
			} catch (HydrologySearch.Unavailable missing) {
				scan.incomplete = true;
			}
		}
		HydrologySearch.checkTime();
		return new Answer(null, scan.incomplete || HydrologySearch.incomplete(), false);
	}

	private static boolean inside(int centre, int side) {
		int first = centre - side / 2;
		int limit = QuartPos.fromBlock(HydrologyLimits.WORLD_LIMIT);
		return first >= -limit && first + side <= limit;
	}

	private static final class Scan {
		final BiomeResolver source;
		final Climate.Sampler climate;
		final BiomeAreaSamples samples;
		final Set<ResourceKey<Biome>> wanted;
		boolean provisional, incomplete;

		Scan(BiomeResolver source, Climate.Sampler climate, @Nullable TileCache tiles, Set<ResourceKey<Biome>> wanted) {
			this.source = source;
			this.climate = climate;
			this.samples = new BiomeAreaSamples(climate, tiles);
			this.wanted = wanted;
		}

		boolean lead(int x, int z, int[] heights) {
			try (var terrain = HydrologySearch.readUnfiltered()) {
				return this.glance(x, z, heights);
			} catch (HydrologySearch.Unavailable missing) {
				this.incomplete = true;
				try (var land = HydrologySearch.readLand()) {
					return this.glance(x, z, heights);
				}
			}
		}

		private boolean glance(int x, int z, int[] heights) {
			try (var glance = HydrologySearch.glance()) {
				for (;;) {
					for (int y : heights) {
						HydrologySearch.checkTime();
						var id = this.biome(x, y, z, this.climate);
						if (id != null && this.wanted.contains(id)) return true;
					}
					var alternatives = HydrologySearch.alternatives();
					if (alternatives == null || !alternatives.advance()) return false;
				}
			}
		}

		boolean square(int x, int y, int z, int side, ResourceKey<Biome> id) {
			int firstX = x - side / 2, firstZ = z - side / 2;
			for (int az = firstZ; az < firstZ + side; az++) {
				for (int ax = firstX; ax < firstX + side; ax++) {
					if ((ax != x || az != z) && !id.equals(this.sample(ax, y, az))) return false;
				}
			}
			return true;
		}

		@Nullable ResourceKey<Biome> sample(int x, int y, int z) {
			HydrologySearch.checkTime();
			try {
				return this.biome(x, y, z, this.samples.at(x, z));
			} catch (HydrologySearch.Unavailable missing) {
				this.incomplete = this.provisional = true;
				try (var terrain = HydrologySearch.readUnfiltered()) {
					return this.biome(x, y, z, this.climate);
				} catch (HydrologySearch.Unavailable cold) {
					try (var land = HydrologySearch.readLand()) {
						return this.biome(x, y, z, this.climate);
					}
				}
			}
		}

		private @Nullable ResourceKey<Biome> biome(int x, int y, int z, Climate.Sampler sampler) {
			return SurfaceBiomes.resolve(x, y, z, sampler, this.source).unwrapKey().orElse(null);
		}
	}
}
