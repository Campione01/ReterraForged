package raccoonman.reterraforged.world.worldgen.noise.module;

/**
 * The last warps and products of two noises of one lane. A badlands recipe reads its hills six times and the same warp
 * of them twice, a plateau reads its valley twice. A form depends on nothing but the node, the box and the seed.
 */
final class AffineMemo {
    // The native recipes finish at most five other nodes between two uses of the same one.
    private static final int SLOTS = 8;

    private final Noise[] nodes = new Noise[SLOTS];
    private final long[] boxes = new long[SLOTS];
    private final int[] seeds = new int[SLOTS];
    private final AffineForm[] forms = new AffineForm[SLOTS];
    private int next;

    AffineMemo() {
        for (int i = 0; i < SLOTS; i++) forms[i] = new AffineForm();
    }

    /** False when the node has to be evaluated. Otherwise its form is in out. */
    boolean get(Noise node, AffineBox box, int seed, AffineForm out) {
        for (int i = 0; i < SLOTS; i++) {
            if (boxes[i] == box.id() && nodes[i] == node && seeds[i] == seed) {
                out.set(forms[i]);
                return true;
            }
        }
        return false;
    }

    AffineForm put(Noise node, AffineBox box, int seed, AffineForm form) {
        nodes[next] = node;
        boxes[next] = box.id();
        seeds[next] = seed;
        forms[next].set(form);
        next = (next + 1) % SLOTS;
        return form;
    }
}
