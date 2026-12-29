package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static java.lang.invoke.MethodType.methodType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeRidge;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeltas;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverFans;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLevees;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SparseColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Adapts the single-pass FAST solve to the standard stored form. */
public final class FastPreparation {
	// Three columns of the input, the runoff, five of the state, three of the routing, three of the river network. The surface and the
	// correction of the stored form come behind the last ones.
	private static final int WORDS = 15;
	// Three columns of the frame, two of the input, the flags of the state, the rock, the directions of the routing, the order of the rivers,
	// the flags of the stored form, the marks of sediment at the sea.
	private static final int FLAGS = 11;
	// What follows the terrain and not the lattice: rivers, the lists of the lakes, pages of a traversal, the queue of the conditioning,
	// the sediment at the sea. The stored tiles, 8.7 bytes a node, stand here and in the columns of the network that have gone.
	private static final int TERRAIN_BYTES = 10;
	/**
	 * Heap bytes that a solve holds at its largest for each node of its lattice, without the climate and the ends of its columns. A
	 * traversal that needs more tells the owner of its stack ({@link FastRealistic.StackOwner}).
	 */
	public static final int BYTES_PER_NODE = WORDS * Float.BYTES + FLAGS + TERRAIN_BYTES;
	/** The same once the stored form is complete: the input, the state, the routing, the tiles and the rivers, without a river table. */
	public static final int KEPT_BYTES_PER_NODE = 66;
	/** Forecast before the lines exist. The pack reserves the actual rows and types separately. */
	private static final int TABLE_BYTES_PER_NODE = 1;
	private static final PreparedPacker PACKER = FrozenCorePacking::pack;

	private FastPreparation() {
	}

	/** Packs a FAST solve for an admitted, enclosed owned-divide lattice. */
	public static HydrologyResult solve(HydrologyInput input) { return solve(input, false).result(); }

	/** The packed result and the final routing and network used to place its rill companion. */
	public record Detailed(HydrologyResult result, ErosionState terrain, FlowRouting routing, ChannelNetwork network) {}

	public static Detailed solveDetailed(HydrologyInput input) { return solve(input, true); }

	private static Detailed solve(HydrologyInput input, boolean retainRouting) {
		requireOwnedDivide(input);
		var routed = FastRealistic.solveForPreparation(input, retainRouting);
		var fast = routed.result();
		var terrain = fast.terrain();
		var network = fast.network();
		var routing = routed.routing();
		var rivers = routed.rivers();
		var statistics = new LinkedHashMap<String, Object>();
		if (routed.runoffReceipt() != null) statistics.put("climateRunoff", routed.runoffReceipt());
		input.control.progress("stored form", 0.0);
		var stored = pack(input, fast);
		if (terrain.fans != null) RiverFans.release(terrain, input.control);
		// The deltas find room where the packed columns were.
		routed = null;
		fast = null;
		if (rivers != null) stored = withDeltas(input, stored, rivers, statistics);
		// Place of RiverPieces.MOUTHS: after the deltas, which choose their mouths first.
		var result = FrozenCorePacking.result(stored, statistics);
		input.control.check();
		input.control.progress("stored form", 1.0);
		return new Detailed(result, terrain, routing, network);
	}

	/** Heap bytes that these regions leave empty behind the columns of a solve, those of the climate and of the stored lake numbers included. */
	public static long endBytes(int nodes, HeapRegions regions) {
		// The network borrows the input kinds, then releases its ocean mask before the writer builds its own.
		return columnEnds(nodes, regions) + regions.array(Long.BYTES * Math.ceilDiv((long) nodes, Long.SIZE));
	}

	private static long columnEnds(int nodes, HeapRegions regions) {
		return (WORDS + 1) * regions.end((long) Float.BYTES * nodes) + regions.end((long) Short.BYTES * nodes) + FLAGS * regions.end(nodes)
			+ startBytes(nodes, regions);
	}

	static long startBytes(int nodes, HeapRegions regions) {
		return RiverPieces.STARTS.on() ? regions.array(Long.BYTES * Math.ceilDiv((long) nodes, Long.SIZE)) : 0;
	}

