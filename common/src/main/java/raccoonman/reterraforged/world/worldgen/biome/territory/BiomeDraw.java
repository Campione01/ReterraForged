package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/**
 * Who can be drawn for one kind of land, and how often. Each biome has its part of that land. Inside a belt it is drawn more often the nearer
 * its own temperature is to that of the place, and so much less elsewhere that its part of the whole belt stays the same. Never changes.
 */
final class BiomeDraw {
	/** The steps of warmth in a belt, each with weights of its own. They are about equally common. */
	static final int STEPS = 8;
	/** The distance in temperature levels at which a biome is drawn a quarter as often as right at its own temperature. */
	private static final double QUARTER_AWAY = 0.65;
	/** How often the weights are set right by what comes out of them. The parts are met to a few millionths long before. */
	private static final int ROUNDS = 60;
	/** Below this weight in a step nobody is drawn for the others. */
	private static final double LEAST_FOR_OTHERS = 1.0E-6;
	/** Stands for the others in the draw, where a biome has the sum over its name. */
	private static final long OTHERS = 77;

	/**
	 * A biome that may stand in one climate.
	 *
	 * @param level see {@link LandBiome#level}
	 * @param number the one that its luck follows from
	 * @param sharePercent the share of its mod
	 */
	record Member(LandBiome biome, double level, long number, int sharePercent, Holder<Biome> holder) {
	}

	private final List<Member> members;
	/** Of the members in their order, and behind them the part that is left to the others, together 1. */
	private final double[] parts;
	/** The temperature level of the belt, null where only the parts count. */
	@Nullable
	private final Integer belt;
	/** Only whoever draws needs them, and working them out twice at the same time gives the same. */
	@Nullable
	private Weights weights;

	/** By step and member, then the others. */
	private record Weights(double[][] bySteps) {
	}

	/**
	 * @param parts of the members in their order, in any unit; may be 0 for some, not for all of them
	 * @param others the part that is left to those of another draw, in the same unit
	 * @param belt the temperature level of the climate; null where it does not matter how warm a place is
	 */
	BiomeDraw(List<Member> members, double[] parts, double others, @Nullable Integer belt) {
		this.members = List.copyOf(members);
		this.belt = belt;
		double all = ClimateDraws.sum(parts) + others;
		this.parts = Arrays.copyOf(parts, parts.length + 1);
		this.parts[parts.length] = others;
		for (int i = 0; i < this.parts.length; i++) {
			this.parts[i] /= all;
		}
	}

	/** Below the snow line every outcome of this draw would go to the high ground draw. */
	boolean onlySnow() {
		for (Member member : this.members) {
			if (member.biome().level() != 0) return false;
		}
		return true;
	}

	/**
	 * @param territory whose luck decides
	 * @param purpose what is drawn, so that two draws of a territory say nothing about each other
	 * @param step of {@link #STEPS}, from the cold end of the belt on
	 * @return null for the others
	 */
	@Nullable
	Holder<Biome> draw(int territory, long purpose, int step) {
		Weights known = this.weights;
		if (known == null) {
			this.weights = known = new Weights(this.settle());
		}
		double[] weights = known.bySteps[step];
		double others = weights[this.members.size()];
		double least = others > LEAST_FOR_OTHERS ? LandChoice.waiting(territory, OTHERS, purpose, others) : Double.POSITIVE_INFINITY;
		Member drawn = null;
		for (int i = 0; i < this.members.size(); i++) {
			if (weights[i] == 0) {
				continue;
			}
			// Drawn like this, a biome that comes, goes or gets another weight moves its own borders only.
			double wait = LandChoice.waiting(territory, this.members.get(i).number, purpose, weights[i]);
			if (wait < least) {
				least = wait;
				drawn = this.members.get(i);
			}
		}
		return drawn == null ? null : drawn.holder;
	}

	/**
	 * What each mod gets over many territories in all steps.
	 *
	 * @param land how much of it there is; the parts are of this
	 * @param parts where they are added, by mod id
	 * @return the land that is left to the others
	 */
	double addParts(double land, Map<String, Double> parts) {
		for (int i = 0; i < this.members.size(); i++) {
			if (this.parts[i] > 0) {
				parts.merge(this.members.get(i).biome.modId(), land * this.parts[i], Double::sum);
			}
		}
		return land * this.parts[this.members.size()];
	}

	/** The weights with which every member gets its part in the mean of all steps, however near it is to them. */
	private double[][] settle() {
		double[][] near = this.nearness();
		double[] factors = this.parts.clone();
		for (int round = 0; round < ROUNDS; round++) {
			double[] drawn = new double[factors.length];
			for (double[] weights : weights(near, factors)) {
				for (int i = 0; i < drawn.length; i++) {
					drawn[i] += weights[i] / near.length;
				}
			}
			for (int i = 0; i < factors.length; i++) {
				if (factors[i] > 0) {
					factors[i] *= this.parts[i] / drawn[i];
				}
			}
		}
		double[][] steps = weights(near, factors);
		return near.length == STEPS ? steps : Collections.nCopies(STEPS, steps[0]).toArray(double[][]::new);
	}

	/** For each step the weights that follow from the nearness and one factor for each member, together 1. */
	private static double[][] weights(double[][] near, double[] factors) {
		double[][] weights = new double[near.length][factors.length];
		for (int step = 0; step < near.length; step++) {
			double all = 0;
			for (int i = 0; i < factors.length; i++) {
				weights[step][i] = near[step][i] * factors[i];
				all += weights[step][i];
			}
			for (int i = 0; i < factors.length; i++) {
				weights[step][i] /= all;
			}
		}
		return weights;
	}

	/** By step and member; a single step where the warmth does not matter. The others are as near to every step. */
	private double[][] nearness() {
		double[][] near = new double[this.belt == null ? 1 : STEPS][this.parts.length];
		for (int step = 0; step < near.length; step++) {
			Arrays.fill(near[step], 1);
			for (int i = 0; this.belt != null && i < this.members.size(); i++) {
				double cold = this.belt - 0.5, hot = this.belt + 0.5;
				double distance = (cold + (step + 0.5) / STEPS - Math.clamp(this.members.get(i).level, cold, hot)) / QUARTER_AWAY;
				double fallen = 1 + distance * distance;
				near[step][i] = 1 / (fallen * fallen);
			}
		}
		return near;
	}
}
