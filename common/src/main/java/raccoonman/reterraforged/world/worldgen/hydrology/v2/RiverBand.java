package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Dry banks follow the nearest wetted edge, even outside the strip that changes the shape of the bank. */
final class RiverBand {
    private static final double EDGE_BLOCKS = 2, FLOOD_BLOCKS = 6, BANK_BLOCKS = 12;

    private RiverBand() {}

    /** The seal has finished using edgeLevel. Keep the nearest river's own level through final ground placement. */
    static void remember(FluvialReader reader, BlockSample out, int segment, double t, double distance) {
        out.edgeLevel = Double.NaN;
        if (segment < 0 || distance > BANK_BLOCKS || distance > out.distanceToWater
            || reader.kindAt != null && reader.kindAt[segment] != ChannelVectors.KIND_ACTIVE) return;
        int stream = reader.streamOf(segment);
        int row = (int) Math.round(RiverSection.row(reader.v, reader.arcAt, stream, segment, t));
        if (reader.v.table.reach[row] == ColumnClass.PLACE_DRY_BED) return;
        out.edgeLevel = reader.effectiveLevel(segment, t);
        if (reader.rp.riverSurface) out.bankSegment = segment;
        out.distanceToWater = distance;
    }

    static void apply(BlockSample out) {
        int band = ColumnClass.BAND_NONE;
        if (Double.isFinite(out.edgeLevel) && out.relict < 0 && out.lake < 0 && !Double.isFinite(out.water)
            && out.landform != BlockSample.PALEOCHANNEL && out.landform != BlockSample.WETLAND
            && out.landform != BlockSample.DELTA && ColumnClass.place(out.columnClass) != ColumnClass.PLACE_DRY_BED) {
            double above = Math.floor(out.height) - Math.floor(out.edgeLevel);
            if (out.distanceToWater <= EDGE_BLOCKS && above == 0) band = ColumnClass.BAND_WET_EDGE;
            else if (out.distanceToWater <= FLOOD_BLOCKS && above <= 2) band = ColumnClass.BAND_FLOODED;
            else if (out.distanceToWater <= BANK_BLOCKS && above <= 5) band = ColumnClass.BAND_BANK;
        }
        out.columnClass = ColumnClass.withBand(out.columnClass, band);
    }
}
