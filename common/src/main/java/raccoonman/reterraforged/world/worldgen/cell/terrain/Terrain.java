package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/**
 * A kind of ground. Its answers are read once, while it is made: the stages of a tile ask for them many times per cell, and through
 * a chain of delegates each answer costs several dispatched calls. A subclass passes its own answers up instead of overriding.
 */
public class Terrain implements ITerrain.Delegate {
    private static final int FLAT = 1, RIVER = 1 << 1, SHALLOW_OCEAN = 1 << 2, DEEP_OCEAN = 1 << 3, COAST = 1 << 4, SUBMERGED = 1 << 5,
        OVERGROUND = 1 << 6, OVERRIDES_RIVER = 1 << 7, OVERRIDES_COAST = 1 << 8, LAKE = 1 << 9, WETLAND = 1 << 10, MOUNTAIN = 1 << 11,
        VOLCANO = 1 << 12;

    private int id;
    private String name;
    private TerrainCategory type;
    private ITerrain delegate;
    private final float erosionModifier;
    private final int answers;
    
    Terrain(int id, String name, Terrain terrain) {
        this(id, name, terrain.getCategory(), terrain);
    }
    
    Terrain(int id, String name, TerrainCategory type) {
        this(id, name, type, type);
    }
    
    Terrain(int id, String name, TerrainCategory type, ITerrain delegate) {
        this(id, name, type, delegate, delegate);
    }

    /** @param answers what the new terrain says of itself; not kept */
    Terrain(int id, String name, TerrainCategory type, ITerrain delegate, ITerrain answers) {
        this.id = id;
        this.name = name;
        this.type = type;
        this.delegate = delegate;
        this.erosionModifier = answers.erosionModifier();
        this.answers = answersOf(answers);
    }
    
    public int getId() {
        return this.id;
    }
    
    public String getName() {
        return this.name;
    }
    
    public TerrainCategory getCategory() {
        return this.type;
    }
    
    public float getRenderHue() {
        return NoiseUtil.valCoord2D(this.name.hashCode(), 0, 0);
    }
    
    @Override
    public ITerrain getDelegate() {
        return this.delegate;
    }
    
    @Override
    public float erosionModifier() {
        return this.erosionModifier;
    }

    @Override
    public boolean isFlat() {
        return (this.answers & FLAT) != 0;
    }

    @Override
    public boolean isRiver() {
        return (this.answers & RIVER) != 0;
    }

    @Override
    public boolean isShallowOcean() {
        return (this.answers & SHALLOW_OCEAN) != 0;
    }

    @Override
    public boolean isDeepOcean() {
        return (this.answers & DEEP_OCEAN) != 0;
    }

    @Override
    public boolean isCoast() {
        return (this.answers & COAST) != 0;
    }

    @Override
    public boolean isSubmerged() {
        return (this.answers & SUBMERGED) != 0;
    }

    @Override
    public boolean isOverground() {
        return (this.answers & OVERGROUND) != 0;
    }

    @Override
    public boolean overridesRiver() {
        return (this.answers & OVERRIDES_RIVER) != 0;
    }

    @Override
    public boolean overridesCoast() {
        return (this.answers & OVERRIDES_COAST) != 0;
    }

    @Override
    public boolean isLake() {
        return (this.answers & LAKE) != 0;
    }

    @Override
    public boolean isWetland() {
        return (this.answers & WETLAND) != 0;
    }

    @Override
    public boolean isMountain() {
        return (this.answers & MOUNTAIN) != 0;
    }

    @Override
    public boolean isVolcano() {
        return (this.answers & VOLCANO) != 0;
    }

    private static int answersOf(ITerrain terrain) {
        return (terrain.isFlat() ? FLAT : 0)
            | (terrain.isRiver() ? RIVER : 0)
            | (terrain.isShallowOcean() ? SHALLOW_OCEAN : 0)
            | (terrain.isDeepOcean() ? DEEP_OCEAN : 0)
            | (terrain.isCoast() ? COAST : 0)
            | (terrain.isSubmerged() ? SUBMERGED : 0)
            | (terrain.isOverground() ? OVERGROUND : 0)
            | (terrain.overridesRiver() ? OVERRIDES_RIVER : 0)
            | (terrain.overridesCoast() ? OVERRIDES_COAST : 0)
            | (terrain.isLake() ? LAKE : 0)
            | (terrain.isWetland() ? WETLAND : 0)
            | (terrain.isMountain() ? MOUNTAIN : 0)
            | (terrain.isVolcano() ? VOLCANO : 0);
    }

    @Override
    public String toString() {
        return this.getName();
    }
    
    public Terrain withId(int id) {
        ITerrain delegate = (this.delegate instanceof Terrain) ? this.delegate : this;
        return new Terrain(id, this.name, this.type, delegate);
    }
}
