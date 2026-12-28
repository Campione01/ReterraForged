package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/**
 * The hook of the client's play connection. The screen's requests go to the server as v1 payloads, and the server's updates reach the
 * screens on the game thread. Everything it remembers belongs to one connection: a new connection starts afresh, and an update from
 * another connection, an older session, a sequence already seen or a view already closed is dropped.
 */
public final class HydrologyConnectionHook implements HydrologyScreenHook, RuntimeStatusSource, IdleSettingsTarget {
	/** What a loader supplies: the current play connection and the way to the server on it. */
	public interface Transport {
		/** The current play connection, compared by identity, or null when the client is not in a world. */
		@Nullable
		Object connection();

		/** Whether the server registered the hydrology requests for this connection; an older server did not. */
		boolean serverListens();

		void send(HydrologyStatusRequestV1 payload);

		void send(HydrologyControlRequestV1 payload);

		/** Whether the server registered the optional frame report for this connection. */
		default boolean serverAcceptsFrameTiming() {
			return false;
		}

		default void send(FrameTimingV2 payload) {
		}

		/** Whether the server registered the optional idle settings write for this connection. */
		default boolean serverAcceptsIdleSettings() {
			return false;
		}

		default void send(IdleSettingsV2 payload) {
		}
	}

	private final Transport transport;
	private final Executor gameThread;
	private final List<Consumer<HydrologyUpdate>> listeners = new ArrayList<>();
	// Takes the updates that reach no screen, or none.
	@Nullable
	private Consumer<HydrologyUpdate> unheard;
	private final Set<Long> openViews = new HashSet<>();
	// The newest detailed status of each open view; it shares the session, view and sequence of the update it came with.
	private final Map<Long, RuntimeStatusV2> runtime = new HashMap<>();
	// Takes the player's own move statuses, with the connection they came on.
	@Nullable
	private BiConsumer<Object, ArrivalStatusV2> arrivals;
	// The connection the state below belongs to.
	@Nullable
	private Object connection;
	// The server's last word on availability since the latest subscription; null until it answers.
	@Nullable
	private HydrologyAvailability answer;
	private long session;
	private long sequence;

	public HydrologyConnectionHook(Transport transport, Executor gameThread) {
		this.transport = Objects.requireNonNull(transport, "transport");
		this.gameThread = Objects.requireNonNull(gameThread, "gameThread");
	}

	/**
	 * Until the server answers, a server that listens counts as available, so that the screen opens its view and asks; the answer
	 * then says whether this world computes hydrology.
	 */
	@Override
	public HydrologyAvailability availability() {
		if (this.current() == null) {
			return HydrologyAvailability.DISCONNECTED;
		}
		if (!this.transport.serverListens()) {
			return HydrologyAvailability.UNSUPPORTED;
		}
		return this.answer == null ? HydrologyAvailability.AVAILABLE : this.answer;
	}

	/** A new subscription is a new screen: it asks the server again rather than trusting an earlier refusal. */
	@Override
	public AutoCloseable subscribeUpdates(Consumer<HydrologyUpdate> listener) {
		Objects.requireNonNull(listener, "listener");
		this.current();
		this.answer = null;
		this.listeners.add(listener);
		return () -> this.listeners.remove(listener);
	}

	/**
	 * Sets the one taker of updates that reach no screen: the final answer of a pregeneration queued from a screen that has since
	 * closed comes on the connection all the same.
	 */
	public void whenUnheard(@Nullable Consumer<HydrologyUpdate> unheard) {
		this.unheard = unheard;
	}

	@Override
	public void requestStatus(HydrologyStatusRequest request) {
		if (!this.canSend()) {
			return;
		}
		if (request.action() == HydrologyStatusRequest.Action.CLOSE) {
			this.openViews.remove(request.viewId());
			this.runtime.remove(request.viewId());
		} else {
			this.openViews.add(request.viewId());
		}
		this.transport.send(new HydrologyStatusRequestV1(request));
	}

	@Override
	public void sendControl(HydrologyControlRequest request) {
		if (this.canSend()) {
			this.transport.send(new HydrologyControlRequestV1(request));
		}
	}