	/**
	 * Heap bytes that a solve holds at its largest, traversals included and the climate not.
	 *
	 * @param land nodes of the lattice that its traversals reach
	 * @param lakeNodes those of them that lie in lakes
	 * @param valleyWidth the player's setting, 1 for the usual width
	 * @param spacing blocks between two nodes
	 */
	public static long peakBytes(int nodes, int land, int lakeNodes, double valleyWidth, int spacing, HeapRegions regions) {
		long solve = Math.max((long) BYTES_PER_NODE * nodes + endBytes(nodes, regions), StackWorkspace.most(nodes, land, lakeNodes, valleyWidth, regions));
		return RiverDeltas.enabled() ? Math.max(solve, keptBytes(nodes, regions) + RiverDeltas.mostBytes(spacing)) : solve;
	}

	/** {@link #KEPT_BYTES_PER_NODE} with the river table, where new landmasses get one. */
	public static int keptBytesPerNode() { return KEPT_BYTES_PER_NODE + (RiverPieces.table() ? TABLE_BYTES_PER_NODE : 0); }

	/** Heap bytes once the stored form is complete. */
	private static long keptBytes(int nodes, HeapRegions regions) { return (long) keptBytesPerNode() * nodes + endBytes(nodes, regions); }

	/** The deltas follow when everything of the solve but the kept columns has gone. */
	private static StoredForm withDeltas(HydrologyInput input, StoredForm stored, RiverDeltas.Rivers rivers, Map<String, Object> statistics) {
		int nodes = input.width * input.height;
		var regions = ErosionSolver.regions(input.control);
		long table = stored.vectors.table == null ? 0L : stored.vectors.table.bytes();
		long kept = (long) KEPT_BYTES_PER_NODE * nodes + columnEnds(nodes, regions) + FluvialReader.publicationReaderBytes(stored);
		long room = (long) BYTES_PER_NODE * nodes + endBytes(nodes, regions) - kept - table;
		var owner = input.control instanceof FastRealistic.StackOwner account ? account : null;
		return RiverDeltas.grow(input, stored, rivers, List.of(), new RiverDeltas.Account() {
			@Override public boolean takeIfFree(long bytes) {
				if (bytes > room) return false;
				this.take(bytes);
				return true;
			}

			@Override public void take(long bytes) {
				if (owner != null) owner.fastStackBytes(bytes == 0 ? 0L : Math.addExact(kept, bytes));
			}
		}, BlockCompositionAssembly.Lease.none(), statistics);
	}

	private static void requireOwnedDivide(HydrologyInput input) {
		if (input.boundaryMode != HydrologyInput.BoundaryMode.OWNED_DIVIDE) {
			throw new UnsupportedDomainException("FAST preparation requires an owned-divide lattice");
		}
	}

	private static StoredForm pack(HydrologyInput input, FastRealistic.Result fast) {
		var read = new ReadParameters();
		input.read.asMap().forEach((name, value) -> read.set(name, String.valueOf(value)));
		read.riserWidth = ReadParameters.DEFAULT_RISER_WIDTH;
		read.heldBetweenRivers = fast.network().params.naturalCourses;
		read.floorShore = fast.terrain().floorRule != null;
		read.biomeRiverBeds = fast.network().params.naturalCourses;
		var header = new StoredForm.Header(input.originX, input.originZ, input.spacing,
			input.width, input.height, input.seaLevel, read);
		var shore = (fast.network().params.naturalCourses || fast.terrain().fans != null) ? ShoreDeposits.of(input, fast) : ShoreDeposits.NONE;
		return PACKER.pack(header, fast.terrain(), fast.network(), fast.correction(), fast.surface(),
			fast.flags(), fast.lakes(), fast.rock(), shore, input);
	}

	/**
	 * Sediment on land whose nodes shape blocks beside the sea, stored as a full solve stores it: the reader then lets it build no land
	 * where the sea was. Farther inland the marks would change nothing.
	 *
	 * @param details the second flags of every node, or null without any
	 * @param laid blocks of sediment on every node, or null without any
	 */
	private record ShoreDeposits(@Nullable byte[] details, @Nullable SparseColumn laid) {
		static final ShoreDeposits NONE = new ShoreDeposits(null, null);
		/** Two nodes that shape the same block are at most this many rows or columns apart. */
		private static final int REACH_NODES = 3;

