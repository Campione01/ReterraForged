package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;

/**
 * {@code exploration.settings}: what the player decides about a world's exploration and may change while playing. None of it
 * belongs to the world's identity, and no landmass already computed depends on it: an entry records the node budget it was computed
 * with, so a change of the quality affects only landmasses not yet computed.
 * <p>
 * The exploration quality either follows the quality of the world's preset (the default) or is one the player chose in game. The
 * other fields are provisional (the in-game screen that edits them does not exist yet): whether background computation is paused,
 * how far ahead of a player landmasses are started, and how many workers background computation may use while the game is busy and
 * while it is idle (0: the game decides), plus the idle generation limits. Lines this build does not know are kept and written back.
 * <p>
 * {@code startAheadBlocks}: how many blocks ahead of a player landmasses are started. A file without the line means
 * {@link #DEFAULT_START_AHEAD_BLOCKS}; {@code 0} means no start ahead.
 * <p>
 * The file is written when the world is created and replaced atomically on every save. One that is missing or damaged is read as
 * the defaults, with a warning, and never fails the world.
 */
public final class LandmassWorldSettings {
	public static final String FILE_NAME = "exploration.settings";
	public static final int VERSION = 1;
	private static final String KIND = "reterraforged-exploration-settings";
	/** The start ahead of a file that does not name one. */
	public static final int DEFAULT_START_AHEAD_BLOCKS = 2048;
	public static final boolean DEFAULT_IDLE_GENERATION_ENABLED = true;
	public static final int DEFAULT_IDLE_TARGET_MSPT = 35;
	public static final int DEFAULT_IDLE_CPU_DUTY_PERCENT = 25;
	public static final int DEFAULT_IDLE_NEIGHBOUR_COUNT = 2;
	private static final String FOLLOW_PRESET = "PRESET";
	private static final IdleGeneration DEFAULT_IDLE = new IdleGeneration(DEFAULT_IDLE_GENERATION_ENABLED, DEFAULT_IDLE_TARGET_MSPT,
		DEFAULT_IDLE_CPU_DUTY_PERCENT, DEFAULT_IDLE_NEIGHBOUR_COUNT);
	private static final LandmassWorldSettings DEFAULTS = new LandmassWorldSettings(null, false, DEFAULT_START_AHEAD_BLOCKS, 0, 0, DEFAULT_IDLE, List.of());

	private final @Nullable FluvialQuality quality;
	private final int startAheadBlocks, busyWorkers, idleWorkers;
	private final boolean paused;
	private final IdleGeneration idleGeneration;
	private final List<StoreTextFile.Line> unknown;

	private LandmassWorldSettings(@Nullable FluvialQuality quality, boolean paused, int startAheadBlocks, int busyWorkers, int idleWorkers,
		IdleGeneration idleGeneration, List<StoreTextFile.Line> unknown) {
		if (startAheadBlocks < 0 || busyWorkers < 0 || idleWorkers < 0) {
			throw new IllegalArgumentException("Exploration settings are out of range");
		}
		this.quality = quality;
		this.paused = paused;
		this.startAheadBlocks = startAheadBlocks;
		this.busyWorkers = busyWorkers;
		this.idleWorkers = idleWorkers;
		this.idleGeneration = idleGeneration;
		this.unknown = List.copyOf(unknown);
	}

	/** The quality follows the preset, nothing is paused, the default start ahead, the game decides the workers. */
	public static LandmassWorldSettings defaults() {
		return DEFAULTS;
	}

	/** The quality the player chose in game; null while the exploration quality follows the preset's. */
	public @Nullable FluvialQuality quality() {
		return this.quality;
	}

	public boolean followsPreset() {
		return this.quality == null;
	}

	/** The node budget landmasses are computed with from now on, in a world whose preset has {@code presetQuality}. */
	public int nodeBudget(FluvialQuality presetQuality) {
		return (this.quality != null ? this.quality : Objects.requireNonNull(presetQuality)).nodeBudget();
	}

	public boolean paused() {
		return this.paused;
	}

	/** Blocks ahead of a player that landmasses are started; 0: no start ahead. */
	public int startAheadBlocks() {
		return this.startAheadBlocks;
	}

	public int busyWorkers() {
		return this.busyWorkers;
	}

	public int idleWorkers() {
		return this.idleWorkers;
	}

	public boolean idleGenerationEnabled() {
		return this.idleGeneration.enabled();
	}

	public int idleTargetMspt() {
		return this.idleGeneration.targetMspt();
	}

	public int idleCpuDutyPercent() {
		return this.idleGeneration.cpuDutyPercent();
	}

	public int idleNeighbourCount() {
		return this.idleGeneration.neighbourCount();
	}

	/** @param quality a quality of the player's choice, or null to follow the preset's again */
	public LandmassWorldSettings withQuality(@Nullable FluvialQuality quality) {
		return new LandmassWorldSettings(quality, this.paused, this.startAheadBlocks, this.busyWorkers, this.idleWorkers, this.idleGeneration, this.unknown);
	}

	public LandmassWorldSettings withPaused(boolean paused) {
		return new LandmassWorldSettings(this.quality, paused, this.startAheadBlocks, this.busyWorkers, this.idleWorkers, this.idleGeneration, this.unknown);
	}

	public LandmassWorldSettings withStartAheadBlocks(int startAheadBlocks) {
		return new LandmassWorldSettings(this.quality, this.paused, startAheadBlocks, this.busyWorkers, this.idleWorkers, this.idleGeneration, this.unknown);
	}

	public LandmassWorldSettings withWorkers(int busyWorkers, int idleWorkers) {
		return new LandmassWorldSettings(this.quality, this.paused, this.startAheadBlocks, busyWorkers, idleWorkers, this.idleGeneration, this.unknown);
	}