	/** An update without the connection it came on; the loaders pass theirs through {@link #accept}. */
	@Override
	public void acceptUpdate(HydrologyUpdate update) {
		this.accept(this.transport.connection(), update);
	}

	/** Receiver entry point, from any thread: the update and the connection it came on go to the game thread. */
	public void accept(@Nullable Object from, HydrologyUpdate update) {
		Objects.requireNonNull(update, "update");
		this.gameThread.execute(() -> this.deliver(from, update));
	}

	private void deliver(@Nullable Object from, HydrologyUpdate update) {
		Object current = this.current();
		if (from == null || from != current) {
			return;
		}
		// Session zero carries the answers of a server without a session, which repeat their sequence.
		if (update.sessionId() != 0) {
			if (update.sessionId() < this.session) {
				return;
			}
			if (update.sessionId() > this.session) {
				this.session = update.sessionId();
				this.sequence = 0;
			}
			if (update.sequence() <= this.sequence) {
				return;
			}
			this.sequence = update.sequence();
		}
		if (update.viewId() != 0 && !this.openViews.contains(update.viewId())) {
			return;
		}
		if (update.body() instanceof HydrologyUpdate.Availability availability) {
			this.answer = availability.availability();
		}
		if (this.listeners.isEmpty()) {
			if (this.unheard != null) {
				this.unheard.accept(update);
			}
			return;
		}
		for (Consumer<HydrologyUpdate> listener : List.copyOf(this.listeners)) {
			listener.accept(update);
		}
	}

	@Override
	public boolean acceptsIdleSettings() {
		return this.canSend() && this.transport.serverAcceptsIdleSettings();
	}

	@Override
	public void sendIdleSettings(IdleSettingsV2 request) {
		if (this.acceptsIdleSettings()) {
			this.transport.send(request);
		}
	}

	/** Receiver entry point for runtime_status_v2, from any thread. */
	public void acceptRuntime(@Nullable Object from, RuntimeStatusV2 status) {
		Objects.requireNonNull(status, "status");
		this.gameThread.execute(() -> this.deliverRuntime(from, status));
	}

	/** Receiver entry point for arrival_status_v2, from any thread: the player's own move, whether or not a screen is open. */
	public void acceptArrival(@Nullable Object from, ArrivalStatusV2 status) {
		Objects.requireNonNull(status, "status");
		this.gameThread.execute(() -> {
			if (from != null && from == this.current() && this.arrivals != null) {
				this.arrivals.accept(from, status);
			}
		});
	}

	/** Sets the one taker of the player's move statuses. */
	public void whenArrival(@Nullable BiConsumer<Object, ArrivalStatusV2> arrivals) {
		this.arrivals = arrivals;
	}

	// A status for a view this connection did not open, of an older session or older than the one kept is dropped.
	private void deliverRuntime(@Nullable Object from, RuntimeStatusV2 status) {
		if (from == null || from != this.current() || !this.openViews.contains(status.viewId()) || status.sessionId() < this.session) {
			return;
		}
		RuntimeStatusV2 kept = this.runtime.get(status.viewId());
		if (kept != null && kept.sessionId() == status.sessionId() && kept.sequence() >= status.sequence()) {
			return;
		}
		this.runtime.put(status.viewId(), status);
	}

	@Override
	@Nullable
	public RuntimeStatusV2 runtime(long viewId) {
		this.current();
		return this.runtime.get(viewId);
	}

	private boolean canSend() {
		return this.current() != null && this.transport.serverListens();
	}

	/** Lets go of a connection the client has left, without waiting for the next screen or update. Game thread only. */
	void follow() {
		this.current();
	}

	// The current connection; a different one than before clears what the old one left.
	@Nullable
	private Object current() {
		Object current = this.transport.connection();
		if (current != this.connection) {
			this.connection = current;
			this.answer = null;
			this.session = 0;
			this.sequence = 0;
			this.openViews.clear();
			this.runtime.clear();
		}
		return current;
	}
}
