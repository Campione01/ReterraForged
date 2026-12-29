package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.util.Arrays;

import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.concurrent.cache.SafeCloseable;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.biome.territory.SnowCaps;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Filterable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BarLinks;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants;

/**
 * One square of filtered terrain. While it is made it holds a cell for every column, the border included. What {@link TileCache} gives out is
 * a {@link PackedTile} with the same values: it makes a new cell for each call that returns one, so a reader of many columns should fill one
 * of its own ({@link #read}, {@link Chunk#read}, {@link Chunk#sample}).
 */
public class Tile implements SafeCloseable, Filterable, CellLookup {
	private int x, z;
	private int chunkX, chunkZ;
	private int size;
	private int border;
	private Size blockSize;
	private Size chunkSize;
	private Resource<Cell[]> cacheResource;
	private Resource<Chunk[]> chunkResource;
	private Cell[] cache;
	private Chunk[] chunks;
	private SnowCaps snowCaps;
	private BarLinks barLinks;
	
	public Tile(int x, int z, int size, int border, Size blockSize, Size chunkSize, Resource<Cell[]> cacheResource, Resource<Chunk[]> chunkResource) {
		this(x, z, size, border, blockSize, chunkSize, cacheResource, chunkResource, true);
	}

	/** Unless it is open from the start, a tile takes its cells with {@link #open}, so that one that waits for a worker holds none. */
	public Tile(int x, int z, int size, int border, Size blockSize, Size chunkSize, Resource<Cell[]> cacheResource, Resource<Chunk[]> chunkResource, boolean open) {
		this.x = x;
		this.z = z;
        this.chunkX = x << size;
        this.chunkZ = z << size;
        this.size = size;
        this.border = border;
		this.blockSize = blockSize;
		this.chunkSize = chunkSize;
		this.cacheResource = cacheResource;
		this.chunkResource = chunkResource;
		if (open) this.open();
	}

	/** Takes the cells unless that has happened. Each thread that fills the tile calls it before it asks for a chunk, and then sees the same ones. */
	public synchronized void open() {
		if (this.cache == null) {
			this.chunks = this.chunkResource.get();
			this.cache = this.cacheResource.get();
		}
	}

	/** A tile of the same place and shape that has no cells. */
	Tile(Tile place) {
		this.x = place.x;
		this.z = place.z;
		this.chunkX = place.chunkX;
		this.chunkZ = place.chunkZ;
		this.size = place.size;
		this.border = place.border;
		this.blockSize = place.blockSize;
		this.chunkSize = place.chunkSize;
		this.snowCaps = place.snowCaps;
		this.cacheResource = Resource.empty();
		this.chunkResource = Resource.empty();
		this.chunks = new Chunk[place.chunkSize.arraySize()];
	}
	
	public void setSnowCaps(SnowCaps caps) {
		this.snowCaps = caps;
	}

	/** Before scheduling the fill tasks, include the border in their grid. */
	public void prepareBarLinks() {
		int margin = this.blockSize.border();
		this.barLinks = new BarLinks(this.getBlockX() - margin, this.getBlockZ() - margin, this.chunkSize.total());
	}

	public void bindBarLinks(Object scratch, int x, int z, int endX, int endZ) {
		if (this.barLinks != null) this.barLinks.bind(scratch, x, z, endX, endZ);
	}

	/** After all fills finish, only the composition scratch needs the grid. */
	public void takeBarLinks(Object scratch) {
		this.bindBarLinks(scratch, 0, 0, this.chunkSize.total(), this.chunkSize.total());
		this.barLinks = null;
	}

	public boolean smallSummit(int quartX, int quartZ) {
		return this.snowCaps != null && this.snowCaps.small(quartX, quartZ);
	}

	public int getX() {
		return this.x;
	}
	
	public int getZ() {
		return this.z;
	}
	
	@Override
	public Cell lookup(int blockX, int blockZ) {
		int border = this.blockSize.border();
        int relBlockX = border + this.blockSize.mask(blockX);
        int relBlockZ = border + this.blockSize.mask(blockZ);
        return this.cell(relBlockX, relBlockZ);
	}

	/** Copies what {@link #lookup} returns for the column into a cell of the caller, without an allocation. */
	public void read(int blockX, int blockZ, Cell into) {
		int border = this.blockSize.border();
		this.load(border + this.blockSize.mask(blockX), border + this.blockSize.mask(blockZ), into);
	}
	
	public Chunk getChunkWriter(int chunkX, int chunkZ) {
        int index = this.chunkSize.indexOf(chunkX, chunkZ);
        return this.computeChunk(index, chunkX, chunkZ);
	}
	
	public Chunk getChunkReader(int chunkX, int chunkZ) {
        int relChunkX = this.chunkSize.border() + this.chunkSize.mask(chunkX);
        int relChunkZ = this.chunkSize.border() + this.chunkSize.mask(chunkZ);
        int index = this.chunkSize.indexOf(relChunkX, relChunkZ);
        return this.computeChunk(index, relChunkX, relChunkZ);
	}
	
    public void iterate(Cell.Visitor visitor) {
        for (int dz = 0; dz < this.blockSize.size(); ++dz) {
            int z = this.blockSize.border() + dz;
            for (int dx = 0; dx < this.blockSize.size(); ++dx) {
                int x = this.blockSize.border() + dx;
                visitor.visit(this.cell(x, z), dx, dz);
            }
        }
    }

	@Override
	public int getBlockX() {
		return Size.chunkToBlock(this.chunkX);
	}

