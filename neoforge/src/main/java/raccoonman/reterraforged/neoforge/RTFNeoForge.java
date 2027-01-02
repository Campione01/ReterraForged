package raccoonman.reterraforged.neoforge;

import java.util.Objects;

import net.minecraft.data.DataGenerator;
import net.minecraft.data.PackOutput;
import net.minecraft.data.metadata.PackMetadataGenerator;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.data.event.GatherDataEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerRespawnPositionEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import raccoonman.reterraforged.compat.hooks.ByePregenChunkSave;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ServerEdge;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFLanguageProvider;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyControlRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyStatusRequestV1;
import raccoonman.reterraforged.network.hydrology.HydrologyPayloads.HydrologyUpdateV1;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;
import raccoonman.reterraforged.neoforge.current.CurrentClient;
import raccoonman.reterraforged.neoforge.current.NeoForgeCurrents;
import raccoonman.reterraforged.platform.neoforge.RegistryUtilImpl;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.server.hydrology.DedicatedHydrologyWarning;
import raccoonman.reterraforged.server.hydrology.HydrologyCommands;
import raccoonman.reterraforged.world.worldgen.biome.CustomBiomeFeatures;

@Mod("reterraforged")
public class RTFNeoForge {
    private static volatile IPayloadHandler<HydrologyUpdateV1> hydrologyUpdates;
    private static volatile IPayloadHandler<RuntimeStatusV2> runtimeStatus;
    private static volatile IPayloadHandler<ArrivalStatusV2> arrivalStatus;

