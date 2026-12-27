package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2DoubleLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;

/**
 * The biomes that a structure search can find in a column, for thousands of columns in a row. One search has its own.
 *
 * <p>Generation reads them from a tile, which takes a large part of a second to make. A tile that is not there is not made for this:
 * what its filters can change of a biome is only that the land there is a beach, and how high it is. So the terrain before the filters
 * is read, as it is and as a beach, and the biomes for every climate depth that any height of the land gives.
 */
final class ColumnBiomes {
	/** The structures of one set at one place mostly share their column. */
	private static final int MAX_COLUMNS = 8;
	/** Heights on either side of every bound that the climate of a place has, whatever terrain it is. */
	private static final float[] BELOW_AND_ABOVE = {-Float.MAX_VALUE, Float.MAX_VALUE};
	/** Above the sea, where that no longer decides about the biome of the land. */
	private static final int HIGH_LAND_BLOCKS = 64;
	/** A step over the bound between two ranges of the climate. One quantum is not enough, because quantizing cuts off what is behind it. */
	private static final double OVER_A_BOUND = 1.5 * Climate.unquantizeCoord(1);

	private record Column(int quartX, int quartZ, boolean land) { }

	/** All of a climate but its depth, and the rest of the place but the height of its land; null where RTF does not share out the land. */
	private record Surface(double temperature, double humidity, double continentalness, double erosion, double weirdness, @Nullable ManagedClimate.Place place) { }

	/**
	 * Heights between which only the depth tells one biome from another.
	 *
	 * @param quartY one of them
	 * @param depths all that a height of the land gives one of them, by their quantized values
	 */
	private record Layer(int quartY, Long2DoubleMap depths) { }

