package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.Serializable;
import java.util.List;

import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;

/** One editor admission. All options use the same physical heap and outstanding reservations. */
public record EditorMemory(Heap heap, Option selected, List<Option> alternatives) implements Serializable {
	public EditorMemory {
		alternatives = List.copyOf(alternatives);
	}

	/** Pending excludes allocations already counted in usedBytes. The fixed limit is separate from the live margin. */
	public record Heap(long maxHeapBytes, long usedBytes, long pendingBytes, long fixedLimitBytes,
			boolean collectionRequested, boolean collectionCompleted) implements Serializable {
		public long availableBytes(boolean quick) {
			return Math.max(0, allowance(quick));
		}

		private long allowance(boolean quick) {
			long live = maxHeapBytes - usedBytes - origin(quick).headroom(maxHeapBytes);
			return Math.min(fixedLimitBytes, live) - pendingBytes;
		}

		HeapReservations.Forecast forecast(long required, boolean quick) {
			return new HeapReservations.Forecast(required, allowance(quick), maxHeapBytes, usedBytes, collectionRequested);
		}

		Option option(FluvialQuality quality, boolean quick, long required) {
			long minimum = required < 0 ? -1 : forecast(required, quick).minimumHeap(origin(quick));
			return new Option(quality, quick, required, availableBytes(quick), minimum);
		}

		/** A later refused allocation may have a live projection, or just a smaller fixed allowance. */
		Heap atRefusal(LandmassPreparation.MemoryRequirement failure, boolean quick) {
			var projection = failure.shortage() == null ? null : failure.shortage().projection;
			if (projection == null) {
				long limit = Math.min(fixedLimitBytes, failure.availableBytes());
				return new Heap(maxHeapBytes, usedBytes, pendingBytes, limit, collectionRequested, collectionCompleted);
			}
			long reserve = origin(quick).headroom(projection.maxHeap());
			long pending = projection.maxHeap() - projection.used() - reserve - projection.available();
			return new Heap(projection.maxHeap(), projection.used(), pending, fixedLimitBytes, collectionRequested, collectionCompleted);
		}

		private static Origin origin(boolean quick) {
			return quick ? Origin.OTHER : Origin.EDITOR;
		}
	}

	/** Required bytes are the LATTICE admission cost, not the total JVM heap. A plan that cannot be
	 * constructed has no byte estimate (-1) and must never be offered as fitting. */
	public record Option(FluvialQuality quality, boolean quick, long requiredBytes, long availableBytes,
			long minimumHeapBytes) implements Serializable {
		public boolean fits() { return requiredBytes >= 0 && requiredBytes <= availableBytes; }
		public long displayedHeapMiB() {
			return minimumHeapBytes < 0 ? -1 : FluvialPreparationRefusedException.displayedHeapMiB(minimumHeapBytes);
		}
	}

	/**
	 * Whether the selected plan exceeds the configured heap less its reserve, so it would not fit even with nothing else in use. A
	 * later admission measures usage again but can never accept it, as the reservations refuse the same bound.
	 */
	public boolean selectedNeverFits() {
		long required = this.selected.requiredBytes;
		return required >= 0 && required > this.heap.maxHeapBytes - Heap.origin(this.selected.quick).headroom(this.heap.maxHeapBytes);
	}

	/** The existing single-quality hint cannot express a change of solver. */
	public @Nullable FluvialQuality recommendedQuality() {
		for (var option : alternatives) {
			if (option.quick == selected.quick && option.quality.ordinal() < selected.quality.ordinal() && option.fits()) {
				return option.quality;
			}
		}
		return null;
	}
}
