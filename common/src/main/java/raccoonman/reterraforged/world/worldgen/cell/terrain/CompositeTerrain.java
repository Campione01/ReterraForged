package raccoonman.reterraforged.world.worldgen.cell.terrain;

public class CompositeTerrain extends Terrain {
    
    CompositeTerrain(int id, Terrain a, Terrain b) {
        this(id, a, b, getDominant(a, b));
    }
    
    private CompositeTerrain(int id, Terrain a, Terrain b, Terrain dominant) {
        super(id, a.getName() + "-" + b.getName(), dominant.getCategory(), dominant, new ITerrain.Delegate() {
            @Override
            public ITerrain getDelegate() {
                return dominant;
            }

            @Override
            public float erosionModifier() {
                return Math.min(a.erosionModifier(), b.erosionModifier());
            }

            @Override
            public boolean isFlat() {
                return a.isFlat() && b.isFlat();
            }
        });
    }
    
    private static Terrain getDominant(Terrain a, Terrain b) {
        TerrainCategory typeA = a.getCategory();
        TerrainCategory typeB = b.getCategory();
        TerrainCategory dom = typeA.getDominant(typeB);
        if (dom == typeA) {
            return a;
        }
        return b;
    }
}
