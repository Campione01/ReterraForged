package raccoonman.reterraforged.neoforge;

import net.minecraft.client.Minecraft;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ClientEdge;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.event.RegisterPresetEditorsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyClient;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyConnectionHook;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetConfigScreen;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;

class RTFNeoForgeClient {

	public static void registerPresetEditors(RegisterPresetEditorsEvent event) {
		// TODO we probably shouldn't register this for the default preset
		event.register(WorldPresets.NORMAL, (screen, ctx) -> new PresetConfigScreen(screen));
	}

	/** The mod list's Config button, from the title screen or the pause menu, opens the hydrology screen. */
	public static void registerHydrologyScreen(ModContainer container) {
		container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> HydrologyClient.open(parent));
	}

	/**
	 * Binds the hydrology screen to the play connection: its requests go out on the optional v1 channels when the server registered
	 * them, and the server's updates come back to the screen with the connection they arrived on.
	 */
	public static void bindHydrology() {
		RTFNeoForge.bindEdge((boundary, context) -> {
			var client = Minecraft.getInstance();
			if (client.getConnection() == context.listener() && (Object) client.player instanceof ClientEdge.Receiver receiver
					&& NetworkRegistry.hasChannel(client.getConnection(), Proposal.TYPE.id())) {
				receiver.reterraforged$boundary(boundary, proposal -> PacketDistributor.sendToServer(proposal));
			}
		});
		HydrologyConnectionHook hook = HydrologyClient.bind(new HydrologyConnectionHook.Transport() {
			@Override
			public Object connection() {
				return Minecraft.getInstance().getConnection();
			}

			@Override
			public boolean serverListens() {
				ClientPacketListener connection = Minecraft.getInstance().getConnection();
				return connection != null && NetworkRegistry.hasChannel(connection, HydrologyStatusRequestV1.TYPE.id())
					&& NetworkRegistry.hasChannel(connection, HydrologyControlRequestV1.TYPE.id());
			}

			@Override
			public void send(HydrologyStatusRequestV1 payload) {
				PacketDistributor.sendToServer(payload);
			}

			@Override
			public void send(HydrologyControlRequestV1 payload) {
				PacketDistributor.sendToServer(payload);
			}

			@Override
			public boolean serverAcceptsFrameTiming() {
				ClientPacketListener connection = Minecraft.getInstance().getConnection();
				return connection != null && NetworkRegistry.hasChannel(connection, FrameTimingV2.TYPE.id());
			}

			@Override
			public void send(FrameTimingV2 payload) {
				PacketDistributor.sendToServer(payload);
			}

			@Override
			public boolean serverAcceptsIdleSettings() {
				ClientPacketListener connection = Minecraft.getInstance().getConnection();
				return connection != null && NetworkRegistry.hasChannel(connection, IdleSettingsV2.TYPE.id());
			}

			@Override
			public void send(IdleSettingsV2 payload) {
				PacketDistributor.sendToServer(payload);
			}
		}, task -> Minecraft.getInstance().execute(task));
		RTFNeoForge.bindHydrologyUpdates((payload, context) -> hook.accept(context.listener(), payload.update()));
		RTFNeoForge.bindTelemetry((payload, context) -> hook.acceptRuntime(context.listener(), payload),
			(payload, context) -> hook.acceptArrival(context.listener(), payload));
	}
}