	public LandmassWorldSettings withIdleGeneration(boolean enabled, int targetMspt, int cpuDutyPercent, int neighbourCount) {
		return new LandmassWorldSettings(this.quality, this.paused, this.startAheadBlocks, this.busyWorkers, this.idleWorkers,
			new IdleGeneration(enabled, targetMspt, cpuDutyPercent, neighbourCount), this.unknown);
	}

	static LandmassWorldSettings load(Path directory, Consumer<String> warn) {
		Path file = directory.resolve(FILE_NAME);
		StoreTextFile.Content content = StoreTextFile.read(file, KIND, warn);
		if (content == null) {
			if (!Files.exists(file)) {
				warn.accept("The REALISTIC exploration settings " + file + " are missing; the defaults apply until they are saved again");
			}
			return DEFAULTS;
		}
		try {
			FluvialQuality quality = null;
			int startAhead = DEFAULT_START_AHEAD_BLOCKS, busy = 0, idle = 0;
			boolean paused = false, idleEnabled = DEFAULT_IDLE_GENERATION_ENABLED;
			int idleTarget = DEFAULT_IDLE_TARGET_MSPT, idleDuty = DEFAULT_IDLE_CPU_DUTY_PERCENT, idleNeighbours = DEFAULT_IDLE_NEIGHBOUR_COUNT;
			List<StoreTextFile.Line> unknown = new ArrayList<>();
			for (StoreTextFile.Line line : content.lines()) {
				switch (line.key()) {
					case "quality" -> quality = line.value().equals(FOLLOW_PRESET) ? null : FluvialQuality.valueOf(line.value());
					case "paused" -> paused = parseBoolean(line);
					case "startAheadBlocks" -> startAhead = Integer.parseInt(line.value());
					case "busyWorkers" -> busy = Integer.parseInt(line.value());
					case "idleWorkers" -> idle = Integer.parseInt(line.value());
					case "idleGenerationEnabled" -> idleEnabled = parseBoolean(line);
					case "idleTargetMspt" -> idleTarget = Integer.parseInt(line.value());
					case "idleCpuDutyPercent" -> idleDuty = Integer.parseInt(line.value());
					case "idleNeighbourCount" -> idleNeighbours = Integer.parseInt(line.value());
					default -> unknown.add(line);
				}
			}
			return new LandmassWorldSettings(quality, paused, startAhead, busy, idle,
				new IdleGeneration(idleEnabled, idleTarget, idleDuty, idleNeighbours), unknown);
		} catch (RuntimeException invalid) {
			warn.accept("The REALISTIC exploration settings " + file + " cannot be used (" + invalid.getMessage() + "); the defaults apply until they are saved again");
			return DEFAULTS;
		}
	}

	private static boolean parseBoolean(StoreTextFile.Line line) {
		return switch (line.value()) {
			case "true" -> true;
			case "false" -> false;
			default -> throw new IllegalArgumentException(line.key() + " is neither true nor false");
		};
	}

	void save(Path directory) throws IOException {
		List<StoreTextFile.Line> lines = new ArrayList<>();
		lines.add(new StoreTextFile.Line("quality", this.quality == null ? FOLLOW_PRESET : this.quality.name()));
		lines.add(new StoreTextFile.Line("paused", Boolean.toString(this.paused)));
		lines.add(new StoreTextFile.Line("startAheadBlocks", Integer.toString(this.startAheadBlocks)));
		lines.add(new StoreTextFile.Line("busyWorkers", Integer.toString(this.busyWorkers)));
		lines.add(new StoreTextFile.Line("idleWorkers", Integer.toString(this.idleWorkers)));
		lines.add(new StoreTextFile.Line("idleGenerationEnabled", Boolean.toString(this.idleGenerationEnabled())));
		lines.add(new StoreTextFile.Line("idleTargetMspt", Integer.toString(this.idleTargetMspt())));
		lines.add(new StoreTextFile.Line("idleCpuDutyPercent", Integer.toString(this.idleCpuDutyPercent())));
		lines.add(new StoreTextFile.Line("idleNeighbourCount", Integer.toString(this.idleNeighbourCount())));
		lines.addAll(this.unknown);
		StoreTextFile.write(directory.resolve(FILE_NAME), KIND, VERSION, lines);
	}

	@Override
	public boolean equals(Object other) {
		return other == this || other instanceof LandmassWorldSettings settings && this.quality == settings.quality && this.paused == settings.paused
			&& this.startAheadBlocks == settings.startAheadBlocks && this.busyWorkers == settings.busyWorkers && this.idleWorkers == settings.idleWorkers
			&& this.idleGeneration.equals(settings.idleGeneration) && this.unknown.equals(settings.unknown);
	}

	@Override
	public int hashCode() {
		return Objects.hash(this.quality, this.paused, this.startAheadBlocks, this.busyWorkers, this.idleWorkers, this.idleGeneration, this.unknown);
	}

	@Override
	public String toString() {
		return "LandmassWorldSettings[quality=" + (this.quality == null ? "the preset's" : this.quality) + ", paused=" + this.paused + ", startAheadBlocks="
			+ this.startAheadBlocks + ", busyWorkers=" + this.busyWorkers + ", idleWorkers=" + this.idleWorkers + ", idleGeneration=" + this.idleGeneration
			+ ", other lines=" + this.unknown.size() + "]";
	}

	private record IdleGeneration(boolean enabled, int targetMspt, int cpuDutyPercent, int neighbourCount) {
		private IdleGeneration {
			if (targetMspt < 1 || targetMspt > 40 || cpuDutyPercent < 0 || cpuDutyPercent > 100 || neighbourCount < 0 || neighbourCount > 4) {
				throw new IllegalArgumentException("Idle exploration settings are out of range");
			}
		}
	}
}
