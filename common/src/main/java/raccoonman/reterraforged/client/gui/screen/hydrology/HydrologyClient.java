package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.WrappedToast;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.RealisticRefusalScreen;
import raccoonman.reterraforged.client.telemetry.FrameTimingReporter;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;

/** Where the client opens the hydrology screen from: the mod list's entry, in the menus or in game. */
public final class HydrologyClient {
	static final SystemToast.SystemToastId OUTCOME_TOAST = new SystemToast.SystemToastId(10_000L);
	/** A pregeneration's outcome stays as long as the game's own notifications. */
	static final long OUTCOME_MILLIS = 10_000L;
	/** The width the notice splits its message to, at spaces only; lines no wider pass through as they are. */
	static final int TOAST_TEXT_WIDTH = 200;

	private static HydrologyScreenHook hook = new UnboundHook(() -> Minecraft.getInstance().getConnection() != null);
	// The queued pregenerations of the bound connection, which outlive the screens that queued them.
	private static HydrologyRequests requests = new HydrologyRequests();
	// The frame report of the bound connection; none before a loader binds one.
	@Nullable
	private static FrameTimingReporter frames;
	// The line above the hotbar while the server prepares the player's destination.
	private static final ArrivalDisplay ARRIVALS = new ArrivalDisplay(line -> Minecraft.getInstance().gui.setOverlayMessage(line, false));
	@Nullable
	private static HydrologyConnectionHook.Transport transport;

	private HydrologyClient() {
	}

	/** The hook of the current play connection. */
	public static HydrologyScreenHook hook() {
		return hook;
	}

	/** Binds the screen to the play connection; each loader's client start calls this once with its transport. */
	public static HydrologyConnectionHook bind(HydrologyConnectionHook.Transport transport, Executor gameThread) {
		return bind(transport, gameThread, HydrologyClient::toast);
	}

	/** @param toast shows the outcome of a pregeneration that ended while no hydrology screen was open: where, then what became of it */
	static HydrologyConnectionHook bind(HydrologyConnectionHook.Transport transport, Executor gameThread, HydrologyRequests.Toaster toast) {
		HydrologyConnectionHook bound = new HydrologyConnectionHook(transport, gameThread);
		HydrologyRequests kept = new HydrologyRequests(transport::connection, toast, Util::getMillis);
		bound.whenUnheard(kept::unheard);
		bound.whenArrival((connection, status) -> ARRIVALS.accept(connection, status, Util.getMillis()));
		requests = kept;
		HydrologyClient.transport = transport;
		frames = new FrameTimingReporter(new FrameTimingReporter.Link() {
			@Override
			public Object connection() {
				return transport.connection();
			}

			@Override
			public boolean accepts() {
				return transport.serverAcceptsFrameTiming();
			}

			@Override
			public void send(FrameTimingV2 report) {
				transport.send(report);
			}
		}, new FrameTimingReporter.Game() {
			@Override
			public int frameCap() {
				Minecraft minecraft = Minecraft.getInstance();
				return FrameTimingReporter.frameCap(minecraft.getWindow().getFramerateLimit(), minecraft.options.enableVsync().get(),
					minecraft.getWindow().getRefreshRate());
			}

			@Override
			public boolean paused() {
				return Minecraft.getInstance().isPaused();
			}
		});
		hook = bound;
		return bound;
	}

	/** Called by the client's frame loop at the start of every frame, on the render thread. */
	public static void frame(long nanos) {
		CellSampler.renderFrame();
		FrameTimingReporter reporter = frames;
		if (reporter != null) {
			reporter.frame(nanos);
		}
		HydrologyConnectionHook.Transport bound = transport;
		if (bound != null) {
			if (hook instanceof HydrologyConnectionHook connected) connected.follow();
			requests.follow();
			ARRIVALS.tick(bound.connection(), Util.getMillis());
		}
	}

	/** The ledger that keeps the hook's queued pregenerations: the bound connection's, or a screen's own for any other hook. */
	static HydrologyRequests requests(HydrologyScreenHook of) {
		return of == hook && of instanceof HydrologyConnectionHook ? requests : new HydrologyRequests();
	}

	/** The outcome of a pregeneration that ended while no hydrology screen was open, under the screen's own name, as its notice. */
	static void toast(Component where, Component outcome, HydrologyControls.Tone tone) {
		Minecraft minecraft = Minecraft.getInstance();
		Locale locale = RealisticRefusalScreen.locale(minecraft.getLanguageManager().getSelected());
		List<String> lines = toastLines(where.getString(), outcome.getString(), minecraft.font::width, TOAST_TEXT_WIDTH, locale);
		minecraft.getToasts().addToast(WrappedToast.of(minecraft.font, OUTCOME_TOAST, Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_TOAST),
			Component.literal(String.join("\n", lines)), minecraft.getWindow().getGuiScaledWidth(), HydrologyPalette.feedback(tone)).lasting(OUTCOME_MILLIS));
	}


	/**
	 * The toast's message lines: where the request was asked for, then what became of it, each on lines of its own. A part wider
	 * than the toast wraps where BreakIterator allows, and a number keeps its unit; vanilla would break at any space, between
	 * "9" and "个陆块". Every line fits, so the toast's own splitter only follows the line ends.
	 */
	static List<String> toastLines(String where, String outcome, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> lines = new ArrayList<>(LineBreaking.wrapKeepingNumbers(where, width, maxWidth, locale));
		lines.addAll(LineBreaking.wrapKeepingNumbers(outcome, width, maxWidth, locale));
		return lines;
	}

	/** The hydrology screen over a parent screen, centred on the player when one is in a world. */
	public static Screen open(Screen parent) {
		Player player = Minecraft.getInstance().player;
		return new HydrologyScreen(parent, hook(), player == null ? 0.0D : player.getX(), player == null ? 0.0D : player.getZ());
	}

	/**
	 * Before a loader binds the play connection, the screen can only say whether there is a world: none, or one it cannot ask.
	 */
	static final class UnboundHook implements HydrologyScreenHook {
		private final BooleanSupplier connected;

		UnboundHook(BooleanSupplier connected) {
			this.connected = connected;
		}

		@Override
		public HydrologyAvailability availability() {
			return this.connected.getAsBoolean() ? HydrologyAvailability.UNSUPPORTED : HydrologyAvailability.DISCONNECTED;
		}

		@Override
		public AutoCloseable subscribeUpdates(Consumer<HydrologyUpdate> listener) {
			return () -> {
			};
		}

		@Override
		public void requestStatus(HydrologyStatusRequest request) {
		}

		@Override
		public void sendControl(HydrologyControlRequest request) {
		}

		@Override
		public void acceptUpdate(HydrologyUpdate update) {
		}
	}
}
