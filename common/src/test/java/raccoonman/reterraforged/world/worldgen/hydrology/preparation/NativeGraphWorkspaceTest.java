package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeEvolutionFixture;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMaterialAdmissionTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@NativeEvolutionFixture
class NativeGraphWorkspaceTest {
	private static HydrologyInput materialInput() {
		int n = 9 * 9;
		var base = new float[n];
		var driver = new float[n];
		var kinds = new byte[n];
		var owned = new byte[n];
		Arrays.fill(driver, 1f);
		base[40] = 1f;
		kinds[40] = HydrologyInput.LAND;
		owned[40] = 1;
		kinds[0] = HydrologyInput.UNOWNED_LAND;
		var p = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").set("strength", "0")
			.set("upliftFactor", "0.5").set("upliftSteps", "1").set("captureBudget", "0")
			.set("diffusion", "0").set("sediment", "false").set("alluviumMax", "0").build();
		return new HydrologyInput(0, 0, 8, 9, 9, 0, base, kinds, owned, driver, driver, p,
			new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
	}

	@Test
	void fullOrdinaryFrameDefersOnlyHalfTheCappedProofBudget() throws FluvialPreparationRefusedException {
		// Use the seed 42 frame for the proof budget. The packing masks can stay on the small fixture.
		var lattice = new PreparationLattice(-2496, -5376, 12, 3297, 2913, true);
		long columns = NativeAdaptivePreparation.censusColumns(lattice);
		assertEquals(1_382_179_585L, columns);
		long cap = 48L << 20;
		long below = cap / 228;
		assertEquals(below * 228, NativeAdaptiveDrainage.proofBudget(below));
		assertEquals(cap, NativeAdaptiveDrainage.proofBudget(below + 1));
		assertEquals(cap, NativeAdaptiveDrainage.proofBudget(columns));
		var working = new NativeAdaptivePreparation.EpochProjection(materialInput(), columns);
		assertEquals((24L << 20) + 500, working.deferredBytes(300, 500, true));
		assertEquals((24L << 20) + 500, working.deferredBytes(300, 500, false));
	}

	@ParameterizedTest
	@CsvSource({"300,500,300,false", "500,300,300,true", "500,0,0,true"})
	void ordinaryHandbackCreditsPackingAndOpenRollbackWithoutRepeatingWideCredits(
		long tiles, long rills, long terminalOverlap, boolean belt) {
		var input = materialInput();
		int n = input.nodeKind.length;
		var p = input.erosion;
		var source = new AdaptiveDrainage.Source() {
			@Override public AdaptiveDrainage.Coverage coverage(AdaptiveDrainage.Bounds b) {
				return new AdaptiveDrainage.Coverage(0, b.area(), 0, 0);
			}
			@Override public AdaptiveDrainage.Site exactSample(int x, int z) {
				return new AdaptiveDrainage.Site(x, z, new AdaptiveDrainage.Sample(0, 0), AdaptiveDrainage.Kind.SEA,
					Round6Contracts.Terminal.SEA, 0);
			}
			@Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf a, AdaptiveDrainage.Leaf b) { return null; }
		};
		var bounds = new AdaptiveDrainage.Bounds(0, 0, 65, 65);
		var working = new NativeAdaptivePreparation.EpochProjection(input, bounds.area());
		var wide = new NativeAdaptivePreparation.EpochProjection(input, 1L << 31);
		var calls = new java.util.ArrayList<Long>();
		var before = new AtomicLong();
		var increments = new java.util.ArrayList<Long>();
		var materials = new java.util.ArrayList<Long>();
		var graph = NativeAdaptivePreparation.graphWorkspace((total, resident, material, allocation, deferred, increment, indexCost) -> {
			if (allocation == AdaptiveDrainage.Allocation.RESUME) {
				calls.add(material - before.get());
				increments.add(increment);
				materials.add(material);
				long proofs = 65L * 65 * 228 / 2;
				assertEquals(proofs + (!belt && calls.size() == 3 + 2 * p.steps ? terminalOverlap : rills), deferred);
			} else {
				assertEquals(before.get(), material);
				assertEquals(0, deferred);
			}
		}, tiles, 0, () -> 0, working::residentMaterial, validating -> working.deferredBytes(tiles, rills, validating));
		AdaptiveDrainage.StagedAdmission record = (total, resident, material, allocation, increment, indexCost) -> {
			assertEquals(0, wide.residentMaterial());
			assertEquals(0, wide.deferredBytes(300, 500, false));
			before.set(material);
			graph.admitStage(total, resident, material, allocation, increment, indexCost);
		};
		var domain = new AdaptiveDrainage.Domain(bounds, new AdaptiveDrainage.Profile(256, 64, 8), source, 8, record);
		var adaptive = new AdaptiveEpochInput("handback", domain, (state, topology) -> {
			working.bind(state, topology);
			wide.bind(state, topology);
			return leaf -> leaf.site().base();
		}, null, 16);
		if (belt) AdaptiveMaterialAdmissionTest.solveThroughBelt(input.withAdaptiveEpoch(adaptive), 0);
		else HydrologySolver.solveForPreparation(input.withAdaptiveEpoch(adaptive));
		assertEquals(3 + 2 * p.steps, calls.size());
		assertEquals(6L * n, calls.getLast());
		assertEquals(belt ? 86_912L - 3_296 : Long.MAX_VALUE, increments.getLast(), "a dry belt only needs remaining stack growth");
		assertEquals(5L * n, calls.get(0)); // Four packing masks and rock.
		assertEquals(5L * n, calls.get(1));
		assertEquals(6L * n, calls.get(2)); // The first bind also exposes bandBase.
		long stack = 86_912L - 3_296; // pre-guarantee maximum less the live directory and two pages
		long masks = 5L * 48;
		long pit = 128L + 368 + 2 * 262_176;
		// The lake and planation buffers share five bytes per node. Uplift has one
		// touched mask and a single datum. Only solveForPreparation expands the cliff.
		long loop = (9L + 8 + 5 + Float.BYTES + 1 + Float.BYTES) * n;
		long routing = (20L + (belt ? 0 : Float.BYTES)) * n + 3_296;
		// The first uplift saves z and one bit per node of the touched mask for the entire run, z0 follows from the
		// original terrain. No incision, lakes or sediment means that the lastDrop and lake id backups hold two empty
		// bitmap words each and that there are no rollback pages.
		long words = Math.ceilDiv(n, Long.SIZE);
		long rollback = (long) n * Float.BYTES + 2 * 2 * Long.BYTES + words * Long.BYTES;
		long planation = 1024L * (Integer.BYTES + 2 * Float.BYTES);
		// Passage and collapse each have committed and pending masks. Transition has one mask.
		long retreat = 5L * StoredFormFiles.arrayBytes(Long.BYTES * Math.ceilDiv(n, 64));
		long expected = 6L * n + loop + routing + rollback + planation + retreat;
		for (int epoch = 1; epoch <= p.steps; epoch++) {
			int i = 3 + (epoch - 1) * 2;
			assertEquals(6L * n, calls.get(i), "only masks are added by native admission");
			assertEquals(expected, materials.get(i), "absolute validation credit " + epoch);
			boolean finalPit = !belt && epoch == p.steps;
			assertEquals(stack + (finalPit ? pit : 368 + masks), increments.get(i), "validation " + epoch);
			if (epoch < p.steps) {
				assertEquals(Long.MAX_VALUE, increments.get(i + 1), "next proposal " + epoch);
				assertEquals(expected, materials.get(i + 1), "absolute proposal credit " + (epoch + 1));
			}
		}
	}