	@Override
	public int getBlockZ() {
		return Size.chunkToBlock(this.chunkZ);
	}

	@Override
	public Size getBlockSize() {
		return this.blockSize;
	}

	public Size getChunksSize() {
		return this.chunkSize;
	}

	@Override
	public Cell[] getBacking() {
		if (this.cache == null) this.open();
		return this.cache;
	}

	@Override
	public Cell getCellRaw(int x, int z) {
		int index = Tile.this.blockSize.indexOf(x, z);
        if (index < 0 || index >= Tile.this.blockSize.arraySize()) {
            return Cell.empty();
        }
        return Tile.this.cache[index];
	}

	@Override
	public void close() {
		if (this.cache != null) {
			for (Cell cell : this.cache) {
				cell.reset();
			}
			Arrays.fill(this.chunks, null);
		}
		this.cacheResource.close();
		this.chunkResource.close();
	}
	
	// How the values of a column are read, by its position in the padded tile.
	Cell cell(int relX, int relZ) {
		return this.cache[this.blockSize.indexOf(relX, relZ)];
	}

	void load(int relX, int relZ, Cell into) {
		into.copyFrom(this.cell(relX, relZ));
	}

    boolean classified(int relX, int relZ) {
        for (int z = relZ; z < relZ + 16; z++) {
            for (int x = relX; x < relX + 16; x++) {
                Cell cell = this.cell(x, z);
                if (cell.fluvialPlants() && RiverPlants.classified(cell)) return true;
            }
        }
        return false;
    }

	float height(int relX, int relZ) {
		return this.cell(relX, relZ).height;
	}

	float biomeRegionEdge(int relX, int relZ) {
		return this.cell(relX, relZ).biomeRegionEdge;
	}

	Cell sample(CellSampler.Field field, int relX, int relZ, Cell scratch) {
		return this.cell(relX, relZ);
	}

	public void setSites(BiomePatches patches) {
		int margin = this.blockSize.border() >> 2;
		for (int z = 0; z < this.chunkSize.size(); z++) {
			for (int x = 0; x < this.chunkSize.size(); x++) {
				Chunk chunk = this.getChunkReader(x, z);
				chunk.sites = patches.chunk(margin + x * 4, margin + z * 4);
				chunk.hasSites = true;
			}
		}
	}

    private Chunk computeChunk(int index, int chunkX, int chunkZ) {
        if (this.chunks == null) this.open();
        Chunk chunk = this.chunks[index];
        if (chunk == null) {
            chunk = new Chunk(chunkX, chunkZ);
            this.chunks[index] = chunk;
        }
        return chunk;
    }
	
	public class Chunk {
        private int chunkX;
        private int chunkZ;
        // Companion mods read the two block origins directly.
        private int blockX;
        private int blockZ;
        private int sites;
        private boolean hasSites;
        private int regionBlockX;
        private int regionBlockZ;
		
		public Chunk(int regionChunkX, int regionChunkZ) {
            this.regionBlockX = regionChunkX << 4;
            this.regionBlockZ = regionChunkZ << 4;
            this.chunkX = Tile.this.chunkX + regionChunkX - Tile.this.border;
            this.chunkZ = Tile.this.chunkZ + regionChunkZ - Tile.this.border;
            this.blockX = this.chunkX << 4;
            this.blockZ = this.chunkZ << 4;
		}
		
        public int getChunkX() {
            return this.chunkX;
        }
        
        public int getChunkZ() {
            return this.chunkZ;
        }
        
        public int getBlockX() {
            return this.blockX;
        }
        
        public int getBlockZ() {
            return this.blockZ;
        }

        void copySites(Chunk source) {
            this.sites = source.sites;
            this.hasSites = source.hasSites;
        }

        public int site(int x, int z) {
            int quart = (z & 12) | ((x & 12) >> 2);
            return this.hasSites ? this.sites >>> (2 * quart) & 3 : -1;
        }

        public boolean hasRiverClass() {
            return Tile.this.classified(this.regionBlockX, this.regionBlockZ);
        }
        
        public Cell getCell(int blockX, int blockZ) {
            int relX = this.regionBlockX + (blockX & 0xF);
            int relZ = this.regionBlockZ + (blockZ & 0xF);
            return Tile.this.cell(relX, relZ);
        }

        /** Copies what {@link #getCell} returns for the column into a cell of the caller, without an allocation. */
        public void read(int blockX, int blockZ, Cell into) {
            Tile.this.load(this.regionBlockX + (blockX & 0xF), this.regionBlockZ + (blockZ & 0xF), into);
        }

        /** The height of the column's cell. */
        public float getHeight(int blockX, int blockZ) {
            return Tile.this.height(this.regionBlockX + (blockX & 0xF), this.regionBlockZ + (blockZ & 0xF));
        }

        /** The biome region edge of the column's cell. */
        public float getBiomeRegionEdge(int blockX, int blockZ) {
            return Tile.this.biomeRegionEdge(this.regionBlockX + (blockX & 0xF), this.regionBlockZ + (blockZ & 0xF));
        }

        /**
         * A cell for {@link CellSampler.Field#read} of this one field at the column. A finished tile puts only the values that the field looks at
         * into {@code scratch} and returns that, so the rest of the cell means nothing; other tiles return their own cell.
         */
        public Cell sample(CellSampler.Field field, int blockX, int blockZ, Cell scratch) {
            return Tile.this.sample(field, this.regionBlockX + (blockX & 0xF), this.regionBlockZ + (blockZ & 0xF), scratch);
        }
	}
}
