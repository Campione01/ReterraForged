package raccoonman.reterraforged.client.gui.screen.hydrology;

import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;

/** A hook that can carry the operator's idle generation settings to the server (idle_settings_v2), when the server takes them. */
public interface IdleSettingsTarget {
	/** Whether the current connection's server registered the optional idle settings write. */
	boolean acceptsIdleSettings();

	/** Sends all four settings together; the answer comes back as a V1 control result under the request's id. */
	void sendIdleSettings(IdleSettingsV2 request);
}
