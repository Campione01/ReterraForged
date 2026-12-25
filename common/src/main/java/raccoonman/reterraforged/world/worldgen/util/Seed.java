package raccoonman.reterraforged.world.worldgen.util;

/** Terrain offsets and increments deliberately wrap as signed 32-bit arithmetic. */
public class Seed {
    private final int root;
    private int value;

    public Seed(int value) {
        this.root = value;
        this.value = value;
    }

    public int next() {
        return this.value++;
    }

    public int get() {
        return this.value;
    }

    public int root() {
        return this.root;
    }

    /** Full-width conversion for Phacelle, not for the terrain stream. */
    public static int toInt(long seed) {
        if (seed == (int) seed) return (int) seed;
        long mixed = seed;
        mixed = (mixed ^ (mixed >>> 33)) * -49064778989728563L;
        mixed = (mixed ^ (mixed >>> 33)) * -4265267296055464877L;
        mixed ^= mixed >>> 33;
        return (int) (mixed ^ (mixed >>> 32));
    }

    public Seed split() {
        return new Seed(this.root);
    }

    public Seed offset(int offset) {
        return new Seed(this.root + offset);
    }
}
