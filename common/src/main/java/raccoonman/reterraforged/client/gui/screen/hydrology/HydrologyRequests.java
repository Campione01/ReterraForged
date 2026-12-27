package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/**
 * The pregenerations queued on one play connection, each kept under its request id for its final answer. The answer can come
 * minutes after Queue was pressed, so the ledger outlives the screen that queued them: an answer that comes while no hydrology
 * screen is open shows as a toast with the screen's outcome line, and the next screen opened on the same connection shows that
 * line again as its feedback. A new connection starts with an empty ledger.
 */
final class HydrologyRequests {
	/** The most queued pregenerations kept for their final answer; the oldest is forgotten first. */
	static final int MAX_QUEUED = 256;

	/** @param mode the way to compute it was asked for with, or {@code PRESET} for none */
	record Queued(HydrologyControlRequest.RequestKey key, HydrologySnapshot.FastMode mode, long sessionId) {
	}

	/**
	 * What a later answer means for a queued request: the screen's line, whether the request ended or stays pending, and the
	 * line's two parts, where it was asked for and what became of it.
	 */
	record Answer(HydrologyControls.Feedback feedback, boolean ended, Component where, Component body) {
	}

	private final Supplier<Object> connection;
	private final Toaster toast;
	private final LongSupplier clock;
	private final Map<Long, Queued> queued = new LinkedHashMap<>();
	// The connection the ledger belongs to, compared by identity.
	@Nullable
	private Object owner;
	// The outcome that came while no screen was open, for the next screen on the connection.
	@Nullable
	private HydrologyControls.Feedback unseen;
	private int version;

	/** A screen's own ledger, for a screen that has no play connection to keep it on; it never toasts. */
	HydrologyRequests() {
		this(() -> null, (where, outcome, tone) -> {
		}, () -> 0L);
	}

	/** Shows an outcome no screen took: where the request was asked for, what became of it, and its tone. */
	@FunctionalInterface
	interface Toaster {
		void toast(Component where, Component outcome, HydrologyControls.Tone tone);
	}

	/**
	 * @param connection the current play connection, or null outside a world
	 * @param toast shows an outcome that no screen took, on the game thread: where the request was asked for, then what became of it,
	 * in the tone the screen would have given it
	 */
	HydrologyRequests(Supplier<Object> connection, Toaster toast, LongSupplier clock) {
		this.connection = connection;
		this.toast = toast;
		this.clock = clock;
	}

	/** Keeps a request the server queued. A retry the server accepts for the same request takes over its final answer. */
	void keep(long id, HydrologyControlRequest.Pregenerate request, long sessionId) {
		this.follow();
		this.queued.values().removeIf(other -> other.key().equals(request.key()));
		this.queued.put(id, new Queued(request.key(), request.mode(), sessionId));
		Iterator<Long> oldest = this.queued.keySet().iterator();
		while (this.queued.size() > MAX_QUEUED) {
			oldest.next();
			oldest.remove();
		}
		this.version++;
	}

	/**
	 * A later answer to a queued request of the given session, or null when the id is no queued request of that session: an answer
	 * from an ended session forgets its request, since nothing else of that session can arrive.
	 */
	@Nullable
	Answer answer(HydrologyUpdate.ControlResult result, long sessionId, long now) {
		this.follow();
		Queued request = this.queued.get(result.requestId());
		if (request == null) {
			return null;
		}
		if (sessionId != 0 && sessionId != request.sessionId()) {
			this.forget(result.requestId());
			return null;
		}
		Component where = HydrologyText.request(request.key());
		if (!HydrologyControls.terminal(result.code())) {
			// Still pending on the server, which shows the reason on the request's row.
			Component body = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_STILL_PENDING);
			return new Answer(new HydrologyControls.Feedback(HydrologyControls.line(where, body), HydrologyControls.Tone.NOTE, now), false,
				where, body);
		}
		this.forget(result.requestId());
		Component body = HydrologyControls.outcomeBody(result);
		return new Answer(new HydrologyControls.Feedback(HydrologyControls.line(where, body), HydrologyControls.outcomeTone(result.code()), now,
			HydrologyControls.OUTCOME_MILLIS), true, where, body);
	}

	/**
	 * An update that reached no screen. The end of a queued request is toasted and kept for the next screen; a retry the server
	 * keeps stays quiet until it ends.
	 */
	void unheard(HydrologyUpdate update) {
		if (!(update.body() instanceof HydrologyUpdate.ControlResult result)) {
			return;
		}
		Answer answer = this.answer(result, update.sessionId(), this.clock.getAsLong());
		if (answer != null && answer.ended()) {
			this.unseen = answer.feedback();
			this.toast.toast(answer.where(), answer.body(), answer.feedback().tone());
		}
	}

	/** The outcome no screen has shown yet, given once to the screen that opens next. */
	@Nullable
	HydrologyControls.Feedback takeUnseen() {
		this.follow();
		HydrologyControls.Feedback unseen = this.unseen;
		this.unseen = null;
		return unseen;
	}

	void forget(HydrologyControlRequest.RequestKey key) {
		this.follow();
		if (this.queued.values().removeIf(request -> request.key().equals(key))) {
			this.version++;
		}
	}

	private void forget(long id) {
		if (this.queued.remove(id) != null) {
			this.version++;
		}
	}

	/** Forgets every request and every unseen outcome: the session that would answer them has ended. */
	void clear() {
		this.follow();
		this.unseen = null;
		if (!this.queued.isEmpty()) {
			this.queued.clear();
			this.version++;
		}
	}

	Collection<Queued> queued() {
		this.follow();
		return Collections.unmodifiableCollection(this.queued.values());
	}

	/** Changes whenever the requests kept for their final answer change. */
	int version() {
		this.follow();
		return this.version;
	}

	// A different connection than before forgets what the old one queued.
	private void follow() {
		Object current = this.connection.get();
		if (current != this.owner) {
			this.owner = current;
			this.unseen = null;
			if (!this.queued.isEmpty()) {
				this.queued.clear();
				this.version++;
			}
		}
	}
}
