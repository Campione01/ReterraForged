package raccoonman.reterraforged.world.worldgen.densityfunction;

import it.unimi.dsi.fastutil.HashCommon;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/** A bounded set of original point samplers, keyed by published sample identity. */
public final class PointCellCache {
    private static final int SIZE = 4096;
    private static final ThreadLocal<PointCellCache> LOCAL = ThreadLocal.withInitial(PointCellCache::new);
    private final CellSampler.Cache2d[] slots = new CellSampler.Cache2d[SIZE];
    private final Object[] tokens = new Object[SIZE];

    private PointCellCache() {}
    public static void clear() { LOCAL.remove(); }

    public static Cell get(WorldLookup lookup, int x, int z, boolean climate) {
        if (!climate) return null;
        x &= ~3;
        z &= ~3;
        Object token = lookup.sampleIdentity(x, z);
        if (token == null) return null;
        PointCellCache cache = LOCAL.get();
        int slot = (int) HashCommon.mix(PosUtil.pack(x, z)) & (SIZE - 1);
        if (cache.tokens[slot] != token) {
            cache.slots[slot] = new CellSampler.Cache2d();
            cache.tokens[slot] = token;
        }
        try {
            Cell result = cache.slots[slot].getAndUpdate(lookup, x, z, true);
            if (lookup.sampleIdentity(x, z) != token) cache.tokens[slot] = null;
            return result;
        } catch (RuntimeException | Error failure) {
            cache.tokens[slot] = null;
            throw failure;
        }
    }
}
