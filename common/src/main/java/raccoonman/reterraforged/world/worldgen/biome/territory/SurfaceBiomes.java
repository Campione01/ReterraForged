package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/**
 * Which biome the land of the overworld has, where RTF shares it out among the game and the mods ({@link Preset#managesBiomes()}), and the
 * caves below ({@link CaveChoice}). Seas, coasts and rivers stay with the biome source and whatever other mods have made of it; both together
 * are the chain here.
 * <p>
 * The answer follows from the {@link Snapshot} and the climate functions alone: it is the same on a server and a client, on every thread
 * and in any order. An object never changes, and reading it takes no lock. One exception: inside the land the chain is asked where another
 * mod may have placed a biome of its own, and if two of its biomes are exactly as near to such a place, it gives the one that the thread
 * found last, as it does without RTF.
 */
public final class SurfaceBiomes {
	private final Snapshot snapshot;
	private final Levels levels;
	private final LandChoice choice;
	/** Null where the chain decides about the caves. */
	@Nullable
	private final CaveChoice caves;
	private final Set<Biome> land = new HashSet<>();
	/** The biomes with a place on the surface, land or not. Below it they give way to the biome of their column. */
	private final Set<Biome> surface = new HashSet<>();
	private final List<Kept> kept;

	/**
	 * As {@link LandBiomes.Kept}.
	 *
	 * @param inCaves whether the target is a cave biome: the ground above says nothing about where the chain has that one
	 */
	private record Kept(Biome biome, @Nullable Biome target, boolean inCaves, Climate.ParameterPoint range) {
		private boolean isPossibleIn(@Nullable Biome column, Climate.TargetPoint point) {
			return (this.target == null || this.inCaves || this.target == column) && contains(this.range.temperature(), point.temperature()) && contains(this.range.humidity(), point.humidity())
				&& contains(this.range.continentalness(), point.continentalness()) && contains(this.range.erosion(), point.erosion())
				&& contains(this.range.weirdness(), point.weirdness());
		}

		private boolean isOnSurface() {
			return !this.inCaves && this.range.depth().min() < BiomeHomes.BELOW_SURFACE;
		}

		private boolean isBelowSurface() {
			return this.range.depth().max() >= BiomeHomes.BELOW_SURFACE;
		}

		private static boolean contains(Climate.Parameter range, long value) {
			return range.min() <= value && value <= range.max();
		}
	}

