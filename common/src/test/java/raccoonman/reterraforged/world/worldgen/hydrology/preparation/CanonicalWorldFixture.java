package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;

/** Exact synthetic LAND with real preparation, drivers and solver. The caller bootstraps Minecraft and owns every context. */
public final class CanonicalWorldFixture {
	public static HeapReservations reservations(AdmissionCollector collector, long maxHeap, LongSupplier measuredFreeHeap) {
		return new HeapReservations(collector, System::nanoTime, maxHeap, measuredFreeHeap);
	}

	private CanonicalWorldFixture() {}

	@FunctionalInterface
	public interface Land { boolean land(int x, int z); }

	/** Sets a cell's height and terrain type (FLATS when untouched); returns whether the block is dry land. */
	@FunctionalInterface
	public interface Surface { boolean apply(int x, int z, Cell cell, float water); }

	/** Dry land a little above the water, with a 7-block ripple, and sea below it. */
	public static Surface flat(Land land) {
		Objects.requireNonNull(land);
		return (x, z, cell, water) -> {
			boolean dry = land.land(x, z);
			cell.height = water + (dry ? .05F + Math.floorMod(x + z, 7) / 4096F : -.02F);
			return dry;
		};
	}

	public static LandmassPreparation preparation(Preset preset, long seed, LongSupplier availableHeap, Land land, AtomicInteger closed) {
		HolderGetter<Noise> noises = TestContexts.noise(preset);
		return new LandmassPreparation(preset, noises, seed, availableHeap, () -> new FixtureContext(preset, noises, seed, flat(land), closed));
	}

	public static LandmassPreparation preparation(Preset preset, long seed, LongSupplier availableHeap, Surface surface, AtomicInteger closed) {
		HolderGetter<Noise> noises = TestContexts.noise(preset);
		return new LandmassPreparation(preset, noises, seed, availableHeap, () -> new FixtureContext(preset, noises, seed, surface, closed));
	}

	/** A preparation of the given forcing over the fixture's land (production's, or a control's). */
	static LandmassPreparation preparation(Preset preset, long seed, LongSupplier availableHeap, Land land, AtomicInteger closed,
		ErosionForcing forcing) {
		return preparation(preset, seed, availableHeap, land, closed, forcing, ErosionOverrides.PRODUCTION);
	}

	static LandmassPreparation preparation(Preset preset, long seed, LongSupplier availableHeap, Land land, AtomicInteger closed,
		ErosionForcing forcing, ErosionOverrides overrides) {
		var noises = TestContexts.noise(preset);
		return new LandmassPreparation(preset, noises, seed, availableHeap, () -> new FixtureContext(preset, noises, seed, flat(land), closed), forcing, overrides);
	}

	public static LandmassPreparation preparation(Preset preset, long seed, LongSupplier availableHeap, Land land, AtomicInteger closed,
		AdmissionCollector admission) {
		HolderGetter<Noise> noises = TestContexts.noise(preset);
		return new LandmassPreparation(preset, noises, seed, availableHeap, () -> new FixtureContext(preset, noises, seed, flat(land), closed), admission);
	}

	public static LandmassPreparation preparation(Preset preset, long seed, LongSupplier availableHeap, Land land, AtomicInteger closed,
		AdmissionCollector admission, boolean authorRills) {
		var noises = TestContexts.noise(preset);
		return new LandmassPreparation(preset, noises, seed, availableHeap, () -> new FixtureContext(preset, noises, seed, flat(land), closed),
			ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, authorRills, FluvialPreparationRequest.Origin.OTHER,
			FluvialPreparationRequest.freezeStrata(preset, seed), admission);
	}

	public static GeneratorContext context(Preset preset, long seed, Land land, AtomicInteger closed) {
		return context(preset, seed, flat(land), closed);
	}

	public static GeneratorContext context(Preset preset, long seed, Surface surface, AtomicInteger closed) {
		return new FixtureContext(preset, TestContexts.noise(preset), seed, surface, closed);
	}

	/** As above under a landscape, with the cache and the lookup of a level over it. */
	public static GeneratorContext context(Preset preset, long seed, Surface surface, AtomicInteger closed, FluvialOverlay overlay) {
		return new FixtureContext(preset, TestContexts.noise(preset), seed, surface, closed, Objects.requireNonNull(overlay));
	}

	/** As above; {@code closing} runs when the context is being closed, before anything of it is released. */
	public static GeneratorContext context(Preset preset, long seed, Land land, AtomicInteger closed, Runnable closing) {
		var context = new FixtureContext(preset, TestContexts.noise(preset), seed, flat(land), closed);
		context.closing = Objects.requireNonNull(closing);
		return context;
	}

	/** The real default editor service, with only its call-owned terrain contexts replaced by this fixture. */
	public static FluvialPreparationService service(HydrologyArtifactStore store, int workers, LongSupplier availableHeap, Land land, AtomicInteger closed) {
		return service(store, workers, availableHeap, flat(land), closed);
	}

	public static FluvialPreparationService service(HydrologyArtifactStore store, int workers, LongSupplier availableHeap, Surface surface, AtomicInteger closed) {
		return new FluvialPreparationService(store, workers, availableHeap,
			(preset, noises, seed) -> new FixtureContext(preset, noises, seed, surface, closed));
	}

	private static final class FixtureContext extends GeneratorContext {
		private final TileGenerator original;
		private final WorldFilters fixtureFilters;
		private final AtomicInteger closed;
		private Runnable closing = () -> {};

		FixtureContext(Preset preset, HolderGetter<Noise> noises, long seed, Surface surface, AtomicInteger closed) {
			this(preset, noises, seed, surface, closed, null);
		}

		FixtureContext(Preset preset, HolderGetter<Noise> noises, long seed, Surface surface, AtomicInteger closed, @Nullable FluvialOverlay overlay) {
			super(preset, noises, (int) seed, 3, 0, 2, null, overlay);
			Objects.requireNonNull(surface);
			this.closed = Objects.requireNonNull(closed);
			this.original = this.generator;
			Heightmap template = this.original.getHeightmap();
			var heightmap = new Heightmap((cell, xf, zf) -> {
				int x = (int) xf, z = (int) zf;
				cell.terrain = TerrainType.FLATS;
				boolean dry = surface.apply(x, z, cell, template.levels().water);
				cell.continentEdge = dry ? 1.0F : 0.0F;
				cell.continentCellX = cell.continentCellZ = 0;
				cell.continentX = cell.continentZ = 0;
			}, (cell, x, z) -> {}, template.continent(), template.climate(), template.levels(), template.controlPoints(),
				1.0F, template.beachNoise(), template.fakeWaterBiomeResolver());
			this.fixtureFilters = new WorldFilters(this);
			this.generator = new TileGenerator(heightmap, this.fixtureFilters, 3, 0, 2, overlay);
			if (overlay != null) {
				this.cache = new TileCache(3, false, this.generator);
				this.lookup = new WorldLookup(this);
			}
		}

		@Override
		public void close() {
			this.closing.run();
			// The two generators share one continent; the original closes it, and each filter set is released once.
			this.generator = this.original;
			try {
				super.close();
			} finally {
				try {
					this.fixtureFilters.close();
				} finally {
					this.closed.incrementAndGet();
				}
			}
		}
	}
}
