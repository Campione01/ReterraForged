package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Collection;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Column;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;

/**
 * What a climate sampler carries where RTF shares out the land: who decides, and what has to be known of a column beside its climate. A
 * biome source that is asked with such a sampler answers through this. A sampler without it is asked as in the game.
 * <p>
 * The climate itself is that of the preset, also where RTF cannot read the biomes of all mods and leaves land and caves to the biome source.
 * There this only keeps the rain of the caves.
 */
public final class ManagedClimate {
	private static final int CHUNK_QUARTS = 4;
	/** A name for the random numbers of the cave biomes, so that they are others than those of everything else in the same world. */
	private static final ResourceLocation LUCK_OF_THE_CAVES = RTFCommon.location("cave_biomes");
	/**
	 * The part of the areas in which the wettest rain reaches the caves where the biome source decides about them. With all of them the game's
	 * lush caves would take nearly three times the room that they have in a world without this; with this part they take about as much.
	 */
	static final double WET_CAVES = 0.375;
	private static final double NO_LIMIT = Double.MAX_VALUE;

	/**
	 * The functions beside those of the climate.
	 *
	 * @param territory the number of the territory, and {@code area} that of the area inside it
	 * @param land the height of the land, in a cell's units; in a river or a lake that of its banks
	 * @param formation see {@link Formation}
	 * @param warmth how far the place lies from the cold end of its belt to the warm one, from 0 to 1
	 * @param ground the height of the ground, in the same units; in water that of the bed
	 * @param sites the finished ground at block coordinates, null where the biome rules do not use it
	 */
	public record Place(DensityFunction territory, DensityFunction area, DensityFunction land, DensityFunction formation, DensityFunction warmth,
			DensityFunction ground, @Nullable BiomeGround.Source sites) {
		public Place(DensityFunction territory, DensityFunction area, DensityFunction land, DensityFunction formation, DensityFunction warmth, DensityFunction ground) {
			this(territory, area, land, formation, warmth, ground, boundSource(territory));
		}

		@Nullable
		private static BiomeGround.Source boundSource(DensityFunction region) {
			CellSampler cells = CellSampler.of(region);
			if (cells == null) return source(region);
			var lookup = cells.deferredLookup().get();
			return lookup != null && lookup.getHeightmap().levels().biomeRules.active() ? source(region) : null;
		}

		// Add-ons depend on the declared interfaces of CellSampler and its chunk wrapper.
		private record GroundSource(DensityFunction region) implements BiomeGround.Source {
			@Override
			public BiomeGround at(int x, int z) {
				return this.region instanceof CellSampler.CacheChunk chunk ? chunk.at(x, z) : ((CellSampler) this.region).at(x, z);
			}
		}

		@Nullable
		private static BiomeGround.Source source(DensityFunction region) {
			if (CellSampler.of(region) != null) return new GroundSource(region);
			return region instanceof BiomeGround.Source custom ? custom : null;
		}

		private Place map(UnaryOperator<DensityFunction> change) {
			DensityFunction region = change.apply(this.territory);
			BiomeGround.Source mapped = this.sites;
			if (region != this.territory && this.usesRegion()) {
				var replacement = source(region);
				if (replacement != null) mapped = replacement;
			}
			return new Place(region, change.apply(this.area), change.apply(this.land), change.apply(this.formation), change.apply(this.warmth),
				change.apply(this.ground), mapped);
		}

		private boolean usesRegion() {
			return this.sites == this.territory || this.sites instanceof GroundSource source && source.region() == this.territory;
		}

		private boolean all(Predicate<DensityFunction> what) {
			return Stream.of(this.territory, this.area, this.land, this.formation, this.warmth, this.ground).allMatch(what);
		}

		/** With the values that this has at one place, wherever it is asked. */
		public Place fixed(DensityFunction.FunctionContext place) {
			Place fixed = this.map(function -> DensityFunctions.constant(function.compute(place)));
			if (this.sites == null) return fixed;
			BiomeGround value = this.sites.at(place.blockX(), place.blockZ());
			return new Place(fixed.territory, fixed.area, fixed.land, fixed.formation, fixed.warmth, fixed.ground, (x, z) -> value);
		}

		/** The same place as dry land of another height. */
		public Place withLand(double height) {
			DensityFunction land = DensityFunctions.constant(height);
			return new Place(this.territory, this.area, land, this.formation, this.warmth, land, this.sites);
		}
	}

