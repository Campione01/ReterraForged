package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;

/**
 * Opens the landscape of the persistent RTF Overworld and lends read-only views
 * to matched levels. MixinRandomState supplies the inputs from its marked router.
 */
public final class FluvialWorldBinding {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	public enum FallbackReason {
		NOT_DETECTED,
		EXCLUDED,
		TERRAIN_OVERRIDE,
		NOT_PERSISTENT,
		OWNER_UNAVAILABLE,
		SEED_MISMATCH,
		SETTINGS_MISMATCH,
		PRESET_MISMATCH
	}

	/** The level's generation overlay. Only the Overworld owns a registration and session. */
	public record Result(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlayRegistry.Registration registration,
			@Nullable AutoCloseable session, @Nullable FallbackReason fallbackReason) {
		public static final Result NONE = new Result(null, null, null);

		public Result(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlayRegistry.Registration registration,
				@Nullable AutoCloseable session) {
			this(overlay, registration, session, null);
		}

		public Result(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlayRegistry.Registration registration) {
			this(overlay, registration, null);
		}

		private static Result fallback(FallbackReason reason) {
			return new Result(null, null, null, reason);
		}
	}

	/** Closes a session a level owned; a failure is logged, never thrown, so the level's other resources are still released. */
	public static void closeQuietly(@Nullable AutoCloseable session) {
		if (session == null) {
			return;
		}
		try {
			session.close();
		} catch (Exception failure) {
			LOGGER.error("Could not close the REALISTIC landscape of a level", failure);
		}
	}

	private final FluvialOverlaySource source;
	private final FluvialOverlayRegistry registry;
	private final Consumer<String> info;

	public FluvialWorldBinding(FluvialOverlaySource source, FluvialOverlayRegistry registry, Consumer<String> warn, Consumer<String> info) {
		this.source = source;
		this.registry = registry;
		this.info = info;
	}

	/** The binding of this process: the installed source, the global registry, the mod's log. */
	public static FluvialWorldBinding standard() {
		return new FluvialWorldBinding(FluvialOverlaySources.current(), FluvialOverlayRegistry.global(), LOGGER::warn, LOGGER::info);
	}

	/** Binds without generator settings, so only the Overworld can have an overlay. */
	public Result bind(boolean overworld, boolean persistent, boolean realistic, @Nullable Object server, FluvialOverlayRequest request) {
		if (!realistic) {
			return Result.NONE;
		}
		Result result = this.bind(overworld, persistent, server, null, request);
		if (result.fallbackReason() == FallbackReason.NOT_DETECTED) {
			this.info.accept(overworldOnlyMessage(request.dimension()));
		}
		if (result.fallbackReason() == FallbackReason.NOT_PERSISTENT) {
			this.info.accept("REALISTIC hydrology is off for " + request.dimension() + ": the level is not part of the world's saved dimensions");
		}
		return result;
	}

	/**
	 * Uses the level's actual NoiseBasedChunkGenerator settings. An absent holder cannot establish mirror identity.
	 * The caller reports the returned reason in the world census.
	 */
	public Result bind(boolean overworld, boolean persistent, @Nullable Object server,
			@Nullable Holder<NoiseGeneratorSettings> settings, FluvialOverlayRequest request) {
		if (request.preset().rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			return Result.NONE;
		}
		if (!overworld) {
			return this.bindMirror(persistent, server, settings, request);
		}
		if (!persistent) {
			return Result.fallback(FallbackReason.NOT_PERSISTENT);
		}
		FluvialOverlaySource.Loaded loaded;
		try {
			if (this.source instanceof WorldFluvialRepositoryLoader loader && server instanceof MinecraftServer minecraft
				&& minecraft.isDedicatedServer() && !minecraft.getWorldData().overworldData().isInitialized()) {
				loader.prepareDedicatedSpawn(request);
			}
			loaded = this.source.open(request);
		} catch (FluvialOverlayUnavailableException unavailable) {
			throw new IllegalStateException("Cannot generate " + request.dimension() + ": its REALISTIC landscape is unavailable (" + unavailable.getMessage()
					+ "). A REALISTIC world needs its precomputed landscape; generating with legacy rivers instead would save terrain the landscape does not describe.", unavailable);
		}
		FluvialOverlay overlay = loaded == null ? null : loaded.overlay();
		if (overlay == null) {
			closeQuietly(loaded == null ? null : loaded.session());
			throw new IllegalStateException("Cannot generate " + request.dimension() + ": the landscape source returned no overlay. A REALISTIC world needs its precomputed landscape.");
		}
		try {
			if (loaded.session() instanceof ExploredLandscape landscape) {
				landscape.attach(server);
			} else if (loaded.session() instanceof FluvialWorldSession fixed) {
				RealisticExploration.attachFixed(server, fixed);
			}
			var registration = settings == null
				? this.registry.register(overlay, request.seed(), request.dimension(), request.preset(), server)
				: this.registry.register(overlay, request.seed(), request.dimension(), request.preset(), server, settings);
			if (loaded.session() instanceof ExploredLandscape landscape && server instanceof MinecraftServer minecraft) {
				RealisticExploration.entry(minecraft, landscape);
			}
			return new Result(overlay, registration, loaded.session());
		} catch (RuntimeException | Error failure) {
			closeQuietly(loaded.session());
			throw failure;
		}
	}

	private Result bindMirror(boolean persistent, @Nullable Object server, @Nullable Holder<NoiseGeneratorSettings> settings,
			FluvialOverlayRequest request) {
		if (settings == null || !settings.is(NoiseGeneratorSettings.OVERWORLD)) {
			return Result.fallback(FallbackReason.NOT_DETECTED);
		}
		var override = request.preset().overworldTerrainOverrides().get(ResourceLocation.parse(request.dimension()));
		if (override != null && override.exclude()) {
			return Result.fallback(FallbackReason.EXCLUDED);
		}
		if (override != null && override.kind() == OverworldTerrainOverride.Kind.TERRAIN) {
			return Result.fallback(FallbackReason.TERRAIN_OVERRIDE);
		}
		if (!persistent) {
			return Result.fallback(FallbackReason.NOT_PERSISTENT);
		}
		var owner = server == null ? null : this.registry.overworldOf(server);
		if (owner == null) {
			return Result.fallback(FallbackReason.OWNER_UNAVAILABLE);
		}
		if (owner.seed() != request.seed()) {
			return Result.fallback(FallbackReason.SEED_MISMATCH);
		}
		if (!owner.hasSettings(settings)) {
			return Result.fallback(FallbackReason.SETTINGS_MISMATCH);
		}
		if (!owner.hasPreset(request.preset())) {
			return Result.fallback(FallbackReason.PRESET_MISMATCH);
		}
		MirrorFluvialOverlay mirror = owner.mirror(request.dimension());
		return mirror == null ? Result.fallback(FallbackReason.OWNER_UNAVAILABLE) : new Result(mirror, null);
	}

	public static String overworldOnlyMessage(String dimension) {
		return "REALISTIC hydrology is off for " + dimension + ": only the RTF Overworld uses a fluvial landscape";
	}
}
