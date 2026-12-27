package raccoonman.reterraforged.world.worldgen.feature.placement;

import static raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.UNCHANGED;
import static raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.adapt;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.BlockPredicateFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RandomOffsetPlacement;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Frame;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Plan;

/** Only downward scans through air followed by a one-block rise qualify. */
final class CaveSurfacePlacement {
	private static final int LOW = -64, HIGH = 256, SPAN = HIGH - LOW + 1;

	private CaveSurfacePlacement() {}

	static Plan plan(List<PlacementModifier> modifiers, Frame frame, DynamicOps<JsonElement> ops) {
		int count = -1, index = 0;
		while (index < modifiers.size()) {
			var modifier = modifiers.get(index);
			if (modifier instanceof CountPlacement) {
				if (count >= 0) return UNCHANGED;
				count = index;
			} else if (!(modifier instanceof RarityFilter)) break;
			index++;
		}
		if (index + 4 > modifiers.size() || !(modifiers.get(index) instanceof InSquarePlacement)
				|| !(modifiers.get(index + 1) instanceof HeightRangePlacement height)
				|| !(modifiers.get(index + 2) instanceof EnvironmentScanPlacement scan)
				|| !(modifiers.get(index + 3) instanceof RandomOffsetPlacement offset)) return UNCHANGED;
		for (int i = index + 4; i < modifiers.size(); i++) {
			if (!(modifiers.get(i) instanceof BiomeFilter || modifiers.get(i) instanceof BlockPredicateFilter)) return UNCHANGED;
		}

		var extra = extensions(frame);
		if (extra.isEmpty()) return UNCHANGED;
		var heights = HeightRangePlacement.CODEC.codec();
		var canonical = HeightRangePlacement.uniform(VerticalAnchor.bottom(), VerticalAnchor.absolute(HIGH));
		if (!heights.encodeStart(ops, canonical).getOrThrow().equals(heights.encodeStart(ops, height).getOrThrow())) return UNCHANGED;
		var offsets = RandomOffsetPlacement.CODEC.codec();
		var oneUp = RandomOffsetPlacement.vertical(ConstantInt.of(1));
		if (!offsets.encodeStart(ops, oneUp).getOrThrow().equals(offsets.encodeStart(ops, offset).getOrThrow())) return UNCHANGED;
		var rules = EnvironmentScanPlacement.CODEC.codec().encodeStart(ops, scan).getOrThrow().getAsJsonObject();
		if (!"down".equals(rules.get("direction_of_search").getAsString())
				|| !BlockPredicate.CODEC.encodeStart(ops, BlockPredicate.ONLY_IN_AIR_PREDICATE).getOrThrow()
					.equals(rules.get("allowed_search_condition"))) return UNCHANGED;
		for (var target : List.of(BlockPredicate.solid(), BlockPredicate.hasSturdyFace(Direction.UP))) {
			if (BlockPredicate.CODEC.encodeStart(ops, target).getOrThrow().equals(rules.get("target_condition"))) {
				return new Pipeline(frame, count, index + 2, target, extra);
			}
		}
		return UNCHANGED;
	}

	private record Pipeline(Frame frame, int count, int scan, BlockPredicate target, List<Band> extra) implements Plan {
		@Override
		public List<PlacementModifier> apply(List<PlacementModifier> original, GeneratorContext generator) {
			List<PlacementModifier> result = new ArrayList<>(original);
			var rescue = new CaveSurfaceRescue(frame, generator, target, original.subList(scan + 2, original.size()));
			if (count >= 0) {
				var stage = original.get(count);
				result.set(count, adapt(stage, (context, random, origin) -> {
					// Vanilla RepeatingPlacement emits a sized range. Never roll its count provider twice.
					var authored = stage.getPositions(context, random, origin);
					var trials = authored.spliterator();
					rescue.sampledCount(trials.getExactSizeIfKnown());
					return StreamSupport.stream(trials, false).onClose(authored::close);
				}));
			}
			result.set(scan - 1, adapt(original.get(scan - 1), (context, random, origin) ->
				positions(extra, frame.id(), context.getLevel().getSeed(), random, origin)));
			var search = original.get(scan);
			result.set(scan, adapt(search, (context, random, origin) -> {
				try (var authored = search.getPositions(context, random, origin)) {
					var found = authored.findFirst();
					return found.isPresent() ? found.stream() : rescue.retry(context, origin);
				}
			}));
			return result;
		}
	}

	record Band(int min, int max) {
		int size() { return max - min + 1; }
	}

	static Band band(Frame frame, int y) {
		if (y < frame.min() || y > frame.max()) throw new IllegalArgumentException("Outside generation frame");
		int start = LOW + Math.floorDiv(y - LOW, SPAN) * SPAN;
		return new Band(Math.max(start, frame.min()), Math.min(start + SPAN - 1, frame.max()));
	}

	static boolean referenceBand(int y) {
		return y >= LOW && y <= HIGH;
	}

	static List<Band> extensions(Frame frame) {
		List<Band> extra = new ArrayList<>();
		for (int y = Math.min(LOW - 1, frame.max()); y >= frame.min();) {
			Band lower = band(frame, y);
			extra.add(lower);
			y = lower.min() - 1;
		}
		// The game already leaves the last 63 blocks of its normal world above the plant range.
		if (frame.max() > 319) {
			for (int y = Math.max(HIGH + 1, frame.min()); y <= frame.max();) {
				Band upper = band(frame, y);
				extra.add(upper);
				y = upper.max() + 1;
			}
		}
		return List.copyOf(extra);
	}

	static Stream<BlockPos> positions(List<Band> extra, ResourceLocation id, long seed, RandomSource random, BlockPos origin) {
		int base = Mth.randomBetweenInclusive(random, LOW, HIGH);
		var result = Stream.<BlockPos>builder().add(origin.atY(base));
		// Only the reference candidate consumes the feature RNG.
		seed ^= Mth.getSeed(origin.getX(), base, origin.getZ());
		seed ^= (long) id.getNamespace().hashCode() << 32;
		seed ^= Integer.toUnsignedLong(id.getPath().hashCode());
		var extension = new BandRandom(mix(seed));
		for (Band band : extra) {
			if (band.size() == SPAN || extension.next(SPAN) < band.size()) {
				result.add(origin.atY(band.min() + extension.next(band.size())));
			}
		}
		return result.build();
	}

	private static long mix(long value) {
		value = (value ^ value >>> 30) * -4658895280553007687L;
		value = (value ^ value >>> 27) * -7723592293110705685L;
		return value ^ value >>> 31;
	}

	private static final class BandRandom {
		private long state;
		BandRandom(long seed) { this.state = seed; }
		int next(int bound) {
			this.state += -7046029254386353131L;
			return (int) Long.remainderUnsigned(mix(this.state), bound);
		}
	}
}
