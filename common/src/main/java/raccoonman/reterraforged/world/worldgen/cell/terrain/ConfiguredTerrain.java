package raccoonman.reterraforged.world.worldgen.cell.terrain;

public class ConfiguredTerrain extends Terrain {
    
    ConfiguredTerrain(int id, String name, TerrainCategory category, float erosionModifier) {
        this(id, name, category, erosionModifier, category.isMountain(), category.overridesRiver(), category.isVolcano());
    }
    
    ConfiguredTerrain(int id, String name, TerrainCategory category, boolean overridesRiver) {
        this(id, name, category, category.erosionModifier(), category.isMountain(), overridesRiver, category.isVolcano());
    }
    
    ConfiguredTerrain(int id, String name, TerrainCategory category, boolean isMountain, boolean overridesRiver, boolean isVolcano) {
        this(id, name, category, category.erosionModifier(), isMountain, overridesRiver, isVolcano);
    }
    
    /** A volcano also overrides the coast. */
    ConfiguredTerrain(int id, String name, TerrainCategory category, float erosionModifier, boolean isMountain, boolean overridesRiver, boolean isVolcano) {
        super(id, name, category, category, new ITerrain.Delegate() {
            @Override
            public ITerrain getDelegate() {
                return category;
            }

            @Override
            public float erosionModifier() {
                return erosionModifier;
            }

            @Override
            public boolean isMountain() {
                return isMountain;
            }

            @Override
            public boolean overridesRiver() {
                return overridesRiver;
            }

            @Override
            public boolean isVolcano() {
                return isVolcano;
            }

            @Override
            public boolean overridesCoast() {
                return isVolcano;
            }
        });
    }
}