    public RTFNeoForge(IEventBus modEventBus, ModContainer container) {
    	RTFCommon.bootstrap();

    	if (FMLEnvironment.dist == Dist.CLIENT) {
    		modEventBus.addListener(RTFNeoForgeClient::registerPresetEditors);
    		RTFNeoForgeClient.registerHydrologyScreen(container);
    		RTFNeoForgeClient.bindHydrology();
            CurrentClient.register();
    	}
        NeoForgeCurrents.register(modEventBus, container);
        if (ModList.get().isLoaded("byepregen")) {
            ByePregenChunkSave.register(ServerLifecycleHooks.getCurrentServer() != null);
        }
    	modEventBus.addListener(RTFNeoForge::gatherData);
        modEventBus.addListener(RTFNeoForge::registerHydrologyPayloads);
        RegistryUtilImpl.register(NeoForgeRegistries.BIOME_MODIFIER_SERIALIZERS, "custom_biome_features", CustomBiomeFeaturesModifier.CODEC);
    	RegistryUtilImpl.register(modEventBus);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, CustomBiomeFeaturesModifier::levelLoaded);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> CustomBiomeFeatures.forgetFormer());
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> HydrologyCommands.register(event.getDispatcher()));
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> DedicatedHydrologyWarning.serverStarted(event.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> ExplorationHooks.serverStopping(event.getServer()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) DedicatedHydrologyWarning.playerJoined(player);
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityTeleportEvent.EnderPearl.class, RTFNeoForge::pearlArrival);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityTeleportEvent.ChorusFruit.class, RTFNeoForge::chorusArrival);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, PlayerRespawnPositionEvent.class, RTFNeoForge::creditsArrival);
    }

    private static volatile IPayloadHandler<Boundary> edgeUpdates;

    static void bindEdge(IPayloadHandler<Boundary> listener) { edgeUpdates = listener; }

    private static void registerHydrologyPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional()
            .playToServer(Proposal.TYPE, Proposal.CODEC, (payload, context) -> ServerEdge.propose((ServerPlayer) context.player(), payload))
            .playToClient(Boundary.TYPE, Boundary.CODEC, (payload, context) -> {
                var handler = edgeUpdates;
                if (handler != null) handler.handle(payload, context);
            });
        EdgePackets.bind(player -> NetworkRegistry.hasChannel(player.connection, Boundary.TYPE.id())
                && NetworkRegistry.hasChannel(player.connection, Proposal.TYPE.id()),
            (player, payload) -> PacketDistributor.sendToPlayer(player, payload));
        // Negotiate requests and updates together so older decoders never receive new reason tags.
        event.registrar(HydrologyPayloads.PROTOCOL_VERSION).optional()
            .playToServer(HydrologyStatusRequestV1.TYPE, HydrologyStatusRequestV1.CODEC, (payload, context) -> {
                ServerPlayer player = (ServerPlayer) context.player();
                ExplorationHooks.hydrologyStatus(player, payload.request(), update -> sendHydrologyUpdate(player, update));
            })
            .playToServer(HydrologyControlRequestV1.TYPE, HydrologyControlRequestV1.CODEC, (payload, context) -> {
                ServerPlayer player = (ServerPlayer) context.player();
                ExplorationHooks.hydrologyControl(player, payload.request(), update -> sendHydrologyUpdate(player, update));
            })
            .playToClient(HydrologyUpdateV1.TYPE, HydrologyUpdateV1.CODEC, RTFNeoForge::forwardHydrologyUpdate);
        event.registrar(HydrologyTelemetryPayloads.PROTOCOL_VERSION).optional()
            .playToServer(FrameTimingV2.TYPE, FrameTimingV2.CODEC, (payload, context) ->
                ExplorationHooks.frameTiming((ServerPlayer) context.player(), payload))
            .playToServer(IdleSettingsV2.TYPE, IdleSettingsV2.CODEC, (payload, context) -> {
                ServerPlayer player = (ServerPlayer) context.player();
                ExplorationHooks.idleSettings(player, payload, update -> sendHydrologyUpdate(player, update));
            })
            .playToClient(RuntimeStatusV2.TYPE, RuntimeStatusV2.CODEC, RTFNeoForge::forwardRuntimeStatus)
            .playToClient(ArrivalStatusV2.TYPE, ArrivalStatusV2.CODEC, RTFNeoForge::forwardArrivalStatus);
        ExplorationHooks.bindArrivalStatus((player, update) -> {
            if (NetworkRegistry.hasChannel(player.connection, ArrivalStatusV2.TYPE.id())) PacketDistributor.sendToPlayer(player, update);
        });
    }

    /** Binds the play update handoff during client initialization. */
    public static void bindHydrologyUpdates(IPayloadHandler<HydrologyUpdateV1> handler) {
        hydrologyUpdates = Objects.requireNonNull(handler, "handler");
    }

    /** Binds the optional telemetry handoff (the operator's detailed status, the player's own moves) during client initialization. */
    public static void bindTelemetry(IPayloadHandler<RuntimeStatusV2> runtime, IPayloadHandler<ArrivalStatusV2> arrival) {
        runtimeStatus = Objects.requireNonNull(runtime, "runtime");
        arrivalStatus = Objects.requireNonNull(arrival, "arrival");
    }

    private static void forwardRuntimeStatus(RuntimeStatusV2 payload, IPayloadContext context) {
        IPayloadHandler<RuntimeStatusV2> handler = runtimeStatus;
        if (handler != null) {
            handler.handle(payload, context);
        }
    }

    private static void forwardArrivalStatus(ArrivalStatusV2 payload, IPayloadContext context) {
        IPayloadHandler<ArrivalStatusV2> handler = arrivalStatus;
        if (handler != null) {
            handler.handle(payload, context);
        }
    }

    private static void forwardHydrologyUpdate(HydrologyUpdateV1 payload, IPayloadContext context) {
        IPayloadHandler<HydrologyUpdateV1> handler = hydrologyUpdates;
        if (handler != null) {
            handler.handle(payload, context);
        }
    }

    private static void sendHydrologyUpdate(ServerPlayer player, HydrologyUpdate update) {
        HydrologyPayloads.sendUpdateIfSupported(update, type -> NetworkRegistry.hasChannel(player.connection, type.id()),
            payload -> PacketDistributor.sendToPlayer(player, payload));
        if (NetworkRegistry.hasChannel(player.connection, RuntimeStatusV2.TYPE.id())) {
            var telemetry = ExplorationHooks.runtimeTelemetry(player, update);
            if (telemetry != null) PacketDistributor.sendToPlayer(player, telemetry);
        }
    }

    private static void pearlArrival(EntityTeleportEvent.EnderPearl event) {
        if (event.getPearlEntity().level() instanceof ServerLevel target) {
            ExplorationHooks.teleport(event.getEntity(), target, event.getTargetX(), event.getTargetZ());
        }
    }

    private static void chorusArrival(EntityTeleportEvent.ChorusFruit event) {
        if (event.getEntity().level() instanceof ServerLevel target) {
            ExplorationHooks.teleport(event.getEntity(), target, event.getTargetX(), event.getTargetZ());
        }
    }

    // The first return from the End goes through the credits respawn instead of ServerPlayer.changeDimension.
    private static void creditsArrival(PlayerRespawnPositionEvent event) {
        if (event.isFromEndFight()) {
            ExplorationHooks.teleport(event.getEntity(), event.getDimensionTransition());
        }
    }
    
    private static void gatherData(GatherDataEvent event) {
    	boolean includeClient = true; //event.includeClient();
    	DataGenerator generator = event.getGenerator();
    	PackOutput output = generator.getPackOutput();

    	generator.addProvider(includeClient, new RTFLanguageProvider.EnglishUS(output));
    	generator.addProvider(includeClient, PackMetadataGenerator.forFeaturePack(output, Component.translatable(RTFTranslationKeys.METADATA_DESCRIPTION)));
    }
}
