package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;

/**
 * {@link RegionCrossFade#apply} for the lanes of a batch, in rounds. A round asks for every recipe once per column, however
 * many sites around the column choose it, so that its owner can evaluate a recipe for all of its columns together. The
 * weights and the order of every sum are those of the single column, and a recipe reads nothing of a column but its position.
 */
public final class RegionFadeLanes {
    /** The most entries of one column, its own recipe included. */
    private static final int ENTRIES = RegionCrossFade.Sample.OTHERS + 1;

    private final RegionCrossFade fade;
    private final RegionCrossFade.Sample sample = new RegionCrossFade.Sample();
    private final float[] px, pz;

    // The columns of a round. The entries of a column end with its own recipe.
    private final int[] lane, first;
    private int columns;
    private final int[] answer;
    private final double[] weight;
    private int entries;

    // What the round asks for. A recipe is dropped as soon as it is handed out.
    private final int[] asking;
    private final TerrainPopulator[] recipe;
    private final float[] height, erosion, weirdness;
    private int asked, next;
    private final int[] handed;
    private int lanes;

    /** @param capacity the most lanes of a batch. A round of 256 keeps about 25 KB, see TerrainBatch.MAX_BYTES. */
    public RegionFadeLanes(RegionCrossFade fade, int capacity) {
        this.fade = fade;
        this.px = new float[capacity];
        this.pz = new float[capacity];
        this.lane = new int[capacity];
        this.first = new int[capacity];
        this.handed = new int[capacity];
        int room = 2 * capacity + ENTRIES;
        this.answer = new int[room];
        this.weight = new double[room];
        this.asking = new int[room];
        this.recipe = new TerrainPopulator[room];
        this.height = new float[room];
        this.erosion = new float[room];
        this.weirdness = new float[room];
    }

    /** Remembers where the listed lanes lie among the regions, as {@link RegionModule#applyWarped} leaves their positions. */
    public void place(int[] lanes, float[] x, float[] z, int n) {
        for (int i = 0; i < n; ++i) {
            this.px[lanes[i]] = x[i];
            this.pz[lanes[i]] = z[i];
        }
    }

    /**
     * Opens a round for located columns, beginning with the one at a place of the list.
     * @param x the coordinates of the recipes, by lane
     * @return the place of the first column that waits for the next round
     */
    public int open(Cell[] cells, int[] list, int from, int n, float[] x, float[] z) {
        this.columns = this.entries = this.asked = this.next = 0;
        RegionSelector selector = this.fade.selector();
        int place = from;
        for (; place < n && this.entries + ENTRIES <= this.answer.length; ++place) {
            int i = list[place];
            Cell cell = cells[i];
            int own = this.asked;
            this.lane[this.columns] = i;
            this.first[this.columns++] = this.entries;
            if (cell.terrainRegionEdge != 1.0F) {
                cell.terrain = TerrainType.FLATS;
                this.fade.regions().measure(this.px[i], this.pz[i], this.sample);
                int others = this.fade.weigh(this.sample);
                for (int k = 0; k < others; ++k) {
                    CellPopulator choice = selector.get(this.sample.id(k));
                    if (choice instanceof TerrainPopulator known) {
                        this.enter(this.ask(known, i, own), this.sample.weights[k]);
                    } else {
                        this.enter(this.sampled(choice, this.sample.neighbor(cell, k), i, x[i], z[i]), this.sample.weights[k]);
                    }
                }
            }
            CellPopulator choice = selector.get(cell.terrainRegionId);
            if (choice instanceof TerrainPopulator known) {
                cell.terrain = known.type();
                this.enter(this.ask(known, i, own), this.sample.nearestWeight);
            } else {
                this.enter(this.sampled(choice, cell, i, x[i], z[i]), this.sample.nearestWeight);
            }
        }
        return place;
    }

    private void enter(int answer, double weight) {
        this.answer[this.entries] = answer;
        this.weight[this.entries++] = weight;
    }

    private int ask(TerrainPopulator known, int lane, int own) {
        for (int k = own; k < this.asked; ++k) {
            if (this.recipe[k] == known) return k;
        }
        this.asking[this.asked] = lane;
        this.recipe[this.asked] = known;
        return this.asked++;
    }

    /** A volcano can keep the tag that it finds, so it is applied to a cell and not asked for. */
    private int sampled(CellPopulator choice, Cell cell, int lane, float x, float z) {
        choice.apply(cell, x, z);
        this.asking[this.asked] = lane;
        this.recipe[this.asked] = null;
        this.height[this.asked] = cell.height;
        this.erosion[this.asked] = cell.erosion;
        this.weirdness[this.asked] = cell.weirdness;
        return this.asked++;
    }

    /** Hands out a recipe of the round with its lanes, or null when all of them have been handed out. */
    public TerrainPopulator next() {
        while (this.next < this.asked && this.recipe[this.next] == null) ++this.next;
        this.lanes = 0;
        if (this.next == this.asked) return null;
        TerrainPopulator choice = this.recipe[this.next];
        for (int k = this.next; k < this.asked; ++k) {
            if (this.recipe[k] != choice) continue;
            this.recipe[k] = null;
            this.handed[this.lanes++] = k;
        }
        return choice;
    }

    /** The lanes of the recipe that was handed out last. */
    public int lanes() { return this.lanes; }
    public int lane(int i) { return this.asking[this.handed[i]]; }

    public void height(int i, float height) { this.height[this.handed[i]] = height; }

    /** Not asked of geometry samples. */
    public void shape(int i, float erosion, float weirdness) {
        this.erosion[this.handed[i]] = erosion;
        this.weirdness[this.handed[i]] = weirdness;
    }

    /** Mixes the answers of the round into its columns. */
    public void close(Cell[] cells) {
        for (int column = 0; column < this.columns; ++column) {
            Cell cell = cells[this.lane[column]];
            int last = (column + 1 < this.columns ? this.first[column + 1] : this.entries) - 1;
            double total = 0.0D;
            double height = 0.0D;
            double erosion = 0.0D;
            double weirdness = 0.0D;
            for (int k = this.first[column]; k < last; ++k) {
                double weight = this.weight[k];
                int from = this.answer[k];
                total += weight;
                height += weight * this.height[from];
                erosion += weight * this.erosion[from];
                weirdness += weight * this.weirdness[from];
            }
            double weight = this.weight[last];
            double sum = total + weight;
            int own = this.answer[last];
            boolean mixed = total > 0.0D;
            cell.height = mixed ? (float) ((height + weight * this.height[own]) / sum) : this.height[own];
            if (!(cell instanceof Cell.GeometrySample)) {
                cell.erosion = mixed ? (float) ((erosion + weight * this.erosion[own]) / sum) : this.erosion[own];
                cell.weirdness = mixed ? (float) ((weirdness + weight * this.weirdness[own]) / sum) : this.weirdness[own];
            }
        }
    }
}
