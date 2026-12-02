package raccoonman.reterraforged.network.hydrology;

import java.util.function.Consumer;

/** Common contract implemented by the screen lane for the current play connection. */
public interface HydrologyScreenHook {
	/** Called on the client game thread. */
	HydrologyAvailability availability();

	/** Registers a local listener. Registration, callbacks and closing the handle use the client game thread. */
	AutoCloseable subscribeUpdates(Consumer<HydrologyUpdate> listener);

	/** Opens, refreshes or closes a server view from the client game thread. */
	void requestStatus(HydrologyStatusRequest request);

	/** Sends a control from the client game thread. Its result carries the same request id. */
	void sendControl(HydrologyControlRequest request);

	/** Receiver entry point. Marshal delivery to the client game thread and discard obsolete updates. */
	void acceptUpdate(HydrologyUpdate update);
}
