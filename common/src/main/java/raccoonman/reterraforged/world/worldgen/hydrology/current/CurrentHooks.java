package raccoonman.reterraforged.world.worldgen.hydrology.current;

import java.util.Objects;
import java.util.function.BiConsumer;

import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.Vec3;

/** Loader integration; an unbound loader does no chunk work. No sampling or world load occurs during a boat tick. */
public final class CurrentHooks {
    private static volatile BiConsumer<ChunkAccess, ChunkCurrent> publisher;
    private static volatile BoatMotion boatMotion;
    private static volatile boolean recording;

    private CurrentHooks() {}

    public static void bind(BiConsumer<ChunkAccess, ChunkCurrent> publisher, BoatMotion boatMotion) {
        CurrentHooks.publisher = Objects.requireNonNull(publisher);
        CurrentHooks.boatMotion = Objects.requireNonNull(boatMotion);
    }

    public static void record(boolean enabled) { recording = enabled; }

    public static boolean collecting() { return recording && publisher != null; }

    public static void publish(ChunkAccess chunk, ChunkCurrent current) {
        var sink = publisher;
        if (sink != null) sink.accept(chunk, current);
    }

    public static Vec3 moveBoat(Boat boat, Boat.Status status, Vec3 velocity, boolean forward, boolean backward) {
        var motion = boatMotion;
        return motion == null ? velocity : motion.apply(boat, status, velocity, forward, backward);
    }

    @FunctionalInterface
    public interface BoatMotion {
        Vec3 apply(Boat boat, Boat.Status status, Vec3 velocity, boolean forward, boolean backward);
    }

    /** Manual upstream input opposes the stored downstream flow. */
    public static boolean paddlingUpstream(byte flow, double paddleX, double paddleZ) {
        return flow != 0 && ChunkCurrent.x(flow) * paddleX + ChunkCurrent.z(flow) * paddleZ < -1.0e-5;
    }

    /** Small vertical assistance for a manually rowed boat that has dipped under a REALISTIC river step. */
    public static double stepLift(byte flow, boolean underwater, boolean paddlingUpstream, boolean enabled) {
        return enabled && underwater && paddlingUpstream && flow != 0 ? 0.3 : 0.0;
    }

    /** Bounded drift; upstream paddle input is never cancelled or given an artificial downstream speed floor. */
    public static double push(byte flow, double vx, double vz, double paddleX, double paddleZ) {
        if (flow == 0 || paddlingUpstream(flow, paddleX, paddleZ)) return 0;
        double x = ChunkCurrent.x(flow), z = ChunkCurrent.z(flow);
        double strength = ChunkCurrent.strength(flow);
        return Math.max(0, Math.min(0.008 * strength, 0.065 * strength - (vx * x + vz * z)));
    }
}
