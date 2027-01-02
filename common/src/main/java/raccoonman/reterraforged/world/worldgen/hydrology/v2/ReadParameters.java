package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;
import java.util.Map;

/** Constants of the block reconstruction. Stored in the header, so a stored form always samples the same way. */
public final class ReadParameters {
    /** Bank top above the water at the wetted edge, blocks. */
    public double freeboard = 1.0;
    /** Width of the bank blend beyond the wetted edge, in channel widths. */
    public double bankBlendWidths = 0.75;
    /** Narrowest bank blend, blocks. */
    public double minBankBlocks = 3.0;
    /** Smallest wetted half-width, blocks: a band at least 1/sqrt(2) wide on each side of any line is 4-connected. */
    public double minHalfWidth = 0.75;
    /** Water depth at the wetted edge, blocks; the centre is as deep as the vertex depth. */
    public double edgeDepth = 1.0;
    /** Share of the base detail kept on floodplain and filled-basin floors. */
    public double floorDetailKeep = 0.35;
    /** Deepest the base's detail may take a floor below its planed surface B(zFinal), blocks (revision 3). */
    public double floorHollowDepth = 0.5;
    /** A dry block whose base is at or above sea level and whose composed height falls below it is set to sea level plus
     * this, blocks: 0.5 keeps its top block at the sea's top water block under either block convention (floor(h) or
     * ceil(h) - 1), so the sea does not flood it; 0 turns the guard off (revision 3). */
    public double landAboveSea = 0.5;
    /** Revision 1 only (the lake outline was this weight of the lake mask's B-spline); not read since revision 2, where the
     * outline is the level crossing of the bilinear lattice surface. Kept so revision-1 code and stored headers still work. */
    public double lakeMinWeight = 0.25;
    /** Drop of the lake shore floor per block of distance from the nearest wetted lake cell beyond the first ring, blocks. */
    public double lakeShoreFall = 1.0;
    /** Farthest distance from a wetted lake cell at which the shore floor applies, blocks (keep below the spacing). */
    public double lakeShoreReach = 6.0;
    /** Largest distance to water reported, blocks. */
    public double waterSearch = 16.0;
    /** Revision 5a. Least reach of a valley side, blocks, counted from the outer edge of a channel's bench (the wetted edge
     * where there is none); where the ground stands high it reaches further, up to sideReach + the bank zone from the wetted
     * edge (sideClimb). A stream has a bank floor within sideReach of its bench. At most waterSearch (the index reach).
     * 0: revision 4's fixed bank blend and bank floors. */
    public double sideReach = 16.0;
    /** Slope of the valley side at the outer edge of the bench (the wetted edge where there is none), blocks per block. */
    public double sideBankSlope = 0.5;
    /** Slope the valley side steepens to at sideRadius and keeps beyond it. */
    public double sideWallSlope = 1.5;
    /** Distance from the outer edge of the bench over which the side steepens from the bank slope to the wall slope,
     * blocks; above 0 while sideReach is. */
    public double sideRadius = 8.0;
    /** Revision 5a. A channel wider than this has a bench beside it, blocks of width. */
    public double sideBenchFrom = 12.0;
    /** Width of the bench per block of channel width beyond sideBenchFrom: over it ground above the bank top is lowered to
     * the bank top (a floodplain beside a wide river), and the valley side starts at its outer edge. 0: no bench. */
    public double sideBenchWidths = 0.35;
    /** Revision 5a. The steepest average slope a valley side is given to meet the ground: its reach beyond the bench is the
     * ground's height above the bank top divided by this, at least sideReach and at most sideReach + the bank zone - the
     * bench (as far as the channel index reaches). 0: the reach is sideReach whatever the height. */
    public double sideClimb = 1.5;
    /** Revision 5a. Width of the talus apron of a cliff, blocks: where the stored rock value says cliff, ground above the
     * side's line is lowered to it over this distance from the bench's outer edge and left as it is beyond, so the cliff
     * stands back from the water and the ground behind its rim is untouched. At most sideReach while sideReach is above 0. */
    public double sideApron = 3.0;
    /** Fall of the bank floor beyond the bank zone, blocks per block: low ground beside a channel is raised to a bank that
     * slopes away instead of ending in a face. Also the slope of the cone over the channel water around a raised block that
     * bounds its bank floor. */
    public double leveeSlope = 1.5;
    /** Half-length of the stretch of channel whose mean level a dry block refers to, per block of its distance from the
     * wetted edge (at least 1.5 blocks): beside a fall the side follows the smoothed long profile, not the fall itself.
     * Above 0 while sideReach is. */
    public double levelWindow = 2.0;
    /** Revision 5a. A bend run's level lies below the stored level at its downstream end by at most the next run's own drop
     * plus this, blocks, and a lead-in lowers the water by no more than its run lies below the stored level at its start.
     * Negative: no limit (revision 4, where the lowering piled up from run to run on reaches steeper than the lead-in). */
    public double bendInherit = 1.0;
    /** Revision 5c. How far the valley side of a bend differs between its banks, 0 .. 1: on the outer bank the bench is
     * dropped and the side rises at the wall slope from the water's edge (a cut bank), on the inner bank its line is
     * flattened (a slip-off slope), each in proportion to the bend (full from a radius of four widths) times this.
     * 0: both banks as revision 5a; then it is not listed in the header. */
    public double bendAsymmetry = 0.0;
    /** Revision 5c. A lake cell with channel water more than one block below the lake's level within this many blocks
     * (itself included) is not drawn as lake: channel where a channel's band covers it, else dry at the lake's shore
     * floor, so a sill this wide stands between a lake and channel water falling beside it. 0: off, not listed. */
    public double lakeStrip = 0.0;
    /** Keep admitted same-level inlet beds under the lake mask. Omitted in legacy forms. */
    public boolean sameLakeInletBed;
    /** Bound the dry ring of a low bank to its nearest water and the supported valley profile. */
    public boolean localBankFreeboard;
    /** Native Standard beds and bank transitions. Absent in previously written forms. */
    public boolean c4Hydraulics;
    /** Keep the ground beside rivers and between them at least at the mean height of the banks around it. Absent in previously written
     * forms, which are read as they were: up to 0.0.9 the valley side of the lowest water alone decided. */
    public boolean heldBetweenRivers;
    /** The vectors hold the columns of river deltas, see {@link DeltaColumns}. Absent without one, also in previously written forms. */
    public boolean riverDeltas;
    /** The columns of the deltas name their mouths, and in the coldest climates the new land has the biome of the land there. Absent
     * without a delta and in previously written forms, whose new land is frozen river there. */
    public boolean deltaMouths;
    /** The vectors hold a {@link RiverTable}, and its landmass is read by the rules that belong to one. Absent without it, also in
     * previously written forms. */
    public boolean riverTable;
    /** The surface uses the river table and the climate of the land. */
    public boolean riverSurface;
    /** Placement rules of the landmass. Absent in releases through producer 28. */
    public boolean valleySides;
    public boolean riverPlants;
    /** Pools shoal along the river and meet a slanting riffle. Absent through producer 29. */
    public boolean poolLips;
    /** Tall grasses behind the cane on a sheltered lake shelf. */
    public boolean bayGrass;
    /** The low bank meets the water between short rises. */
    public boolean shortRims;
    /** Ease the shoulders around a tapered head, including its spring pool. */
    public boolean headHollows;
    /** A single water step follows the slant of its riffle. */
    public boolean riffleFronts;
    /** Grade loose banks from the edge of the exposed bar. */
    public boolean looseBanks;
    /** Asymmetric mid-channel bars with graded sediment. Absent through producer 31. */
    public boolean variedBars;
    /** Uneven banks, beds, shallows and sea floors. Absent through producer 33. */
    public boolean softWaters;
    /** Landmass rules selected during preparation. Absent through producer 34. */
    public boolean waterfalls;
    public boolean tallFalls;
    public boolean glaciers;
    /** The display of a solved fill is derived from its producer and has no entry in the parameter map. */
    public boolean gradedFills;
    /** Derived from the producer, like gradedFills. */
    public boolean iceShores;
    private DryBankCut bankCut;
    private int bankVertices;