	/** Null where the biome source decides about the land as well. */
	@Nullable
	private final SurfaceBiomes biomes;
	/** The climate functions of the sampler that carries this, on one that does not. */
	private final Climate.Sampler sampler;
	/** The same for the biome source, with the rain of the caves below the surface. */
	private final Climate.Sampler forChain;
	/** The same with the depth of the surface at every height. */
	private final Climate.Sampler ofSurface;
	private final Place place;
	/** The seed of {@link CaveChoice} in this world. */
	private final long caveSeed;
	/** The columns of one chunk that were asked for already; null for a sampler that anybody asks anywhere. */
	@Nullable
	private final Column[] columns;
	/** The cells behind the place; null where it has none. */
	@Nullable
	private final CellSampler cells;
	/** Whether the last column can be kept, because the functions of the place say when they give another answer: RTF's cells do, and constants never give one. */
	private final boolean keepsAnswers;
	/**
	 * For such a sampler the one that was asked for last. Threads may overwrite each other's: whoever finds another column works out its own.
	 * Never one of a search, which reads the terrain otherwise than generation ({@link HydrologySearch.Reading}) and also twice in one place,
	 * and never one from RTF's own terrain, which the rings and the spawn are looked for on ({@link StrongholdRingLookup}).
	 */
	@Nullable
	private Answer last;

	/**
	 * @param chain who was asked for the placements of other mods in the column
	 * @param tileChanges {@link CellSampler#tileChanges} from before the column was read: with its tile it can have another height
	 */
	private record Answer(Column column, BiomeResolver chain, int tileChanges) {
	}

	private ManagedClimate(@Nullable SurfaceBiomes biomes, Climate.Sampler sampler, Place place, long caveSeed, @Nullable Column[] columns) {
		this.biomes = biomes;
		this.sampler = sampler;
		this.forChain = copy(sampler, rainOfTheCaves(sampler, place.area), sampler.depth());
		this.ofSurface = copy(sampler, sampler.humidity(), DensityFunctions.zero());
		this.place = place;
		this.caveSeed = caveSeed;
		this.columns = columns;
		this.cells = CellSampler.of(place.territory);
		this.keepsAnswers = columns == null && (place.sites == null || place.usesRegion())
			&& (place.all(function -> CellSampler.of(function) != null) || place.all(function -> function.minValue() == function.maxValue()));
	}

	@Nullable
	public static ManagedClimate of(Climate.Sampler sampler) {
		return (Object) sampler instanceof RTFClimateSampler carrier ? carrier.getManagedClimate() : null;
	}

	/** For a dimension with the climate of the biome management whose land the biome source shares out. Comes when {@link SurfaceBiomes#bind} would. */
	public static void bindCaves(RandomState state) {
		bind(null, state, BiomeTrials.NONE);
	}

	static void bind(@Nullable SurfaceBiomes biomes, RandomState state, BiomeTrials rules) {
		var cells = (RTFRandomState) (Object) state;
		var territory = cell(cells, CellSampler.Field.TERRITORY);
		mark(state.sampler(), biomes, new Place(territory, cell(cells, CellSampler.Field.BIOME_REGION), cell(cells, CellSampler.Field.LAND),
			cell(cells, CellSampler.Field.FORMATION), cell(cells, CellSampler.Field.WARMTH), cell(cells, CellSampler.Field.HEIGHT), rules.active() ? Place.source(territory) : null),
			caveSeed(state.getOrCreateRandomFactory(LUCK_OF_THE_CAVES)));
	}

