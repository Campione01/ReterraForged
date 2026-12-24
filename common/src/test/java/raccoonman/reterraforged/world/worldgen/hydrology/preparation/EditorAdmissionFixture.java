package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;

/** For editor tests outside this package: a service with a fixed heap and full-mode peaks, and refusals built from one admission. */
public final class EditorAdmissionFixture {
	private EditorAdmissionFixture() {}

	/** The service measures {@code freeHeap} out of {@code maxHeap}; a collection runs {@code collection}; a full plan peaks at {@code fullPeak}. */
	public static void limit(FluvialPreparationService service, long maxHeap, LongSupplier freeHeap, Runnable collection,
			ToLongFunction<FluvialQuality> fullPeak) {
		service.forecastForTest(new HeapReservations(new AdmissionCollector(System::nanoTime, collection), System::nanoTime, maxHeap, freeHeap),
			input -> new FullModeMemoryForecast.Peak(fullPeak.applyAsLong(((LandmassPreparation.Named) input.quality()).quality()), 0L));
		service.computeForTest((plan, ordinal) -> {
			throw new AssertionError("Start must stop at the memory admission");
		});
	}

	/** The reserve Quick Hydrology keeps out of this heap. */
	public static long quickReserve(long maxHeap) {
		return FluvialPreparationRequest.Origin.OTHER.headroom(maxHeap);
	}

	public static FluvialPreparationRefusedException refusal(EditorMemory report) {
		return FluvialPreparationRefusedException.editorRefusal(report);
	}
}
