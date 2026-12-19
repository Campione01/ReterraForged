package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.file.Path;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveArcStorage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Exercise the same file owners from the solver fixtures without loading a world. */
public final class ScratchTestAdapter {
	private ScratchTestAdapter() {}

	static TerrainScratch scratch(Path path) {
		return new TerrainScratch(path, ArtifactFingerprint.hashUtf8("graph-pages"),
			dir -> java.nio.file.Files.getFileStore(dir).getUsableSpace());
	}

	public static AdaptiveArcStorage.Windowed arcs(Path path, int pageSize) {
		return new NativeAdaptiveArcStorage(scratch(path), pageSize);
	}

	public static SolveControl rollback(Path path) { return new Control(scratch(path), java.nio.channels.FileChannel::read); }

	/** Split the first transfer of each frame, keeping the same channel and production read loop. */
	public static SolveControl rollback(Path path, LongConsumer afterFirstByte) {
		return new Control(scratch(path), (channel, data, offset) -> {
			if (data.position() != 0) return channel.read(data, offset);
			int limit = data.limit();
			int count = channel.read(data.limit(1), offset);
			data.limit(limit);
			if (count == 1) afterFirstByte.accept(offset);
			return count;
		});
	}

	public static long openings(SolveControl control) { return ((Control) control).opened; }

	private static final class Control implements SolveControl, EpochRollbackPages.Provider {
		private final TerrainScratch scratch;
		private final RollbackStorage.Reader reader;
		private long opened;
		Control(TerrainScratch scratch, RollbackStorage.Reader reader) {
			this.scratch = scratch;
			this.reader = reader;
		}
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}
		@Override public EpochRollbackPages.Segment openRollback(long bytes) {
			var segment = RollbackStorage.open(this.scratch, bytes, this.reader);
			if (segment != null) this.opened++;
			return segment;
		}
	}
}