	/**
	 * Everything that the choice follows from beside the climate functions, for one dimension: in whole numbers and a fixed order, so that
	 * the same world with the same mods gives the same data every time. {@link #CODEC} works with every {@code DynamicOps}.
	 *
	 * @param settings the player's settings for each mod; not to be changed
	 * @param terrainHeightBlocks the height in blocks that a cell's height of 1 stands for
	 * @param seaLevel the Y of the first block above the water
	 * @param mountainUsagePerMille the share of the mountains for the biomes made for them, from 0 to {@link #PER_MILLE}
	 * @param volcanoUsagePerMille the share of the volcanoes for the volcanic biomes, from 0 to {@link #PER_MILLE}
	 * @param caves how the cave biomes lie; null where the chain decides about them
	 */
	public record Snapshot(LandBiomes land, BiomeSettings settings, int terrainHeightBlocks, int seaLevel, int mountainUsagePerMille, int volcanoUsagePerMille,
			@Nullable Caves caves) {
		/** All of it, for the two shares. */
		static final int PER_MILLE = 1000;
		public static final Codec<Snapshot> CODEC = SnapshotCodec.CODEC;

		static Snapshot of(LandBiomes land, Preset preset) {
			var shape = preset.world().properties;
			var usage = preset.miscellaneous();
			ClimateSettings.BiomeShape biomes = preset.climate().biomeShape;
			Caves caves = preset.rulesVersion() < WorldRules.CAVE_BIOMES ? null : new Caves(biomes.undergroundBiomeSize, biomes.undergroundBiomeVerticalSize,
				perMille(biomes.undergroundBiomeCoverage), perMille(biomes.undergroundBiomeClimateInfluence), biomes.undergroundBiomeBanding,
				preset.rulesVersion() >= WorldRules.CAVE_BORDERS ? Math.max(0, shape.worldDepth) : -1);
			return new Snapshot(land, preset.biomes().copy(), shape.terrainScaler(), shape.seaLevel, perMille(usage.mountainBiomeUsage), perMille(usage.volcanoBiomeUsage), caves);
		}

		/**
		 * How the cave biomes lie, see {@link CaveChoice}.
		 *
		 * @param squareBlocks the side of a square of the mean cell area, and {@code layerBlocks} the mean height of a layer
		 * @param coveragePerMille the part of the cells that have cave biomes, from 0 to {@link #PER_MILLE}
		 * @param climateInfluencePerMille from 0, where every cave biome can be in every square, to {@link #PER_MILLE}, where it is the one that
		 *     fits the climate best
		 * @param layered whether another one can follow below
		 * @param worldDepth blocks below zero for curved borders, or -1 for the original squares and level layers
		 */
		public record Caves(int squareBlocks, int layerBlocks, int coveragePerMille, int climateInfluencePerMille, boolean layered, int worldDepth) {
			/** @deprecated The five settings alone identify the original layout. Pass the world's depth for curved borders. */
			@Deprecated
			public Caves(int squareBlocks, int layerBlocks, int coveragePerMille, int climateInfluencePerMille, boolean layered) {
				this(squareBlocks, layerBlocks, coveragePerMille, climateInfluencePerMille, layered, -1);
			}
		}

		private static int perMille(float share) {
			return Math.round(Math.clamp(share, 0.0F, 1.0F) * PER_MILLE);
		}
	}

	private SurfaceBiomes(Snapshot snapshot, HolderGetter<Biome> biomes) {
		LandBiomes land = snapshot.land();
		this.snapshot = snapshot;
		this.levels = new Levels(snapshot.terrainHeightBlocks(), snapshot.seaLevel());
		this.choice = new LandChoice(land, snapshot.settings(), snapshot.mountainUsagePerMille(), snapshot.volcanoUsagePerMille(), biomes);
		this.caves = snapshot.caves() == null ? null : new CaveChoice(land.caves(), snapshot.caves(), biomes);
		land.biomes().forEach(biome -> this.land.add(biomes.getOrThrow(biome.biome()).value()));
		this.surface.addAll(this.land);
		land.otherSurface().forEach(biome -> this.surface.add(biomes.getOrThrow(biome).value()));
		this.kept = land.kept().stream().map(placement -> new Kept(biomes.getOrThrow(placement.biome()).value(),
			placement.target() == null ? null : biomes.getOrThrow(placement.target()).value(),
			land.caves().stream().anyMatch(cave -> cave.biome().equals(placement.target())), placement.range())).toList();
		// What stands inside a biome of the surface is one itself.
		this.kept.stream().filter(placement -> this.surface.contains(placement.target())).forEach(placement -> this.surface.add(placement.biome()));
	}

	/**
	 * From a dimension's own data, on the logical server.
	 *
	 * @param source the biome source of the dimension's generator as it is now, and {@code built} the one it was built with
	 * @return null where the biome source goes on deciding alone: it has no table of climates, or RTF cannot read the biomes of all mods
	 */
	@Nullable
	public static SurfaceBiomes read(RegistryAccess registries, ResourceKey<LevelStem> dimension, Holder<DimensionType> type, BiomeSource source, BiomeSource built,
			Preset preset) {
		LandBiomes land = LandBiomes.read(registries, dimension, type, built);
		return land == null || land.game().isEmpty() ? null : of(Snapshot.of(land.within(source.possibleBiomes()), preset), registries.lookupOrThrow(Registries.BIOME));
	}

