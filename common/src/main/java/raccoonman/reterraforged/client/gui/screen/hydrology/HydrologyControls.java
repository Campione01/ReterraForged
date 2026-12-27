package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/**
 * The controls the screen has sent and not yet heard back about, and the line that reports the last answer. Each request carries
 * its own id; an answer to an id this screen did not send is not its business. A pregeneration the server queued answers a second
 * time under the same id when it ends, however long that takes, so it is kept until then in the connection's ledger, which outlives
 * the screen.
 */
final class HydrologyControls {
	/** How long a control waits for its answer before the screen says the server did not reply. */
	static final long ANSWER_TIMEOUT_MILLIS = 10_000;
	/** How long the last answer stays on screen. */
	static final long FEEDBACK_MILLIS = 8_000;
	/** How long the end of a queued pregeneration stays on screen: it comes unasked, often long after Queue was pressed. */
	static final long OUTCOME_MILLIS = 30_000;
	/** How long an applied quality stands in for the snapshot, which the server refreshes every second. */
	static final long QUALITY_HOLD_MILLIS = 5_000;
	enum Tone { DONE, NOTE, REFUSED }

	record Feedback(Component message, Tone tone, long at, long millis) {
		Feedback(Component message, Tone tone, long at) {
			this(message, tone, at, FEEDBACK_MILLIS);
		}
	}

	private record Sent(HydrologyControlRequest.Control control, long sessionId, long at) {
	}

	private final Map<Long, Sent> waiting = new LinkedHashMap<>();
	// The idle settings writes waiting for their answer, by request id, with when they were sent. They share the id space.
	private final Map<Long, Long> idleWaiting = new LinkedHashMap<>();
	// Request ids are unique on the connection, across every hydrology screen opened on it.
	private final LongSupplier requestIds;
	private final HydrologyRequests requests;
	@Nullable
	private Feedback feedback;
	// The quality the server last applied for this screen, until a snapshot shows it or the hold runs out.
	@Nullable
	private HydrologySnapshot.Quality appliedQuality;
	private long appliedQualityAt;
	// The worker pair the server last applied for this screen, held like the quality: both settings arrive as one write.
	@Nullable
	private Workers appliedWorkers;
	private long appliedWorkersAt;

	record Workers(int busy, int idle) {
	}

	/** Controls with a ledger of their own, for a screen that has no play connection to keep one on. */
	HydrologyControls(LongSupplier requestIds) {
		this(requestIds, new HydrologyRequests());
	}

	HydrologyControls(LongSupplier requestIds, HydrologyRequests requests) {
		this.requestIds = requestIds;
		this.requests = requests;
	}

	/** A request for the session, remembered until its answer arrives or times out. */
	HydrologyControlRequest send(long sessionId, HydrologyControlRequest.Control control, long now) {
		long id = this.requestIds.getAsLong();
		this.waiting.put(id, new Sent(control, sessionId, now));
		return new HydrologyControlRequest(id, sessionId, control);
	}

	/** The four idle settings together for the session, remembered until their answer arrives or times out. */
	IdleSettingsV2 sendIdle(long sessionId, boolean enabled, int targetMspt, int cpuDutyPercent, int neighbourCount, long now) {
		long id = this.requestIds.getAsLong();
		IdleSettingsV2 request = new IdleSettingsV2(id, sessionId, enabled, targetMspt, cpuDutyPercent, neighbourCount);
		this.idleWaiting.put(id, now);
		return request;
	}

	/** Whether an idle settings write still waits for its answer; the idle controls stay inactive and keep the sent values meanwhile. */
	boolean waitingIdle() {
		return !this.idleWaiting.isEmpty();
	}

	/** Whether a control of this kind is still waiting for its answer; the screen keeps its button inactive meanwhile. */
	boolean waiting(Class<? extends HydrologyControlRequest.Control> kind) {
		return this.waiting.values().stream().anyMatch(sent -> kind.isInstance(sent.control()));
	}

	/**
	 * A status snapshot arrived. The server answers a control only after applying it, and drops a projection that began before the
	 * answer (HydrologyService.deliver), so a snapshot that follows the answer shows the applied quality or a later change of
	 * another administrator; either way it replaces the held value, whatever it shows.
	 */
	void snapshotArrived() {
		this.appliedQuality = null;
		this.appliedWorkers = null;
	}

