package raccoonman.reterraforged.neoforge.current;

import java.lang.ref.WeakReference;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.attachment.IAttachmentHolder;
import net.neoforged.neoforge.attachment.IAttachmentSerializer;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;

/**
 * Keeps the currents of the rivers with their chunks, tells the players who see these chunks, and lets them carry boats. A chunk
 * without a river has nothing of it: no data, no packet. In a world without currents no boat looks for one either.
 */
public final class NeoForgeCurrents {
	/** What is done with currents, one bit each: they carry boats, they show on the water, they help a boat up a step. */
	static final int DRIFT = 1, TRACES = 2, STEPS = 4, ALL = DRIFT | TRACES | STEPS;

	private static final ModConfigSpec SPEC;
	private static final ModConfigSpec.BooleanValue RECORD_FLOW, STEP_LIFT, BOAT_DRIFT, SHOW_TRACES;

	static {
		var builder = new ModConfigSpec.Builder();
		RECORD_FLOW = builder.comment("All of these settings are read when a world is opened.",
			"Records the river current in new Realistic Hydrology chunks. Chunks generated while this is off never get one.").define("recordFlowField", true);
		STEP_LIFT = builder.comment("Boats pushed underwater by a river step rise again while the player paddles upstream.").define("navigableWaterfalls", true);
		BOAT_DRIFT = builder.comment("Rivers carry boats along.").define("boatDrift", true);
		SHOW_TRACES = builder.comment("Small dots on the water show which way a river flows.").define("syncVisuals", true);
		SPEC = builder.build();
	}