	/**
	 * The same object from plain data, on either side.
	 *
	 * @param biomes the biomes of the world; it has to know every biome that the snapshot names
	 */
	public static SurfaceBiomes of(Snapshot snapshot, HolderGetter<Biome> biomes) {
		return new SurfaceBiomes(snapshot, biomes);
	}

	/** Of the dimension that a state generates, on either side; null where RTF does not share out the land, and the biome source alone decides. */
	@Nullable
	public static SurfaceBiomes of(RandomState state) {
		ManagedClimate climate = ManagedClimate.of(state.sampler());
		return climate == null ? null : climate.biomes();
	}

	public Snapshot snapshot() {
		return this.snapshot;
	}

	/**
	 * Has this decide for the dimension of a state, on either side: from now on {@link #of(RandomState)} gives it, and so does every
	 * question to a biome source with the state's own sampler. Several states can have the same one. Comes after everything else that the
	 * state's sampler gets, such as TerraBlender's uniqueness.
	 *
	 * @throws IllegalStateException for a state whose noise router has no cells of RTF
	 */
	public void bind(RandomState state) {
		var context = ((RTFRandomState) (Object) state).generatorContext();
		this.bind(state, context == null ? BiomeTrials.NONE : context.levels.biomeRules);
	}

	/** During initialization the state cannot yet publish the context its samplers will read. */
	public void bind(RandomState state, BiomeTrials rules) {
		ManagedClimate.bind(this, state, rules);
	}

	/**
	 * Gives another sampler of the same dimension what this mod and TerraBlender keep on a state's sampler beside its climate functions.
	 * Without anything there it does nothing. The other sampler has to have its climate functions already, as they are fixed.
	 */
	public static void carry(Climate.Sampler from, Climate.Sampler to) {
		ManagedClimate.carryUniqueness(from, to);
		ManagedClimate climate = ManagedClimate.of(from);
		if (climate != null) {
			climate.applyTo(to, function -> function);
		}
	}

	/**
	 * The biome at a place, by the whole rule, caves and seas included. RTF's own hooks take the same way.
	 *
	 * @param quartX in quarters of a chunk's side: a block's coordinate divided by four; the others in the same way
	 * @param sampler the state's own, or one that it was {@link #carry carried} to
	 * @param chain who decides without RTF. It is asked only where that matters, sometimes for another height of the same column, and with
	 *     a sampler that leaves RTF out: whoever passes that on to a biome source does not come back here
	 */
	public static Holder<Biome> resolve(int quartX, int quartY, int quartZ, Climate.Sampler sampler, BiomeResolver chain) {
		ManagedClimate climate = ManagedClimate.of(sampler);
		return climate == null ? chain.getNoiseBiome(quartX, quartY, quartZ, sampler) : climate.biome(quartX, quartY, quartZ, chain);
	}

	boolean isLand(Holder<Biome> biome) {
		return this.land.contains(biome.value());
	}

	boolean isOfSurface(Holder<Biome> biome) {
		return this.surface.contains(biome.value());
	}

	/** Null where the chain decides about the caves. */
	@Nullable
	CaveChoice caves() {
		return this.caves;
	}

