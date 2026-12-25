package raccoonman.reterraforged.neoforge.current;

import static net.minecraft.commands.Commands.literal;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Vector3f;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/** Client-only display; the chunk itself owns the data, so unload/dimension changes cannot retain a stale cache. */
public final class CurrentClient {
    private static final DustParticleOptions TRACE = new DustParticleOptions(new Vector3f(0.23f, 0.57f, 0.82f), 0.26f);
    private static final DustParticleOptions TRACE_TIP = new DustParticleOptions(new Vector3f(0.48f, 0.88f, 1f), 0.41f);
    private static final DustParticleOptions ARROW = new DustParticleOptions(new Vector3f(0.16f, 0.85f, 0.33f), 0.48f);
    private static final DustParticleOptions TIP = new DustParticleOptions(new Vector3f(1f, 0.83f, 0.24f), 0.54f);
    private static final RandomSource RANDOM = RandomSource.create();
    private static boolean particles = true;
    private static boolean debug;

    private CurrentClient() {}

    public static void register() {
        NeoForgeCurrents.bindClient((payload, context) -> {
            if (!(context.player().level() instanceof ClientLevel level) || level != Minecraft.getInstance().level
                || !level.dimension().location().equals(payload.dimension())) return;
            var chunk = level.getChunkSource().getChunkNow(payload.x(), payload.z());
            if (chunk != null) NeoForgeCurrents.accept(chunk, payload);
        });
        NeoForge.EVENT_BUS.addListener(CurrentClient::tick);
        NeoForge.EVENT_BUS.addListener(CurrentClient::registerCommands);
    }

    private static void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(literal("rtfcurrent")
            .then(literal("particles").executes(ctx -> {
                particles = !particles;
                ctx.getSource().sendSystemMessage(Component.translatable(particles ? "reterraforged.current.particles.on" : "reterraforged.current.particles.off"));
                return 1;
            }))
            .then(literal("debug").executes(ctx -> {
                debug = !debug;
                ctx.getSource().sendSystemMessage(Component.translatable(debug ? "reterraforged.current.debug.on" : "reterraforged.current.debug.off"));
                return 1;
            })));
    }

    private static void tick(ClientTickEvent.Post event) {
        if (!particles && !debug) return;
        Minecraft client = Minecraft.getInstance();
        ClientLevel level = client.level;
        if (level == null || client.player == null || client.isPaused() || (level.getGameTime() & 3L) != 0) return;
        BlockPos player = client.player.blockPosition();
        for (int attempt = 0; attempt < (debug ? 18 : 8); attempt++) {
            int x = player.getX() + RANDOM.nextInt(17) - 8, z = player.getZ() + RANDOM.nextInt(17) - 8;
            var chunk = NeoForgeCurrents.loaded(level, x, z);
            if (chunk == null || !NeoForgeCurrents.visuals(chunk)) continue;
            var field = NeoForgeCurrents.field(chunk);
            int i = ChunkCurrent.index(x, z);
            byte flow = field.flow(i);
            if (flow == 0) continue;
            int y = field.surface(i);
            if (Math.abs(y - player.getY()) > 9 || !level.isInWorldBounds(new BlockPos(x, y, z))) continue;
            BlockPos pos = new BlockPos(x, y, z);
            if (!NeoForgeCurrents.openWater(chunk, pos)) continue;
            double top = y + chunk.getFluidState(pos).getHeight(chunk, pos) + 0.04;
            double dx = ChunkCurrent.x(flow), dz = ChunkCurrent.z(flow);
            // The complete trace fits inside the validated surface column, including at a chunk edge.
            dot(level, debug ? ARROW : TRACE, x, top, z, dx, dz, -0.30);
            if (debug) dot(level, ARROW, x, top, z, dx, dz, 0.0);
            dot(level, debug ? TIP : TRACE_TIP, x, top, z, dx, dz, 0.30);
        }
    }

    private static void dot(ClientLevel level, DustParticleOptions type, int x, double y, int z, double dx, double dz, double along) {
        level.addParticle(type, x + 0.5 + dx * along, y, z + 0.5 + dz * along, 0, 0, 0);
    }
}
