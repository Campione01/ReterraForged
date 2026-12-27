package raccoonman.reterraforged.world.worldgen.densityfunction;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BinaryOperator;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import org.jetbrains.annotations.Nullable;

import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import raccoonman.reterraforged.RTFCommon;

/**
 * Proves from the data of a noise router that a chunk holds nothing but air from some height on.
 * <p>Every function of the router gets the lowest and the highest value it can take while y runs from that height to the top of the
 * world and the ground lies between the lowest and the highest column of the chunk. Noises, and whatever is read beside the chunk, can
 * have any value. So the final density is proven to stay below zero only where the rest of it does that by itself: in RTF's router the
 * depth below the ground, which is negative from the first block above the ground on, and which caves only ever lower.
 * <p>A router is not read at all when it holds a function that is neither Minecraft's nor RTF's nor one of those of Lithostitched that
 * answer from the block alone, or a cache whose answer for one block depends on the blocks asked before it.
 */
public final class AirProof {
	/**
	 * Gives every function as it is computed. Where a mod has changed one through Lithostitched, what stands in its place writes the old one
	 * as its data, but hands the changed one on when it is mapped.
	 */
	private static final DensityFunction.Visitor AS_COMPUTED = function -> function;
	/** Data may print a float with fewer digits than the generator uses, and interpolation rounds. */
	private static final double MARGIN = 1.0E-6;
	/** The density above which NoiseChunk.computePreliminarySurfaceLevel sees a surface. */
	private static final double SURFACE_DENSITY = 0.390625;
	/**
	 * This many blocks above the higher of two water levels Aquifer.calculatePressure is below -2, where it no longer asks for the
	 * barrier noise that could turn it into stone.
	 */
	static final int AQUIFER_REACH_BLOCKS = 5;

	private final Node density;
	private final Node surface;
	private final AtomicBoolean reported = new AtomicBoolean();

	private AirProof(Node density, Node surface) {
		this.density = density;
		this.surface = surface;
	}

	/** The proof for this router as it stands in the noise settings, or null (with a line in the log) when it cannot be read. */
	@Nullable
	public static AirProof of(NoiseRouter router) {
		Reader reader = new Reader();
		AirProof proof = new AirProof(reader.read(router.finalDensity()), reader.read(router.initialDensityWithoutJaggedness()));
		// Asked while the blocks are filled as well. Their values do not matter here, but leaving out blocks must not change them.
		for (DensityFunction function : new DensityFunction[] { router.barrierNoise(), router.fluidLevelFloodednessNoise(),
				router.fluidLevelSpreadNoise(), router.lavaNoise(), router.erosion(), router.depth(), router.veinToggle(),
				router.veinRidged(), router.veinGap() }) {
			reader.read(function);
		}
		if (reader.refusal != null) {
			logFullHeight(reader.refusal);
			return null;
		}
		return proof;
	}

	/** Writes one line a world into the log: why its chunks get their noise up to the top although this proof would spare them the air. */
	public void reportFullHeight(String reason) {
		if (!this.reported.get() && this.reported.compareAndSet(false, true)) {
			logFullHeight(reason);
		}
	}

	private static void logFullHeight(String reason) {
		RTFCommon.LOGGER.info("Noise is computed up to the top of the world, the air above the ground included: {}", reason);
	}

	/**
	 * Whether the density leaves nothing but air and fluids from firstY on, and whether the aquifers of these blocks take no level from
	 * the surface that is higher than {@link #AQUIFER_REACH_BLOCKS} below firstY.
	 *
	 * @param topY the first block above the noise
	 * @param lowestGround, highestGround the ends of what {@link CellSampler.Field#HEIGHT} gives in the columns of the chunk
	 */
	public boolean airFrom(int firstY, int topY, double lowestGround, double highestGround) {
		Interval density = this.density.in(new Space(firstY, topY, lowestGround, highestGround));
		if (!(density.high < -MARGIN)) {
			return false;
		}
		Interval surface = this.surface.in(new Space(firstY - AQUIFER_REACH_BLOCKS + 1, topY, lowestGround, highestGround));
		return surface.high < SURFACE_DENSITY - MARGIN;
	}

