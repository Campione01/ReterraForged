package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

/** Owns one live solve's reservation from READY until the store takes it or the computation exits. */
public final class CommitGrant implements AutoCloseable {
	private HeapReservations.@Nullable Reservation held;
	private long product, geometryHeld;

	void take(HeapReservations.Reservation reservation, LandmassPreparation.Computed computed) {
		this.product = Math.addExact(RemainingWorkspace.productBytes(computed), computed.memberBytes());
		this.geometryHeld = Math.addExact(this.product, RemainingWorkspace.preparationBytes(computed));
		reservation.endSampling();
		this.held = reservation;
	}

	/** Closing the solver's readers may have returned part of the grant since READY. */
	public boolean coversGeometry(long bytes) {
		return this.held != null && bytes <= this.held.bytes() - this.geometryHeld;
	}

	/** Transfer the grant to the writer. If an extension fails, release it before ordinary readback admission. */
	public LandmassPreparation.Readback readback(HeapReservations account, long scratch, LongSupplier freeHeap,
			AdmissionCollector admission, Runnable releaseCaches, BooleanSupplier cancelled, Supplier<MemoryWaiter> waiter) {
		if (this.held != null) {
			LatticeSampler.checkCancelled(cancelled);
			if (this.held.tryCommit(this.product, scratch, freeHeap)) {
				var result = new LandmassPreparation.Readback(account, this.held, scratch, freeHeap, admission, releaseCaches);
				this.held = null;
				return result;
			}
			close();
		}
		return LandmassPreparation.reserveReadback(account, scratch, freeHeap, admission, releaseCaches, cancelled, waiter);
	}

	@Override public void close() {
		if (this.held != null) {
			this.held.close();
			this.held = null;
		}
	}
}