	/**
	 * What RTF says about a column.
	 *
	 * @param caveSeed the same world draw as for questions at a single height
	 * @param point its climate; depth is ignored
	 * @param ground its height, in a cell's units; under water that of the bed
	 * @param height of the land, in a cell's units; the four numbers behind it are those of {@link LandChoice#biome}
	 * @param chain see {@link #resolve}, with the sampler that it is to be asked with
	 */
	Column column(int quartX, int quartZ, long caveSeed, Climate.TargetPoint point, float ground, float height, float territory, float area, float formation, float warmth,
			BiomeResolver chain, Climate.Sampler sampler, @Nullable CellSampler cells, @Nullable BiomeGround facts) {
		LandChoice.Site site = this.site(point, height, formation, warmth);
		if (site.lower() != null && height * this.levels.worldHeight <= SnowCaps.HIGH && cells != null
				&& cells.deferredLookup().get().smallSummit(quartX, quartZ)) site = site.lower();
		int x = QuartPos.toBlock(quartX), z = QuartPos.toBlock(quartZ);
		Holder<Biome> chosen = site.land() ? this.adjusted(site, point, height, territory, area, formation, warmth, facts, x, z) : null;
		Holder<Biome> own = site.land() ? chosen : site.game(), biome = own, found = null;
		// A conditional placement still belongs to the source column on which its mod requested it.
		if ((formation == Formation.CROWN || Formation.flank(formation) || formation == Formation.GLACIER) && site.land() && !this.kept.isEmpty()) {
			own = this.landBiome(point, height, territory, area, Formation.NONE, warmth);
		} else if (facts != null && facts != BiomeGround.UNCHANGED && !this.kept.isEmpty() && site.land()) {
			own = this.landBiome(point, height, territory, area, formation, warmth);
		}
		List<Biome> keptBelow = List.of();
		for (Kept placement : this.kept) {
			if (!placement.isPossibleIn(own == null ? null : own.value(), point)) {
				continue;
			}
			if (placement.isBelowSurface()) {
				if (keptBelow.isEmpty()) {
					keptBelow = new ArrayList<>();
				}
				keptBelow.add(placement.biome);
			}
			if (chosen != null && placement.isOnSurface()) {
				if (found == null) {
					found = chain.getNoiseBiome(quartX, QuartPos.fromBlock(this.levels.scale(height)), quartZ, sampler);
				}
				if (found.value() == placement.biome) {
					biome = found;
				}
			}
		}
		long cell = this.caves == null ? 0 : this.caves.cell(caveSeed, x, z);
		double phase = this.caves == null ? 0 : this.caves.phase(cell, x, z);
		return new Column(quartX, quartZ, chosen != null, biome, point, this.levels.scale(ground), keptBelow, cell, phase);
	}

	/** The biome that RTF chooses for the land of a column, whatever other mods place in it; null where it is no land. See {@link #column}. */
	@Nullable
	Holder<Biome> landBiome(Climate.TargetPoint point, float height, float territory, float area, float formation, float warmth) {
		LandChoice.Site site = this.site(point, height, formation, warmth);
		return site.land() ? this.choice.biome(site, territory, area, formation, warmth) : null;
	}

	/** A planner may skip depth only if every filtered height and possible ground vote give the same managed biome. */
	@Nullable
	Holder<Biome> independentLand(Climate.TargetPoint point, Cell cell, Heightmap map) {
		float territory = CellSampler.Field.TERRITORY.read(cell, map);
		float area = CellSampler.Field.BIOME_REGION.read(cell, map);
		float warmth = CellSampler.Field.WARMTH.read(cell, map);
		// On ordinary land, height selects the high draw, its lower (including small summits), or wet lowland.
		var high = this.choice.site(point, Float.POSITIVE_INFINITY, Formation.NONE, warmth);
		if (!high.land()) return null;
		var answer = this.choice.biome(high, territory, area, Formation.NONE, warmth);
		if (answer == null || !this.sameGround(high, answer, point, cell, map, territory, area, warmth)) return null;
		if (high.lower() != null && !this.sameGround(high.lower(), answer, point, cell, map, territory, area, warmth)) return null;
		if (LandChoice.wetLowland(point, 1, Formation.NONE)) {
			var wet = this.choice.site(point, 1, Formation.NONE, warmth);
			if (!wet.land() || this.choice.biome(wet, territory, area, Formation.NONE, warmth) != answer) return null;
			if (wet.lower() != null && this.choice.biome(wet.lower(), territory, area, Formation.NONE, warmth) != answer) return null;
		}
		for (Kept placement : this.kept) if (placement.isPossibleIn(answer.value(), point)) return null;
		return answer;
	}

