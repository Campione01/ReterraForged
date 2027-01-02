package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;

/** Selects the arithmetic when binding a graph. Wide leaves still encode as their original sources. */
public final class NoiseGraph implements Noise.Visitor {
	public static final int WIDE_LATTICES = WorldRules.WIDE_LATTICES;
	private static final float WORLD_EDGE = 30_000_000.0F;
	private final float reach;
	private boolean changed;

	private NoiseGraph(float reach) {
		this.reach = reach;
	}

	public static Noise bind(Noise input, int rules, float scale) {
		if (rules < WIDE_LATTICES) return input;
		var graph = new NoiseGraph(WORLD_EDGE * Math.abs(scale));
		Noise bound = input.mapAll(graph);
		return graph.changed ? bound : input;
	}

	private Noise nested(Noise child, float limit) {
		var inner = new NoiseGraph(limit);
		Noise result = child.mapAll(inner);
		this.changed |= inner.changed;
		return inner.changed ? result : child;
	}

	Noise warped(Warp warp) {
		float limit = this.reach + Domains.displacement(warp.domain());
		// A compound domain can move the coordinates of its second warp too.
		var axes = new NoiseGraph(limit);
		var domain = warp.domain().mapAll(axes);
		this.changed |= axes.changed;
		return new Warp(nested(warp.input(), limit), axes.changed ? domain : warp.domain());
	}

	Noise scaled(Frequency f) {
		float factor = Math.max(extent(f.xFreq()), extent(f.zFreq()));
		return new Frequency(nested(f.input(), this.reach * factor), f.xFreq().mapAll(this), f.zFreq().mapAll(this));
	}

	Noise lookup(Worley cells) {
		// A lookup reads the nearest cell's coordinates plus its offset vector.
		return nested(cells.lookup(), this.reach * Math.abs(cells.frequency()) + 3);
	}

	Noise erosionInput(Erosion erosion) {
		float x = this.reach, grid = Math.abs(erosion.gridSize()), limit = x;
		for (int i = 0; i < erosion.octaves(); i++) {
			// Two neighbouring cells, plus the partial cell and its jitter.
			limit = Math.max(limit, x + 4 * grid);
			x *= Math.abs(erosion.lacunarity());
			grid *= Math.abs(erosion.distanceFallOff());
		}
		if (erosion.input() instanceof ErosionInputCache cache) {
			Noise source = nested(cache.source(), limit);
			return source == cache.source() ? cache : new ErosionInputCache(source);
		}
		return nested(erosion.input(), limit);
	}

	private static float extent(Noise n) {
		return Math.max(Math.abs(n.minValue()), Math.abs(n.maxValue()));
	}

	@Override
	public Noise apply(Noise input) {
		Noise leaf = RidgeWeights.prepare(input);
		boolean wide = switch (leaf) {
			case Sin s -> NoiseUtil.needsWidePhase(this.reach * Math.abs(s.frequency()));
			case LegacyTemperature t -> NoiseUtil.needsWidePhase(this.reach * Math.abs(t.frequency()));
			case Worley w -> wide(w.frequency(), 1, 1);
			case WorleyEdge w -> wide(w.frequency(), 1, 1);
			case White w -> wide(w.frequency(), 1, 1);
			case Perlin p -> wide(p.frequency(), p.octaves(), p.lacunarity());
			case Perlin2 p -> wide(p.frequency(), p.octaves(), p.lacunarity());
			case PerlinRidge p -> wide(p.frequency(), p.octaves(), p.lacunarity());
			case Billow p -> wide(p.frequency(), p.octaves(), p.lacunarity());
			case Cubic c -> wide(c.frequency(), c.octaves(), c.lacunarity());
			case Simplex s -> wideSimplex(s.frequency(), s.octaves(), s.lacunarity());
			case Simplex2 s -> wideSimplex(s.frequency(), s.octaves(), s.lacunarity());
			case SimplexRidge s -> wideSimplex(s.frequency(), s.octaves(), s.lacunarity());
			default -> false;
		};
		this.changed |= wide || leaf != input;
		return wide ? new WideLattice(leaf) : leaf;
	}

	private boolean wide(float frequency, int count, float step) {
		return !(limit(frequency, count, step) < 0x1p31F);
	}

	private boolean wideSimplex(float frequency, int count, float step) {
		// The unskew adds two signed indices. Both skewed axes can reach this bound together.
		float axis = limit(frequency, count, step);
		return !(axis + (axis + axis) * Simplex.SKEW < 0x1p30F);
	}

	private float limit(float frequency, int count, float step) {
		// Round as in the octave loop. A step below one makes the first octave the largest.
		float limit = this.reach * Math.abs(frequency);
		for (int i = 1; i < count && Math.abs(step) > 1.0F && limit < 0x1p31F; i++) limit *= Math.abs(step);
		return limit;
	}
}
