package raccoonman.reterraforged.world.worldgen.noise.module;

/** Coordinates of the first n lanes of a batch. Their range is read once, on first use. */
final class Lanes {
    float[] x, z;
    int n;
    private float lowX, highX, lowZ, highZ;
    private boolean ranged;

    void set(float[] x, float[] z, int n) {
        this.x = x;
        this.z = z;
        this.n = n;
        ranged = false;
    }

    private void range() {
        if (ranged) return;
        float[] x = this.x, z = this.z;
        float west = x[0], east = west, north = z[0], south = north;
        for (int i = 1; i < n; i++) {
            west = Math.min(west, x[i]);
            east = Math.max(east, x[i]);
            north = Math.min(north, z[i]);
            south = Math.max(south, z[i]);
        }
        lowX = west;
        highX = east;
        lowZ = north;
        highZ = south;
        ranged = true;
    }

    float lowX() {
        range();
        return lowX;
    }

    float highX() {
        range();
        return highX;
    }

    float lowZ() {
        range();
        return lowZ;
    }

    float highZ() {
        range();
        return highZ;
    }

    /** The largest absolute coordinate, or NaN when a lane is NaN. */
    float reach() {
        range();
        return Math.max(Math.max(-lowX, highX), Math.max(-lowZ, highZ));
    }
}
