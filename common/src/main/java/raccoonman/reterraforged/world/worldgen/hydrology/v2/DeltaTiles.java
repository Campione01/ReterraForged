package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.function.IntConsumer;

/** Gives a finished landmass the nodes of the sea that its river deltas stand on. Tiles that have none of them stay the same objects. */
final class DeltaTiles {
    private static final int TILE = StoredForm.TILE, EDGE = StoredForm.EDGE, LOW = StoredForm.APRON_LO, HIGH = StoredForm.APRON_HI;

    private final HydrologyInput in;
    private final StoredForm.Tile[] before;
    private final int tilesX, tilesZ;

    private DeltaTiles(StoredForm form, HydrologyInput in) {
        this.in = in;
        this.before = form.tiles;
        this.tilesX = form.header.tilesX;
        this.tilesZ = form.header.tilesZ;
    }

    /**
     * @param sea nodes of the lattice, all of them sea, that become owned
     * @return the tiles of the form, those with one of the nodes replaced and those that were absent before added
     */
    static StoredForm.Tile[] owning(StoredForm form, HydrologyInput in, BitSet sea) {
        return new DeltaTiles(form, in).owning(sea);
    }

    private StoredForm.Tile[] owning(BitSet sea) {
        var tiles = before.clone();
        byte[][] flags = new byte[tiles.length][];
        for (int node = sea.nextSetBit(0); node >= 0; node = sea.nextSetBit(node + 1)) {
            int home = node / in.width / TILE * tilesX + node % in.width / TILE;
            if (tiles[home] == null) {
                tiles[home] = make(home);
                flags[home] = tiles[home].flags;
            }
        }
        for (int node = sea.nextSetBit(0); node >= 0; node = sea.nextSetBit(node + 1)) {
            int i = node % in.width, j = node / in.width;
            around(i, j, t -> {
                if (tiles[t] == null) return;
                if (flags[t] == null) flags[t] = tiles[t].flags.clone();
                flags[t][entry(t, i, j)] |= StoredForm.OWNED;
            });
        }
        for (int t = 0; t < tiles.length; t++) if (flags[t] != null && flags[t] != tiles[t].flags) tiles[t] = with(tiles[t], flags[t]);
        return tiles;
    }

    /** Every tile that holds this node, inside or in its apron. */
    private void around(int i, int j, IntConsumer tile) {
        for (int tz = Math.max(0, (j - HIGH) / TILE); tz <= Math.min(tilesZ - 1, (j + LOW) / TILE); tz++) {
            for (int tx = Math.max(0, (i - HIGH) / TILE); tx <= Math.min(tilesX - 1, (i + LOW) / TILE); tx++) tile.accept(tz * tilesX + tx);
        }
    }

    private int entry(int tile, int i, int j) {
        return (j - tile / tilesX * TILE + LOW) * EDGE + i - tile % tilesX * TILE + LOW;
    }

    private static StoredForm.Tile with(StoredForm.Tile tile, byte[] flags) {
        return new StoredForm.Tile(tile.tx, tile.tz, tile.dz, tile.zFinal, flags, tile.lake, tile.rock, tile.alluvium, tile.flags2, tile.landLaid,
            tile.beltCorrection).withJoins(tile.joins);
    }

    /** A tile that had no owned node: raw ground, and at its edge what the tiles beside it know about the same nodes. */
    private StoredForm.Tile make(int index) {
        int tx = index % tilesX, tz = index / tilesX;
        short[] dz = new short[EDGE * EDGE], height = new short[EDGE * EDGE], lake = null, belt = null;
        byte[] flags = new byte[EDGE * EDGE], rock = null, alluvium = null, details = null;
        float[] laid = null;
        boolean floors = false;
        for (int b = 0, e = 0; b < EDGE; b++) {
            for (int a = 0; a < EDGE; a++, e++) {
                int i = tx * TILE - LOW + a, j = tz * TILE - LOW + b;
                if (i < 0 || j < 0 || i >= in.width || j >= in.height) continue;
                int node = j * in.width + i;
                var from = known(i, j);
                if (from == null) {
                    flags[e] = (byte) (in.nodeKind[node] == HydrologyInput.OCEAN ? StoredForm.OCEAN : StoredForm.OUTSIDE);
                    height[e] = StoredForm.quantize(in.baseElevation[node], StoredForm.Z_QUANTUM);
                    continue;
                }
                int f = entry(from.tz * tilesX + from.tx, i, j);
                dz[e] = from.dz[f];
                flags[e] = from.flags[f];
                height[e] = from.zFinal != null ? from.zFinal[f]
                    : StoredForm.quantize(in.baseElevation[node] + from.dz[f] * StoredForm.DZ_QUANTUM, StoredForm.Z_QUANTUM);
                floors |= (from.flags[f] & (StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.LAKE)) != 0;
                if (from.lake != null && from.lake[f] != 0) (lake == null ? lake = new short[EDGE * EDGE] : lake)[e] = from.lake[f];
                if (from.beltCorrection != null && from.beltCorrection[f] != 0) {
                    (belt == null ? belt = new short[EDGE * EDGE] : belt)[e] = from.beltCorrection[f];
                }
                if (from.rock != null && from.rock[f] != 0) (rock == null ? rock = new byte[EDGE * EDGE] : rock)[e] = from.rock[f];
                if (from.alluvium != null && from.alluvium[f] != 0) {
                    (alluvium == null ? alluvium = new byte[EDGE * EDGE] : alluvium)[e] = from.alluvium[f];
                }
                if (from.flags2 != null && from.flags2[f] != 0) {
                    (details == null ? details = new byte[EDGE * EDGE] : details)[e] = from.flags2[f];
                    floors |= (from.flags2[f] & (StoredForm.DEPOSIT | StoredForm.TERRACE_MASK | StoredForm.ENTRENCHED)) != 0;
                }
                if (from.landLaid != null && from.landLaid[f] != 0f) (laid == null ? laid = new float[EDGE * EDGE] : laid)[e] = from.landLaid[f];
            }
        }
        return new StoredForm.Tile(tx, tz, dz, floors ? height : null, flags, lake, rock, alluvium, details, laid, belt);
    }

    /** A tile that was there before and holds this node, or null. */
    private StoredForm.Tile known(int i, int j) {
        StoredForm.Tile[] found = {null};
        around(i, j, t -> {
            if (found[0] == null) found[0] = before[t];
        });
        return found[0];
    }
}