	/** Where a density is asked: these blocks, in columns whose ground lies between these heights. */
	private record Space(int lowY, int highY, double lowGround, double highGround) {
	}

	private record Interval(double low, double high) {
		private static final Interval ANY = new Interval(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);

		private Interval rising(DoubleUnaryOperator function) {
			return new Interval(function.applyAsDouble(this.low), function.applyAsDouble(this.high));
		}

		private Interval plus(Interval other) {
			return new Interval(this.low + other.low, this.high + other.high);
		}

		private Interval times(Interval other) {
			double a = product(this.low, other.low), b = product(this.low, other.high);
			double c = product(this.high, other.low), d = product(this.high, other.high);
			return new Interval(Math.min(Math.min(a, b), Math.min(c, d)), Math.max(Math.max(a, b), Math.max(c, d)));
		}

		/** No function has an infinite value, only its bound is unknown, so zero times it is zero. */
		private static double product(double a, double b) {
			return a == 0.0 || b == 0.0 ? 0.0 : a * b;
		}

		private Interval min(Interval other) {
			return new Interval(Math.min(this.low, other.low), Math.min(this.high, other.high));
		}

		private Interval max(Interval other) {
			return new Interval(Math.max(this.low, other.low), Math.max(this.high, other.high));
		}

		private Interval hull(Interval other) {
			return new Interval(Math.min(this.low, other.low), Math.max(this.high, other.high));
		}

		private Interval magnitude() {
			double a = Math.abs(this.low), b = Math.abs(this.high);
			return new Interval(this.low <= 0.0 && this.high >= 0.0 ? 0.0 : Math.min(a, b), Math.max(a, b));
		}
	}

	/**
	 * @param fixed the same interval everywhere, or null
	 * @param readsY whether two blocks of one column can have two values
	 */
	private record Node(@Nullable Interval fixed, boolean readsY, @Nullable Function<Space, Interval> value) {
		private static Node fixed(Interval interval, boolean readsY) {
			return new Node(interval, readsY, null);
		}

		private static Node constant(double value) {
			return fixed(new Interval(value, value), false);
		}

		private Interval in(Space space) {
			return this.fixed != null ? this.fixed : this.value.apply(space);
		}

		private Node map(UnaryOperator<Interval> operation) {
			return this.fixed != null ? fixed(operation.apply(this.fixed), this.readsY)
				: new Node(null, this.readsY, space -> operation.apply(this.in(space)));
		}

		private Node with(Node other, BinaryOperator<Interval> operation) {
			boolean readsY = this.readsY || other.readsY;
			return this.fixed != null && other.fixed != null ? fixed(operation.apply(this.fixed, other.fixed), readsY)
				: new Node(null, readsY, space -> operation.apply(this.in(space), other.in(space)));
		}
	}

	/**
	 * How the noise chunk asks a function.
	 *
	 * @param everyBlock block after block while the chunk is filled, and not once into an array of its own
	 * @param ownColumns only in columns of the chunk
	 * @param flat always at y 0
	 */
	private record Place(boolean everyBlock, boolean ownColumns, boolean flat) {
	}

	private static final class Reader {
		@Nullable
		private String refusal;

		private Node read(DensityFunction function) {
			try {
				JsonElement data = DensityFunction.HOLDER_HELPER_CODEC.encodeStart(JsonOps.INSTANCE, function.mapAll(AS_COMPUTED)).getOrThrow();
				return this.read(data, new Place(true, true, false));
			} catch (RuntimeException failure) {
				// A function of another mod may have no data at all, and then fails in its own way.
				return this.refuse("a density function cannot be read as data (" + failure + ")");
			}
		}

		private Node refuse(String reason) {
			if (this.refusal == null) {
				this.refusal = reason;
			}
			return Node.fixed(Interval.ANY, true);
		}