	private boolean sameGround(LandChoice.Site site, Holder<Biome> answer, Climate.TargetPoint point, Cell cell, Heightmap map,
			float territory, float area, float warmth) {
		if (!site.land() || this.choice.biome(site, territory, area, Formation.NONE, warmth) != answer) return false;
		if (site.mountains() || point.continentalness() <= BiomeHomes.LAND) return true;
		var rules = map.levels().biomeRules;
		if (rules.borders() && BiomeGround.atEdge(cell) && BiomeHomes.temperatureLevel(point.temperature()) != 0) return false;
		if (!rules.sites()) return true;
		// Site.candidate excludes the coldest belt, and open ground can only carry a strip.
		int belt = BiomeHomes.temperatureLevel(Climate.quantizeCoord(cell.temperature));
		if (belt == 0) return true;
		int rain = BiomeHomes.humidityLevel(Climate.quantizeCoord(cell.moisture));
		var climate = LandClimate.of(belt, rain);
		if (!climate.isWooded() && climate != LandClimate.HOT_AND_DRY && rain >= 2) return true;
		// Green strips and valleys take the same draw. A hollow can also select a specialist.
		return GroundChoice.choose(this.choice, site, point, territory, area, Formation.NONE, warmth, BiomeGround.site(Site.VALLEY_FLOOR.ordinal())) == answer
			&& (!climate.isWooded() || GroundChoice.choose(this.choice, site, point, territory, area, Formation.NONE, warmth, BiomeGround.site(Site.WET_HOLLOW.ordinal())) == answer);
	}

	/**
	 * The biome on the surface of a column for whoever has no biome source to ask, as the map of the biome mods: {@link #landBiome}, and where it
	 * is no land what the game's own table has there. Null where a mod took that biome out of the world.
	 */
	@Nullable
	Holder<Biome> surfaceBiome(Climate.TargetPoint point, float height, float territory, float area, float formation, float warmth) {
		return this.surfaceBiome(point, height, territory, area, formation, warmth, null, false, 0, 0);
	}

	@Nullable
	private Holder<Biome> surfaceBiome(Climate.TargetPoint point, float height, float territory, float area, float formation, float warmth,
			@Nullable BiomeGround facts, boolean smallSummit, int x, int z) {
		LandChoice.Site site = this.site(point, height, formation, warmth);
		if (smallSummit && site.lower() != null && height * this.levels.worldHeight <= SnowCaps.HIGH) site = site.lower();
		return site.land() ? this.adjusted(site, point, height, territory, area, formation, warmth, facts, x, z) : site.game();
	}

	/**
	 * Surface for far views in world block coordinates. Null when no registered biome covers the position.
	 *
	 * @param neighbours the finished cells around it. Only a tile tells a small summit, which has the biome of its slope, from a mountain.
	 */
	@Nullable
	public Holder<Biome> surfaceBiome(Cell cell, Heightmap map, int x, int z, boolean solved, @Nullable CellLookup neighbours) {
		return this.surfaceBiome(cell, map, map.levels().biomeRules.active() ? BiomeGround.read(cell, map, x, z, solved, neighbours) : null,
			neighbours instanceof Tile tile && tile.smallSummit(QuartPos.fromBlock(x), QuartPos.fromBlock(z)), x, z);
	}

	/** A map can compare the same column under separate rules without changing any live sampler. */
	@Nullable
	public Holder<Biome> surfaceBiome(Cell cell, Heightmap map, int x, int z, boolean solved, boolean sites, boolean borders,
			@Nullable CellLookup neighbours, Site site) {
		return this.surfaceBiome(cell, map, BiomeGround.decide(cell, map, x, z, solved, sites, borders, neighbours, 1, site), false, x, z);
	}

