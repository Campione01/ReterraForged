package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/** The frozen fixture, with every call the screen makes written down and an optional rewrite of what it answers. */
final class RecordingHook implements HydrologyScreenHook {
	final FixtureHydrologyScreenHook fixture;
	final List<String> calls = new ArrayList<>();
	final List<HydrologyStatusRequest> requests = new ArrayList<>();
	final List<HydrologyControlRequest> controls = new ArrayList<>();
	private final UnaryOperator<HydrologyUpdate.Body> rewrite;

	RecordingHook() {
		this(Runnable::run, body -> body);
	}

	RecordingHook(Executor gameThread, UnaryOperator<HydrologyUpdate.Body> rewrite) {
		this.fixture = new FixtureHydrologyScreenHook(gameThread);
		this.rewrite = rewrite;
	}

	/** The fixture as a guest sees it: totals only, and every write denied. */
	static RecordingHook guest() {
		return new RecordingHook(Runnable::run, body -> switch (body) {
			case HydrologySnapshot page -> new HydrologySnapshot(page.activity(), null, List.of(), null, true, List.of(), List.of());
			case HydrologyUpdate.ControlResult result -> new HydrologyUpdate.ControlResult(result.requestId(), HydrologyUpdate.Result.DENIED, result.key(), 0);
			case HydrologyUpdate.Availability availability -> availability;
			default -> null;
		});
	}

	@Override
	public HydrologyAvailability availability() {
		return this.fixture.availability();
	}

	@Override
	public AutoCloseable subscribeUpdates(Consumer<HydrologyUpdate> listener) {
		this.calls.add("subscribe");
		AutoCloseable inner = this.fixture.subscribeUpdates(update -> {
			HydrologyUpdate.Body body = this.rewrite.apply(update.body());
			if (body != null) {
				listener.accept(new HydrologyUpdate(update.sessionId(), update.viewId(), update.sequence(), body));
			}
		});
		return () -> {
			this.calls.add("unsubscribe");
			inner.close();
		};
	}

	@Override
	public void requestStatus(HydrologyStatusRequest request) {
		this.calls.add(request.action() + " " + request.viewId());
		this.requests.add(request);
		this.fixture.requestStatus(request);
	}

	@Override
	public void sendControl(HydrologyControlRequest request) {
		this.calls.add("control " + request.requestId());
		this.controls.add(request);
		this.fixture.sendControl(request);
	}

	@Override
	public void acceptUpdate(HydrologyUpdate update) {
		this.fixture.acceptUpdate(update);
	}
}