	private static final DeferredRegister<AttachmentType<?>> TYPES = DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, "reterraforged");
	private static final DeferredHolder<AttachmentType<?>, AttachmentType<ChunkCurrent>> FIELD = TYPES.register("river_current_v1",
		() -> AttachmentType.builder(() -> ChunkCurrent.EMPTY).serialize(new IAttachmentSerializer<ByteArrayTag, ChunkCurrent>() {
			@Override
			public ChunkCurrent read(IAttachmentHolder holder, ByteArrayTag tag, HolderLookup.Provider provider) {
				return ChunkCurrent.decode(tag.getAsByteArray());
			}

			@Override
			public @Nullable ByteArrayTag write(ChunkCurrent current, HolderLookup.Provider provider) {
				return current.isEmpty() ? null : new ByteArrayTag(current.encode());
			}
		}).copyHandler((current, holder, provider) -> current).build());

	/** What the running server does with currents, 0 in a world without them. */
	private static volatile int serverOptions;
	private static volatile Seen seen = new Seen(new WeakReference<>(null), 0);
	private static volatile IPayloadHandler<CurrentPayload> clientHandler;

	private NeoForgeCurrents() {
	}

	/** The level in which this client was told of a current, and what its server does with them. */
	private record Seen(WeakReference<Level> level, int options) {
	}

	public static void register(IEventBus modEventBus, ModContainer container) {
		TYPES.register(modEventBus);
		container.registerConfig(ModConfig.Type.COMMON, SPEC, "reterraforged-currents.toml");
		modEventBus.addListener(NeoForgeCurrents::registerPayload);
		NeoForge.EVENT_BUS.addListener(NeoForgeCurrents::serverStarts);
		NeoForge.EVENT_BUS.addListener(NeoForgeCurrents::serverStopped);
		NeoForge.EVENT_BUS.addListener(NeoForgeCurrents::chunkSent);
		CurrentHooks.bind((chunk, current) -> chunk.setData(FIELD, current), NeoForgeCurrents::moveBoat);
	}

	/** Binds what a client does with a current, during its initialization. */
	static void bindClient(IPayloadHandler<CurrentPayload> handler) {
		clientHandler = Objects.requireNonNull(handler, "handler");
	}

	private static void registerPayload(RegisterPayloadHandlersEvent event) {
		event.registrar(CurrentPayload.PROTOCOL_VERSION).optional().playToClient(CurrentPayload.TYPE, CurrentPayload.CODEC, (payload, context) -> {
			var handler = clientHandler;
			if (handler != null) {
				handler.handle(payload, context);
			}
		});
	}

	private static void serverStarts(ServerAboutToStartEvent event) {
		Preset preset = event.getServer().registryAccess().lookup(RTFRegistries.PRESET).flatMap(presets -> presets.get(Preset.KEY)).map(Holder::value).orElse(null);
		boolean currents = CurrentHooks.hasCurrents(preset);
		CurrentHooks.record(currents && RECORD_FLOW.get());
		serverOptions = currents ? (BOAT_DRIFT.get() ? DRIFT : 0) | (SHOW_TRACES.get() ? TRACES : 0) | (STEP_LIFT.get() ? STEPS : 0) : 0;
		checkBoats(serverOptions);
	}

	private static void serverStopped(ServerStoppedEvent event) {
		CurrentHooks.record(false);
		serverOptions = 0;
	}

	private static void checkBoats(int options) {
		if ((options & (DRIFT | STEPS)) != 0) {
			OptionalHooks.boatCurrents();
		}
	}

	private static void chunkSent(ChunkWatchEvent.Sent event) {
		int options = serverOptions;
		if (options == 0) {
			return;
		}
		ChunkCurrent current = current(event.getChunk());
		if (!current.isEmpty() && NetworkRegistry.hasChannel(event.getPlayer().connection, CurrentPayload.TYPE.id())) {
			PacketDistributor.sendToPlayer(event.getPlayer(), new CurrentPayload(event.getLevel().dimension().location(), event.getPos().x, event.getPos().z,
				current, options));
		}
	}

	/** Client thread, with a chunk of the level that the player is in. */
	static void accept(LevelChunk chunk, CurrentPayload payload) {
		Level level = chunk.getLevel();
		if (seen.level.get() != level) {
			seen = new Seen(new WeakReference<>(level), payload.options());
			checkBoats(payload.options());
		}
		chunk.setData(FIELD, payload.current());
	}

	/** What is done with currents in a level, 0 on a client that knows of none there. */
	static int options(Level level) {
		if (!level.isClientSide) {
			return serverOptions;
		}
		Seen now = seen;
		return now.level.get() == level ? now.options : 0;
	}

	static ChunkCurrent current(LevelChunk chunk) {
		return chunk.hasData(FIELD) ? chunk.getData(FIELD) : ChunkCurrent.EMPTY;
	}

	private static Vec3 moveBoat(Boat boat, Boat.Status status, Vec3 velocity, boolean forward, boolean backward) {
		Level level = boat.level();
		int options = options(level);
		if ((options & (DRIFT | STEPS)) == 0) {
			return velocity;
		}
		BlockPos pos = boat.blockPosition();
		LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		if (chunk == null) {
			return velocity;
		}
		ChunkCurrent current = current(chunk);
		int column = ChunkCurrent.column(pos.getX(), pos.getZ());
		byte flow = current.flow(column);
		if (flow == 0) {
			return velocity;
		}
		int surface = current.surface(column);
		double paddle = (forward ? 1 : 0) - (backward ? 1 : 0);
		Vec3 look = paddle == 0 ? Vec3.ZERO : boat.getLookAngle();
		double paddleX = paddle * look.x, paddleZ = paddle * look.z;
		Vec3 moved = velocity;
		if ((options & STEPS) != 0 && Math.abs(boat.getY() - surface) <= 3.0 && !chunk.getFluidState(pos).isEmpty()) {
			boolean underwater = status == Boat.Status.UNDER_WATER || status == Boat.Status.UNDER_FLOWING_WATER;
			double lift = CurrentHooks.stepLift(flow, underwater, CurrentHooks.paddlingUpstream(flow, paddleX, paddleZ));
			if (lift > 0 && lift > velocity.y) {
				moved = new Vec3(velocity.x, lift, velocity.z);
			}
		}
		if ((options & DRIFT) != 0 && status == Boat.Status.IN_WATER && boat.getY() >= surface + 0.15 && boat.getY() <= surface + 1.25
				&& CurrentHooks.isOpenWater(chunk, pos.atY(surface))) {
			double push = CurrentHooks.push(flow, velocity.x, velocity.z, paddleX, paddleZ);
			if (push > 0) {
				moved = velocity.add(push * ChunkCurrent.x(flow), 0, push * ChunkCurrent.z(flow));
			}
		}
		if (moved != velocity) {
			boat.setDeltaMovement(moved);
		}
		return moved;
	}
}
