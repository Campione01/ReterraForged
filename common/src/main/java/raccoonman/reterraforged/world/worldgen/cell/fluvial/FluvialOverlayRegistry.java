package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;

/**
 * The overlays the server levels of this process generate with, for contexts built elsewhere in the same JVM (add-ons, previews):
 * {@link #lookup} finds the overlay of a level whose preset and seed match. Levels register what they bind and unregister when they
 * close or initialize again. Entries hold the overlay and the server weakly, so a level dropped without closing pins neither.
 */
public class FluvialOverlayRegistry {
	public static final String OVERWORLD = "minecraft:overworld";
	private static final FluvialOverlayRegistry GLOBAL = new FluvialOverlayRegistry(LogManager.getLogger("ReTerraForged")::warn);

	private final CopyOnWriteArrayList<Registration> entries = new CopyOnWriteArrayList<>();
	// Fingerprints of preset instances asked about that were not registered instances, by identity and held weakly.
	private final List<KnownPreset> lookupFingerprints = new ArrayList<>();
	private final Consumer<String> warn;

	public FluvialOverlayRegistry(Consumer<String> warn) {
		this.warn = warn;
	}

	/** The registry of this process. */
	public static FluvialOverlayRegistry global() {
		return GLOBAL;
	}

	/** Registers the overlay a level of the given server binds. The returned registration is what {@link #unregister} takes. */
	public Registration register(FluvialOverlay overlay, long seed, String dimension, Preset preset, @Nullable Object server) {
		return this.register(overlay, seed, dimension, preset, server, null);
	}

	/** Registers the owner together with its actual generator settings for mirror identity checks. */
	public Registration register(FluvialOverlay overlay, long seed, String dimension, Preset preset, @Nullable Object server,
			@Nullable Holder<NoiseGeneratorSettings> settings) {
		Registration registration = new Registration(overlay, seed, dimension, preset, server, settings);
		this.entries.removeIf(Registration::isCleared);
		this.entries.add(registration);
		return registration;
	}

	public void unregister(@Nullable Registration registration) {
		if (registration != null && this.entries.remove(registration)) {
			registration.borrow.revoke();
		}
	}

	/** A worldgen worker can be waiting on the tick thread for the landscape it samples. */
	public boolean onServerThread() {
		for (Registration registration : this.entries) {
			if (registration.server.get() instanceof MinecraftServer server && server.isSameThread()) return true;
		}
		return false;
	}

	/** The live registration of the Overworld of a server, or null. */
	@Nullable
	public Registration overworldOf(@Nullable Object server) {
		for (Registration registration : this.entries) {
			if (registration.dimension.equals(OVERWORLD) && registration.server.get() == server && !registration.isCleared()) {
				return registration;
			}
		}
		return null;
	}

	/** The overlay the level of this server and dimension registered and still holds, or null. */
	@Nullable
	public FluvialOverlay overlayOf(@Nullable Object server, String dimension) {
		for (Registration registration : this.entries) {
			if (registration.dimension.equals(dimension) && registration.server.get() == server) {
				FluvialOverlay overlay = registration.overlay();
				if (overlay != null) {
					return overlay;
				}
			}
		}
		return null;
	}

	/**
	 * The overlay of a registered level whose preset is this instance or encodes to the same canonical JSON, and whose seed has these
	 * low 32 bits. Null when the preset is not REALISTIC (checked first, without touching the registry),
	 * when nothing matches, or when the matches hold different overlays.
	 */
	@Nullable
	public FluvialOverlay lookup(Preset preset, int seed) {
		return this.lookup(preset, seed, false);
	}

	/** Matches the entire world seed, even when only one world with its low word is registered. */
	@Nullable
	public FluvialOverlay lookup(Preset preset, long seed) {
		return this.lookup(preset, seed, true);
	}

