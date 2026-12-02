package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;

/** Small defined lattice exercising the same preflight arithmetic as a real preparation. */
public final class K9HeapAdmissionFixture {
	private static final List<PreparationDomains.Domain> DOMAINS = List.of(
		new PreparationDomains.Domain("k9-heap-fixture", 0, 0, 256, new HydrologyBounds(0, 0, 4608, 4608), new long[0]));
	private static final List<PreparationLattice> LATTICES = List.of(new PreparationLattice(0, 0, 8, 577, 577, true));

	private K9HeapAdmissionFixture() {
	}

	public static long requiredBytes() {
		return FluvialPreparationService.requiredHeap(LATTICES.getFirst().nodes());
	}

	public static void check(long availableBytes) throws FluvialPreparationRefusedException {
		FluvialPreparationService.preflight(DOMAINS, LATTICES, FluvialQuality.DRAFT, availableBytes);
	}

	public static FluvialPreparationRefusedException refusal() {
		try {
			check(0);
		} catch (FluvialPreparationRefusedException refusal) {
			return refusal;
		}
		throw new AssertionError("The fixture requires memory");
	}
}
