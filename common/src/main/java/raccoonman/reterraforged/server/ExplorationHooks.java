package raccoonman.reterraforged.server;

import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import io.netty.channel.local.LocalAddress;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;

/**
 * Where the game tells REALISTIC exploration what players do: the mixins and event listeners of both loaders call these, on the
 * server thread (a dedicated server's watchdog asks on its own). Until a world whose landscape follows exploration is opened nothing
 * is installed, and the exploration hooks each read just one field. Command authority does not depend on a world listener.
 * Failures from the listener's exploration callbacks are logged once and dropped.
 */
public final class ExplorationHooks {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	/** What the hooks report; implemented by the hydrology side. */
	public interface Listener {
		/** At the start of every server tick that is not paused. */
		void serverTick(MinecraftServer server);

		default void serverStopping(MinecraftServer server) { }

		/** After each pass of the loop in which a stopping server waits for its last chunk steps, before it saves its levels. */
		default void serverStopPass(MinecraftServer server) { }

		/**
		 * Asked on the server thread before a chunk of {@code level} is stored. False when the chunk must not be: what the disk holds of it
		 * stays, and it is generated from there when it is next loaded.
		 */
		default boolean mayStore(ServerLevel level, ChunkAccess chunk) {
			return true;
		}

		/** After every tick of an integrated server, paused or not. */
		void paused(MinecraftServer server, boolean paused);

		default boolean hydrologyStatus(ServerPlayer player, HydrologyStatusRequest request, Consumer<HydrologyUpdate> send) {
			return false;
		}

		default boolean hydrologyControl(ServerPlayer player, HydrologyControlRequest request, Consumer<HydrologyUpdate> send) {
			return false;
		}

		default boolean idleSettings(ServerPlayer player, IdleSettingsV2 request, Consumer<HydrologyUpdate> send) {
			return false;
		}

		default int hydrologyCommandStatus(CommandSourceStack source, String after) {
			return -1;
		}

		default int hydrologyCommandControl(CommandSourceStack source, HydrologyControlRequest.Control control) {
			return -1;
		}

		default int hydrologyCommandExport(CommandSourceStack source, boolean allReady, Set<String> ids) {
			return -1;
		}

		/** An entity touches a Nether portal block in {@code level}. */
		void portal(Entity entity, Level level);

		/** An entity is about to be moved to block (x, z) of {@code target}; null: of the level it is in. */
		void teleport(Entity entity, @Nullable ServerLevel target, double x, double z);

		default void acceptedDimensionTransfer(ServerPlayer player, ServerLevel target, Vec3 position) {
			this.teleport(player, target, position.x(), position.z());
		}

		default boolean holdTeleport(ServerPlayer player, ServerLevel target, Vec3 position, boolean replaceWarm, BooleanSupplier move) {
			return false;
		}

		default boolean portalArrival(ServerPlayer player, ServerLevel source, PortalProcessor portal) {
			return true;
		}

		default int queueTravel(ServerPlayer player, ServerLevel destination, Vec3 point) {
			return -1;
		}

		default int cancelTravel(ServerPlayer player) {
			return 0;
		}

		default void frameTiming(ServerPlayer player, FrameTimingV2 timing) { }

		default @Nullable RuntimeStatusV2 runtimeTelemetry(ServerPlayer player, HydrologyUpdate update) {
			return null;
		}

		default boolean watchesLandmasses(MinecraftServer server) {
			return false;
		}

		/**
		 * On a dedicated server's watchdog thread: the nanoseconds of the tick due at {@code nextTickTime} that the server thread
		 * spent waiting for landmasses until {@code now}, which the watchdog does not count ({@link LandmassWaitGrace}).
		 */
		default long watchdogGrace(MinecraftServer server, long nextTickTime, long now, long maxTickNanos) {
			return 0L;
		}
	}

	@Nullable
	private static volatile Listener listener;
	private static volatile BiConsumer<ServerPlayer, ArrivalStatusV2> arrivalStatus = (player, update) -> { };

	public static void bindArrivalStatus(BiConsumer<ServerPlayer, ArrivalStatusV2> sender) {
		arrivalStatus = java.util.Objects.requireNonNull(sender);
	}

	public static void sendArrivalStatus(ServerPlayer player, ArrivalStatusV2 update) {
		try {
			arrivalStatus.accept(player, update);
		} catch (RuntimeException failure) {
			failed(failure);
		}
	}

