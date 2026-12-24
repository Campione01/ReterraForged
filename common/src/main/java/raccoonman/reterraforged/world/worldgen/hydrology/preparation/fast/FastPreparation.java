package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static java.lang.invoke.MethodType.methodType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Adapts the single-pass FAST solve to the standard stored form. */
public final class FastPreparation {
	private static final PreparedPacker PACKER = FrozenCorePacking::pack;

	private FastPreparation() {
	}

	/** Packs a FAST solve for an admitted, enclosed owned-divide lattice. */
	public static HydrologyResult solve(HydrologyInput input) {
		requireOwnedDivide(input);
		return pack(input, FastRealistic.solveForPreparation(input, false));
	}

	/** The packed result and the final routing and network used to place its rill companion. */
	public record Detailed(HydrologyResult result, ErosionState terrain, FlowRouting routing, ChannelNetwork network) {}

	public static Detailed solveDetailed(HydrologyInput input) {
		requireOwnedDivide(input);
		var routed = FastRealistic.solveForPreparation(input, true);
		var fast = routed.result();
		return new Detailed(pack(input, routed), fast.terrain(), routed.routing(), fast.network());
	}

	private static void requireOwnedDivide(HydrologyInput input) {
		if (input.boundaryMode != HydrologyInput.BoundaryMode.OWNED_DIVIDE) {
			throw new UnsupportedDomainException("FAST preparation requires an owned-divide lattice");
		}
	}

	private static HydrologyResult pack(HydrologyInput input, FastRealistic.Routed routed) {
		var fast = routed.result();
		input.control.progress("stored form", 0.0);
		var read = new ReadParameters();
		input.read.asMap().forEach((name, value) -> read.set(name, String.valueOf(value)));
		read.riserWidth = ReadParameters.DEFAULT_RISER_WIDTH;
		var header = new StoredForm.Header(input.originX, input.originZ, input.spacing,
			input.width, input.height, input.seaLevel, read);
		Map<String, Object> statistics = routed.runoffReceipt() == null ? Map.of() : Map.of("climateRunoff", routed.runoffReceipt());
		var result = PACKER.pack(header, fast.terrain(), fast.network(), fast.correction(), fast.surface(),
			fast.flags(), fast.lakes(), fast.rock(), statistics, input.control);
		input.control.progress("stored form", 1.0);
		return result;
	}

	public static final class UnsupportedDomainException extends IllegalArgumentException {
		private static final long serialVersionUID = 1L;

		UnsupportedDomainException(String detail) {
			super(detail);
		}
	}

	@FunctionalInterface
	private interface PreparedPacker {
		HydrologyResult pack(StoredForm.Header header, ErosionState state, ChannelNetwork network,
			float[] correction, float[] elevation, byte[] flags, short[] lake, byte[] rock,
			Map<String, Object> statistics, SolveControl control);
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
						byte[].class, short[].class, byte[].class));
				BUILD_VECTORS = MethodHandles.privateLookupIn(ChannelVectors.class, lookup).findStatic(ChannelVectors.class, "build",
					methodType(ChannelVectors.class, ChannelNetwork.class, ErosionState.class, ReadParameters.class,
						double.class, double.class));
				RESULT = MethodHandles.privateLookupIn(HydrologyResult.class, lookup).findConstructor(HydrologyResult.class,
					methodType(void.class, boolean.class, String.class, StoredForm.class, Map.class, int.class));
			} catch (ReflectiveOperationException failure) {
				throw new ExceptionInInitializerError(failure);
			}
		}

		private static HydrologyResult pack(StoredForm.Header header, ErosionState state, ChannelNetwork network,
			float[] correction, float[] elevation, byte[] flags, short[] lake, byte[] rock,
			Map<String, Object> statistics, SolveControl control) {
			try {
				control.check();
				var tiles = (StoredForm.Tile[]) BUILD_TILES.invokeExact(header, correction, elevation, flags, lake, rock);
				control.check();
				var vectors = (ChannelVectors) BUILD_VECTORS.invokeExact(network, state, header.read, header.originX, header.originZ);
				var stored = new StoredForm(header, tiles, vectors);
				var result = (HydrologyResult) RESULT.invokeExact(false, (String) null, stored, statistics, 0);
				control.check();
				return result;
			} catch (RuntimeException | Error failure) {
				throw failure;
			} catch (Throwable failure) {
				throw new IllegalStateException("Cannot pack FAST preparation with the frozen v2 stored form", failure);
			}
		}
	}
}
