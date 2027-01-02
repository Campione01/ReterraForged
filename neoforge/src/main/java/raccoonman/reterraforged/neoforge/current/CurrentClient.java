package raccoonman.reterraforged.neoforge.current;

import org.joml.Vector3f;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentOptions;

/** Takes the currents a server sends and shows them as faint traces on the water around the player. */
public final class CurrentClient {
	private static final int INTERVAL_TICKS = 4, TRIES = 8, REACH_BLOCKS = 8, REACH_UP_BLOCKS = 9;
	/** A trace is two dots, the lighter one downstream, each this far from the middle of its column so that both lie on its water. */
	private static final double HALF_TRACE = 0.3, ABOVE_WATER = 0.04;
	private static final DustParticleOptions TAIL = new DustParticleOptions(new Vector3f(0.23F, 0.57F, 0.82F), 0.26F);
	private static final DustParticleOptions TIP = new DustParticleOptions(new Vector3f(0.48F, 0.88F, 1.0F), 0.41F);
	private static final RandomSource RANDOM = RandomSource.create();

	private CurrentClient() {
	}

	public static void register() {
		NeoForgeCurrents.bindClient((payload, context) -> {
			ClientLevel level = Minecraft.getInstance().level;
			if (level == null || context.player().level() != level || !level.dimension().location().equals(payload.dimension())) {
				return;
			}
			LevelChunk chunk = level.getChunkSource().getChunkNow(payload.chunkX(), payload.chunkZ());
			if (chunk != null) {
				NeoForgeCurrents.accept(chunk, payload);
			}
		});
		NeoForge.EVENT_BUS.addListener(CurrentClient::tick);
	}

	private static void tick(ClientTickEvent.Post event) {
		Minecraft client = Minecraft.getInstance();
		ClientLevel level = client.level;
		if (level == null || (NeoForgeCurrents.options(level) & CurrentOptions.TRACES) == 0 || client.player == null || client.isPaused()
				|| level.getGameTime() % INTERVAL_TICKS != 0) {
			return;
		}
		BlockPos player = client.player.blockPosition();
		for (int i = 0; i < TRIES; i++) {
			int x = player.getX() + RANDOM.nextInt(2 * REACH_BLOCKS + 1) - REACH_BLOCKS;
			int z = player.getZ() + RANDOM.nextInt(2 * REACH_BLOCKS + 1) - REACH_BLOCKS;
			LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
			if (chunk != null) {
				trace(level, chunk, x, z, player.getY());
			}
		}
	}

	private static void trace(ClientLevel level, LevelChunk chunk, int x, int z, int playerY) {
		ChunkCurrent current = NeoForgeCurrents.current(chunk);
		int column = ChunkCurrent.column(x, z);
		byte flow = current.flow(column);
		if (flow == 0 || Math.abs(current.surface(column) - playerY) > REACH_UP_BLOCKS) {
			return;
		}
		BlockPos water = new BlockPos(x, current.surface(column), z);
		if (!CurrentHooks.isOpenWater(chunk, water)) {
			return;
		}
		double y = water.getY() + chunk.getFluidState(water).getHeight(chunk, water) + ABOVE_WATER;
		if ((NeoForgeCurrents.options(level) & CurrentOptions.QUIET) != 0) {
			double strength = ChunkCurrent.strength(flow);
			if (RANDOM.nextDouble() < 0.2 + 0.45 * strength) {
				double speed = 0.2 + 0.2 * strength;
				// The darker dot has the colour of the water and cannot be made out alone.
				level.addParticle(TIP, x + 0.2 + RANDOM.nextDouble() * 0.6, y, z + 0.2 + RANDOM.nextDouble() * 0.6,
					speed * ChunkCurrent.x(flow), 0, speed * ChunkCurrent.z(flow));
			}
			return;
		}
		double dx = HALF_TRACE * ChunkCurrent.x(flow), dz = HALF_TRACE * ChunkCurrent.z(flow);
		level.addParticle(TAIL, x + 0.5 - dx, y, z + 0.5 - dz, 0, 0, 0);
		level.addParticle(TIP, x + 0.5 + dx, y, z + 0.5 + dz, 0, 0, 0);
	}
}
