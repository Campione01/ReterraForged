package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/**
 * One screen's conversation with the hook, in the order the hook asks for: subscribe, then open the view; refresh it under the same
 * id when the visible tiles or the page change; close it and drop the subscription when the screen goes. The server pushes the view
 * on its own after that, so the client asks again only for something new.
 */
final class HydrologyViewSession {
	/** A change of visible tiles waits this long after the last request, so that a drag sends one request, not dozens. */
	static final long REFRESH_SPACING_MILLIS = 250;

	private final HydrologyScreenHook hook;
	private final long viewId;
	private final HydrologyScreenModel model;
	private final HydrologyControls controls;
	private final LongSupplier clock;
	private final Runnable changed;
	@Nullable
	private AutoCloseable subscription;
	private boolean open;
	private long lastRequest = Long.MIN_VALUE / 2;
	private Set<HydrologyMapTile.Key> requestedTiles = Set.of();

	HydrologyViewSession(HydrologyScreenHook hook, long viewId, HydrologyScreenModel model, HydrologyControls controls, LongSupplier clock,
		Runnable changed) {
		if (viewId <= 0) {
			throw new IllegalArgumentException("viewId must be positive");
		}
		this.hook = Objects.requireNonNull(hook, "hook");
		this.viewId = viewId;
		this.model = model;
		this.controls = controls;
		this.clock = clock;
		this.changed = changed;
	}

	long viewId() {
		return this.viewId;
	}

	boolean isOpen() {
		return this.open;
	}

	/** Subscribes once, then opens the view if the hook can serve it. */
	void start(Set<HydrologyMapTile.Key> tiles) {
		if (this.subscription == null) {
			this.subscription = this.hook.subscribeUpdates(this::accept);
		}
		this.tick(tiles);
	}

	/** Follows the hook's availability and asks for the tiles the map now shows, at most once per spacing. */
	void tick(Set<HydrologyMapTile.Key> tiles) {
		long now = this.clock.getAsLong();
		this.follow(this.hook.availability());
		if (!this.open && this.subscription != null && this.model.availability() == HydrologyAvailability.AVAILABLE) {
			this.open = true;
			this.request(HydrologyStatusRequest.Action.OPEN, tiles);
		} else if (this.open && !tiles.equals(this.requestedTiles) && now - this.lastRequest >= REFRESH_SPACING_MILLIS) {
			this.model.retainTiles(tiles);
			this.request(HydrologyStatusRequest.Action.REFRESH, tiles);
		}
		this.controls.tick(now);
	}

	/** The server's detailed status of this view, of the session the page came from; null when the server sent none. */
	@Nullable
	RuntimeStatusV2 runtime() {
		if (!this.open || !(this.hook instanceof RuntimeStatusSource source)) {
			return null;
		}
		RuntimeStatusV2 status = source.runtime(this.viewId);
		return status != null && status.sessionId() == this.model.sessionId() ? status : null;
	}

	/** Whether the operator can change the idle settings here: an open view of a session, and a server that takes the write. */
	boolean idleWritable() {
		return this.open && this.model.access() == HydrologyScreenModel.Access.OPERATOR && this.model.sessionId() > 0
			&& this.hook instanceof IdleSettingsTarget target && target.acceptsIdleSettings();
	}

	/** Sends the four idle settings together under the page's session; returns false when there is no one to send them to. */
	boolean sendIdle(boolean enabled, int targetMspt, int cpuDutyPercent, int neighbourCount) {
		if (!this.idleWritable()) {
			return false;
		}
		((IdleSettingsTarget) this.hook).sendIdleSettings(this.controls.sendIdle(this.model.sessionId(), enabled, targetMspt, cpuDutyPercent,
			neighbourCount, this.clock.getAsLong()));
		return true;
	}

	/** Asks again at once, for a new page. */
	void refreshNow(Set<HydrologyMapTile.Key> tiles) {
		if (this.open) {
			this.request(HydrologyStatusRequest.Action.REFRESH, tiles);
		}
	}

	private void request(HydrologyStatusRequest.Action action, Set<HydrologyMapTile.Key> tiles) {
		this.requestedTiles = Set.copyOf(tiles);
		this.lastRequest = this.clock.getAsLong();
		this.hook.requestStatus(new HydrologyStatusRequest(this.viewId, action, this.model.pageCursor(), List.copyOf(tiles), true));
	}

	private void follow(HydrologyAvailability availability) {
		this.model.setAvailability(availability);
		if (availability != HydrologyAvailability.AVAILABLE) {
			// The server forgot the view with the session; the next one is opened afresh.
			this.open = false;
			this.requestedTiles = Set.of();
			this.controls.clear();
		}
	}

	/** One update from the hook. A view update for another view id is some other screen's. */
	void accept(HydrologyUpdate update) {
		if (update.body() instanceof HydrologyUpdate.ControlResult result) {
			if (this.controls.accept(result, update.sessionId(), this.clock.getAsLong())) {
				this.changed.run();
			}
			return;
		}
		if (update.viewId() != 0 && update.viewId() != this.viewId) {
			return;
		}
		this.model.accept(update);
		if (update.body() instanceof HydrologySnapshot) {
			this.controls.snapshotArrived();
		}
		if (update.body() instanceof HydrologyUpdate.Availability) {
			this.follow(this.model.availability());
		}
		this.changed.run();
	}

	/** Sends a control under the session the latest page came from; returns false when there is none to address. */
	boolean send(HydrologyControlRequest.Control control) {
		if (!this.open || this.model.access() != HydrologyScreenModel.Access.OPERATOR || this.model.sessionId() <= 0) {
			return false;
		}
		this.hook.sendControl(this.controls.send(this.model.sessionId(), control, this.clock.getAsLong()));
		return true;
	}

	/** Closes the view and drops the subscription; safe to call twice. */
	void close() {
		if (this.open) {
			this.open = false;
			this.hook.requestStatus(new HydrologyStatusRequest(this.viewId, HydrologyStatusRequest.Action.CLOSE, null, List.of(), false));
		}
		if (this.subscription != null) {
			AutoCloseable subscription = this.subscription;
			this.subscription = null;
			try {
				subscription.close();
			} catch (Exception ignored) {
				// Closing only removes the local listener; there is nothing left to undo.
			}
		}
	}
}
