package raccoonman.reterraforged.network.hydrology;

/** State of the local play connection and the server's exploration session. */
public enum HydrologyAvailability {
	DISCONNECTED,
	CONNECTING,
	UNSUPPORTED,
	WORLD_UNAVAILABLE,
	AVAILABLE
}
