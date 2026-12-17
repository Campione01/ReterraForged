package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.file.Path;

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

	public static SolveControl rollback(Path path) { return new Control(scratch(path)); }
	public static long openings(SolveControl control) { return ((Control) control).opened; }

	private static final class Control implements SolveControl, EpochRollbackPages.Provider {
		private final TerrainScratch scratch;
		private long opened;
		Control(TerrainScratch scratch) { this.scratch = scratch; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}
		@Override public EpochRollbackPages.Segment openRollback(long bytes) {
			var segment = RollbackStorage.open(this.scratch, bytes);
			if (segment != null) this.opened++;
			return segment;
		}
	}
}
