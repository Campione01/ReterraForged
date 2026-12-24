package raccoonman.reterraforged.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyClient;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyConnectionHook;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyUpdateV1;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;

/** The client side of the hydrology screen's connection; the payload types themselves are registered by {@link RTFFabric}. */
public class RTFFabricClient implements ClientModInitializer {

	@Override
	public void onInitializeClient() {
		HydrologyConnectionHook hook = HydrologyClient.bind(new HydrologyConnectionHook.Transport() {
			@Override
			public Object connection() {
				return Minecraft.getInstance().getConnection();
			}

			@Override
			public boolean serverListens() {
				return ClientPlayNetworking.canSend(HydrologyStatusRequestV1.TYPE) && ClientPlayNetworking.canSend(HydrologyControlRequestV1.TYPE);
			}

			@Override
			public void send(HydrologyStatusRequestV1 payload) {
				ClientPlayNetworking.send(payload);
			}

			@Override
			public void send(HydrologyControlRequestV1 payload) {
				ClientPlayNetworking.send(payload);
			}

			@Override
			public boolean serverAcceptsFrameTiming() {
				return ClientPlayNetworking.canSend(FrameTimingV2.TYPE);
			}

			@Override
			public void send(FrameTimingV2 payload) {
				ClientPlayNetworking.send(payload);
			}

			@Override
			public boolean serverAcceptsIdleSettings() {
				return ClientPlayNetworking.canSend(IdleSettingsV2.TYPE);
			}

			@Override
			public void send(IdleSettingsV2 payload) {
				ClientPlayNetworking.send(payload);
			}
		}, task -> Minecraft.getInstance().execute(task));
		ClientPlayNetworking.registerGlobalReceiver(HydrologyUpdateV1.TYPE, (payload, context) -> hook.accept(context.player().connection, payload.update()));
		ClientPlayNetworking.registerGlobalReceiver(RuntimeStatusV2.TYPE, (payload, context) -> hook.acceptRuntime(context.player().connection, payload));
		ClientPlayNetworking.registerGlobalReceiver(ArrivalStatusV2.TYPE, (payload, context) -> hook.acceptArrival(context.player().connection, payload));
	}
}
