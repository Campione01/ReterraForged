package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static java.lang.invoke.MethodType.methodType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DrainageTile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;

/** Construction and packing access for the frozen 5c/5d fields that have no public codec API. */
final class StoredFormCoreAccess {
	private static final MethodHandle TERRACE_KEYS;
	private static final MethodHandle TERRACE_STRENGTHS;
	private static final MethodHandle TERRACE;
	private static final MethodHandle HEADER;
	private static final MethodHandle SHOULDER_VECTORS;
	private static final MethodHandle JOIN_KEYS;
	private static final MethodHandle JOIN_HEIGHTS;
	private static final MethodHandle WITH_JOINS;

	static {
		try {
			var lookup = MethodHandles.lookup();
			var terrace = MethodHandles.privateLookupIn(TerraceDrainage.class, lookup);
			TERRACE_KEYS = terrace.findGetter(TerraceDrainage.class, "columns", long[].class);
			TERRACE_STRENGTHS = terrace.findGetter(TerraceDrainage.class, "keep", byte[].class);
			TERRACE = terrace.findConstructor(TerraceDrainage.class, methodType(void.class, long[].class, byte[].class));
			HEADER = MethodHandles.privateLookupIn(StoredForm.Header.class, lookup).findConstructor(StoredForm.Header.class,
				methodType(void.class, double.class, double.class, double.class, int.class, int.class, double.class, ReadParameters.class,
					TerraceDrainage.class));
			SHOULDER_VECTORS = MethodHandles.privateLookupIn(ChannelVectors.class, lookup).findConstructor(ChannelVectors.class,
				methodType(void.class, int[].class, float[].class, float[].class, float[].class, float[].class, float[].class,
					int[].class, int[].class, byte[].class, byte[].class, int[].class, float[].class, float[].class, int[].class,
					double.class, double.class, int.class, int.class, int[].class, int[].class, float[].class));
			var joins = MethodHandles.privateLookupIn(DrainageTile.class, lookup);
			JOIN_KEYS = joins.findGetter(DrainageTile.class, "columns", long[].class);
			JOIN_HEIGHTS = joins.findGetter(DrainageTile.class, "heights", double[].class);
			WITH_JOINS = MethodHandles.privateLookupIn(StoredForm.Tile.class, lookup).findVirtual(StoredForm.Tile.class, "withJoins",
				methodType(StoredForm.Tile.class, DrainageTile.class));
		} catch (ReflectiveOperationException failure) {
			throw new ExceptionInInitializerError(failure);
		}
	}

	private StoredFormCoreAccess() {
	}

	static long[] terraceKeys(TerraceDrainage drainage) {
		try {
			return (long[]) TERRACE_KEYS.invokeExact(drainage);
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	static byte[] terraceStrengths(TerraceDrainage drainage) {
		try {
			return (byte[]) TERRACE_STRENGTHS.invokeExact(drainage);
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	static TerraceDrainage terrace(long[] keys, byte[] strengths) {
		try {
			return (TerraceDrainage) TERRACE.invokeExact(keys, strengths);
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	static StoredForm.Header withTerrace(StoredForm.Header header, TerraceDrainage drainage) {
		if (drainage == null) return header;
		try {
			return (StoredForm.Header) HEADER.invokeExact(header.originX, header.originZ, header.spacing, header.width, header.height,
				header.seaLevel, header.read, drainage);
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	/** The public factory already checked the stream, vertex and index columns. */
	static ChannelVectors withShoulder(ChannelVectors vectors, float[] shoulder) {
		if (shoulder == null) return vectors;
		try {
			return (ChannelVectors) SHOULDER_VECTORS.invokeExact(vectors.start, vectors.x, vectors.z, vectors.water, vectors.depth,
				vectors.width, vectors.order, vectors.receiving, vectors.end, vectors.kind, vectors.parent, vectors.age, vectors.lakeLevel,
				vectors.lakeNodes, vectors.indexOriginX, vectors.indexOriginZ, vectors.cellsX, vectors.cellsZ, vectors.cellStart,
				vectors.cellSegment, shoulder);
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	static RasterContainer.JoinedColumns joinedColumns(DrainageTile joins) {
		if (joins == null) return null;
		try {
			return new RasterContainer.JoinedColumns((long[]) JOIN_KEYS.invokeExact(joins), (double[]) JOIN_HEIGHTS.invokeExact(joins));
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	static StoredForm.Tile withJoins(StoredForm.Tile tile, RasterContainer.JoinedColumns columns) {
		if (columns == null) return tile;
		try {
			var joins = DrainageTile.fromColumns(columns.keys(), columns.heights());
			return (StoredForm.Tile) WITH_JOINS.invokeExact(tile, joins);
		} catch (Throwable failure) {
			throw accessFailure(failure);
		}
	}

	private static RuntimeException accessFailure(Throwable failure) {
		if (failure instanceof RuntimeException runtime) return runtime;
		if (failure instanceof Error error) throw error;
		return new IllegalStateException("Cannot reconstruct the frozen stored form", failure);
	}
}