	@Nullable
	Holder<Biome> surfaceBiome(Cell cell, Heightmap map, @Nullable BiomeGround facts) {
		return this.surfaceBiome(cell, map, facts, false, 0, 0);
	}

	@Nullable
	Holder<Biome> surfaceBiome(Cell cell, Heightmap map, @Nullable BiomeGround facts, boolean smallSummit, int x, int z) {
		return this.surfaceBiome(FluvialMarks.landClimate(cell, map), CellSampler.Field.LAND.read(cell, map),
			CellSampler.Field.TERRITORY.read(cell, map), CellSampler.Field.BIOME_REGION.read(cell, map),
			CellSampler.Field.FORMATION.read(cell, map), CellSampler.Field.WARMTH.read(cell, map), facts, smallSummit, x, z);
	}

	/** Rarity for comparisons uses the same climate and mod as the leadership draw. */
	public boolean rare(Holder<Biome> holder, LandClimate climate) {
		return ClimateDraws.rare(this.snapshot.land().biomes(), holder, climate);
	}

	private Holder<Biome> adjusted(LandChoice.Site base, Climate.TargetPoint point, float height, float territory, float area,
			float formation, float warmth, @Nullable BiomeGround facts, int x, int z) {
		if (formation == Formation.GLACIER) return this.choice.biome(base, territory, area, formation, warmth);
		if (formation == Formation.CROWN || Formation.flank(formation)) {
			Holder<Biome> selected = formation == Formation.CROWN ? this.choice.biome(base, territory, area, Formation.NONE, warmth)
				: this.choice.special(formation, point);
			Holder<Biome> local = formation == Formation.CROWN ? this.landBiome(point, height, territory, area, Formation.NONE, warmth)
				: this.choice.biome(base, territory, area, Formation.NONE, warmth);
			if (selected == null || local == selected) return local;
			if (local != null && local.value().coldEnoughToSnow(new BlockPos(x, this.levels.scale(height) + 1, z))) return local;
			return selected;
		}
		if (facts == null || facts == BiomeGround.UNCHANGED || LandChoice.wetLowland(point, height * this.levels.worldHeight - this.levels.waterY, formation)) {
			return this.choice.biome(base, territory, area, formation, warmth);
		}
		Holder<Biome> target = GroundChoice.choose(this.choice, base, point, territory, area, formation, warmth, facts);
		return target != null ? target : this.choice.biome(base, territory, area, formation, warmth);
	}

	private LandChoice.Site site(Climate.TargetPoint point, float height, float formation, float warmth) {
		return this.choice.site(point, height * this.levels.worldHeight - this.levels.waterY, formation, warmth);
	}

	/**
	 * One column of quarts.
	 *
	 * @param land whether RTF decides on the surface
	 * @param biome that of its land, never null; elsewhere what stands in for a biome of the land, null for none
	 * @param climate without its depth
	 * @param groundY the block height of its ground; under water that of the bed
	 * @param keptBelow the biomes that other mods can have placed below the surface here by rules of their own, see {@link LandBiomes.Kept}: only
	 *     the chain knows whether and where they have
	 * @param caveCell the seed of the nearest cave cell
	 * @param cavePhase the local shift of its layers, in layer heights
	 */
	record Column(int quartX, int quartZ, boolean land, @Nullable Holder<Biome> biome, Climate.TargetPoint climate, int groundY, List<Biome> keptBelow,
			long caveCell, double cavePhase) {
	}

	/**
	 * Has this decide where there is no state, before there is a world: {@link #resolve} asks it with this sampler from now on, at the surface alone,
	 * as the caves follow from the seed of a world. Comes after everything else that the sampler gets.
	 *
	 * @param place the functions beside the climate, for the places of the sampler's own
	 */
	public void decideFor(Climate.Sampler sampler, ManagedClimate.Place place) {
		ManagedClimate.mark(sampler, this, place, 0L);
	}
}
