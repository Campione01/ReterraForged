package raccoonman.reterraforged.world.worldgen.feature.placement;

import static raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.UNCHANGED;
import static raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.adapt;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.heightproviders.TrapezoidHeight;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Frame;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Plan;

/** Integrate the authored distribution over every mapped block. */
final class DynamicOrePlacement {
	private static final int BOTTOM = -64, TOP = 319, SEA = 63;
	private static final double EPSILON = 1.0E-12;

	private DynamicOrePlacement() {}

	static Plan plan(List<PlacementModifier> modifiers, Frame frame, DynamicOps<JsonElement> ops) {
		boolean reference = frame.min() == BOTTOM && frame.max() == TOP && frame.sea() == SEA;
		if (frame.min() > 0 || frame.sea() <= 8 || frame.sea() > frame.max()
				|| reference && !frame.airAbove()) return UNCHANGED;
		int height = -1, square = -1;
		for (int i = 0; i < modifiers.size(); i++) {
			PlacementModifier modifier = modifiers.get(i);
			if (modifier instanceof HeightRangePlacement) {
				if (height >= 0) return UNCHANGED;
				height = i;
			} else if (modifier instanceof InSquarePlacement) {
				if (square < 0) square = i;
			} else if (!(modifier instanceof CountPlacement || modifier instanceof PlacementFilter)) {
				return UNCHANGED;
			}
		}
		if (height < 0) return UNCHANGED;
		// Split after the last authored count/rarity trial but before the first spatial draw.
		int split = square < 0 ? height : Math.min(height, square);
		for (int i = split - 1; i >= 0; i--) {
			if (modifiers.get(i) instanceof CountPlacement || modifiers.get(i) instanceof RarityFilter) {
				split = i;
				break;
			}
		}
		for (int i = 0; i < split; i++) {
			if (modifiers.get(i) instanceof PlacementFilter) return UNCHANGED;
		}
		var placement = (HeightRangePlacement) modifiers.get(height);
		JsonObject provider = HeightRangePlacement.CODEC.codec().encodeStart(ops, placement).getOrThrow()
			.getAsJsonObject().getAsJsonObject("height");
		if (!provider.has("type")) return UNCHANGED; // constant anchor
		String type = provider.get("type").getAsString();
		if (!type.equals("minecraft:uniform") && !type.equals("minecraft:trapezoid")) return UNCHANGED;
		int plateau = type.equals("minecraft:uniform") ? Integer.MAX_VALUE
			: provider.has("plateau") ? provider.get("plateau").getAsInt() : 0;
		JsonObject lower = provider.getAsJsonObject("min_inclusive"), upper = provider.getAsJsonObject("max_inclusive");
		boolean topRelative = frame.airAbove() && (lower.has("below_top") || upper.has("below_top"));
		if (reference && !topRelative) return UNCHANGED;
		int min = resolve(lower, BOTTOM, TOP), max = resolve(upper, BOTTOM, TOP);
		if (plateau < 0 || max < min || (long) max - min >= 16384) return UNCHANGED;
		int first = Math.max(frame.min(), (int) Math.floor(boundary(min, frame)));
		int last = Math.min(frame.max(), (int) Math.ceil(boundary(max + 1, frame)) - 1);
		if (last < first) return UNCHANGED;
		// Clamping a third-party range would pile up its weight at one end.
		if (!frame.vanilla() && (first < resolve(lower, frame.min(), frame.max())
				|| last > resolve(upper, frame.min(), frame.max()))) return UNCHANGED;

		int width = max - min;
		int left = plateau >= width ? 0 : (width - plateau) / 2, right = width - left;
		double[] weights = new double[last - first + 1];
		boolean identity = true;
		for (int offset = 0; offset <= width; offset++) {
			// TrapezoidHeight draws two independent inclusive uniforms; uniform is the left=0 case.
			int combinations = Math.min(offset, right) - Math.max(0, offset - left) + 1;
			double probability = combinations / ((left + 1.0) * (right + 1.0));
			int y = min + offset;
			double low = boundary(y, frame), high = boundary(y + 1, frame);
			identity &= low == y && high == y + 1;
			for (int target = Math.max(first, (int) Math.floor(low)); target <= last && target < high; target++) {
				double overlap = Math.min(high, target + 1.0) - Math.max(low, target);
				weights[target - first] += probability * overlap;
			}
		}
		if (identity) {
			boolean whole = reference || first == min && last == max;
			if (topRelative) {
				// Keep vanilla's integer draws, including when the result still needs clipping.
				var start = VerticalAnchor.absolute(resolve(lower, frame.min(), frame.max()));
				var end = VerticalAnchor.absolute(resolve(upper, frame.min(), frame.max()));
				var result = new ArrayList<>(modifiers);
				result.set(height, type.equals("minecraft:uniform") ? HeightRangePlacement.uniform(start, end)
					: HeightRangePlacement.of(TrapezoidHeight.of(start, end, plateau)));
				var grounded = List.copyOf(result);
				if (whole) return (original, generator) -> grounded;
				modifiers = grounded;
			} else if (whole) return UNCHANGED;
		}
		for (int i = 1; i < weights.length; i++) weights[i] += weights[i - 1];
		return weights[weights.length - 1] > 0 ? new Transform(modifiers, split, height, first, weights, identity) : UNCHANGED;
	}