	/** An absent or unavailable optional hook leaves the original portal flow eligible. */
	public static boolean portalArrival(ServerPlayer player, ServerLevel source, PortalProcessor portal) {
		Listener current = listener;
		if (current != null) {
			try {
				return current.portalArrival(player, source, portal);
			} catch (RuntimeException | LinkageError failure) {
				failed(failure);
			}
		}
		return true;
	}

	public static int queueTravel(ServerPlayer player, ServerLevel level, Vec3 target) {
		Listener current = listener;
		return current == null ? -1 : current.queueTravel(player, level, target);
	}

	/** An intercepted move runs on the server tick after its exact destination is ready. */
	public static boolean holdTeleport(ServerPlayer player, ServerLevel target, double x, double y, double z, boolean replaceWarm, BooleanSupplier move) {
		Listener current = listener;
		return current != null && current.holdTeleport(player, target, new Vec3(x, y, z), replaceWarm, move);
	}

	public static int cancelTravel(ServerPlayer player) {
		Listener current = listener;
		return current == null ? 0 : current.cancelTravel(player);
	}
	private static volatile boolean failureReported;

	private ExplorationHooks() {
	}

	/** Installs the listener; the hydrology side does so when it opens its first world that follows exploration. */
	public static void install(Listener installed) {
		listener = installed;
	}