	/** The preset Overworld's random factory before there is a RandomState. Keep all 64 bits of the world seed. */
	public static long caveSeed(long worldSeed) {
		return caveSeed(new XoroshiroRandomSource(worldSeed).forkPositional().fromHashOf(LUCK_OF_THE_CAVES).forkPositional());
	}

	private static long caveSeed(PositionalRandomFactory factory) {
		return factory.at(0, 0, 0).nextLong();
	}

	/** Leaves the land to the biome source again, for whoever asks it with this sampler; nothing happens to one that is not marked. */
	public static void unbind(Climate.Sampler sampler) {
		if (of(sampler) != null) {
			set(sampler, null);
		}
	}

	private static DensityFunction cell(RTFRandomState state, CellSampler.Field field) {
		if (state.wrap(new CellSampler.Marker(field)) instanceof CellSampler cell) {
			return cell;
		}
		throw new IllegalStateException("The noise router of this state has no cells of RTF");
	}

	/**
	 * The sampler for the biomes of the chunk that is being made.
	 *
	 * @param sampler the chunk's own
	 * @return the same one where the state's dimension is not managed
	 */
	public static Climate.Sampler forChunk(Climate.Sampler sampler, RandomState state, NoiseChunk chunk) {
		ManagedClimate climate = of(state.sampler());
		if (climate == null) {
			return sampler;
		}
		return inChunk(sampler, climate.biomes, climate.place.map(chunk::wrap), climate.caveSeed);
	}

	/** As in the biome stage, bind the region as well as the climate and the ground to this search's filtered chunk. */
	public static Climate.Sampler forSearchChunk(Climate.Sampler world, Climate.Sampler sampler, DensityFunction.Visitor bind) {
		if ((Object) world instanceof TBClimateSampler source && source.getUniqueness() != null) {
			((TBClimateSampler) (Object) sampler).setUniqueness(source.getUniqueness().mapAll(bind));
		}
		ManagedClimate climate = of(world);
		if (climate == null) return sampler;
		return inChunk(sampler, climate.biomes, climate.place.map(function -> function.mapAll(bind)), climate.caveSeed);
	}

	/** One filtered chunk and one resolver. Generation, area search and audit retain the same cell and phase down each column. */
	public static Climate.Sampler inChunk(Climate.Sampler sampler, @Nullable SurfaceBiomes biomes, Place place, long caveSeed) {
		Climate.Sampler managed = copy(sampler);
		set(managed, new ManagedClimate(biomes, sampler, place, caveSeed, new Column[CHUNK_QUARTS * CHUNK_QUARTS]));
		return managed;
	}

	/** @param places for the functions beside the climate, in the way that the other sampler's own were made */
	public void applyTo(Climate.Sampler other, DensityFunction.Visitor places) {
		this.applyTo(other, this.place.map(function -> function.mapAll(places)));
	}

	/** For a sampler that is asked about one place only, whose cell need not be the one that is read there. */
	public void applyTo(Climate.Sampler other, Place place) {
		mark(other, this.biomes, place, this.caveSeed);
	}

	public Place place() {
		return this.place;
	}