	private static int resolve(JsonObject anchor, int bottom, int top) {
		if (anchor.size() == 1) {
			if (anchor.has("absolute")) return anchor.get("absolute").getAsInt();
			if (anchor.has("above_bottom")) return Math.addExact(bottom, anchor.get("above_bottom").getAsInt());
			if (anchor.has("below_top")) return Math.subtractExact(top, anchor.get("below_top").getAsInt());
		}
		throw new IllegalArgumentException("Unsupported height anchor");
	}

	// Use half-open cells [y,y+1) instead of center coordinates; keep the 0..8 geology transition fixed.
	private static double boundary(int y, Frame frame) {
		if (y < 0) return (double) y * frame.min() / BOTTOM;
		if (y <= 9) return y;
		if (y < SEA) return 9 + (y - 9.0) * (frame.sea() - 9) / (SEA - 9);
		return frame.sea() + (y - (double) SEA) * (frame.max() + 1 - frame.sea()) / (TOP + 1 - SEA);
	}

	static final class Transform implements Plan {
		private final int first;
		private final double[] cumulative;
		private final List<PlacementModifier> modifiers;

		Transform(List<PlacementModifier> original, int split, int height, int first, double[] cumulative, boolean clipOnly) {
			this.first = first;
			this.cumulative = cumulative;
			var result = new ArrayList<>(original);
			var range = original.get(height);
			if (clipOnly) {
				// An unchanged triangle can still start below the floor. Keep its original random draws.
				result.set(height, adapt(range, (context, random, origin) -> range.getPositions(context, random, origin)
					.filter(pos -> pos.getY() >= first && pos.getY() < first + cumulative.length)));
			} else {
				result.set(height, adapt(range, (context, random, origin) -> {
					int outputs = height == split ? count(random) : 1;
					if (outputs == 1) return Stream.of(origin.atY(sample(random)));
					return IntStream.range(0, outputs).mapToObj(i -> origin.atY(sample(random)));
				}));
				if (height != split) {
					var stage = original.get(split);
					result.set(split, adapt(stage, (context, random, origin) -> {
						if (stage instanceof InSquarePlacement) {
							return IntStream.range(0, count(random)).boxed().flatMap(i -> stage.getPositions(context, random, origin));
						}
						return stage.getPositions(context, random, origin).flatMap(pos -> IntStream.range(0, count(random)).mapToObj(i -> pos));
					}));
				}
			}
			this.modifiers = List.copyOf(result);
		}

		@Override
		public List<PlacementModifier> apply(List<PlacementModifier> original, GeneratorContext generator) {
			return modifiers;
		}

		double drawsThrough(int y) {
			return y < first ? 0 : cumulative[Math.min(y, first + cumulative.length - 1) - first];
		}

		private int count(RandomSource random) {
			double expected = cumulative[cumulative.length - 1];
			if (Math.abs(expected - Math.rint(expected)) <= EPSILON) return (int) Math.rint(expected);
			int guaranteed = (int) expected;
			return guaranteed + (random.nextDouble() < expected - guaranteed ? 1 : 0);
		}

		private int sample(RandomSource random) {
			int low = 0, high = cumulative.length - 1;
			double target = random.nextDouble() * cumulative[high];
			while (low < high) {
				int middle = (low + high) >>> 1;
				if (target < cumulative[middle]) high = middle;
				else low = middle + 1;
			}
			return first + low;
		}
	}
}