		private Node read(JsonElement data, Place place) {
			if (data.isJsonPrimitive() && data.getAsJsonPrimitive().isNumber()) {
				return Node.constant(data.getAsDouble());
			}
			if (!data.isJsonObject() || !data.getAsJsonObject().has("type")) {
				return this.refuse("a density function reads " + data);
			}
			JsonObject function = data.getAsJsonObject();
			String type = function.get("type").getAsString();
			return switch (type) {
				case "minecraft:constant" -> Node.constant(function.get("argument").getAsDouble());
				// With the empty blender, the only one this proof is used for.
				case "minecraft:blend_alpha" -> Node.constant(1.0);
				case "minecraft:blend_offset" -> Node.constant(0.0);
				case "minecraft:blend_density" -> this.argument(function, place);

				case "minecraft:add" -> this.arguments(function, place, Interval::plus);
				case "minecraft:mul" -> this.arguments(function, place, Interval::times);
				case "minecraft:min" -> this.arguments(function, place, Interval::min);
				case "minecraft:max" -> this.arguments(function, place, Interval::max);
				case "minecraft:abs" -> this.argument(function, place).map(Interval::magnitude);
				case "minecraft:square" -> this.argument(function, place).map(value -> value.magnitude().rising(v -> v * v));
				case "minecraft:cube" -> this.rising(function, place, DensityFunction::cube);
				case "minecraft:half_negative" -> this.rising(function, place, DensityFunction::halfNegative);
				case "minecraft:quarter_negative" -> this.rising(function, place, DensityFunction::quarterNegative);
				case "minecraft:squeeze" -> this.rising(function, place, DensityFunction::squeeze);
				case "minecraft:clamp" -> {
					double min = function.get("min").getAsDouble(), max = function.get("max").getAsDouble();
					yield this.read(function.get("input"), place).map(value -> value.rising(v -> Mth.clamp(v, min, max)));
				}
				case "minecraft:range_choice" -> this.rangeChoice(function, place);
				case "minecraft:y_clamped_gradient" -> gradient(function, place);
				case "minecraft:spline" -> this.spline(function.get("spline"), place);

				// The corners of the noise cells: up to the block beside the chunk, and never outside of the values between them.
				case "minecraft:interpolated" -> this.argument(function, new Place(false, false, place.flat));
				case "minecraft:flat_cache" -> this.argument(function, new Place(false, place.ownColumns, true));
				case "minecraft:cache_2d" -> this.columnCache(function, place);
				case "minecraft:cache_once" -> {
					Node argument = this.argument(function, place);
					yield place.everyBlock ? this.refuse("cache_once is read block by block") : argument;
				}

				case "minecraft:noise", "minecraft:shift", "minecraft:shift_a", "minecraft:shift_b", "minecraft:old_blended_noise" -> this.noise(function, place);
				case "minecraft:shifted_noise" -> this.noise(function, place, "shift_x", "shift_y", "shift_z");
				case "minecraft:weird_scaled_sampler" -> this.noise(function, place, "input");

				case "reterraforged:cell" -> cell(function, place);
				case "reterraforged:noise" -> Node.fixed(Interval.ANY, false);
				case "reterraforged:clamp_to_nearest_unit" -> {
					int resolution = function.get("resolution").getAsInt();
					yield this.read(function.get("function"), place).map(value -> value.rising(v -> Double.isInfinite(v) ? v
						: new ClampToNearestUnit(DensityFunctions.constant(v), resolution).minValue()));
				}

				case "lithostitched:cellular" -> function.has("condition") ? this.refuse("a cellular density function has a condition")
					: Node.fixed(Interval.ANY, true);
				case "lithostitched:fast_noise" -> this.noise(function, place, "shift_x", "shift_y", "shift_z");
				case "lithostitched:shift" -> {
					// Its input is asked at another block, maybe beyond what the caches of the chunk hold.
					String input = function.getAsJsonObject("input").get("type").getAsString();
					yield input.equals("lithostitched:cellular") || input.equals("minecraft:noise")
						? this.noise(function, place, "input", "shift_x", "shift_y", "shift_z")
						: this.refuse("density function " + type + " moves " + input);
				}
				default -> this.refuse("density function " + type + " is not known");
			};
		}