	/** The cave biomes that a column can have, whatever the height and the climate of its land; others can be among them. None where the chain decides about them. */
	public void addCaves(int quartX, int quartZ, Collection<Holder<Biome>> biomes) {
		CaveChoice caves = this.biomes == null ? null : this.biomes.caves();
		if (caves != null) {
			caves.addPossible(this.caveSeed, QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ), biomes::add);
		}
	}

	static void mark(Climate.Sampler sampler, @Nullable SurfaceBiomes biomes, Place place, long caveSeed) {
		set(sampler, new ManagedClimate(biomes, copy(sampler), place, caveSeed, null));
	}

	private static void set(Climate.Sampler sampler, @Nullable ManagedClimate climate) {
		((RTFClimateSampler) (Object) sampler).setManagedClimate(climate);
	}

	private static Climate.Sampler copy(Climate.Sampler sampler) {
		return copy(sampler, sampler.humidity(), sampler.depth());
	}

	private static Climate.Sampler copy(Climate.Sampler sampler, DensityFunction humidity, DensityFunction depth) {
		var copy = new Climate.Sampler(sampler.temperature(), humidity, sampler.continentalness(), sampler.erosion(), depth, sampler.weirdness(), sampler.spawnTarget());
		carryUniqueness(sampler, copy);
		return copy;
	}

	/** The rain as it is on the surface. Below it the wettest level counts as the one before, but for {@link #WET_CAVES}. */
	private static DensityFunction rainOfTheCaves(Climate.Sampler sampler, DensityFunction area) {
		DensityFunction rain = sampler.humidity(), drier = DensityFunctions.constant(Humidity.LEVEL_3.mid());
		DensityFunction drierBelow = DensityFunctions.rangeChoice(sampler.depth(), Climate.unquantizeCoord(BiomeHomes.BELOW_SURFACE), NO_LIMIT, drier, rain);
		// The rain is asked first: anywhere but in the wettest land nothing else is worked out.
		return DensityFunctions.rangeChoice(rain, Humidity.LEVEL_4.min(), NO_LIMIT, DensityFunctions.rangeChoice(area, 0, WET_CAVES, rain, drierBelow), rain);
	}

	static void carryUniqueness(Climate.Sampler from, Climate.Sampler to) {
		if ((Object) from instanceof TBClimateSampler source && source.getUniqueness() != null) {
			((TBClimateSampler) (Object) to).setUniqueness(source.getUniqueness());
		}
	}

	@Nullable
	SurfaceBiomes biomes() {
		return this.biomes;
	}

	/** See {@link SurfaceBiomes#resolve}. */
	public Holder<Biome> biome(int quartX, int quartY, int quartZ, BiomeResolver chain) {
		if (this.biomes == null) {
			return chain.getNoiseBiome(quartX, quartY, quartZ, this.forChain);
		}
		if (this.columns == null && HydrologySearch.road() != null) {
			var answer = this.roadBiome(quartX, quartY, quartZ);
			if (answer != null) return answer;
		}
		Column column = this.column(quartX, quartZ, chain);
		CaveChoice caves = this.biomes.caves();
		boolean atSurface = (column.land() || caves != null) && this.isAtSurface(quartX, quartY, quartZ);
		if (column.land() && atSurface) {
			return column.biome();
		}
		if (caves == null || atSurface) {
			return this.instead(chain.getNoiseBiome(quartX, quartY, quartZ, this.forChain), column);
		}
		int blockY = QuartPos.toBlock(quartY);
		Holder<Biome> found = null;
		if (!column.keptBelow().isEmpty() && CaveChoice.isFarBelow(blockY, column.groundY())) {
			found = chain.getNoiseBiome(quartX, quartY, quartZ, this.forChain);
			if (column.keptBelow().contains(found.value())) {
				return found;
			}
		}
		Holder<Biome> cave = caves.inColumn(column.caveCell(), column.cavePhase(), QuartPos.toBlock(quartX), blockY,
			QuartPos.toBlock(quartZ), column.groundY(), column.climate());
		if (cave != null) {
			return cave;
		}
		if (column.land()) {
			return column.biome();
		}
		return this.instead(found != null && !caves.contains(found) ? found : chain.getNoiseBiome(quartX, quartY, quartZ, this.ofSurface), column);
	}

	/** What the column has where the chain gives a biome that only RTF places. */
	private Holder<Biome> instead(Holder<Biome> found, Column column) {
		return column.biome() != null && (column.land() ? this.biomes.isOfSurface(found) : this.biomes.isLand(found)) ? column.biome() : found;
	}

	/** Also anywhere above it. */
	private boolean isAtSurface(int quartX, int quartY, int quartZ) {
		var place = new DensityFunction.SinglePointContext(QuartPos.toBlock(quartX), QuartPos.toBlock(quartY), QuartPos.toBlock(quartZ));
		return quantized(this.sampler.depth(), place) < BiomeHomes.BELOW_SURFACE;
	}

	private Column column(int quartX, int quartZ, BiomeResolver chain) {
		if (this.columns == null) {
			if (!this.keepsAnswers || HydrologySearch.active() || StrongholdRingLookup.placing()) {
				return this.evaluate(quartX, quartZ, chain);
			}
			int tileChanges = this.cells == null ? 0 : this.cells.tileChanges();
			Answer last = this.last;
			if (last == null || last.tileChanges != tileChanges || last.chain != chain || last.column.quartX() != quartX || last.column.quartZ() != quartZ) {
				if (CellSampler.onRenderThread()) return this.evaluate(quartX, quartZ, chain);
				this.last = last = new Answer(this.evaluate(quartX, quartZ, chain), chain, tileChanges);
			}
			return last.column;
		}
		int index = (quartZ & CHUNK_QUARTS - 1) * CHUNK_QUARTS + (quartX & CHUNK_QUARTS - 1);
		Column column = this.columns[index];
		if (column == null || column.quartX() != quartX || column.quartZ() != quartZ) {
			column = this.evaluate(quartX, quartZ, chain);
			if (!CellSampler.onRenderThread()) this.columns[index] = column;
		}
		return column;
	}

	private Climate.TargetPoint surfaceClimate(DensityFunction.FunctionContext place) {
		return new Climate.TargetPoint(quantized(this.sampler.temperature(), place), quantized(this.sampler.humidity(), place), quantized(this.sampler.continentalness(), place),
			quantized(this.sampler.erosion(), place), 0L, quantized(this.sampler.weirdness(), place));
	}

	@Nullable
	Holder<Biome> roadBiome(int quartX, int quartY, int quartZ) {
		if (!this.keepsAnswers || this.cells == null || this.biomes == null || StrongholdRingLookup.placing() || CellSampler.onRenderThread()) return null;
		int x = QuartPos.toBlock(quartX), z = QuartPos.toBlock(quartZ);
		CaveChoice caves = this.biomes.caves();
		if (caves == null || caves.possibleAt(this.caveSeed, x, QuartPos.toBlock(quartY), z)) return null;
		var lookup = this.cells.deferredLookup().get();
		if (lookup == null) return null;
		var cell = lookup.plannerClimate(x, z);
		if (cell == null || Formation.of(cell, lookup.getHeightmap()) != Formation.NONE) return null;
		try (var ignored = HydrologySearch.road().climate(lookup, x, z, cell)) {
			var point = this.surfaceClimate(new DensityFunction.SinglePointContext(x, 0, z));
			return this.biomes.independentLand(point, cell, lookup.getHeightmap());
		}
	}

	private Column evaluate(int quartX, int quartZ, BiomeResolver chain) {
		// All but the depth are the same at every height.
		var place = new DensityFunction.SinglePointContext(QuartPos.toBlock(quartX), 0, QuartPos.toBlock(quartZ));
		var point = this.surfaceClimate(place);
		return this.biomes.column(quartX, quartZ, this.caveSeed, point, (float) this.place.ground.compute(place), (float) this.place.land.compute(place), (float) this.place.territory.compute(place),
			(float) this.place.area.compute(place), (float) this.place.formation.compute(place), (float) this.place.warmth.compute(place), chain, this.forChain, this.cells,
			this.place.sites == null ? null : this.place.sites.at(place.blockX(), place.blockZ()));
	}

	/** As the game samples a climate. */
	private static long quantized(DensityFunction function, DensityFunction.FunctionContext place) {
		return Climate.quantizeCoord((float) function.compute(place));
	}
}