		static ShoreDeposits of(HydrologyInput input, FastRealistic.Result fast) {
			byte[] flags = fast.flags(), details = null;
			var fans = fast.terrain().fans;
			if (fans != null) {
				details = new byte[flags.length];
				for (int i = fans.next(0); i >= 0; i = fans.next(i + 1)) details[i] = StoredForm.CORRIDOR;
				if (!fast.network().params.naturalCourses) return new ShoreDeposits(details, null);
			}
			details = RiverLevees.details(input, fast.terrain(), flags, details);
			SparseColumn laid = null;
			for (int i = 0; i < flags.length; i++) {
				if ((i & 0xffff) == 0) input.control.check();
				// Erosion only lowers, and a filled hollow has its own flag.
				float raised = fast.correction()[i];
				if (!(raised > 0F) || (flags[i] & (StoredForm.OCEAN | StoredForm.OUTSIDE | StoredForm.LAKE | StoredForm.FILLED)) != 0
					|| !besideSea(flags, input.width, input.height, i)) continue;
				if (laid == null) {
					if (details == null) details = new byte[flags.length];
					laid = new SparseColumn(flags.length, 0F);
				}
				details[i] |= StoredForm.RAISED;
				laid.set(i, raised);
			}
			return details == null ? NONE : new ShoreDeposits(details, laid);
		}

		private static boolean besideSea(byte[] flags, int width, int height, int node) {
			int x = node % width, z = node / width;
			for (int j = Math.max(0, z - REACH_NODES); j <= Math.min(height - 1, z + REACH_NODES); j++) {
				for (int i = Math.max(0, x - REACH_NODES); i <= Math.min(width - 1, x + REACH_NODES); i++) {
					if ((flags[j * width + i] & StoredForm.OCEAN) != 0) return true;
				}
			}
			return false;
		}
	}

	public static final class UnsupportedDomainException extends IllegalArgumentException {
		private static final long serialVersionUID = 1L;

		UnsupportedDomainException(String detail) {
			super(detail);
		}
	}

	@FunctionalInterface
	private interface PreparedPacker {
		StoredForm pack(StoredForm.Header header, ErosionState state, ChannelNetwork network,
			float[] correction, float[] elevation, byte[] flags, short[] lake, byte[] rock, ShoreDeposits shore,
			HydrologyInput input);
	}

	/** Temporary access to frozen v2 packers until HydrologyResult.packPrepared is available. */
	private static final class FrozenCorePacking {
		private static final MethodHandle BUILD_TILES;
		private static final MethodHandle BUILD_VECTORS;
		private static final MethodHandle RESULT;

		static {
			try {
				var lookup = MethodHandles.lookup();
				BUILD_TILES = MethodHandles.privateLookupIn(StoredForm.class, lookup).findStatic(StoredForm.class, "buildTiles",
					methodType(StoredForm.Tile[].class, StoredForm.Header.class, float[].class, float[].class,
						byte[].class, short[].class, byte[].class, byte[].class, byte[].class, SparseColumn.class));
				BUILD_VECTORS = MethodHandles.privateLookupIn(ChannelVectors.class, lookup).findStatic(ChannelVectors.class, "build",
					methodType(ChannelVectors.class, ChannelNetwork.class, ErosionState.class, ReadParameters.class,
						double.class, double.class));
				RESULT = MethodHandles.privateLookupIn(HydrologyResult.class, lookup).findConstructor(HydrologyResult.class,
					methodType(void.class, boolean.class, String.class, StoredForm.class, Map.class, int.class));
			} catch (ReflectiveOperationException failure) {
				throw new ExceptionInInitializerError(failure);
			}
		}

		private static StoredForm pack(StoredForm.Header header, ErosionState state, ChannelNetwork network,
			float[] correction, float[] elevation, byte[] flags, short[] lake, byte[] rock, ShoreDeposits shore,
			HydrologyInput input) {
			var control = input.control;
			try {
				control.check();
				var tiles = (StoredForm.Tile[]) BUILD_TILES.invokeExact(header, correction, elevation, flags, lake, rock,
					(byte[]) null, shore.details(), shore.laid());
				control.check();
				var vectors = (ChannelVectors) BUILD_VECTORS.invokeExact(network, state, header.read, header.originX, header.originZ);
				LakeRidge.shape(header, tiles, vectors, state, control);
				return RiverTable.lay(new StoredForm(header, tiles, vectors), network, input);
			} catch (RuntimeException | Error failure) {
				throw failure;
			} catch (Throwable failure) {
				throw new IllegalStateException("Cannot pack FAST preparation with the frozen v2 stored form", failure);
			}
		}

		private static HydrologyResult result(StoredForm stored, Map<String, Object> statistics) {
			try {
				return (HydrologyResult) RESULT.invokeExact(false, (String) null, stored, statistics, 0);
			} catch (RuntimeException | Error failure) {
				throw failure;
			} catch (Throwable failure) {
				throw new IllegalStateException("Cannot make the FAST result with the frozen v2 constructor", failure);
			}
		}
	}
}