	/**
	 * The worker pair the sliders show. A change of one slider sends both, so after the server applied a pair the old snapshot must
	 * not put the other slider back, or the next write would undo the first. Same lifetime as the quality hold.
	 */
	Workers workersAfterApplied(Workers shown, long now) {
		if (this.appliedWorkers == null) {
			return shown;
		}
		if (this.appliedWorkers.equals(shown) || now - this.appliedWorkersAt >= QUALITY_HOLD_MILLIS) {
			this.appliedWorkers = null;
			return shown;
		}
		return this.appliedWorkers;
	}

	/**
	 * The quality the next change starts from. The server pushes its settings once a second, so right after it applied a change the
	 * snapshot still shows the old value; a second press would then repeat the first. Until the next snapshot arrives, or
	 * {@link #QUALITY_HOLD_MILLIS} pass, the applied value stands in for it.
	 */
	HydrologySnapshot.Quality qualityAfterApplied(HydrologySnapshot.Quality shown, long now) {
		if (this.appliedQuality == null) {
			return shown;
		}
		if (this.appliedQuality == shown || now - this.appliedQualityAt >= QUALITY_HOLD_MILLIS) {
			this.appliedQuality = null;
			return shown;
		}
		return this.appliedQuality;
	}

	/** Takes an answer of the given session; returns whether it belonged to this screen. */
	boolean accept(HydrologyUpdate.ControlResult result, long sessionId, long now) {
		if (this.idleWaiting.remove(result.requestId()) != null) {
			this.feedback = new Feedback(line(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE), message(result)), tone(result.code()), now);
			return true;
		}
		Sent sent = this.waiting.remove(result.requestId());
		if (sent != null) {
			if (result.code() == HydrologyUpdate.Result.QUEUED && sent.control() instanceof HydrologyControlRequest.Pregenerate pregenerate) {
				this.requests.keep(result.requestId(), pregenerate, sent.sessionId());
			}
			if (result.code() == HydrologyUpdate.Result.QUEUED && result.key() != null
				&& sent.control() instanceof HydrologyControlRequest.PregenerateLandmass landmass) {
				// The server queued a point of that landmass and names it in the answer.
				this.requests.keep(result.requestId(), new HydrologyControlRequest.Pregenerate(result.key(), landmass.mode()), sent.sessionId());
			}
			if (result.code() == HydrologyUpdate.Result.APPLIED && sent.control() instanceof HydrologyControlRequest.SetQuality quality) {
				this.appliedQuality = quality.quality();
				this.appliedQualityAt = now;
			}
			if (result.code() == HydrologyUpdate.Result.APPLIED && sent.control() instanceof HydrologyControlRequest.SetWorkers workers) {
				this.appliedWorkers = new Workers(workers.busy(), workers.idle());
				this.appliedWorkersAt = now;
			}
			if (result.code() == HydrologyUpdate.Result.CANCELLED && sent.control() instanceof HydrologyControlRequest.Cancel cancel) {
				// The server answers the cancel and the queued request alike; either may come first, and both name the request.
				this.requests.forget(cancel.key());
				this.feedback = new Feedback(outcome(cancel.key(), result), outcomeTone(result.code()), now, OUTCOME_MILLIS);
				return true;
			}
			this.feedback = new Feedback(message(result), tone(result.code()), now);
			return true;
		}
		// A request queued from this screen or from an earlier one on the connection.
		HydrologyRequests.Answer answer = this.requests.answer(result, sessionId, now);
		if (answer == null) {
			return false;
		}
		this.feedback = answer.feedback();
		return true;
	}

	/**
	 * Takes over an outcome that came while no screen was open, for its full time from now; gives up on answers older than the
	 * timeout and lets an old answer fade. A queued request waits without a limit.
	 */
	void tick(long now) {
		Feedback unseen = this.requests.takeUnseen();
		if (unseen != null) {
			this.feedback = new Feedback(unseen.message(), unseen.tone(), now, unseen.millis());
		}
		boolean expired = false;
		for (Iterator<Sent> it = this.waiting.values().iterator(); it.hasNext();) {
			if (now - it.next().at() >= ANSWER_TIMEOUT_MILLIS) {
				it.remove();
				expired = true;
			}
		}
		for (Iterator<Long> it = this.idleWaiting.values().iterator(); it.hasNext();) {
			if (now - it.next() >= ANSWER_TIMEOUT_MILLIS) {
				it.remove();
				expired = true;
			}
		}
		if (expired) {
			this.feedback = new Feedback(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_NO_ANSWER), Tone.REFUSED, now);
		} else if (this.feedback != null && now - this.feedback.at() >= this.feedback.millis()) {
			this.feedback = null;
		}
	}

	/** Forgets every request when the session ends: their answers can no longer arrive. */
	void clear() {
		this.waiting.clear();
		this.idleWaiting.clear();
		this.appliedQuality = null;
		this.appliedWorkers = null;
		this.requests.clear();
	}

	@Nullable
	Feedback feedback() {
		return this.feedback;
	}

	/** Changes whenever the requests kept for their final answer change. */
	int version() {
		return this.requests.version();
	}

	/**
	 * The server's pending rows, then a queued row for each request this screen queued that the server's page does not list yet,
	 * such as one that ends within a tick. A request is one row by its key, never two.
	 */
	List<HydrologySnapshot.Pending> rows(List<HydrologySnapshot.Pending> server) {
		if (this.requests.queued().isEmpty()) {
			return server;
		}
		List<HydrologySnapshot.Pending> rows = new ArrayList<>(server);
		Set<HydrologyControlRequest.RequestKey> listed = new HashSet<>();
		for (HydrologySnapshot.Pending row : server) {
			listed.add(row.key());
		}
		for (HydrologyRequests.Queued request : this.requests.queued()) {
			if (listed.add(request.key())) {
				rows.add(new HydrologySnapshot.Pending(request.key(), HydrologySnapshot.RequestState.QUEUED, HydrologySnapshot.Reason.NONE, 0, 0, request.mode()));
			}
		}
		return rows;
	}

	static Tone tone(HydrologyUpdate.Result code) {
		return switch (code) {
			case APPLIED, QUEUED, CANCELLED, ALREADY_COMMITTED -> Tone.DONE;
			case ALREADY_QUEUED, RETRY_PENDING, NOT_FOUND -> Tone.NOTE;
			case NO_OWNED_LAND, DENIED, UNAVAILABLE, INVALID, CAPACITY, PERSISTENCE_FAILED -> Tone.REFUSED;
		};
	}

	static Component message(HydrologyUpdate.ControlResult result) {
		if (result.code() == HydrologyUpdate.Result.QUEUED && result.affected() > 1) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_QUEUED_COUNT, result.affected());
		}
		if (result.code() == HydrologyUpdate.Result.CANCELLED && result.affected() > 0) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_CANCELLED_RUNNING, result.affected());
		}
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX + result.code().name());
	}

	/** Whether a later answer to a queued request ends it. A retry the server keeps, or a save it repeats, leaves it pending. */
	static boolean terminal(HydrologyUpdate.Result code) {
		return code != HydrologyUpdate.Result.RETRY_PENDING && code != HydrologyUpdate.Result.PERSISTENCE_FAILED;
	}

	/** How a queued request ended, named by where it was asked for. */
	static Component outcome(HydrologyControlRequest.RequestKey key, HydrologyUpdate.ControlResult result) {
		return line(HydrologyText.request(key), outcomeBody(result));
	}

	/** The screen's line about a request: where it was asked for, then what became of it. */
	static Component line(Component where, Component body) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_LINE, where, body);
	}

	/** What became of a queued request, without where it was asked for: the toast gives each its own line. */
	static Component outcomeBody(HydrologyUpdate.ControlResult result) {
		int count = result.affected();
		return switch (result.code()) {
			case NO_OWNED_LAND -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_NO_LAND);
			case APPLIED -> count == 1 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY_ONE)
				: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_READY, count);
			case ALREADY_COMMITTED -> count == 1 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_ALREADY_ONE)
				: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_ALREADY, count);
			case CANCELLED -> count > 0 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_CANCELLED_RUNNING, count)
				: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_CANCELLED);
			case UNAVAILABLE -> count > 0 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_REFUSED_SOME, count)
				: Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_OUTCOME_REFUSED);
			default -> message(result);
		};
	}

	static Tone outcomeTone(HydrologyUpdate.Result code) {
		return switch (code) {
			case APPLIED, ALREADY_COMMITTED, CANCELLED -> Tone.DONE;
			case NO_OWNED_LAND -> Tone.NOTE;
			default -> Tone.REFUSED;
		};
	}
}
