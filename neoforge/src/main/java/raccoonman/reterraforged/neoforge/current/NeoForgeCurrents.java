package raccoonman.reterraforged.neoforge.current;

import java.util.function.Consumer;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.registries.RTFRegistries;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.attachment.IAttachmentHolder;
import net.neoforged.neoforge.attachment.IAttachmentSerializer;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;

public final class NeoForgeCurrents {
    private static final String FIELD_ID = "river_current_v1";
    private static final Consumer<ChunkDataEvent.Save> C2ME_SAVE = NeoForgeCurrents::preserveOnC2meSave;
    private static final DeferredRegister<AttachmentType<?>> TYPES = DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, "reterraforged");
    private static final ModConfigSpec SPEC;
    private static final ModConfigSpec.BooleanValue BOATS, VISUALS, RECORD, NAVIGABLE_WATERFALLS;
    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        RECORD = builder.comment("Save current data on newly generated REALISTIC river chunks. Turning it on later does not backfill existing chunks.")
            .define("recordFlowField", true);
        NAVIGABLE_WATERFALLS = builder.comment("Let a player-controlled boat rise while manually paddling upstream after it submerges at an active REALISTIC river step. Restart the game/server after changing.")
            .define("navigableWaterfalls", true);
        BOATS = builder.comment("Apply horizontal REALISTIC river currents to boats. Restart the game/server after changing.").define("boatDrift", true);
        VISUALS = builder.comment("Allow clients to display REALISTIC river directions. Restart the game/server after changing.").define("syncVisuals", true);
        SPEC = builder.build();
    }

    private static final DeferredHolder<AttachmentType<?>, AttachmentType<ChunkCurrent>> FIELD = TYPES.register("river_current_v1", () ->
        AttachmentType.builder(() -> ChunkCurrent.EMPTY).serialize(new IAttachmentSerializer<ByteArrayTag, ChunkCurrent>() {
            @Override public ChunkCurrent read(IAttachmentHolder holder, ByteArrayTag tag, HolderLookup.Provider provider) {
                return ChunkCurrent.decode(tag.getAsByteArray());
            }
            @Override @Nullable public ByteArrayTag write(ChunkCurrent field, HolderLookup.Provider provider) {
                return field.isEmpty() ? null : new ByteArrayTag(field.encode());
            }
        }).copyHandler((field, holder, provider) -> field).build());
    private static final DeferredHolder<AttachmentType<?>, AttachmentType<Integer>> CLIENT_OPTIONS = TYPES.register("current_client_options",
        () -> AttachmentType.builder(() -> 0).build());
    private static volatile IPayloadHandler<CurrentPayload> clientHandler;

    private NeoForgeCurrents() {}

    public static void register(IEventBus mods, ModContainer container) {
        TYPES.register(mods);
        container.registerConfig(ModConfig.Type.COMMON, SPEC, "reterraforged-currents.toml");
        mods.addListener(NeoForgeCurrents::registerPayloads);
        NeoForge.EVENT_BUS.addListener(NeoForgeCurrents::onChunkSent);
        // The pinned C2ME checks for NeoForge Save listeners and switches to its attachment-aware serializer.
        // Scope the fallback to REALISTIC worlds so C2ME's ordinary-world fast path is untouched.
        NeoForge.EVENT_BUS.addListener((ServerAboutToStartEvent event) -> {
            boolean realistic = event.getServer().registryAccess().lookup(RTFRegistries.PRESET)
                .flatMap(registry -> registry.get(Preset.KEY))
                .map(holder -> holder.value().rivers().hydrologyMode == HydrologyMode.REALISTIC)
                .orElse(false);
            CurrentHooks.record(realistic && RECORD.get());
            if (realistic && ModList.get().isLoaded("c2me")) {
                NeoForge.EVENT_BUS.addListener(ChunkDataEvent.Save.class, C2ME_SAVE);
            }
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> {
            CurrentHooks.record(false);
            NeoForge.EVENT_BUS.unregister(C2ME_SAVE);
        });
        CurrentHooks.bind(NeoForgeCurrents::publish, NeoForgeCurrents::moveBoat);
    }

    private static void preserveOnC2meSave(ChunkDataEvent.Save event) {
        ChunkCurrent field = field(event.getChunk());
        if (field.isEmpty()) return;
        // Keep the same key as NeoForge ChunkSerializer. Normally already present on the compatibility path.
        var nbt = event.getData();
        var attachments = nbt.getCompound("neoforge:attachments");
        if (!attachments.contains("reterraforged:river_current_v1")) {
            attachments.putByteArray("reterraforged:river_current_v1", field.encode());
            nbt.put("neoforge:attachments", attachments);
        }
    }

    public static void bindClient(IPayloadHandler<CurrentPayload> handler) { clientHandler = handler; }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("2").optional().playToClient(CurrentPayload.TYPE, CurrentPayload.CODEC, (payload, context) -> {
            var handler = clientHandler;
            if (handler != null) handler.handle(payload, context);
        });
    }

    private static void onChunkSent(ChunkWatchEvent.Sent event) {
        if ((!BOATS.get() && !VISUALS.get() && !NAVIGABLE_WATERFALLS.get()) || !NetworkRegistry.hasChannel(event.getPlayer().connection, CurrentPayload.TYPE.id())) return;
        ChunkCurrent field = field(event.getChunk());
        if (!field.isEmpty()) {
            PacketDistributor.sendToPlayer(event.getPlayer(), new CurrentPayload(event.getLevel().dimension().location(),
                event.getPos().x, event.getPos().z, field, BOATS.get(), VISUALS.get(), NAVIGABLE_WATERFALLS.get()));
        }
    }

    private static void publish(ChunkAccess chunk, ChunkCurrent field) {
        if (!field.isEmpty()) chunk.setData(FIELD, field);
        else if (chunk.hasData(FIELD)) chunk.removeData(FIELD);
    }

    static void accept(LevelChunk chunk, CurrentPayload payload) {
        chunk.setData(FIELD, payload.current());
        chunk.setData(CLIENT_OPTIONS, (payload.boats() ? 1 : 0) | (payload.visuals() ? 2 : 0) | (payload.navigableWaterfalls() ? 4 : 0));
    }

    static boolean visuals(LevelChunk chunk) { return chunk.hasData(CLIENT_OPTIONS) && (chunk.getData(CLIENT_OPTIONS) & 2) != 0; }

    static ChunkCurrent field(ChunkAccess chunk) {
        return chunk.hasData(FIELD) ? chunk.getData(FIELD) : ChunkCurrent.EMPTY;
    }

    @Nullable
    static LevelChunk loaded(Level level, int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4);
    }

    static boolean openWater(LevelChunk chunk, BlockPos pos) {
        var state = chunk.getBlockState(pos);
        var fluid = state.getFluidState();
        return state.is(Blocks.WATER) && fluid.is(FluidTags.WATER)
            && (!fluid.hasProperty(FlowingFluid.FALLING) || !fluid.getValue(FlowingFluid.FALLING))
            && chunk.getFluidState(pos.above()).isEmpty() && !chunk.getBlockState(pos.above()).isCollisionShapeFullBlock(chunk, pos.above());
    }

    private static Vec3 moveBoat(Boat boat, Boat.Status status, Vec3 velocity, boolean forward, boolean backward) {
        Level level = boat.level();
        boolean client = level.isClientSide;
        if (!client && !BOATS.get() && !NAVIGABLE_WATERFALLS.get()) return velocity;
        BlockPos pos = boat.blockPosition();
        LevelChunk chunk = loaded(level, pos.getX(), pos.getZ());
        if (chunk == null) return velocity;
        int options = client && chunk.hasData(CLIENT_OPTIONS) ? chunk.getData(CLIENT_OPTIONS) : 0;
        boolean boatsEnabled = client ? (options & 1) != 0 : BOATS.get();
        boolean stepsEnabled = client ? (options & 4) != 0 : NAVIGABLE_WATERFALLS.get();
        if (client && !chunk.hasData(CLIENT_OPTIONS)) return velocity;

        ChunkCurrent field = field(chunk);
        int i = ChunkCurrent.index(pos.getX(), pos.getZ());
        byte flow = field.flow(i);
        if (flow == 0) return velocity;
        int y = field.surface(i);
        double input = (forward ? 1.0 : 0.0) - (backward ? 1.0 : 0.0);
        Vec3 look = input == 0 ? Vec3.ZERO : boat.getLookAngle();
        double paddleX = input * look.x, paddleZ = input * look.z;
        boolean underwater = status == Boat.Status.UNDER_WATER || status == Boat.Status.UNDER_FLOWING_WATER;

        // Match the upstream navigable-waterfall intent, but only assist when the player is actively paddling upstream.
        // The stored field is produced only by the final REALISTIC river overlay, so lakes and other dimensions cannot trigger it.
        double lift = y >= chunk.getMinBuildHeight() && y < chunk.getMaxBuildHeight()
            && Math.abs(boat.getY() - y) <= 3.0 && !chunk.getFluidState(pos).isEmpty()
            ? CurrentHooks.stepLift(flow, underwater, CurrentHooks.paddlingUpstream(flow, paddleX, paddleZ), stepsEnabled) : 0.0;
        Vec3 result = lift > 0 ? velocity.add(0, Math.max(0, lift - velocity.y), 0) : velocity;

        if (boatsEnabled && status == Boat.Status.IN_WATER && boat.getY() >= y + 0.15 && boat.getY() <= y + 1.25
            && openWater(chunk, pos.atY(y))) {
            double push = CurrentHooks.push(flow, result.x, result.z, paddleX, paddleZ);
            if (push > 0) result = result.add(push * ChunkCurrent.x(flow), 0, push * ChunkCurrent.z(flow));
        }
        if (result != velocity) boat.setDeltaMovement(result);
        return result;
    }
}
