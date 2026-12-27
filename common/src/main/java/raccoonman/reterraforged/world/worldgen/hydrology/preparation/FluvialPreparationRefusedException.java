package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;

/** A preparation refusal that callers can explain without parsing its diagnostic message. */
public final class FluvialPreparationRefusedException extends IOException {
	private static final long serialVersionUID = 1L;

	public enum Kind {
		MODE_OFF,
		NO_LAND_NEAR_SPAWN,
		NO_COASTAL_BASIN,
		LAND_EXCLUDED,
		NOT_ENOUGH_MEMORY,
		UNSUPPORTED_TERRAIN_TYPES,
		TOO_MANY_RIVER_MAPS,
		OCEAN_GUARD_BAND_UNPROVED,
		ISLAND_NOT_ENCLOSED,
		SPAWN_NOT_ON_LAND,
		SPAWN_NOT_ON_ISLAND,
		FULL_MODE_TOO_LARGE,
		ADAPTIVE_SUPPORT_UNCERTIFIED
	}

	public enum Scope { WORLD, MACHINE_OR_SESSION }

	public record Memory(FluvialQuality requestedQuality, long requiredMiB, long availableMiB,
		@Nullable FluvialQuality recommendedQuality) implements java.io.Serializable {
	}

	public record GuardBand(int x, int z, int spacing) {
	}

	public record Border(int x, int z) implements java.io.Serializable {
	}

	public record SpawnIsland(int anchorX, int anchorZ) implements java.io.Serializable {
	}

	/** Total heap allocations, distinct from a solver refusal's free-space comparison. */
	public record Forecast(long requiredMiB, long maximumMiB, boolean lowerBound) implements java.io.Serializable {}

	private final @Nullable Forecast forecast;
	private final @Nullable EditorMemory editorMemory;
	private final Kind kind;
	private final @Nullable Memory memory;
	private final int excludedNodes;
	private final @Nullable String coreReason;
	private final @Nullable Border border;
	private final @Nullable SpawnIsland spawnIsland;
	private final @Nullable LandmassPreparation.Refused canonicalRefusal;

	FluvialPreparationRefusedException(Kind kind, String message) {
		this(kind, message, null, 0, null);
	}

	private FluvialPreparationRefusedException(Kind kind, String message, @Nullable Memory memory, int excludedNodes,
		@Nullable String coreReason) {
		this(kind, message, memory, excludedNodes, coreReason, null, null);
	}

	private FluvialPreparationRefusedException(Kind kind, String message, @Nullable Memory memory, int excludedNodes,
		@Nullable String coreReason, @Nullable Border border, @Nullable SpawnIsland spawnIsland) {
		this(kind, message, memory, excludedNodes, coreReason, border, spawnIsland, null);
	}

	private FluvialPreparationRefusedException(Kind kind, String message, @Nullable Memory memory, int excludedNodes,
		@Nullable String coreReason, @Nullable Border border, @Nullable SpawnIsland spawnIsland, @Nullable LandmassPreparation.Refused canonicalRefusal) {
		this(kind, message, memory, excludedNodes, coreReason, border, spawnIsland, canonicalRefusal, null);
	}

	private FluvialPreparationRefusedException(Kind kind, String message, @Nullable Memory memory, int excludedNodes,
		@Nullable String coreReason, @Nullable Border border, @Nullable SpawnIsland spawnIsland,
		@Nullable LandmassPreparation.Refused canonicalRefusal, @Nullable Forecast forecast) {
		this(kind, message, memory, excludedNodes, coreReason, border, spawnIsland, canonicalRefusal, forecast, null);
	}

	private FluvialPreparationRefusedException(Kind kind, String message, @Nullable Memory memory, int excludedNodes,
		@Nullable String coreReason, @Nullable Border border, @Nullable SpawnIsland spawnIsland,
		@Nullable LandmassPreparation.Refused canonicalRefusal, @Nullable Forecast forecast, @Nullable EditorMemory editorMemory) {
		super(message);
		this.editorMemory = editorMemory;
		this.forecast = forecast;
		this.kind = kind;
		this.memory = memory;
		this.excludedNodes = excludedNodes;
		this.coreReason = coreReason;
		this.border = border;
		this.spawnIsland = spawnIsland;
		this.canonicalRefusal = canonicalRefusal;
	}

