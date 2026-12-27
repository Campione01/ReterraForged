package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;

/** The dry landform and wet kind survive a class-based surface. Neither a block nor its sediment source is a shape. */
final class GeometryRows {
    private static final int PLAIN = 0, TREAD = 1, SCAR = 2, MARSH = 3, DEPOSIT = 4, SLOPE = 5, TALUS_SLOPE = 6;
    // Dry deposits without a reach belong to the surface as a whole, never to a parcel of sediment.
    static final long LOCAL_SURFACE = Long.MAX_VALUE;

    private GeometryRows() {}

    static boolean enabled(ReadParameters read) { return read.riverTable && read.riverSurface; }

    static int landform(Material material) {
        return switch (material) {
            case TERRACE_GRAVEL -> TREAD;
            case DRY_PALEOCHANNEL -> SCAR;
            case OXBOW_WETLAND -> MARSH;
            case ALLUVIAL_PLAIN -> DEPOSIT;
            case COLLUVIAL_SLOPE -> SLOPE;
            case TALUS -> TALUS_SLOPE;
            default -> PLAIN;
        };
    }

    /** A one-block description for consumers of the exact column. Climate and the local river section decide the actual surface. */
    static Material surface(WetKind wet, int landform, long geometry) {
        if (landform != PLAIN) {
            if (wet != WetKind.DRY || landform < DEPOSIT && geometry == NO_KEY) throw invalid();
            return switch (landform) {
                case TREAD -> Material.TERRACE_GRAVEL;
                case SCAR -> Material.DRY_PALEOCHANNEL;
                case MARSH -> Material.OXBOW_WETLAND;
                case DEPOSIT -> Material.ALLUVIAL_PLAIN;
                case SLOPE -> Material.COLLUVIAL_SLOPE;
                case TALUS_SLOPE -> Material.TALUS;
                default -> throw invalid();
            };
        }
        if (geometry == NO_KEY) return Material.BASE;
        return switch (wet) {
            case RIVER, OPEN_BRANCH -> Material.BED_GRAVEL;
            case OXBOW -> Material.OXBOW_WETLAND;
            case WETLAND -> Material.WETLAND_MUD;
            default -> Material.BASE;
        };
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid dry landform in an exact river row");
    }

    static long source(Material surface, long geometry) {
        return surface == Material.BASE ? NO_KEY : geometry == NO_KEY ? LOCAL_SURFACE : geometry;
    }

    static Column project(Column row) {
        int dry = row.wet() == WetKind.DRY ? landform(row.material()) : PLAIN;
        long geometry = row.geometrySource();
        var surface = surface(row.wet(), dry, geometry);
        return new Column(row.x(), row.z(), row.solidTopY(), row.waterTopY(), row.wet(), surface,
            surface == Material.BASE ? 0 : 1, source(surface, geometry), false, geometry, row.section(),
            List.of(), List.of(), row.sectionOnly(), row.materialOnly());
    }

    /** A tread retains the local cover left after the cut. Its layers include any exposed side across a tile boundary. */
    static void placeTread(BlockSample sample, double ground, double units) {
        Column row = sample.exactColumn;
        if (row.material() != Material.TERRACE_GRAVEL || row.wet() != WetKind.DRY || !row.layers().isEmpty()) return;
        int top = units > 0 ? (int) ((float) (ground / units) * (float) units) : (int) ground;
        int depth = (int) Math.floor(sample.alluvium - Math.max(0, (double) top - row.solidTopY()));
        if (depth <= row.materialDepth()) return;
        sample.exactColumn = new Column(row.x(), row.z(), row.solidTopY(), row.waterTopY(), row.wet(), row.material(),
            depth, row.materialSource(), false, row.geometrySource(), row.section(), row.faces(), row.layers());
    }

    /** The accepted rows are still ordered and addressable. Write the final station directory directly. */
    static BlockFacts pack(BlockCompositionAssembly.Rows rows, AdaptiveLakeShore.OwnedBase base, SolveControl control) {
        if (rows.size == 0) return BlockFacts.EMPTY;
        var survey = base instanceof PublicationSurvey s && s.hybrid() ? s : null;
        try (var writer = new DressedRows.Writer(rows.size, Lease.of(base), true)) {
            int i = 0;
            for (Column row : rows) {
                if ((i++ & 1023) == 0) control.check();
                if (survey != null && row.overridesPlacement()) {
                    edge(survey, rows, row.x(), row.z(), true);
                }
                writer.geometry(row);
            }
            return writer.finish();
        }
    }

    static void deposit(ErosionState state, BlockCompositionAssembly.Rows rows, PublicationSurvey survey,
                        int x, int z, Round6Contracts.PointFacts point, FluvialReader.PointDetail detail) {
        edge(survey, rows, x, z, false);
        var surface = SurfaceMaterial.deposit(state, x, z, point, detail);
        if (surface == Material.BASE) return;
        rows.put(BlockWindow.key(x, z), new Column(x, z, point.solidTopY, Round6Contracts.NO_Y,
            WetKind.DRY, surface, 1, LOCAL_SURFACE, false, NO_KEY, null, List.of(), List.of(), false, true));
    }

    /** Only missing boundary positions can add LIGHT placements. They need no contact or material sample. */
    static void edge(PublicationSurvey survey, BlockCompositionAssembly.Rows rows, int x, int z, boolean edit) {
        if (survey == null || !survey.hybrid()) return;
        int mask = 0;
        for (int side = 0; side < 4; side++) {
            long a = (long) x + SurfaceMaterial.SIDE_X[side], b = (long) z + SurfaceMaterial.SIDE_Z[side];
            if ((int) a == a && (int) b == b && !rows.containsKey(BlockWindow.key((int) a, (int) b))) mask |= 1 << side;
        }
        if (mask != 0) survey.publishEdge(x, z, mask, edit);
    }
}
