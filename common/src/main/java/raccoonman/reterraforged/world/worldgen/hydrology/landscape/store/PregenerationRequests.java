package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;

/**
 * {@code pregeneration.requests}: the landmasses a player asked to have computed ahead of exploration and that are not done yet.
 * It is a file of its own, beside {@link LandmassWorldSettings}: it changes whenever a request is made or finished, far more often
 * than the settings, and damage to either must not cost the other. Provisional like the settings; same format, same handling: a
 * missing file is no requests, a damaged one is no requests and a warning.
 */
public final class PregenerationRequests {
	public static final String FILE_NAME = "pregeneration.requests";
	public static final int VERSION = 1;
	public static final int MAXIMUM_REQUESTS = 4096;
	private static final String KIND = "reterraforged-pregeneration-requests";

	/** The landmass at block (x, z), and with a radius above 0 every landmass with land within that many blocks of it. */
	public record Request(int x, int z, int radiusBlocks, FastMode mode) {
		public Request(int x, int z, int radiusBlocks) {
			this(x, z, radiusBlocks, FastMode.PRESET);
		}

		public Request {
			Objects.requireNonNull(mode);
			if (radiusBlocks < 0) {
				throw new IllegalArgumentException("A pregeneration radius is not negative");
			}
		}

		private boolean sameArea(Request other) {
			return this.x == other.x && this.z == other.z && this.radiusBlocks == other.radiusBlocks;
		}
	}

	public static final PregenerationRequests NONE = new PregenerationRequests(List.of(), List.of());

	private final List<Request> requests;
	private final List<StoreTextFile.Line> unknown;

	private PregenerationRequests(List<Request> requests, List<StoreTextFile.Line> unknown) {
		if (requests.size() > MAXIMUM_REQUESTS) {
			throw new IllegalArgumentException("More than " + MAXIMUM_REQUESTS + " pregeneration requests");
		}
		this.requests = List.copyOf(requests);
		this.unknown = List.copyOf(unknown);
	}

	/** In the order they were made. */
	public List<Request> requests() {
		return this.requests;
	}

	public PregenerationRequests with(Request request) {
		List<Request> next = new ArrayList<>();
		boolean replaced = false;
		for (Request existing : this.requests) {
			if (existing.sameArea(request)) {
				if (!replaced) next.add(request);
				replaced = true;
			} else next.add(existing);
		}
		if (!replaced) next.add(request);
		return new PregenerationRequests(next, this.unknown);
	}

	/** Removes the logical request, including any duplicate records from earlier writers. */
	public PregenerationRequests without(Request request) {
		List<Request> next = new ArrayList<>(this.requests);
		next.removeIf(request::sameArea);
		return new PregenerationRequests(next, this.unknown);
	}

	static PregenerationRequests load(Path directory, Consumer<String> warn) {
		Path file = directory.resolve(FILE_NAME);
		StoreTextFile.Content content = StoreTextFile.read(file, KIND, warn);
		if (content == null) {
			return NONE;
		}
		try {
			List<Request> requests = new ArrayList<>();
			List<StoreTextFile.Line> unknown = new ArrayList<>();
			for (StoreTextFile.Line line : content.lines()) {
				FastMode mode = switch (line.key()) {
					case "request" -> FastMode.PRESET;
					case "requestFull" -> FastMode.STANDARD;
					case "requestQuick" -> FastMode.FAST;
					default -> null;
				};
				if (mode != null) {
					String[] parts = line.value().split(",", -1);
					if (parts.length != 3) {
						throw new IllegalArgumentException("a request is x,z,radius");
					}
					requests.add(new Request(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), mode));
				} else {
					unknown.add(line);
				}
			}
			return new PregenerationRequests(requests, unknown);
		} catch (RuntimeException invalid) {
			warn.accept("The REALISTIC pregeneration requests " + file + " cannot be used (" + invalid.getMessage() + "); none are pending");
			return NONE;
		}
	}

	void save(Path directory) throws IOException {
		List<StoreTextFile.Line> lines = new ArrayList<>();
		for (Request request : this.requests) {
			String key = switch (request.mode()) {
				case PRESET -> "request";
				case STANDARD -> "requestFull";
				case FAST -> "requestQuick";
			};
			lines.add(new StoreTextFile.Line(key, request.x() + "," + request.z() + "," + request.radiusBlocks()));
		}
		lines.addAll(this.unknown);
		StoreTextFile.write(directory.resolve(FILE_NAME), KIND, VERSION, lines);
	}
}
