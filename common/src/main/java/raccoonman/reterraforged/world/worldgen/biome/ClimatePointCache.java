package raccoonman.reterraforged.world.worldgen.biome;

import java.lang.ref.WeakReference;
import java.util.Arrays;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/** Bounded thread-local direct-mapped memo for biome source, identity token and quart-coordinate tuples. */
public final class ClimatePointCache {
	private static final int SIZE = 512;
	private static final int MASK = SIZE - 1;
	private static final ThreadLocal<ClimatePointCache> LOCAL = ThreadLocal.withInitial(ClimatePointCache::new);
	private WeakReference<Object> source = new WeakReference<>(null);
	private WeakReference<Object> identity = new WeakReference<>(null);
	private final int[] xs = new int[SIZE], ys = new int[SIZE], zs = new int[SIZE];
	private final WeakReference<Holder<Biome>>[] values;

	@SuppressWarnings("unchecked")
	private ClimatePointCache() { this.values = (WeakReference<Holder<Biome>>[]) new WeakReference<?>[SIZE]; }

	public static Holder<Biome> find(Object source, Object identity, int x, int y, int z) {
		return LOCAL.get().lookup(source, identity, x, y, z);
	}

	public static void store(Object source, Object identity, int x, int y, int z, Holder<Biome> value) {
		if (value != null) LOCAL.get().put(source, identity, x, y, z, value);
	}

	private Holder<Biome> lookup(Object src, Object token, int x, int y, int z) {
		if (!this.matches(src, token)) return null;
		int slot = slot(x, y, z);
		WeakReference<Holder<Biome>> ref = this.values[slot];
		Holder<Biome> value = ref == null ? null : ref.get();
		if (value == null || this.xs[slot] != x || this.ys[slot] != y || this.zs[slot] != z) {
			if (value == null) this.values[slot] = null;
			return null;
		}
		return value;
	}

	private void put(Object src, Object token, int x, int y, int z, Holder<Biome> value) {
		if (!this.matches(src, token)) {
			Arrays.fill(this.values, null);
			this.source = new WeakReference<>(src);
			this.identity = new WeakReference<>(token);
		}
		int slot = slot(x, y, z);
		this.xs[slot] = x;
		this.ys[slot] = y;
		this.zs[slot] = z;
		this.values[slot] = new WeakReference<>(value);
	}

	private boolean matches(Object src, Object token) { return this.source.get() == src && this.identity.get() == token; }

	static int slot(int x, int y, int z) {
		int h = x * 0x9E3779B9 ^ y * 0x7F4A7C15 ^ z * 0x85EBCA6B;
		return it.unimi.dsi.fastutil.HashCommon.mix(h) & MASK;
	}
}
