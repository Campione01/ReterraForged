package raccoonman.reterraforged.client.gui.screen.hydrology;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;

/**
 * A hook that also keeps the server's detailed status for the views it opened (runtime_status_v2): the idle generation settings,
 * why idle work runs or waits, and the memory it holds. A server without the optional channel never sends one.
 */
public interface RuntimeStatusSource {
	/** The newest detailed status of an open view, or null when the server sent none for it. */
	@Nullable
	RuntimeStatusV2 runtime(long viewId);
}
