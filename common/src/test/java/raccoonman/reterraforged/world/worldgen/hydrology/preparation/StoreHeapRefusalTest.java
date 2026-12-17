package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreMemoryFaults;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;

public class StoreHeapRefusalTest {
	public static FluvialPreparationRefusedException forecastOnly() {
		return FluvialPreparationRefusedException.memoryForecast(6L << 30, 4L << 30, true);
	}

	public static List<Throwable> unmeasuredRefusals() {
		return List.of(new LandmassPreparation.HeapRefusal("test", "", new LandmassPreparation.Budget(100), 4096, 4095, true),
			forecastOnly(),
			new FluvialOverlayUnavailableException(FluvialOverlayUnavailableException.Reason.NOT_ENOUGH_MEMORY, "preview"),
			new OutOfMemoryError("test"));
	}

	@Test
	void openingRecognizesPrivateSolverRefusalsWithoutParsingMessages() throws Exception {
		var privateRefusal = new LandmassPreparation.HeapRefusal("test", "", new LandmassPreparation.Budget(100), 4096, 4095, true);
		for (Throwable memory : List.of(privateRefusal, StoreMemoryFaults.shortage(), StoreMemoryFaults.refused(),
				StoreMemoryFaults.checked(), LandmassUnavailableException.memory("test", 4096L, null), new OutOfMemoryError("test"))) {
			for (Throwable observed : List.of(memory, StoreMemoryFaults.wrapped(memory))) {
				var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.checkOpenMemory(observed));
				assertEquals(FluvialOverlayUnavailableException.Reason.NOT_ENOUGH_MEMORY, failure.reason());
				assertSame(observed, failure.getCause());
			}
		}
		LandmassStore.checkOpenMemory(new IllegalStateException("OutOfMemoryError: HeapRefusal"));
	}
}
