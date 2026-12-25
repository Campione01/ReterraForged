package raccoonman.reterraforged.world.worldgen.util;

/** Region-owned, atomically published tuple. No worker-local retention of the region or its chunks. */
public record RegionChunkMemo<T>(int x, int z, Object status, boolean required, T chunk) {
    public T find(int x, int z, Object status, boolean required) {
        return this.x == x && this.z == z && this.status == status && this.required == required ? chunk : null;
    }
}