		private Node argument(JsonObject function, Place place) {
			return this.read(function.get("argument"), place);
		}

		private Node arguments(JsonObject function, Place place, BinaryOperator<Interval> operation) {
			return this.read(function.get("argument1"), place).with(this.read(function.get("argument2"), place), operation);
		}

		/** The game's own formula, for one that never falls. */
		private Node rising(JsonObject function, Place place, UnaryOperator<DensityFunction> formula) {
			return this.argument(function, place).map(value -> value.rising(v -> formula.apply(DensityFunctions.constant(v)).maxValue()));
		}

		private Node rangeChoice(JsonObject function, Place place) {
			double min = function.get("min_inclusive").getAsDouble(), max = function.get("max_exclusive").getAsDouble();
			Node input = this.read(function.get("input"), place);
			Node inside = this.read(function.get("when_in_range"), place), outside = this.read(function.get("when_out_of_range"), place);
			return new Node(null, input.readsY || inside.readsY || outside.readsY, space -> {
				Interval value = input.in(space);
				if (value.low >= min + MARGIN && value.high < max - MARGIN) {
					return inside.in(space);
				}
				if (value.high < min - MARGIN || value.low >= max + MARGIN) {
					return outside.in(space);
				}
				return inside.in(space).hull(outside.in(space));
			});
		}

		/** Keeps one value for each column, that of the block asked first. */
		private Node columnCache(JsonObject function, Place place) {
			Node argument = this.argument(function, place);
			if (!argument.readsY || place.flat) {
				return argument;
			}
			return place.everyBlock ? this.refuse("cache_2d keeps a value that changes with the height") : Node.fixed(Interval.ANY, true);
		}

		private Node noise(JsonObject function, Place place, String... inputs) {
			for (String input : inputs) {
				// Lithostitched leaves out what is zero.
				if (function.has(input)) this.read(function.get(input), place);
			}
			return Node.fixed(Interval.ANY, true);
		}

		private static Node gradient(JsonObject function, Place place) {
			DensityFunction gradient = DensityFunctions.yClampedGradient(function.get("from_y").getAsInt(), function.get("to_y").getAsInt(),
				function.get("from_value").getAsDouble(), function.get("to_value").getAsDouble());
			Function<Space, Interval> ends = space -> {
				double low = at(gradient, space.lowY), high = at(gradient, space.highY);
				return new Interval(Math.min(low, high), Math.max(low, high));
			};
			return place.flat ? Node.fixed(ends.apply(new Space(0, 0, 0.0, 0.0)), true) : new Node(null, true, ends);
		}

		private static double at(DensityFunction function, int y) {
			return function.compute(new DensityFunction.SinglePointContext(0, y, 0));
		}

		private static Node cell(JsonObject function, Place place) {
			return place.ownColumns && function.get("field").getAsString().equals(CellSampler.Field.HEIGHT.getSerializedName())
				? new Node(null, false, space -> new Interval(space.lowGround, space.highGround))
				: Node.fixed(Interval.ANY, false);
		}

		/** Without slopes at its points a cubic spline never leaves their values. One with slopes is not followed further. */
		private Node spline(JsonElement data, Place place) {
			if (!data.isJsonObject()) {
				return Node.constant(data.getAsDouble());
			}
			JsonObject spline = data.getAsJsonObject();
			Node values = null;
			boolean sloped = false;
			for (JsonElement element : spline.getAsJsonArray("points")) {
				JsonObject point = element.getAsJsonObject();
				sloped |= point.get("derivative").getAsDouble() != 0.0;
				Node value = this.spline(point.get("value"), place);
				values = values == null ? value : values.with(value, Interval::hull);
			}
			boolean readsY = this.read(spline.get("coordinate"), place).readsY | values.readsY;
			return sloped ? Node.fixed(Interval.ANY, readsY) : new Node(values.fixed, readsY, values.value);
		}
	}
}