	private final BiomeSource source;
	private final Climate.Sampler climate;
	private final GeneratorContext context;
	private final int minBlockY, maxBlockY;
	private final Map<Column, Set<Holder<Biome>>> columns = new LinkedHashMap<>(MAX_COLUMNS * 2, 0.75F, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Column, Set<Holder<Biome>>> eldest) {
			return this.size() > MAX_COLUMNS;
		}
	};
	/** Made for the first column without a tile. */
	private @Nullable Collection<Layer> layers;

	ColumnBiomes(ChunkGenerator generator, Climate.Sampler climate, GeneratorContext context) {
		this.source = generator.getBiomeSource();
		this.climate = climate;
		this.context = context;
		// The climate changes with height only between the bounds of the generator. Beyond them it is that of the nearest bound.
		this.minBlockY = generator.getMinY();
		this.maxBlockY = generator.getMinY() + generator.getGenDepth();
	}

	/**
	 * Every biome that the column can have at any height, on the terrain that the search on this thread reads now. Where its tile is
	 * missing there can be others among them.
	 *
	 * @throws HydrologySearch.Unavailable where that terrain is not decided
	 */
	Set<Holder<Biome>> at(int blockX, int blockZ) {
		var column = new Column(QuartPos.fromBlock(blockX), QuartPos.fromBlock(blockZ), HydrologySearch.readsLand());
		Set<Holder<Biome>> biomes = this.columns.get(column);
		if (biomes == null) {
			biomes = new LinkedHashSet<>();
			if (column.land() || this.hasTile(column)) {
				this.addEveryHeight(biomes, column);
			} else {
				this.addWithoutTile(biomes, column);
			}
			this.columns.put(column, biomes);
		}
		return biomes;
	}

	private boolean hasTile(Column column) {
		var tiles = this.context.cache;
		return HydrologySearch.decidedTiles().holds(tiles, tiles.chunkToTile(QuartPos.toSection(column.quartX())),
			tiles.chunkToTile(QuartPos.toSection(column.quartZ())));
	}

	private void addEveryHeight(Set<Holder<Biome>> biomes, Column column) {
		double[] sides = sides(this.climate.continentalness().compute(new DensityFunction.SinglePointContext(
			QuartPos.toBlock(column.quartX()), this.minBlockY, QuartPos.toBlock(column.quartZ()))));
		for (double side : sides) {
			Climate.Sampler climate = sides.length == 1 ? this.climate : this.sampler(this.climate.temperature(), this.climate.humidity(),
				DensityFunctions.constant(side), this.climate.erosion(), this.climate.depth(), this.climate.weirdness());
			for (int quartY = QuartPos.fromBlock(this.minBlockY); quartY <= QuartPos.fromBlock(this.maxBlockY); quartY++) {
				biomes.add(this.source.getNoiseBiome(column.quartX(), quartY, column.quartZ(), climate));
			}
		}
	}

	/**
	 * RTF holds the continentalness of many a coast exactly on the bound between two ranges. Biomes of both fit there equally well, and the
	 * game takes the one that its thread has found last, so each of them can be generated.
	 */
	private static double[] sides(double continentalness) {
		long value = Climate.quantizeCoord((float) continentalness);
		for (Continentalness range : Continentalness.values()) {
			if (value == Climate.quantizeCoord(range.min())) return new double[] {continentalness - OVER_A_BOUND, continentalness + OVER_A_BOUND};
		}
		return new double[] {continentalness};
	}

	private void addWithoutTile(Set<Holder<Biome>> biomes, Column column) {
		int blockX = QuartPos.toBlock(column.quartX()), blockZ = QuartPos.toBlock(column.quartZ());
		try (var unfiltered = HydrologySearch.readUnfiltered()) {
			this.addEveryHeight(biomes, column);
			// The climate functions read this cell until the scope ends. It is read again because a lookup can have changed its climate
			// for the height that it has here.
			Cell cell = HydrologySearch.columnCell(this.context.lookup, blockX, blockZ);
			this.context.lookup.applyCell(cell.reset(), blockX, blockZ, true);
			if (this.layers == null) this.layers = this.layers(cell, blockX, blockZ);
			ManagedClimate managed = ManagedClimate.of(this.climate);
			if (managed != null) managed.addCaves(column.quartX(), column.quartZ(), biomes);
			for (Surface surface : this.surfaces(cell, blockX, blockZ, managed)) {
				var depth = new Depth();
				Climate.Sampler sampler = this.sampler(DensityFunctions.constant(surface.temperature()),
					DensityFunctions.constant(surface.humidity()), DensityFunctions.constant(surface.continentalness()),
					DensityFunctions.constant(surface.erosion()), depth, DensityFunctions.constant(surface.weirdness()));
				if (managed != null) {
					// Land just above the sea can have another biome than higher land. It is the same at every depth that has one of the land's.
					var levels = this.context.levels;
					managed.applyTo(sampler, surface.place().withLand(levels.water(1)));
					biomes.add(this.source.getNoiseBiome(column.quartX(), QuartPos.fromBlock(levels.waterY + 1), column.quartZ(), sampler));
					managed.applyTo(sampler, surface.place().withLand(levels.water(HIGH_LAND_BLOCKS)));
				}
				for (Layer layer : this.layers) {
					for (double value : layer.depths().values()) {
						depth.value = value;
						biomes.add(this.source.getNoiseBiome(column.quartX(), layer.quartY(), column.quartZ(), sampler));
					}
				}
			}
		}
	}

	/** What the filters can make of the climate. */
	private Set<Surface> surfaces(Cell cell, int blockX, int blockZ, @Nullable ManagedClimate managed) {
		var place = new DensityFunction.SinglePointContext(blockX, this.minBlockY, blockZ);
		Set<Surface> surfaces = new LinkedHashSet<>();
		for (Terrain terrain : List.of(cell.terrain, TerrainType.BEACH)) {
			for (float height : BELOW_AND_ABOVE) {
				cell.terrain = terrain;
				cell.height = height;
				for (double continentalness : sides(this.climate.continentalness().compute(place))) {
					surfaces.add(new Surface(this.climate.temperature().compute(place), this.climate.humidity().compute(place),
						continentalness, this.climate.erosion().compute(place), this.climate.weirdness().compute(place),
						managed == null ? null : managed.place().withLand(0).fixed(place)));
				}
			}
		}
		return surfaces;
	}

	private Climate.Sampler sampler(DensityFunction temperature, DensityFunction humidity, DensityFunction continentalness,
			DensityFunction erosion, DensityFunction depth, DensityFunction weirdness) {
		var sampler = new Climate.Sampler(temperature, humidity, continentalness, erosion, depth, weirdness, List.of());
		SurfaceBiomes.carry(this.climate, sampler);
		return sampler;
	}

	/** The same in every column, so one is enough. */
	private Collection<Layer> layers(Cell cell, int blockX, int blockZ) {
		Map<Integer, Layer> layers = new LinkedHashMap<>();
		for (int quartY = QuartPos.fromBlock(this.minBlockY); quartY <= QuartPos.fromBlock(this.maxBlockY); quartY++) {
			boolean compat = TBCompat.hasUndergroundBiomeCompatTarget() && QuartPos.toBlock(quartY) < TBCompat.CAVE_BIOME_COMPAT_Y_MAX;
			int first = quartY;
			Layer layer = layers.computeIfAbsent(compat ? TBCompat.undergroundCompatLayer(quartY) : Integer.MAX_VALUE,
				key -> new Layer(first, new Long2DoubleLinkedOpenHashMap()));
			var place = new DensityFunction.SinglePointContext(blockX, QuartPos.toBlock(quartY), blockZ);
			for (int landY = this.minBlockY; landY <= this.maxBlockY; landY++) {
				// The middle of the block, because the climate reads the height in whole blocks.
				cell.height = (landY + 0.5F) * this.context.levels.unit;
				double depth = this.climate.depth().compute(place);
				layer.depths().putIfAbsent(Climate.quantizeCoord((float) depth), depth);
			}
		}
		return layers.values();
	}

	private static final class Depth implements DensityFunction.SimpleFunction {
		double value;

		@Override
		public double compute(FunctionContext place) {
			return this.value;
		}

		@Override
		public double minValue() {
			return Double.NEGATIVE_INFINITY;
		}

		@Override
		public double maxValue() {
			return Double.POSITIVE_INFINITY;
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