	@Nullable
	private FluvialOverlay lookup(Preset preset, long seed, boolean exact) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			return null;
		}
		FluvialOverlay found = null;
		boolean ambiguous = false;
		String fingerprint = null;
		for (Registration registration : this.entries) {
			if ((exact ? registration.seed : (int) registration.seed) != seed) {
				continue;
			}
			FluvialOverlay overlay = registration.overlay();
			if (overlay == null) {
				continue;
			}
			if (registration.preset != preset) {
				if (fingerprint == null) {
					fingerprint = this.fingerprintOf(preset);
				}
				if (!fingerprint.equals(registration.fingerprint())) {
					continue;
				}
			}
			if (found == null) {
				found = overlay;
			} else if (found != overlay) {
				ambiguous = true;
			}
		}
		if (ambiguous) {
			this.warn.accept("Several REALISTIC landscapes are registered for seed " + seed + " and this preset; a context built without an overlay gets none");
			return null;
		}
		return found;
	}

	private String fingerprintOf(Preset preset) {
		synchronized (this.lookupFingerprints) {
			this.lookupFingerprints.removeIf(known -> known.preset.get() == null);
			for (KnownPreset known : this.lookupFingerprints) {
				if (known.preset.get() == preset) {
					return known.fingerprint;
				}
			}
			String fingerprint = PresetFingerprints.forAdmission(preset);
			this.lookupFingerprints.add(new KnownPreset(new WeakReference<>(preset), fingerprint));
			return fingerprint;
		}
	}

	/** How many preset fingerprints this registry has computed for lookups and still holds. */
	int lookupFingerprintCount() {
		synchronized (this.lookupFingerprints) {
			return this.lookupFingerprints.size();
		}
	}

	private record KnownPreset(WeakReference<Preset> preset, String fingerprint) {
	}

	/** Registrations whose overlay is still reachable. */
	public int liveRegistrations() {
		int live = 0;
		for (Registration registration : this.entries) {
			if (!registration.isCleared()) {
				live++;
			}
		}
		return live;
	}

	public static final class Registration {
		private final OwnerBorrow borrow;
		private final long seed;
		private final String dimension;
		private final Preset preset;
		private final WeakReference<Object> server;
		private final WeakReference<Holder<NoiseGeneratorSettings>> settings;
		@Nullable
		private String fingerprint;

		Registration(FluvialOverlay overlay, long seed, String dimension, Preset preset, @Nullable Object server,
				@Nullable Holder<NoiseGeneratorSettings> settings) {
			this.borrow = new OwnerBorrow(overlay);
			this.seed = seed;
			this.dimension = Objects.requireNonNull(dimension, "dimension");
			this.preset = Objects.requireNonNull(preset, "preset");
			this.server = new WeakReference<>(server);
			this.settings = new WeakReference<>(settings);
		}

		@Nullable
		public FluvialOverlay overlay() {
			return this.borrow.overlay();
		}

		public long seed() {
			return this.seed;
		}

		public String dimension() {
			return this.dimension;
		}

		public boolean hasSettings(Holder<NoiseGeneratorSettings> settings) {
			return this.settings.get() == settings;
		}

		public boolean hasPreset(Preset preset) {
			return this.preset == preset;
		}

		/** Borrows the live Overworld after its generation inputs have been matched. */
		@Nullable
		public MirrorFluvialOverlay mirror(String dimension) {
			return OVERWORLD.equals(this.dimension) && this.overlay() != null ? new MirrorFluvialOverlay(this.borrow, dimension) : null;
		}

		boolean isCleared() {
			return this.overlay() == null;
		}

		synchronized String fingerprint() {
			if (this.fingerprint == null) {
				this.fingerprint = PresetFingerprints.forAdmission(this.preset);
			}
			return this.fingerprint;
		}
	}

	/** A revocable, weak read of one registration. Retained mirrors hold neither its server nor its landscape alive. */
	static final class OwnerBorrow {
		@Nullable
		private volatile WeakReference<FluvialOverlay> reference;

		private OwnerBorrow(FluvialOverlay overlay) {
			this.reference = new WeakReference<>(Objects.requireNonNull(overlay, "overlay"));
		}

		@Nullable
		FluvialOverlay overlay() {
			WeakReference<FluvialOverlay> reference = this.reference;
			return reference == null ? null : reference.get();
		}

		private void revoke() {
			this.reference = null;
		}
	}
}