	public static FluvialPreparationRefusedException previewMemory(Throwable failure) {
		var refusal = new FluvialPreparationRefusedException(Kind.NOT_ENOUGH_MEMORY,
			"Not enough memory to verify the cached REALISTIC landscape");
		refusal.initCause(failure);
		return refusal;
	}

	/** Total heap allocation, including existing use and headroom, rounded up only for display. */
	static long displayedHeapMiB(long minimumHeapBytes) {
		return Math.ceilDiv(minimumHeapBytes, 512L << 20) * 512;
	}

	static FluvialPreparationRefusedException memoryForecast(long minimumHeapBytes, long maxHeapBytes, boolean lowerBound) {
		var allocation = new Forecast(displayedHeapMiB(minimumHeapBytes), maxHeapBytes >> 20, lowerBound);
		return new FluvialPreparationRefusedException(Kind.NOT_ENOUGH_MEMORY,
			"Full-mode forecast needs at least " + allocation.requiredMiB() + " MiB of heap, configured " + allocation.maximumMiB() + " MiB",
			null, 0, null, null, null, null, allocation);
	}

	static FluvialPreparationRefusedException editorRefusal(EditorMemory report) {
		return editorRefusal(report, null);
	}

	static FluvialPreparationRefusedException editorRefusal(EditorMemory report, @Nullable LandmassPreparation.Refused failure) {
		var choice = report.selected();
		var allocation = new Forecast(choice.displayedHeapMiB(), report.heap().maxHeapBytes() >> 20, false);
		var detail = new Memory(choice.quality(), Math.ceilDiv(choice.requiredBytes(), 1L << 20),
			choice.availableBytes() >> 20, report.recommendedQuality());
		return new FluvialPreparationRefusedException(Kind.NOT_ENOUGH_MEMORY,
			(choice.quick() ? "Quick" : "Full") + " hydrology needs at least " + allocation.requiredMiB()
				+ " MiB of heap, configured " + allocation.maximumMiB() + " MiB",
			detail, 0, null, null, null, failure, allocation, report);
	}

	/** Includes both solver choices when the editor reached lattice admission. */
	public @Nullable EditorMemory editorMemory() { return this.editorMemory; }

	public @Nullable Forecast forecast() { return this.forecast; }
	public Kind kind() { return this.kind; }
	/** A machine/session refusal is not a durable fact about the world and must not be stored. */
	public Scope scope() {
		if (this.canonicalRefusal != null) return this.canonicalRefusal.scope();
		return switch (this.kind) {
			case NOT_ENOUGH_MEMORY, UNSUPPORTED_TERRAIN_TYPES, FULL_MODE_TOO_LARGE,
				ADAPTIVE_SUPPORT_UNCERTIFIED -> Scope.MACHINE_OR_SESSION;
			default -> Scope.WORLD;
		};
	}
	public @Nullable Memory memory() { return this.memory; }
	public int excludedNodes() { return this.excludedNodes; }
	public @Nullable String coreReason() { return this.coreReason; }
	public @Nullable Border border() { return this.border; }
	public @Nullable SpawnIsland spawnIsland() { return this.spawnIsland; }
	/** Exact canonical kind, scope and structured details behind the editor's existing display projection. */
	public @Nullable LandmassPreparation.Refused canonicalRefusal() { return this.canonicalRefusal; }
	public @Nullable GuardBand guardBand() {
		if (this.canonicalRefusal != null && this.canonicalRefusal.preparation() != null) return this.canonicalRefusal.preparation().guardBand();
		if (this.getCause() instanceof IslandDomainResolver.OceanGuardBandException cause) {
			return new GuardBand(cause.x(), cause.z(), cause.spacing());
		}
		return null;
	}