    /** Comparison settings are inputs of a solve only. */
    public ReadParameters() {
        this(DryBankCut.MODE, DryBankCut.VERTICES);
    }

    private ReadParameters(DryBankCut cut, int vertices) {
        bankCut = cut;
        bankVertices = vertices;
    }

    /** The released bank rule when the file has no explicit selection. */
    public static ReadParameters stored() {
        return new ReadParameters(DryBankCut.SECTION, -1);
    }

    DryBankCut cut(ChannelVectors vectors) {
        return bankVertices < 0 || bankVertices == vectors.x.length ? bankCut : DryBankCut.LEGACY;
    }

    long bankKey() {
        return (bankVertices + 1L) * 4 + bankCut.ordinal();
    }

    public boolean extendedPlacement() {
        return poolLips || riverPlants || valleySides || bankCut != DryBankCut.SECTION || bankVertices >= 0;
    }
    /** Shelves, submerged inlet fans and outlet sills. */
    public boolean lakeEnds;
    /** Use the pre-cut slope at a lake edge that the valley floor has planed to water level. */
    public boolean floorShore;
    /** A river bed without exact material facts takes the bed material of its biome. Absent in previously written forms, whose beds
     * are gravel. */
    public boolean biomeRiverBeds;
    /** Use the committed terrain support carried by the second flag raster. */
    public boolean confinedTerrainWrites;
    public static final double DEFAULT_RISER_WIDTH = 5.0;
    /** Revision 5d: width of a terrace riser in blocks. */
    public double riserWidth = DEFAULT_RISER_WIDTH;
    public double cliffBands;
    public double layerThickness = 6.0;
    public double cliffSlope = 4.0;
    public double talusSlope = 0.7;

