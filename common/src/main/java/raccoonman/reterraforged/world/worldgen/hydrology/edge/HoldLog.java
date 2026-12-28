package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ChunkPos;

/** One server hold, attributed to the first blocked chunk even if its tickets change. */
final class HoldLog {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	enum End {
		READY("land ready"), RETREAT("turned away"), DISMOUNT("dismounted"), TELEPORT("teleported"), LOST("lost");

		final String text;
		End(String text) { this.text = text; }
	}

	private final String kind;
	private final ChunkPos chunk;
	private final @Nullable String landmass;
	private final LongSupplier clock;
	private final long start;
	private final BiConsumer<Level, String> sink;

	static HoldLog begin(ServerPlayer player, Entity root, ChunkPos chunk, @Nullable String landmass) {
		String kind = root == player ? (player.isFallFlying() || player.getAbilities().flying || player.isSpectator() ? "flying" : "on foot")
			: root instanceof Boat ? "boat" : root instanceof LivingEntity ? "mount" : "vehicle";
		return new HoldLog(kind, chunk, landmass, System::nanoTime, LOGGER::log);
	}

	HoldLog(String kind, ChunkPos chunk, @Nullable String landmass, LongSupplier clock, BiConsumer<Level, String> sink) {
		this.kind = kind;
		this.chunk = chunk;
		this.landmass = landmass;
		this.clock = clock;
		this.start = clock.getAsLong();
		this.sink = sink;
	}

	void end(End reason) {
		long elapsed = this.clock.getAsLong() - this.start;
		this.sink.accept(elapsed > 30_000_000_000L ? Level.INFO : Level.DEBUG,
			String.format(Locale.ROOT, "REALISTIC hold %s chunk=[%d,%d]%s seconds=%.3f ended=%s",
				this.kind, this.chunk.x, this.chunk.z, this.landmass == null ? "" : " landmass=" + this.landmass,
				elapsed / 1e9, reason.text));
	}
}