	@Test
	void wideProviderCarriesTheIndexGrantWithoutEnablingCoarseDeferral() {
		var charged = new AtomicLong();
		AdaptiveDrainage.StagedAdmission admission = (total, resident, material, allocation, increment, index) -> {
			assertEquals(Long.MAX_VALUE, increment);
			assertEquals(600, total);
			charged.set(index.reserved());
		};
		var graph = (AdaptiveDrainage.StagedAdmission) NativeAdaptiveDrainage.withProvider(admission, 200, false);
		assertEquals(false, graph.stageCoarse());
		graph.admitStage(400, 0, 0, AdaptiveDrainage.Allocation.RESUME, Long.MAX_VALUE, new AdaptiveDrainage.IndexCost(300, 0));
		assertEquals(300, charged.get());
	}

	@Test
	void graphDropsClosedTileViewsButPaysForTheirReturn() {
		var runoff = new AtomicLong();
		var incremental = new AtomicLong();
		var graph = NativeAdaptivePreparation.graphWorkspace((total, resident, material, allocation, deferred, increment, indexCost) -> {
			assertEquals(71L, material);
			incremental.set(total - resident);
			if (incremental.get() > 500L) throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.NODE_LIMIT, "fixture capacity");
		}, 300L, 40L, runoff::get, () -> 0L, validating -> 0L);

		graph.admit(1000, 160, 71, false);
		assertEquals(500L, incremental.get());
		runoff.set(100L);
		graph.admit(1000, 160, 71, false);
		assertEquals(400L, incremental.get());
		assertThrows(AdaptiveDrainage.Refusal.class, () -> graph.admit(1000, 160, 71, true));
		assertEquals(700L, incremental.get());
	}
}