	public static void serverStopping(MinecraftServer server) {
		Listener current = listener;
		if (current != null) {
			try {
				current.serverStopping(server);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	public static void serverStopPass(MinecraftServer server) {
		Listener current = listener;
		if (current != null) {
			try {
				current.serverStopPass(server);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	/** Without a listener, or when it fails, every chunk is stored as always. */
	public static boolean mayStore(ServerLevel level, ChunkAccess chunk) {
		Listener current = listener;
		if (current != null) {
			try {
				return current.mayStore(level, chunk);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
		return true;
	}

	public static void serverTick(MinecraftServer server) {
		Listener current = listener;
		if (current != null) {
			try {
				current.serverTick(server);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	public static void paused(MinecraftServer server, boolean paused) {
		Listener current = listener;
		if (current != null) {
			try {
				current.paused(server, paused);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	/** The absent-listener path depends only on the common wire contract. */
	public static void hydrologyStatus(ServerPlayer player, HydrologyStatusRequest request, Consumer<HydrologyUpdate> send) {
		Listener current = listener;
		if ((current == null || !current.hydrologyStatus(player, request, send)) && request.action() != HydrologyStatusRequest.Action.CLOSE) {
			send.accept(new HydrologyUpdate(0, 0, 1, new HydrologyUpdate.Availability(HydrologyAvailability.WORLD_UNAVAILABLE)));
		}
	}

	public static void hydrologyControl(ServerPlayer player, HydrologyControlRequest request, Consumer<HydrologyUpdate> send) {
		Listener current = listener;
		if (current == null || !current.hydrologyControl(player, request, send)) {
			send.accept(new HydrologyUpdate(0, 0, 1,
				new HydrologyUpdate.ControlResult(request.requestId(), HydrologyUpdate.Result.UNAVAILABLE, null, 0)));
		}
	}

	public static void idleSettings(ServerPlayer player, IdleSettingsV2 request, Consumer<HydrologyUpdate> send) {
		Listener current = listener;
		if (current == null || !current.idleSettings(player, request, send)) {
			send.accept(request.unavailable());
		}
	}

	public static boolean hydrologyCanControl(CommandSourceStack source) {
		MinecraftServer server = source.getServer();
		ServerPlayer player = source.getPlayer();
		if (!server.isSingleplayer()) {
			return player == null ? source.hasPermission(2) : player.createCommandSourceStack().hasPermission(2);
		}
		// An execute-as stack has a substituted entity, while its original command source still owns the stack.
		if (player == null) {
			return source.withSource(server) == source && source.hasPermission(2);
		}
		if (source.withSource(player) != source) {
			return false;
		}
		boolean owner = server.isSingleplayerOwner(player.getGameProfile());
		boolean local = player.connection != null && player.connection.getRemoteAddress() instanceof LocalAddress;
		boolean listed = server.getPlayerList().getOps().get(player.getGameProfile()) != null;
		return canControlIntegrated(owner, local, listed, player.createCommandSourceStack().hasPermission(2));
	}

	public static boolean canControlIntegrated(boolean owner, boolean local, boolean listed, boolean levelTwo) {
		return owner && local || listed && levelTwo;
	}

	public static int hydrologyCommandStatus(CommandSourceStack source, String after) {
		Listener current = listener;
		int result = current == null ? -1 : current.hydrologyCommandStatus(source, after);
		return result >= 0 ? result : unavailable(source);
	}

	public static int hydrologyCommandControl(CommandSourceStack source, HydrologyControlRequest.Control control) {
		Listener current = listener;
		int result = current == null ? -1 : current.hydrologyCommandControl(source, control);
		return result >= 0 ? result : unavailable(source);
	}

	public static int hydrologyCommandExport(CommandSourceStack source, boolean allReady, Set<String> ids) {
		if (!hydrologyCanControl(source)) {
			source.sendFailure(Component.literal("Hydrology DENIED"));
			return 0;
		}
		Listener current = listener;
		int result = current == null ? -1 : current.hydrologyCommandExport(source, allReady, ids);
		return result >= 0 ? result : unavailable(source);
	}

	private static int unavailable(CommandSourceStack source) {
		source.sendFailure(Component.literal("This world does not use REALISTIC hydrology."));
		return 0;
	}

	public static void portal(Entity entity, Level level) {
		Listener current = listener;
		if (current != null) {
			try {
				current.portal(entity, level);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	/** A transition hint carries its resolved destination, including respawn. */
	public static void teleport(Entity entity, DimensionTransition transition) {
		if (listener == null) return;
		Vec3 position = transition.pos();
		teleport(entity, transition.newLevel(), position.x(), position.z());
	}

	/** Called after native acceptance and before a player changes levels. */
	public static void acceptedDimensionTransfer(ServerPlayer player, DimensionTransition transition) {
		Listener current = listener;
		if (current != null) {
			try {
				current.acceptedDimensionTransfer(player, transition.newLevel(), transition.pos());
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	public static void teleport(Entity entity, @Nullable ServerLevel target, double x, double z) {
		Listener current = listener;
		if (current != null) {
			try {
				current.teleport(entity, target, x, z);
			} catch (RuntimeException failure) {
				failed(failure);
			}
		}
	}

	/** Receives an optional play report on the server thread. The live world checks its sender. */
	public static void frameTiming(ServerPlayer player, FrameTimingV2 timing) {
		Listener current = listener;
		if (current != null) current.frameTiming(player, timing);
	}

	/** Adds operator telemetry to the negotiated status view. */
	public static @Nullable RuntimeStatusV2 runtimeTelemetry(ServerPlayer player, HydrologyUpdate update) {
		Listener current = listener;
		return current == null ? null : current.runtimeTelemetry(player, update);
	}

	/** Poll closely enough to observe an indirect wait before the vanilla deadline. */
	public static long watchdogSleep(MinecraftServer server, long sleepMillis, long maxTickNanos) {
		Listener current = listener;
		if (current == null) return sleepMillis;
		try {
			if (current.watchesLandmasses(server)) {
				long pollMillis = Math.max(1L, Math.min(LandmassWaitGrace.CHUNK_POLL_MILLIS, maxTickNanos / 4_000_000L));
				return Math.min(sleepMillis, pollMillis);
			}
		} catch (RuntimeException failure) {
			failed(failure);
		}
		return sleepMillis;
	}

	/**
	 * The time the watchdog leaves out of the tick due at {@code nextTickTime}: 0 unless a world that follows exploration is open
	 * on this server and its server thread waited for a landmass in that tick. A failure counts as none, so the watchdog stays the
	 * game's.
	 */
	public static long watchdogGrace(MinecraftServer server, long nextTickTime, long now, long maxTickNanos) {
		Listener current = listener;
		if (current == null) {
			return 0L;
		}
		try {
			return Math.max(0L, Math.min(LandmassWaitGrace.MAX_NANOS, current.watchdogGrace(server, nextTickTime, now, maxTickNanos)));
		} catch (RuntimeException failure) {
			failed(failure);
			return 0L;
		}
	}

	private static void failed(Throwable failure) {
		if (!failureReported) {
			failureReported = true;
			LOGGER.error("REALISTIC exploration could not take a hint from the game; landmasses are still computed when first needed", failure);
		}
	}
}
