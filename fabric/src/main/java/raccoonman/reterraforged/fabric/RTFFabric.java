package raccoonman.reterraforged.fabric;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator.Pack;
import net.fabricmc.fabric.api.datagen.v1.FabricDataOutput;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.data.metadata.PackMetadataGenerator;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFLanguageProvider;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyUpdateV1;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.platform.RegistryUtil;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.server.hydrology.DedicatedHydrologyWarning;
import raccoonman.reterraforged.server.hydrology.HydrologyCommands;
import raccoonman.reterraforged.world.worldgen.biome.modifier.BiomeModifier;

public class RTFFabric implements ModInitializer, DataGeneratorEntrypoint {

	@Override
	public void onInitialize() {
		RTFCommon.bootstrap();

		RegistryUtil.createDataRegistry(RTFRegistries.BIOME_MODIFIER, BiomeModifier.CODEC, false);
		CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> HydrologyCommands.register(dispatcher));
		ServerLifecycleEvents.SERVER_STARTED.register(DedicatedHydrologyWarning::serverStarted);
		ServerLifecycleEvents.SERVER_STOPPING.register(ExplorationHooks::serverStopping);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> DedicatedHydrologyWarning.playerJoined(handler.getPlayer()));
		registerHydrologyPayloads();
	}

	private static void registerHydrologyPayloads() {
		PayloadTypeRegistry.playC2S().register(HydrologyStatusRequestV1.TYPE, HydrologyStatusRequestV1.CODEC);
		PayloadTypeRegistry.playC2S().register(HydrologyControlRequestV1.TYPE, HydrologyControlRequestV1.CODEC);
		PayloadTypeRegistry.playC2S().register(FrameTimingV2.TYPE, FrameTimingV2.CODEC);
		PayloadTypeRegistry.playC2S().register(IdleSettingsV2.TYPE, IdleSettingsV2.CODEC);
		PayloadTypeRegistry.playS2C().register(HydrologyUpdateV1.TYPE, HydrologyUpdateV1.CODEC);
		PayloadTypeRegistry.playS2C().register(RuntimeStatusV2.TYPE, RuntimeStatusV2.CODEC);
		PayloadTypeRegistry.playS2C().register(ArrivalStatusV2.TYPE, ArrivalStatusV2.CODEC);
		ExplorationHooks.bindArrivalStatus((player, update) -> {
			if (ServerPlayNetworking.canSend(player, ArrivalStatusV2.TYPE)) ServerPlayNetworking.send(player, update);
		});
		ServerPlayNetworking.registerGlobalReceiver(FrameTimingV2.TYPE, (payload, context) ->
			ExplorationHooks.frameTiming(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(IdleSettingsV2.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			ExplorationHooks.idleSettings(player, payload, update -> sendHydrologyUpdate(player, update));
		});
		ServerPlayNetworking.registerGlobalReceiver(HydrologyStatusRequestV1.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			ExplorationHooks.hydrologyStatus(player, payload.request(), update -> sendHydrologyUpdate(player, update));
		});
		ServerPlayNetworking.registerGlobalReceiver(HydrologyControlRequestV1.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			ExplorationHooks.hydrologyControl(player, payload.request(), update -> sendHydrologyUpdate(player, update));
		});
	}

	private static void sendHydrologyUpdate(ServerPlayer player, HydrologyUpdate update) {
		HydrologyPayloads.sendUpdateIfSupported(update, type -> ServerPlayNetworking.canSend(player, type),
			payload -> ServerPlayNetworking.send(player, payload));
		if (ServerPlayNetworking.canSend(player, RuntimeStatusV2.TYPE)) {
			var telemetry = ExplorationHooks.runtimeTelemetry(player, update);
			if (telemetry != null) ServerPlayNetworking.send(player, telemetry);
		}
	}

	//TODO merge this with forge's datagen since they're the same now
	@Override
	public void onInitializeDataGenerator(FabricDataGenerator fabricDataGenerator) {
		Pack pack = fabricDataGenerator.createPack();

		pack.addProvider((FabricDataOutput output) -> new RTFLanguageProvider.EnglishUS(output));
		pack.addProvider((FabricDataOutput output) -> PackMetadataGenerator.forFeaturePack(output, Component.translatable(RTFTranslationKeys.METADATA_DESCRIPTION)));
	}
}
