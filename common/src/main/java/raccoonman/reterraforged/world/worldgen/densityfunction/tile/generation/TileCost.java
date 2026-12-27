package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;

/**
 * One synchronous placement tile on one worker. Read only after successful generation.
 * The height prefix includes the fill, drops, smoothing and terrain finish. All production
 * times exclude the CPU spent reading and hashing the padded tile at the three boundaries.
 */
public final class TileCost {
	private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
	private long start = -1;
	private long phaseStart;
	private long totalNs, terrainNs, dropNs, heightNs, traceNs;
	private String inputHash, markHash, heightHash, outputHash;
	private Witness witness;

	public long totalNs() { return this.totalNs; }
	public long terrainNs() { return this.terrainNs; }
	public long dropNs() { return this.dropNs; }
	public long heightNs() { return this.heightNs; }
	public long traceNs() { return this.traceNs; }
	public String inputHash() { return this.inputHash; }
	public String markHash() { return this.markHash; }
	public String heightHash() { return this.heightHash; }
	public String outputHash() { return this.outputHash; }

	private static long cpu() {
		long now = CPU.getCurrentThreadCpuTime();
		if (now < 0) throw new IllegalStateException("Placement tile CPU time is unavailable");
		return now;
	}

	void start() {
		if (this.start >= 0) throw new IllegalStateException("Placement tile sample already used");
		if (!CPU.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("Placement tile CPU time is unsupported");
		this.start = cpu();
	}

	void beginTerrain() {
		this.phaseStart = cpu();
	}

	void inputReady(Tile tile) {
		long now = cpu();
		this.terrainNs = now - this.phaseStart;
		this.witness = new Witness();
		this.inputHash = this.witness.hash(tile, Fields.ALL);
		this.markHash = this.witness.hash(tile, Fields.MARKS);
		this.traceNs = cpu() - now;
	}

	public void beginDrops() {
		this.phaseStart = cpu();
	}

	public void endDrops() {
		this.dropNs = cpu() - this.phaseStart;
	}

	public void heightReady(Tile tile) {
		long now = cpu();
		this.heightNs = now - this.start - this.traceNs;
		this.heightHash = this.witness.hash(tile, Fields.HEIGHT);
		this.traceNs += cpu() - now;
	}

	void complete(Tile tile) {
		long now = cpu();
		this.totalNs = now - this.start - this.traceNs;
		String finalHeight = this.witness.hash(tile, Fields.HEIGHT);
		if (!this.heightHash.equals(finalHeight)) {
			throw new IllegalStateException("Required filters changed height on tile " + tile.getX() + "," + tile.getZ()
				+ " from " + this.heightHash + " to " + finalHeight);
		}
		this.outputHash = this.witness.hash(tile, Fields.ALL);
		this.witness = null;
		this.traceNs += cpu() - now;
	}

	private enum Fields { ALL, MARKS, HEIGHT }

	/** One SHA-256 state and one fixed buffer for all passes. No cell copies or registry IDs. */
	private static final class Witness {
		private final ByteBuffer buffer = ByteBuffer.allocate(4096);
		private final MessageDigest digest;
		private static final int RIVER_MARKS_VERSION = 2;
		private MessageDigest riverMarks;
		private final ByteBuffer riverEntry = ByteBuffer.allocate(7);

		Witness() {
			this.digest = newDigest();
		}

		private static MessageDigest newDigest() {
			try {
				return MessageDigest.getInstance("SHA-256");
			} catch (NoSuchAlgorithmException impossible) {
				throw new IllegalStateException(impossible);
			}
		}

		String hash(Tile tile, Fields fields) {
			var size = tile.getBlockSize();
			word(tile.getX());
			word(tile.getZ());
			word(size.size());
			word(size.border());
			Cell[] cells = tile.getBacking();
			boolean classified = false;
			// Size.indexOf(x, z) is row-major. Include the whole apron and exclude any spare pool capacity.
			for (int i = 0; i < size.arraySize(); i++) {
				Cell cell = cells[i];
				if (fields != Fields.MARKS) number(cell.height);
				if (fields != Fields.HEIGHT) {
					marks(cell);
					if (cell.fluvialClass != 0 || cell.fluvialWetland) {
						classified |= cell.fluvialClass != 0;
						if (this.riverMarks == null) this.riverMarks = newDigest();
						this.riverEntry.clear().putInt(i).putShort(cell.fluvialClass).put((byte) (cell.fluvialWetland ? 1 : 0));
						this.riverMarks.update(this.riverEntry.array());
					}
				}
				if (fields == Fields.ALL) otherFields(cell);
			}
			// Only a classified tile carries the versioned suffix, including earlier wetland cells.
			if (classified) word(RIVER_MARKS_VERSION);
			flush();
			if (classified) this.digest.update(this.riverMarks.digest());
			else if (this.riverMarks != null) this.riverMarks.reset();
			return HexFormat.of().formatHex(this.digest.digest());
		}

		private void marks(Cell cell) {
			// Compare the resulting marks across views without querying the overlay again.
			flag(cell.erosionMask);
			number(cell.riverMask);
			var terrain = cell.terrain;
			String name = terrain.getName();
			word(name.length());
			for (int i = 0; i < name.length(); i++) {
				if (this.buffer.remaining() < Character.BYTES) flush();
				this.buffer.putChar(name.charAt(i));
			}
			word(terrain.getCategory().ordinal());
			number(terrain.erosionModifier());
			flag(terrain.isCoast());
			flag(terrain.isWetland());
			flag(terrain.isShallowOcean());
			flag(terrain.isDeepOcean());
			flag(terrain.getDelegate() == TerrainCategory.BEACH);
			word(cell.fluvialLandform);
			number(cell.fluvialWaterLevel);
			word(cell.fluvialTerraceLevel);
			flag(cell.fluvialGorgeWall);
			number(cell.fluvialBankBaseHeight);
			number(cell.fluvialBankBaseGradient);
			flag(cell.fluvialRiverClimate);
			var lake = cell.fluvialLakeLandBiome;
			flag(lake != null);
			if (lake != null) {
				number(lake.getBaseTemperature());
				flag(lake.hasPrecipitation());
			}
			var rill = cell.fluvialRill;
			flag(rill != null);
			if (rill != null) {
				word(rill.x());
				word(rill.z());
				word(rill.bedY());
				word(rill.waterY());
				word(rill.role().ordinal());
			}
			flag(cell.fluvialBlock != null);
			if (cell.fluvialBlock != null) block(cell.fluvialBlock);
		}

		@SuppressWarnings("removal")
		private void otherFields(Cell cell) {
			number(cell.seabedHeight);
			number(cell.coastalIslandRelief);
			number(cell.heightErosion);
			number(cell.sediment);
			number(cell.gradient);
			number(cell.regionMoisture);
			number(cell.regionTemperature);
			number(cell.continentId);
			number(cell.continentEdge);
			number(cell.continentEdgeBeforeBay);
			number(cell.continentDistance);
			number(cell.terrainRegionId);
			number(cell.terrainRegionEdge);
			number(cell.terrainRegionCenterX);
			number(cell.terrainRegionCenterZ);
			number(cell.biomeRegionId);
			number(cell.biomeRegionEdge);
			number(cell.macroBiomeId);
			word(cell.continentX);
			word(cell.continentZ);
			word(cell.continentCellX);
			word(cell.continentCellZ);
			word(cell.biome.ordinal());
			number(cell.erosion);
			number(cell.weirdness);
			number(cell.temperature);
			number(cell.moisture);
			word(cell.fakeWaterBiome.ordinal());
			number(cell.beachNoise);
		}

		private void block(BlockFacts.Column column) {
			word(column.x());
			word(column.z());
			word(column.solidTopY());
			word(column.waterTopY());
			word(column.wet().ordinal());
			word(column.material().ordinal());
			word(column.materialDepth());
			wide(column.materialSource());
			flag(column.bareBedrock());
			wide(column.geometrySource());
			flag(column.sectionOnly());
			flag(column.materialOnly());
			var section = column.section();
			flag(section != null);
			if (section != null) {
				word(section.bankY());
				word(section.valleyFloorY());
				wide(Double.doubleToRawLongBits(section.leftExtent()));
				wide(Double.doubleToRawLongBits(section.rightExtent()));
			}
			word(column.faces().size());
			for (int i = 0; i < column.faces().size(); i++) {
				var face = column.faces().get(i);
				word(face.side());
				word(face.bottomY());
				word(face.topY());
				word(face.material().ordinal());
				wide(face.source());
			}
			word(column.layers().size());
			for (int i = 0; i < column.layers().size(); i++) {
				var layer = column.layers().get(i);
				word(layer.bottomY());
				word(layer.topY());
				word(layer.material().ordinal());
				wide(layer.source());
			}
		}

		private void flag(boolean value) {
			if (!this.buffer.hasRemaining()) flush();
			this.buffer.put((byte) (value ? 1 : 0));
		}

		private void number(float value) {
			word(Float.floatToRawIntBits(value));
		}

		private void word(int value) {
			if (this.buffer.remaining() < Integer.BYTES) flush();
			this.buffer.putInt(value);
		}

		private void wide(long value) {
			if (this.buffer.remaining() < Long.BYTES) flush();
			this.buffer.putLong(value);
		}

		private void flush() {
			this.digest.update(this.buffer.array(), 0, this.buffer.position());
			this.buffer.clear();
		}
	}
}