    Map<String, Object> legacyMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("freeboard", freeboard);
        m.put("bankBlendWidths", bankBlendWidths);
        m.put("minBankBlocks", minBankBlocks);
        m.put("minHalfWidth", minHalfWidth);
        m.put("edgeDepth", edgeDepth);
        m.put("floorDetailKeep", floorDetailKeep);
        m.put("floorHollowDepth", floorHollowDepth);
        m.put("landAboveSea", landAboveSea);
        m.put("lakeMinWeight", lakeMinWeight);
        m.put("lakeShoreFall", lakeShoreFall);
        m.put("lakeShoreReach", lakeShoreReach);
        m.put("waterSearch", waterSearch);
        m.put("sideReach", sideReach);
        m.put("sideBankSlope", sideBankSlope);
        m.put("sideWallSlope", sideWallSlope);
        m.put("sideRadius", sideRadius);
        m.put("sideBenchFrom", sideBenchFrom);
        m.put("sideBenchWidths", sideBenchWidths);
        m.put("sideClimb", sideClimb);
        m.put("sideApron", sideApron);
        m.put("leveeSlope", leveeSlope);
        m.put("levelWindow", levelWindow);
        m.put("bendInherit", bendInherit);
        return m;
    }

    public Map<String, Object> asMap() {
        Map<String, Object> m = legacyMap();
        putOptions(m);
        // Custom wall settings belong to the header even with ordinary bands off: a gorge uses them.
        if (layerThickness != 6.0) m.put("layerThickness", layerThickness);
        if (cliffSlope != 4.0) m.put("cliffSlope", cliffSlope);
        if (talusSlope != 0.7) m.put("talusSlope", talusSlope);
        return m;
    }

    private void putOptions(Map<String, Object> m) {
        if (bendAsymmetry != 0.0) m.put("bendAsymmetry", bendAsymmetry);
        if (lakeStrip != 0.0) m.put("lakeStrip", lakeStrip);
        if (sameLakeInletBed) m.put("sameLakeInletBed", 1.0);
        if (localBankFreeboard) m.put("localBankFreeboard", 1.0);
        if (c4Hydraulics) m.put("c4Hydraulics", 1.0);
        if (heldBetweenRivers) m.put("heldBetweenRivers", 1.0);
        if (riverDeltas) m.put("riverDeltas", 1.0);
        if (deltaMouths) m.put("deltaMouths", 1.0);
        if (riverTable) m.put("riverTable", 1.0);
        if (riverSurface) m.put("riverSurface", 1.0);
        if (valleySides) m.put("valleySides", 1.0);
        if (riverPlants) m.put("riverPlants", 1.0);
        if (poolLips) m.put("poolLips", 1.0);
        if (bayGrass) m.put("bayGrass", 1.0);
        if (shortRims) m.put("shortRims", 1.0);
        if (headHollows) m.put("headHollows", 1.0);
        if (riffleFronts) m.put("riffleFronts", 1.0);
        if (looseBanks) m.put("looseBanks", 1.0);
        if (variedBars) m.put("variedBars", 1.0);
        if (softWaters) m.put("softWaters", 1.0);
        if (waterfalls) m.put("waterfalls", 1.0);
        if (tallFalls) m.put("tallFalls", 1.0);
        if (glaciers) m.put("glaciers", 1.0);
        if (bankCut != DryBankCut.SECTION) m.put("bankCut", (double) bankCut.ordinal());
        if (bankVertices >= 0) m.put("bankVertices", (double) bankVertices);
        if (lakeEnds) m.put("lakeEnds", 1.0);
        if (floorShore) m.put("floorShore", 1.0);
        if (biomeRiverBeds) m.put("biomeRiverBeds", 1.0);
        if (confinedTerrainWrites) m.put("confinedTerrainWrites", 1.0);
        if (riserWidth != DEFAULT_RISER_WIDTH) m.put("riserWidth", riserWidth);
        if (cliffBands != 0.0) m.put("cliffBands", cliffBands);
    }

    Map<String, Object> effectiveOptions(boolean bandProfile) {
        Map<String, Object> m = new LinkedHashMap<>();
        putOptions(m);
        if (bandProfile) {
            m.put("layerThickness", layerThickness);
            m.put("cliffSlope", cliffSlope);
            m.put("talusSlope", talusSlope);
        }
        return m;
    }

    public ReadParameters set(String name, String value) {
        double v = Double.parseDouble(value);
        switch (name) {
            case "freeboard" -> freeboard = v;
            case "bankBlendWidths" -> bankBlendWidths = v;
            case "minBankBlocks" -> minBankBlocks = v;
            case "minHalfWidth" -> minHalfWidth = v;
            case "edgeDepth" -> edgeDepth = v;
            case "floorDetailKeep" -> floorDetailKeep = v;
            case "floorHollowDepth" -> floorHollowDepth = v;
            case "landAboveSea" -> landAboveSea = v;
            case "lakeMinWeight" -> lakeMinWeight = v;
            case "lakeShoreFall" -> lakeShoreFall = v;
            case "lakeShoreReach" -> lakeShoreReach = v;
            case "waterSearch" -> waterSearch = v;
            case "sideReach" -> sideReach = v;
            case "sideBankSlope" -> sideBankSlope = v;
            case "sideWallSlope" -> sideWallSlope = v;
            case "sideRadius" -> sideRadius = v;
            case "sideBenchFrom" -> sideBenchFrom = v;
            case "sideBenchWidths" -> sideBenchWidths = v;
            case "sideClimb" -> sideClimb = v;
            case "sideApron" -> sideApron = v;
            case "leveeSlope" -> leveeSlope = v;
            case "levelWindow" -> levelWindow = v;
            case "bendInherit" -> bendInherit = v;
            case "bendAsymmetry" -> bendAsymmetry = v;
            case "lakeStrip" -> lakeStrip = v;
            case "sameLakeInletBed" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("sameLakeInletBed must be 0 or 1");
                sameLakeInletBed = v == 1.0;
            }
            case "localBankFreeboard" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("localBankFreeboard must be 0 or 1");
                localBankFreeboard = v == 1.0;
            }
            case "c4Hydraulics" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("c4Hydraulics must be 0 or 1");
                c4Hydraulics = v == 1.0;
            }
            case "heldBetweenRivers" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("heldBetweenRivers must be 0 or 1");
                heldBetweenRivers = v == 1.0;
            }
            case "riverDeltas" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("riverDeltas must be 0 or 1");
                riverDeltas = v == 1.0;
            }
            case "deltaMouths" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("deltaMouths must be 0 or 1");
                deltaMouths = v == 1.0;
            }
            case "riverTable" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("riverTable must be 0 or 1");
                riverTable = v == 1.0;
            }
            case "riverSurface" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("riverSurface must be 0 or 1");
                riverSurface = v == 1.0;
            }
            case "valleySides", "riverPlants", "poolLips", "bayGrass", "shortRims", "headHollows", "riffleFronts", "looseBanks", "variedBars",
                    "softWaters", "waterfalls", "tallFalls", "glaciers" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("River placement mark must be 0 or 1");
                if (name.equals("valleySides")) valleySides = v == 1.0;
                else if (name.equals("riverPlants")) riverPlants = v == 1.0;
                else if (name.equals("bayGrass")) bayGrass = v == 1.0;
                else if (name.equals("shortRims")) shortRims = v == 1.0;
                else if (name.equals("headHollows")) headHollows = v == 1.0;
                else if (name.equals("riffleFronts")) riffleFronts = v == 1.0;
                else if (name.equals("looseBanks")) looseBanks = v == 1.0;
                else if (name.equals("variedBars")) variedBars = v == 1.0;
                else if (name.equals("softWaters")) softWaters = v == 1.0;
                else if (name.equals("waterfalls")) waterfalls = v == 1.0;
                else if (name.equals("tallFalls")) tallFalls = v == 1.0;
                else if (name.equals("glaciers")) glaciers = v == 1.0;
                else poolLips = v == 1.0;
            }
            case "bankCut" -> {
                if (v != (int) v || v < 0 || v > 2) throw new IllegalArgumentException("Unknown bank cut");
                bankCut = DryBankCut.values()[(int) v];
            }
            case "bankVertices" -> {
                if (v != (int) v || v < 0) throw new IllegalArgumentException("Invalid bank vertex count");
                bankVertices = (int) v;
            }
            case "floorShore" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("floorShore must be 0 or 1");
                floorShore = v == 1.0;
            }
            case "lakeEnds" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("lakeEnds must be 0 or 1");
                lakeEnds = v == 1.0;
            }
            case "biomeRiverBeds" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("biomeRiverBeds must be 0 or 1");
                biomeRiverBeds = v == 1.0;
            }
            case "confinedTerrainWrites" -> {
                if (v != 0.0 && v != 1.0) throw new IllegalArgumentException("confinedTerrainWrites must be 0 or 1");
                confinedTerrainWrites = v == 1.0;
            }
            case "cliffBands" -> {
                if (!(v >= 0.0 && v <= 1.0)) throw new IllegalArgumentException("cliffBands must be in [0, 1]");
                cliffBands = v;
            }
            case "layerThickness" -> {
                if (!(v >= 0.5) || !Double.isFinite(v)) throw new IllegalArgumentException("layerThickness must be finite and at least 0.5");
                layerThickness = v;
            }
            case "cliffSlope" -> {
                if (!(v > 0.0) || !Double.isFinite(v)) throw new IllegalArgumentException("cliffSlope must be finite and positive");
                cliffSlope = v;
            }
            case "talusSlope" -> {
                if (!(v > 0.0) || !Double.isFinite(v)) throw new IllegalArgumentException("talusSlope must be finite and positive");
                talusSlope = v;
            }
            case "riserWidth" -> {
                if (!(v > 0.0) || !Double.isFinite(v)) throw new IllegalArgumentException("riserWidth must be finite and positive");
                riserWidth = v;
            }
            default -> throw new IllegalArgumentException("unknown read parameter " + name);
        }
        return this;
    }

    public ReadParameters forProducer(int producer) {
        gradedFills = producer >= StoredForm.WATERFALLS_PRODUCER;
        iceShores = producer >= StoredForm.ICE_SHORE_PRODUCER;
        return this;
    }

    public ReadParameters copy() {
        ReadParameters r = stored();
        for (Map.Entry<String, Object> e : asMap().entrySet()) r.set(e.getKey(), String.valueOf(e.getValue()));
        r.gradedFills = gradedFills;
        r.iceShores = iceShores;
        return r;
    }
}
