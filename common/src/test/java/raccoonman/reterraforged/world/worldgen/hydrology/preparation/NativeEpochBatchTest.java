package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSurfaceBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveWorkingSurface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeEvolutionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WorkingSurfaceFixture;

@NativeEvolutionFixture
class NativeEpochBatchTest {
	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void exactEpochBatchMatchesUncachedReferenceChargesCertifiedColumnsAndPreservesFixedZero() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 16 && Math.abs(z) <= 16;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var prep = CanonicalWorldFixture.preparation(preset, 42, () -> 512L << 20, land, new AtomicInteger());
		var descriptor = assertInstanceOf(LandmassPreparation.Resolved.class, prep.resolve(BlockPos.ZERO, work)).descriptor();
		var world = CanonicalWorldFixture.context(preset, 42, land, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 1, null, null);
			     var workers = new RowParallel(16)) {
				var fixture = new WorkingSurfaceFixture(25, 2, -24, -24);
				for (int i = 0; i < fixture.state.lattice.size; i++) if (fixture.state.active(i)) fixture.state.z[i] += 0.00390625f;
				var view = fixture.view(1.0);
				var lattice = new PreparationLattice(-24, -24, 2, 25, 25, true);
				var limits = new NativeAdaptiveDrainage.Limits(new AdaptiveDrainage.Profile(128, 32, 4), 4096, 4096, 128);
				NativeAdaptiveDrainage.WorkingSurface[] selected = {projection(view, false)};
				var input = NativeAdaptiveDrainage.create(fixture.input, lattice, terrain, limits,
					(x, z, column) -> x == -12 && z == 0 ? new NativeAdaptiveDrainage.Outlet(Terminal.AUTHORIZED_PARTITION, 7, (float) column.base()) : null,
					(state, topology) -> selected[0], null, null, NativeAdaptiveDrainage.estimatedBytes(lattice, limits), ignored -> {});
				var source = (NativeAdaptiveDrainage) input.domain().source();
				Leaf a = leaf(source, 0, 0, 4), b = leaf(source, 4, 0, 4), c = leaf(source, 4, -4, 4);
				Leaf[] from = {a, b}, to = {b, a}, query = {a, b, c};
				Crossing[] base = {source.crossing(a, b), source.crossing(b, a)};
				var reference = input.surface().bind(null, null);
				Crossing[] expected = {reference.crossing(a, b, base[0]), reference.crossing(b, a, base[1])};
				Sample[] expectedSamples = {reference.sample(a), reference.sample(b), reference.sample(c)};
				selected[0] = projection(view, true);
				var scalar = input.surface().bind(null, null);
				for (int i = 0; i < from.length; i++) assertEquals(expected[i], scalar.crossing(from[i], to[i], base[i]));
				for (int i = 0; i < query.length; i++) assertEquals(expectedSamples[i], scalar.sample(query[i]));
				var parallel = (AdaptiveSurfaceBatch) input.surface().bind(null, null);
				Crossing[] current = new Crossing[2];
				RuntimeException[] errors = new RuntimeException[3];
				parallel.crossings(workers, from, to, base, current, errors, from.length);
				for (int i = 0; i < from.length; i++) {
					assertNull(errors[i]);
					assertEquals(expected[i], current[i]);
				}
				Sample[] samples = new Sample[3];
				parallel.samples(workers, query, samples, errors, query.length);
				for (int i = 0; i < query.length; i++) {
					assertNull(errors[i]);
					assertEquals(expectedSamples[i], samples[i]);
				}
				var counted = NativeAdaptiveDrainage.proofCounts(parallel);
				assertEquals(NativeAdaptiveDrainage.proofCounts(scalar).exactColumns(), counted.exactColumns());
				assertEquals(1, counted.intervalProofs());
				assertEquals(1, counted.stagedFloods());
				assertEquals(1, counted.rootSamples());
				assertEquals(29, counted.exactColumns()); // 12 boundary + 16 changed + 1 root.
				assertEquals(48, counted.exactColumns() + counted.certifiedColumnsSkipped());

				selected[0] = new NativeAdaptiveDrainage.WorkingSurface() {
					@Override public Sample sample(int x, int z, float raw, double runoff) { return new Sample(-0f, runoff); }
					@Override public float baselineElevation(float raw) { return -0f; }
					@Override public boolean changes(Bounds box) { return false; }
					@Override public float terminalElevation(int x, int z, Terminal terminal, float raw) { return +0f; }
				};
				Leaf owned = leaf(source, -11, 0, 1), guard = leaf(source, -12, 0, 1);
				assertEquals(Terminal.AUTHORIZED_PARTITION, guard.site().terminal());
				var fixed = input.surface().bind(null, null);
				assertEquals(Float.floatToRawIntBits(+0f), Float.floatToRawIntBits(fixed.terminal(guard).elevation()));
				var pass = fixed.crossing(owned, guard, source.crossing(owned, guard));
				assertEquals(Float.floatToRawIntBits(-0f), Float.floatToRawIntBits(pass.elevation()));
			}
		} finally {
			world.close();
		}
	}

	private static NativeAdaptiveDrainage.WorkingSurface projection(AdaptiveWorkingSurface view, boolean nativeView) {
		return new NativeAdaptiveDrainage.WorkingSurface() {
			@Override public AdaptiveWorkingSurface nativeProjection() { return nativeView ? view : null; }
			@Override public Sample sample(int x, int z, float h, double rain) { return view.sample(x, z, h, rain); }
			@Override public boolean changes(Bounds box) { return view.changes(box); }
			@Override public float baselineElevation(float raw) { return view.baselineElevation(raw); }
		};
	}

	private static Leaf leaf(NativeAdaptiveDrainage source, int x, int z, int side) {
		var box = new Bounds(x, z, x + side, z + side);
		var cover = source.coverage(box);
		var site = source.leafSite(box, cover);
		assertNotNull(site);
		return new Leaf(box, side, cover, site);
	}
}