	/** Returns the first refusal in the cause chain, or null for a different failure. */
	public static @Nullable FluvialPreparationRefusedException find(@Nullable Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof FluvialPreparationRefusedException refusal) return refusal;
		}
		return null;
	}

	static FluvialPreparationRefusedException fullModeTooLarge() {
		return new FluvialPreparationRefusedException(Kind.FULL_MODE_TOO_LARGE,
			"This continent is too large for full mode. Switch to Quick Hydrology or reduce Continent Scale.");
	}

	static FluvialPreparationRefusedException noCoastalBasin(String coreReason) {
		return new FluvialPreparationRefusedException(Kind.NO_COASTAL_BASIN,
			"REALISTIC needs a coastline: no complete river basin reaches the sea inside the spawn lattice. " + coreReason,
			null, 0, coreReason);
	}

	static FluvialPreparationRefusedException landExcluded(int excludedNodes) {
		return new FluvialPreparationRefusedException(Kind.LAND_EXCLUDED,
			"Enclosed REALISTIC island excluded " + excludedNodes + " LAND nodes", null, excludedNodes, null);
	}

	static FluvialPreparationRefusedException oceanGuardBandUnproved(IslandDomainResolver.OceanGuardBandException cause) {
		var refusal = new FluvialPreparationRefusedException(Kind.OCEAN_GUARD_BAND_UNPROVED, cause.getMessage());
		refusal.initCause(cause);
		return refusal;
	}

	static FluvialPreparationRefusedException islandNotEnclosed(int x, int z) {
		return new FluvialPreparationRefusedException(Kind.ISLAND_NOT_ENCLOSED,
			"Enclosed REALISTIC island has LAND on the lattice border at " + x + ", " + z,
			null, 0, null, new Border(x, z), null);
	}

	static FluvialPreparationRefusedException spawnNotOnLand() {
		return new FluvialPreparationRefusedException(Kind.SPAWN_NOT_ON_LAND, "The selected spawn point is in the water: pick a point on an island.");
	}

	static FluvialPreparationRefusedException spawnNotOnIsland(int anchorX, int anchorZ) {
		return new FluvialPreparationRefusedException(Kind.SPAWN_NOT_ON_ISLAND,
			"The selected spawn point is not on the island REALISTIC found (near " + anchorX + ", " + anchorZ
				+ "): the land under it is too small or separate. Pick a point on that island.",
			null, 0, null, null, new SpawnIsland(anchorX, anchorZ));
	}

	static FluvialPreparationRefusedException notEnoughMemory(FluvialQuality requested, long requiredMiB, long availableMiB,
		@Nullable FluvialQuality recommended) {
		return new FluvialPreparationRefusedException(Kind.NOT_ENOUGH_MEMORY,
			"Not enough heap for " + requested + " (needs " + requiredMiB + " MiB, " + availableMiB + " MiB available). " +
			(recommended == null ? "No lower quality fits; increase the available JVM heap." : "Choose " + recommended + "."),
			new Memory(requested, requiredMiB, availableMiB, recommended), 0, null);
	}

	static FluvialPreparationRefusedException canonical(LandmassPreparation.Refused failure, FluvialQuality requested, int x, int z) {
		var original = failure.preparation();
		if (original != null) {
			return new FluvialPreparationRefusedException(original.kind(), failure.message(), original.memory(), original.excludedNodes(),
				original.coreReason(), original.border(), original.spawnIsland(), failure);
		}
		if (failure.kind() == LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY) {
			var memory = failure.memory();
			if (memory.shortage() != null && memory.shortage().binding != null) {
				var reading = memory.shortage().binding;
				return memoryForecast(reading.minimumHeap(FluvialPreparationRequest.Origin.EDITOR), reading.maxHeap(), true);
			}
			return new FluvialPreparationRefusedException(Kind.NOT_ENOUGH_MEMORY, failure.message(),
				new Memory(requested, Math.ceilDiv(memory.requiredBytes(), 1L << 20), memory.availableBytes() / (1L << 20), null),
				0, null, null, null, failure);
		}
		if (failure.kind() == LandmassPreparation.FailureKind.TOO_LARGE || failure.kind() == LandmassPreparation.FailureKind.TOO_LARGE_FOR_BUDGET
			|| failure.kind() == LandmassPreparation.FailureKind.FINE_DISCOVERY_LIMIT) {
			var fine = failure.fineDiscovery();
			return new FluvialPreparationRefusedException(Kind.ISLAND_NOT_ENCLOSED, failure.message(), null, 0, null,
				new Border(fine == null ? x : fine.x(), fine == null ? z : fine.z()), null, failure);
		}
		return new FluvialPreparationRefusedException(Kind.valueOf(failure.kind().name()), failure.message(), null, 0, null, null, null, failure);
	}
}
