package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;

/** Typed read refusals for the store, repository and world-loader tests. */
public final class StoreMemoryFaults {
	private StoreMemoryFaults() {}

	public static LandmassStore.MemoryRefusedException refused() {
		return new LandmassStore.MemoryRefusedException("ab".repeat(16), 4096L, 4095L);
	}

	public static LandmassStore.NotEnoughMemoryException checked() {
		return new LandmassStore.NotEnoughMemoryException(refused());
	}

	public static HeapReservations.Shortage shortage() {
		var account = HeapReservations.shared();
		return account.refusal(0L, 4096L, 0L, account.snapshot());
	}

	public static IOException wrapped(Throwable cause) {
		return new IOException("read failed", new IllegalStateException("decoder failed", cause));
	}
}
