package raccoonman.reterraforged.world.worldgen.noise.module;

/**
 * The scratch of one evaluation lane: the octave loops, the remembered nodes and two stacks of reused forms and boxes.
 * Whoever takes from the stacks in a loop or below a caller's own forms puts them back with {@link #release}. What is
 * taken holds the values of its last use. A graph too deep for the stacks gets new objects that are not kept.
 */
public final class AffineWork {
    // Includes 64 patches and their directory (6.9 KiB), two axes, five double arrays
    // (20,20,25,28,28), 12 octave forms, eight remembered nodes with their forms (0.5 KiB),
    // both stacks (1.7 KiB) and the enclosing objects: 10.4 KiB with 12-byte headers, 4-byte
    // references and 8-byte alignment. The caller's boxes and AffineSpectrum are separate.
    public static final int RETAINED_BYTES = 12 * 1024;
    // The native recipes take at most 23 forms and 4 boxes at once.
    private static final int FORMS = 32, BOXES = 6;

    final AffineOctaves octaves = new AffineOctaves();
    final AffineMemo memo = new AffineMemo();
    private final AffineForm[] forms = new AffineForm[FORMS];
    private final AffineBox[] boxes = new AffineBox[BOXES];
    private int formsTaken, boxesTaken;
    private long boxesFilled;

    public AffineWork() {
        for (int i = 0; i < FORMS; i++) forms[i] = new AffineForm();
        for (int i = 0; i < BOXES; i++) boxes[i] = new AffineBox(this);
    }

    public AffineForm form() {
        int i = formsTaken++;
        return i < FORMS ? forms[i] : new AffineForm();
    }

    /** A box to be refilled. */
    public AffineBox box() {
        int i = boxesTaken++;
        return i < BOXES ? boxes[i] : new AffineBox(this);
    }

    /** What is taken at this moment, for {@link #release}. */
    public long mark() {
        return (long) boxesTaken << 32 | formsTaken;
    }

    /** Puts back everything taken since the mark. Mark 0 empties the stacks. */
    public void release(long mark) {
        this.formsTaken = (int) mark;
        this.boxesTaken = (int) (mark >>> 32);
    }

    long nextBox() {
        return ++boxesFilled;
    }
}
