package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationSurvey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class NativeFiniteEvidenceTest {
	@Test
	void realValleyRaysPreserveScalarOrderStopsAndSectionExtents() throws ReflectiveOperationException {
		var form = overlappingValleys();
		var scalar = new Survey(null);
		var expected = compile(form, scalar);

		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var key = FilterFiniteProofTest.testKey(layout);
		var revision = key.surface().revision();
		double scale = Double.longBitsToDouble(revision.identity().terrain().scaleBits());
		int side = layout.blocks().size();
		var renders = new AtomicInteger();
		try (var lease = new ChangeSet.Lease(revision);
		     var evidence = new NativeFiniteEvidence(key, lease, null, NativeFiniteEvidenceTest::owned, bounds -> true,
				(tx, tz) -> {
					assertEquals(0, tx);
					assertEquals(0, tz);
					renders.incrementAndGet();
					float[] core = new float[side * side];
					Arrays.fill(core, (float) (96 / scale));
					return core;
				}, SolveControl.NONE, 2)) {
			var survey = new Survey(evidence);
			var actual = compile(form, survey);
			assertEquals(1, renders.get());
			assertEquals(scalar.visits, survey.visits);
			assertEquals(expected, actual);

			// The eastbound reach lies on z=8. Only x=10 has gaps inside the five-block band.
			assertEquals(List.of(new Visit(10, 9, true), new Visit(10, 10, true), new Visit(10, 11, true),
				new Visit(10, 12, false), new Visit(10, 7, true), new Visit(10, 6, true), new Visit(10, 5, false)),
				survey.visits.stream().filter(v -> v.x() == 10).toList());
			assertEquals(5, actual.size());
			for (var column : actual) {
				assertEquals(8, column.z());
				assertNotNull(column.section());
				assertEquals(column.x() == 10 ? 3.0 : 5.0, column.section().leftExtent());
				assertEquals(column.x() == 10 ? 2.0 : 5.0, column.section().rightExtent());
			}
		}
	}

	private static boolean owned(int x, int z) {
		return x != 10 || z != 12 && z != 5;
	}

	private record Visit(int x, int z, boolean finite) {}

	private static final class Survey implements PublicationSurvey {
		final List<Visit> visits = new ArrayList<>();
		final NativeFiniteEvidence evidence;
		String stage;

		Survey(NativeFiniteEvidence evidence) { this.evidence = evidence; }
		@Override public boolean reserve(long bytes) { return true; }
		@Override public void request(int x, int z) {}
		@Override public void prepare() {}
		@Override public void stage(String name) { stage = name; }
		@Override public double height(int x, int z) { return owned(x, z) ? 96 : Double.NaN; }

		@Override public boolean finiteHeight(int x, int z) {
			assertEquals("RESOLVE", stage);
			boolean finite = evidence == null ? PublicationSurvey.super.finiteHeight(x, z) : evidence.finiteHeight(x, z);
			visits.add(new Visit(x, z, finite));
			return finite;
		}
	}

	private static List<BlockFacts.Column> compile(StoredForm form, Survey survey) {
		var lattice = new Lattice(form.header.width, form.header.height, form.header.spacing);
		float[] heights = new float[lattice.size];
		byte[] land = new byte[lattice.size];
		Arrays.fill(heights, 96);
		Arrays.fill(land, (byte) 1);
		var state = new ErosionState(lattice, heights, land, heights, heights, form.header.seaLevel);
		var levels = new Round6Contracts.Quantizer() {
			@Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
			@Override public int waterTopY(double water) { return (int) Math.floor(water); }
		};
		return BlockCompositionAssembly.compile(form, state, survey, levels, SolveControl.NONE).facts().columns();
	}

	private static StoredForm overlappingValleys() throws ReflectiveOperationException {
		// The v2 fixture owns the package-private membership index types. Only borrow the input.
		var fixture = Class.forName(StoredForm.class.getPackageName() + ".PublicationPointLeaseTest");
		var factory = fixture.getDeclaredMethod("overlappingValleys");
		factory.setAccessible(true);
		return (StoredForm) factory.invoke(null);
	}
}
