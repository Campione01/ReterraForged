package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable solver parameters. Units: blocks, blocks^2, dimensionless slopes. */
public final class ErosionParameters {
    public final int seed;
    public final double seaLevel;
    /** Minimum drop along a receiver link after conditioning and repair. */
    public final float epsilon;

    public final double lakeMinDepth;
    public final double lakeMinArea;
    /** Deepest cut allowed when breaching a depression at conditioning; 0 fills every depression (DESIGN). */
    public final double breachMaxDepth;
    /** Depressions at least this deep become lakes whatever their area (tarns), instead of deep fill plugs. */
    public final double tarnMinDepth;
    /** Lakes less compact than this (4 pi A / P^2 on the lattice) are lowered to a compact level or drained; 0 disables. */
    public final double lakeMinCompactness;
    /** An unbreachable depression this many times lakeMinArea and at least 2 blocks deep is a shallow lake, not a flat fill. */
    public final double shallowLakeAreaFactor;
    /** Lakes with more arms than this are lowered until they have at most two, or drained. */
    public final int lakeMaxArms;
    /** A lake that forms during the solve with more than lakeMaxArms arms is filled whole up to this area (blocks^2); a larger
     * one keeps its core and loses its shallowest arms. */
    public final double starFillMaxArea;
    /** Longest breach path in nodes. */
    public final int breachMaxLength;
    /** How far a lake may drain by incision of its outlet; 0 keeps lakes at their spill level. */
    public final double lakeDrainMax;
    public final int lakeUpdateInterval;
    /** Most rounds of outlet settling after the last lake update (slope collapse of the nodes lake updates exposed since,
     * re-flood of lakes whose rim fell); 0 = none (revision 2). */
    public final int lakeSettleRounds;

    public final double dither;
    public final double areaStable;
    /** The fixed epochs route with {@link #dither} too, by {@link FlowRouting#spread}. Off: always to the steepest neighbour. */
    public final boolean naturalReceivers;

    /** K * T, the user-facing erosion strength times landscape age. */
    public final double strength;
    public final int steps;
    /** Delta 6 epoch replay. Kept off in the preserved compatibility controls. */
    public final boolean epochFlow;
    /** Stream power threshold ks in sqrt(A) * S units (blocks). */
    public final double streamPowerThreshold;
    /** Threshold scales as ks / kRock^e; allowed e: 0 (uniform, DESIGN), 0.5, 1. */
    public final double thresholdRockExponent;
    /** Channel head: nodes draining less than this (blocks^2) are hillslopes and get no stream-power incision. */
    public final double channelHeadArea;
    public final double maxIncision;
    /** Erosion rate fades linearly to zero as the cut approaches maxIncision. */
    public final boolean softIncisionCap;

    public final double criticalSlopeHard;
    public final double criticalSlope;
    public final double criticalSlopeSoft;
    public final double inheritedSlopeFactor;
    public final double cliffSlope;

    /** kappa * dt / s^2 per step for the correction diffusion. */
    public final double diffusion;
    public final double areaHillslopeMax;

    public final double areaFloodplain;
    public final double alluvialSlope;
    public final double channelWidthCoefficient;
    public final double floodplainWidthFactor;
    public final double reachHeight;
    public final double floodplainRise;
    public final double lateralPerStep;
    /** A channel is graded (may plane laterally) when its incision in the step stayed below this, in blocks. */
    public final double gradedDrop;
    /** Relative half-amplitude of the smooth floodplain width modulation. */
    public final double floodplainWidthVariation;
    /** Gradient of the ramp planed beyond the floodplain edge, so bluffs are slopes and not one-node steps. */
    public final double bluffSlope;
    /** Width of that ramp in nodes. */
    public final double bluffMarginNodes;

    public final double areaChannel;
    public final int threads;
    /** 5b study, forcing B: the height above sea starts at this share of RTF's and grows back to it over upliftSteps; 1 = off (A). */
    public final double upliftFactor;
    /** 5b study, forcing B: steps over which the relief grows back to RTF's; 0 = off (A). */
    public final int upliftSteps;
    /** 5b study, forcing B's form: false = the relief scaled about sea level (every height above sea, eroded or not);
     * true = the base relief fed in additively (every node rises by its own base's rise, its erosion correction kept). */
    public final boolean upliftAdditive;
    /** 5b study, step structure: "F:steps:share,..." coarse levels first (lattice F times coarser, that many steps, that
     * share of the landscape age), the last level F = 1; empty = {@link #steps} fine steps. */
    public final String stepSchedule;

    /** 5b: sediment transport (capacity, deposition, lake fill, sea export, ledger); false = off (5a: eroded volume vanishes). */
    public final boolean sediment;
    /** 5b: initial alluvium on gentle low ground, blocks (rational ramps of base slope and height above sea); 0 = none. */
    public final double alluviumMax;
    /** 5b: erodibility of alluvium over that of the rock under it (the cover is cut first). */
    public final double coverRatio;
    /** 5b: transport capacity per step Qc = kt (A / cell area) S, in node heights. */
    public final double transportCoefficient;
    /** 5b: adaptation length of deposition lambda sqrt(A): what a node over capacity drops is (supply - Qc) d / (d + L). */
    public final double depositionLength;
    /** 5b: largest relative residual of a step's sediment ledger before the solve fails. */
    public final double sedimentTolerance;
    /** 5b: lake beds fill up to this far below the lake level, blocks. */
    public final double lakeFillDepth;
    /** 5b: decay length of a lake delta, as a share of the lake's length scale sqrt(lake area). */
    public final double lakeDeltaLength;
    /** 5b: a lake's fill stays at most this share of its unfilled volume. */
    public final double lakeFillShare;
    /** 5b: a lake's mean depth never falls under max(lakeKeepDepth, lakeKeepDepthShare x its unfilled mean depth), blocks. */
    public final double lakeKeepDepth;
    public final double lakeKeepDepthShare;
    /**
     * 5b: a lake at one lake update stays a lake at a later re-flood while its depth is at least its class threshold less
     * this share of it ({@link #isLakeKept}); 0 = off (revision 5a).
     */
    public final double lakeKeepMargin;
    /** 5b: share of what a river brings to the sea laid as a shoal under water (the rest is exported); 0 = none. */
    public final double seaDepositShare;
    /** 5b: a sea floor shoal stays at least this far below sea level, blocks. */
    public final double seaShoalDepth;
    /** 5b: most sea nodes one mouth spreads its shoal over. */
    public final int seaShoalNodes;
    /** 5b: the shoal's top deepens by this per block of distance from the mouth. */
    public final double seaShoalSlope;
    /** 5b: nonlinear hillslope flux, the largest S / Sc of the factor 1 / (1 - (S / Sc)^2); 0 = 5a's linear diffusion. */
    public final double hillslopeRhoMax;
    /** 5b: critical slope of the hillslope flux where the rock value says the side stands as a full cliff. */
    public final double hillslopeCliffSlope;
    /** 5b: the hillslope flux amplifies only within this many nodes of the valley zone (river nodes, area at least areaHillslopeMax, the incision stage cut). */
    public final int hillslopeZoneMargin;
    /** 5e: captures committed per run at most, a backstop (default 5; it never binds in a default run, gate 16); 0 = off
     * (revision 5b). */
    public final int captureBudget;
    /** 5e: captures committed per capture step at most. */
    public final int capturesPerStep;
    /** 5e: candidates examined per capture step at most (the best by score). */
    public final int captureCandidates;
    /** 5e: the capture point stands at least this far above the aggressor's head, blocks, times the relief scale. */
    public final double captureMinDrop;
    /** 5e: deepest cut of a capture corridor, blocks (the notch the player sees; not scaled). */
    public final double captureMaxCut;
    /** 5e: longest capture cut, blocks (nodes = floor(captureMaxLength / spacing)). */
    public final double captureMaxLength;
    /** 5e: the victim's capture point is the first node of at least this area (a drawn river). */
    public final double captureVictimArea;
    /** 5e: the aggressor's head is the first node of at least this area (stream power acts there). */
    public final double captureHeadArea;
    /** 5e: the first step (1-based; a capture runs after the end of a step that is a multiple of lakeUpdateInterval) at
     * which a capture may be committed. Default 20: the last rescale step of production's forcing B (upliftSteps 20); the
     * capture after step 20 runs at scale 0.9925 and verifies against the rescale to RTF that starts step 21. The same
     * steps under forcing A. */
    public final int captureFromStep;
    private final int sedimentTicks, meanderTicks, historyTicks, densityTicks;
    /** 5e: per-step report (largest change, receivers changed, captures); statistics only, no effect on the result. */
    public final boolean stepReport;
    /** 5e: blocks of flow path over which the steepness of both sides of a capture is measured (D176). */
    public final double captureReach;
    /** 5d: record abandoned floors and classify river terraces. */
    public final boolean terraces;
    /** 5d: strength of the climate schedule, in [0, 1]. Zero leaves every step flat. */
    public final double climatePulse;
    /** 5d: maximum lowering of an alluvial sweep, zero disables the belt stage. */
    public final double beltPlaneMax;

    private ErosionParameters(Builder b) {
        seed = b.seed;
        seaLevel = b.seaLevel;
        epsilon = b.epsilon;
        lakeMinDepth = b.lakeMinDepth;
        lakeMinArea = b.lakeMinArea;
        breachMaxDepth = b.breachMaxDepth;
        tarnMinDepth = b.tarnMinDepth;
        lakeMinCompactness = b.lakeMinCompactness;
        shallowLakeAreaFactor = b.shallowLakeAreaFactor;
        lakeMaxArms = b.lakeMaxArms;
        starFillMaxArea = b.starFillMaxArea;
        breachMaxLength = b.breachMaxLength;
        lakeDrainMax = b.lakeDrainMax;
        lakeUpdateInterval = b.lakeUpdateInterval;
        lakeSettleRounds = b.lakeSettleRounds;
        dither = b.dither;
        areaStable = b.areaStable;
        naturalReceivers = b.naturalReceivers;
        strength = b.strength;
        steps = b.steps;
        epochFlow = b.epochFlow;
        streamPowerThreshold = b.streamPowerThreshold;
        thresholdRockExponent = b.thresholdRockExponent;
        channelHeadArea = b.channelHeadArea;
        maxIncision = b.maxIncision;
        softIncisionCap = b.softIncisionCap;
        criticalSlopeHard = b.criticalSlopeHard;
        criticalSlope = b.criticalSlope;
        criticalSlopeSoft = b.criticalSlopeSoft;
        inheritedSlopeFactor = b.inheritedSlopeFactor;
        cliffSlope = b.cliffSlope;
        diffusion = b.diffusion;
        areaHillslopeMax = b.areaHillslopeMax;
        areaFloodplain = b.areaFloodplain;
        alluvialSlope = b.alluvialSlope;
        channelWidthCoefficient = b.channelWidthCoefficient;
        floodplainWidthFactor = b.floodplainWidthFactor;
        reachHeight = b.reachHeight;
        floodplainRise = b.floodplainRise;
        lateralPerStep = b.lateralPerStep;
        gradedDrop = b.gradedDrop;
        floodplainWidthVariation = b.floodplainWidthVariation;
        bluffSlope = b.bluffSlope;
        bluffMarginNodes = b.bluffMarginNodes;
        areaChannel = b.areaChannel;
        threads = b.threads;
        upliftFactor = b.upliftFactor;
        upliftSteps = b.upliftSteps;
        upliftAdditive = b.upliftAdditive;
        stepSchedule = b.stepSchedule;
        sediment = b.sediment;
        alluviumMax = b.alluviumMax;
        coverRatio = b.coverRatio;
        transportCoefficient = b.transportCoefficient;
        depositionLength = b.depositionLength;
        sedimentTolerance = b.sedimentTolerance;
        lakeFillDepth = b.lakeFillDepth;
        lakeDeltaLength = b.lakeDeltaLength;
        lakeFillShare = b.lakeFillShare;
        lakeKeepDepth = b.lakeKeepDepth;
        lakeKeepDepthShare = b.lakeKeepDepthShare;
        lakeKeepMargin = b.lakeKeepMargin;
        seaDepositShare = b.seaDepositShare;
        seaShoalDepth = b.seaShoalDepth;
        seaShoalNodes = b.seaShoalNodes;
        seaShoalSlope = b.seaShoalSlope;
        hillslopeRhoMax = b.hillslopeRhoMax;
        hillslopeCliffSlope = b.hillslopeCliffSlope;
        hillslopeZoneMargin = b.hillslopeZoneMargin;
        captureBudget = b.captureBudget;
        capturesPerStep = b.capturesPerStep;
        captureCandidates = b.captureCandidates;
        captureMinDrop = b.captureMinDrop;
        captureMaxCut = b.captureMaxCut;
        captureMaxLength = b.captureMaxLength;
        captureVictimArea = b.captureVictimArea;
        captureHeadArea = b.captureHeadArea;
        captureFromStep = b.captureFromStep;
        sedimentTicks = b.sedimentTicks;
        meanderTicks = b.meanderTicks;
        historyTicks = b.historyTicks;
        densityTicks = b.densityTicks;
        stepReport = b.stepReport;
        captureReach = b.captureReach;
        terraces = b.terraces;
        climatePulse = b.climatePulse;
        beltPlaneMax = b.beltPlaneMax;
    }

    /** Whether 5b's alluvium layer exists (initial alluvium or deposits). */
    public boolean alluvium() {
        return sediment || alluviumMax > 0.0;
    }

    public Round6Contracts.Settings round6() {
        return new Round6Contracts.Settings(steps, sedimentTicks, meanderTicks, historyTicks, densityTicks);
    }

    double settlementLength() { return sedimentTicks == 100 ? depositionLength : depositionLength * 100.0 / sedimentTicks; }

    /** Whether forcing B is on. */
    public boolean uplift() {
        return upliftFactor != 1.0 && upliftSteps > 0;
    }

    /** K * dt for one step. */
    public double incisionPerStep() {
        return strength / steps;
    }

    /** Lake policy for a depression of the given depth (blocks) and node count on a lattice of the given cell area. */
    /**
     * 5b: {@link #isLake} for a depression that was lake at the last lake update: every depth threshold less the share
     * lakeKeepMargin of it (hysteresis against a status flip from a small change of depth); lakeKeepMargin 0 = isLake.
     */
    public boolean isLakeKept(double depth, int nodes, double cellArea) {
        if (lakeKeepMargin == 0.0) return isLake(depth, nodes, cellArea);
        return isLake(depth / (1.0 - lakeKeepMargin), nodes, cellArea);
    }

    public boolean isLake(double depth, int nodes, double cellArea) {
        double area = nodes * cellArea;
        return (depth >= lakeMinDepth && area >= lakeMinArea)
            || (depth >= tarnMinDepth && nodes >= 4)
            || (shallowLakeAreaFactor > 0.0 && depth >= 2.0 && area >= shallowLakeAreaFactor * lakeMinArea);
    }

    /** Critical hillslope gradient for a node of the given erodibility; hard rock stands steeper. */
    public double criticalSlopeFor(double kRock) {
        if (kRock <= 0.3) return criticalSlopeHard;
        if (kRock <= 1.0) return criticalSlopeHard + (criticalSlope - criticalSlopeHard) * (kRock - 0.3) / 0.7;
        if (kRock >= 3.0) return criticalSlopeSoft;
        return criticalSlope + (criticalSlopeSoft - criticalSlope) * (kRock - 1.0) / 2.0;
    }

    public double channelWidth(double area) {
        return channelWidthCoefficient * Math.sqrt(area);
    }

    public Map<String, Object> asMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("seed", seed);
        m.put("seaLevel", seaLevel);
        m.put("epsilon", epsilon);
        m.put("lakeMinDepth", lakeMinDepth);
        m.put("lakeMinArea", lakeMinArea);
        m.put("breachMaxDepth", breachMaxDepth);
        m.put("tarnMinDepth", tarnMinDepth);
        m.put("lakeMinCompactness", lakeMinCompactness);
        m.put("shallowLakeAreaFactor", shallowLakeAreaFactor);
        m.put("lakeMaxArms", lakeMaxArms);
        m.put("starFillMaxArea", starFillMaxArea);
        m.put("breachMaxLength", breachMaxLength);
        m.put("lakeDrainMax", lakeDrainMax);
        m.put("lakeUpdateInterval", lakeUpdateInterval);
        m.put("lakeSettleRounds", lakeSettleRounds);
        m.put("dither", dither);
        m.put("areaStable", areaStable);
        if (naturalReceivers) m.put("naturalReceivers", true);
        m.put("strength", strength);
        m.put("steps", steps);
        if (epochFlow) m.put("epochFlow", true);
        m.put("streamPowerThreshold", streamPowerThreshold);
        m.put("thresholdRockExponent", thresholdRockExponent);
        m.put("channelHeadArea", channelHeadArea);
        m.put("maxIncision", maxIncision);
        m.put("softIncisionCap", softIncisionCap);
        m.put("criticalSlopeHard", criticalSlopeHard);
        m.put("criticalSlope", criticalSlope);
        m.put("criticalSlopeSoft", criticalSlopeSoft);
        m.put("inheritedSlopeFactor", inheritedSlopeFactor);
        m.put("cliffSlope", cliffSlope);
        m.put("diffusion", diffusion);
        m.put("areaHillslopeMax", areaHillslopeMax);
        m.put("areaFloodplain", areaFloodplain);
        m.put("alluvialSlope", alluvialSlope);
        m.put("channelWidthCoefficient", channelWidthCoefficient);
        m.put("floodplainWidthFactor", floodplainWidthFactor);
        m.put("reachHeight", reachHeight);
        m.put("floodplainRise", floodplainRise);
        m.put("lateralPerStep", lateralPerStep);
        m.put("gradedDrop", gradedDrop);
        m.put("floodplainWidthVariation", floodplainWidthVariation);
        m.put("bluffSlope", bluffSlope);
        m.put("bluffMarginNodes", bluffMarginNodes);
        m.put("areaChannel", areaChannel);
        m.put("threads", threads);
        m.put("upliftFactor", upliftFactor);
        m.put("upliftSteps", upliftSteps);
        m.put("upliftAdditive", upliftAdditive);
        m.put("stepSchedule", stepSchedule);
        m.put("sediment", sediment);
        m.put("alluviumMax", alluviumMax);
        m.put("coverRatio", coverRatio);
        m.put("transportCoefficient", transportCoefficient);
        m.put("depositionLength", depositionLength);
        m.put("sedimentTolerance", sedimentTolerance);
        m.put("lakeFillDepth", lakeFillDepth);
        m.put("lakeDeltaLength", lakeDeltaLength);
        m.put("lakeFillShare", lakeFillShare);
        m.put("lakeKeepDepth", lakeKeepDepth);
        m.put("lakeKeepDepthShare", lakeKeepDepthShare);
        m.put("lakeKeepMargin", lakeKeepMargin);
        m.put("seaDepositShare", seaDepositShare);
        m.put("seaShoalDepth", seaShoalDepth);
        m.put("seaShoalNodes", seaShoalNodes);
        m.put("seaShoalSlope", seaShoalSlope);
        m.put("hillslopeRhoMax", hillslopeRhoMax);
        m.put("hillslopeCliffSlope", hillslopeCliffSlope);
        m.put("hillslopeZoneMargin", hillslopeZoneMargin);
        m.put("captureBudget", captureBudget);
        m.put("capturesPerStep", capturesPerStep);
        m.put("captureCandidates", captureCandidates);
        m.put("captureMinDrop", captureMinDrop);
        m.put("captureMaxCut", captureMaxCut);
        m.put("captureMaxLength", captureMaxLength);
        m.put("captureVictimArea", captureVictimArea);
        m.put("captureHeadArea", captureHeadArea);
        m.put("captureFromStep", captureFromStep);
        if (sedimentTicks != 100) m.put("sedimentTicks", sedimentTicks);
        if (meanderTicks != 100) m.put("meanderTicks", meanderTicks);
        if (historyTicks != 100) m.put("historyTicks", historyTicks);
        if (densityTicks != 100) m.put("densityTicks", densityTicks);
        m.put("stepReport", stepReport);
        m.put("captureReach", captureReach);
        if (terraces) m.put("terraces", true);
        if (epochFlow || climatePulse > 0.0) m.put("climatePulse", climatePulse);
        if (beltPlaneMax != 0) m.put("beltPlaneMax", beltPlaneMax);
        return m;
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        for (Map.Entry<String, Object> e : asMap().entrySet()) b.set(e.getKey(), String.valueOf(e.getValue()));
        return b;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int seed = 1;
        private double seaLevel = 63.0;
        private float epsilon = 1.0e-3f;
        private double lakeMinDepth = 8.0;
        private double lakeMinArea = 96.0 * 96.0;
        private double breachMaxDepth = 24.0;
        private double tarnMinDepth = 20.0;
        private double lakeMinCompactness = 0.0;
        private double shallowLakeAreaFactor = 4.0;
        private int lakeMaxArms = 3;
        private double starFillMaxArea = 96.0 * 96.0;
        private int breachMaxLength = 128;
        private double lakeDrainMax = 6.0;
        private int lakeUpdateInterval = 5;
        private int lakeSettleRounds = 32;
        private double dither = 0.9;
        private double areaStable = Double.POSITIVE_INFINITY;
        private boolean naturalReceivers;
        private double strength = 3.0;
        private int steps = 30;
        private boolean epochFlow;
        private double streamPowerThreshold = 15.0;
        private double thresholdRockExponent = 1.0;
        private double channelHeadArea = 3.0e4;
        private double maxIncision = 96.0;
        private boolean softIncisionCap = true;
        private double criticalSlopeHard = 1.4;
        private double criticalSlope = 0.9;
        private double criticalSlopeSoft = 0.6;
        private double inheritedSlopeFactor = 1.5;
        private double cliffSlope = 4.0;
        private double diffusion = 0.08;
        private double areaHillslopeMax = 4.0e5;
        private double areaFloodplain = 2.5e5;
        private double alluvialSlope = 0.02;
        private double channelWidthCoefficient = 0.004;
        private double floodplainWidthFactor = 6.0;
        private double reachHeight = 8.0;
        private double floodplainRise = 0.01;
        private double lateralPerStep = 3.0;
        private double gradedDrop = 0.5;
        private double floodplainWidthVariation = 0.4;
        private double bluffSlope = 0.4;
        private double bluffMarginNodes = 3.0;
        private double areaChannel = 4.0e5;
        private int threads = 1;
        private double upliftFactor = 1.0;
        private int upliftSteps = 0;
        private boolean upliftAdditive = false;
        private String stepSchedule = "";
        private boolean sediment = true;
        private double alluviumMax = 3.0;
        private double coverRatio = 3.0;
        private double transportCoefficient = 16.0;
        private double depositionLength = 0.1;
        private double sedimentTolerance = 0.01;
        private double lakeFillDepth = 1.0;
        private double lakeDeltaLength = 0.33;
        private double lakeFillShare = 0.25;
        private double lakeKeepDepth = 3.0;
        private double lakeKeepDepthShare = 0.5;
        private double lakeKeepMargin = 0.1;
        private double seaDepositShare = 0.5;
        private double seaShoalDepth = 1.5;
        private int seaShoalNodes = 64;
        private double seaShoalSlope = 0.1;
        private double hillslopeRhoMax = 0.85;
        private double hillslopeCliffSlope = 2.0;
        private int hillslopeZoneMargin = 2;
        private int captureBudget = 5;
        private int capturesPerStep = 1;
        private int captureCandidates = 8;
        private double captureMinDrop = 4.0;
        private double captureMaxCut = 6.0;
        private double captureMaxLength = 144.0;
        private double captureVictimArea = 2.0e5;
        private double captureHeadArea = 3.0e4;
        private int captureFromStep = 20;
        private int sedimentTicks = 100, meanderTicks = 100, historyTicks = 100, densityTicks = 100;
        private boolean stepReport = false;
        private double captureReach = 96.0;
        private boolean terraces;
        private double climatePulse;
        private double beltPlaneMax;

        /** Sets a parameter by its name as listed in {@link ErosionParameters#asMap()}. */
        public Builder set(String name, String value) {
            switch (name) {
                case "seed" -> seed = Integer.parseInt(value);
                case "seaLevel" -> seaLevel = Double.parseDouble(value);
                case "epsilon" -> epsilon = Float.parseFloat(value);
                case "lakeMinDepth" -> lakeMinDepth = Double.parseDouble(value);
                case "lakeMinArea" -> lakeMinArea = Double.parseDouble(value);
                case "breachMaxDepth" -> breachMaxDepth = Double.parseDouble(value);
                case "tarnMinDepth" -> tarnMinDepth = Double.parseDouble(value);
                case "lakeMinCompactness" -> lakeMinCompactness = Double.parseDouble(value);
                case "shallowLakeAreaFactor" -> shallowLakeAreaFactor = Double.parseDouble(value);
                case "lakeMaxArms" -> lakeMaxArms = Integer.parseInt(value);
                case "starFillMaxArea" -> starFillMaxArea = Double.parseDouble(value);
                case "breachMaxLength" -> breachMaxLength = Integer.parseInt(value);
                case "lakeDrainMax" -> lakeDrainMax = Double.parseDouble(value);
                case "lakeUpdateInterval" -> lakeUpdateInterval = Integer.parseInt(value);
                case "lakeSettleRounds" -> lakeSettleRounds = Integer.parseInt(value);
                case "dither" -> dither = Double.parseDouble(value);
                case "areaStable" -> areaStable = Double.parseDouble(value);
                case "naturalReceivers" -> naturalReceivers = Boolean.parseBoolean(value);
                case "strength" -> strength = Double.parseDouble(value);
                case "steps" -> steps = Integer.parseInt(value);
                case "epochFlow" -> epochFlow = Boolean.parseBoolean(value);
                case "streamPowerThreshold" -> streamPowerThreshold = Double.parseDouble(value);
                case "thresholdRockExponent" -> thresholdRockExponent = Double.parseDouble(value);
                case "channelHeadArea" -> channelHeadArea = Double.parseDouble(value);
                case "maxIncision" -> maxIncision = Double.parseDouble(value);
                case "softIncisionCap" -> softIncisionCap = Boolean.parseBoolean(value);
                case "criticalSlopeHard" -> criticalSlopeHard = Double.parseDouble(value);
                case "criticalSlope" -> criticalSlope = Double.parseDouble(value);
                case "criticalSlopeSoft" -> criticalSlopeSoft = Double.parseDouble(value);
                case "inheritedSlopeFactor" -> inheritedSlopeFactor = Double.parseDouble(value);
                case "cliffSlope" -> cliffSlope = Double.parseDouble(value);
                case "diffusion" -> diffusion = Double.parseDouble(value);
                case "areaHillslopeMax" -> areaHillslopeMax = Double.parseDouble(value);
                case "areaFloodplain" -> areaFloodplain = Double.parseDouble(value);
                case "alluvialSlope" -> alluvialSlope = Double.parseDouble(value);
                case "channelWidthCoefficient" -> channelWidthCoefficient = Double.parseDouble(value);
                case "floodplainWidthFactor" -> floodplainWidthFactor = Double.parseDouble(value);
                case "reachHeight" -> reachHeight = Double.parseDouble(value);
                case "floodplainRise" -> floodplainRise = Double.parseDouble(value);
                case "lateralPerStep" -> lateralPerStep = Double.parseDouble(value);
                case "gradedDrop" -> gradedDrop = Double.parseDouble(value);
                case "floodplainWidthVariation" -> floodplainWidthVariation = Double.parseDouble(value);
                case "bluffSlope" -> bluffSlope = Double.parseDouble(value);
                case "bluffMarginNodes" -> bluffMarginNodes = Double.parseDouble(value);
                case "areaChannel" -> areaChannel = Double.parseDouble(value);
                case "threads" -> threads = Integer.parseInt(value);
                case "upliftFactor" -> upliftFactor = Double.parseDouble(value);
                case "upliftSteps" -> upliftSteps = Integer.parseInt(value);
                case "upliftAdditive" -> upliftAdditive = Boolean.parseBoolean(value);
                case "stepSchedule" -> stepSchedule = value;
                case "sediment" -> sediment = Boolean.parseBoolean(value);
                case "alluviumMax" -> alluviumMax = Double.parseDouble(value);
                case "coverRatio" -> coverRatio = Double.parseDouble(value);
                case "transportCoefficient" -> transportCoefficient = Double.parseDouble(value);
                case "depositionLength" -> depositionLength = Double.parseDouble(value);
                case "sedimentTolerance" -> sedimentTolerance = Double.parseDouble(value);
                case "lakeFillDepth" -> lakeFillDepth = Double.parseDouble(value);
                case "lakeDeltaLength" -> lakeDeltaLength = Double.parseDouble(value);
                case "lakeFillShare" -> lakeFillShare = Double.parseDouble(value);
                case "lakeKeepDepth" -> lakeKeepDepth = Double.parseDouble(value);
                case "lakeKeepDepthShare" -> lakeKeepDepthShare = Double.parseDouble(value);
                case "lakeKeepMargin" -> lakeKeepMargin = Double.parseDouble(value);
                case "seaDepositShare" -> seaDepositShare = Double.parseDouble(value);
                case "seaShoalDepth" -> seaShoalDepth = Double.parseDouble(value);
                case "seaShoalNodes" -> seaShoalNodes = Integer.parseInt(value);
                case "seaShoalSlope" -> seaShoalSlope = Double.parseDouble(value);
                case "hillslopeRhoMax" -> hillslopeRhoMax = Double.parseDouble(value);
                case "hillslopeCliffSlope" -> hillslopeCliffSlope = Double.parseDouble(value);
                case "hillslopeZoneMargin" -> hillslopeZoneMargin = (int) Double.parseDouble(value);
                case "captureBudget" -> captureBudget = Integer.parseInt(value);
                case "capturesPerStep" -> capturesPerStep = Integer.parseInt(value);
                case "captureCandidates" -> captureCandidates = Integer.parseInt(value);
                case "captureMinDrop" -> captureMinDrop = Double.parseDouble(value);
                case "captureMaxCut" -> captureMaxCut = Double.parseDouble(value);
                case "captureMaxLength" -> captureMaxLength = Double.parseDouble(value);
                case "captureVictimArea" -> captureVictimArea = Double.parseDouble(value);
                case "captureHeadArea" -> captureHeadArea = Double.parseDouble(value);
                case "captureFromStep" -> captureFromStep = Integer.parseInt(value);
                case "sedimentTicks" -> sedimentTicks = Integer.parseInt(value);
                case "meanderTicks" -> meanderTicks = Integer.parseInt(value);
                case "historyTicks" -> historyTicks = Integer.parseInt(value);
                case "densityTicks" -> densityTicks = Integer.parseInt(value);
                case "stepReport" -> stepReport = Boolean.parseBoolean(value);
                case "captureReach" -> captureReach = Double.parseDouble(value);
                case "terraces" -> terraces = Boolean.parseBoolean(value);
                case "climatePulse" -> climatePulse = Double.parseDouble(value);
                case "beltPlaneMax" -> beltPlaneMax = Double.parseDouble(value);
                default -> throw new IllegalArgumentException("unknown parameter " + name);
            }
            return this;
        }

        public ErosionParameters build() {
            if (steps < 1) throw new IllegalArgumentException("steps must be >= 1");
            if (epochFlow && steps != 15 && steps != 30 && steps != 45 && steps != 60) {
                throw new IllegalArgumentException("epoch landscape age must be 15, 30, 45 or 60");
            }
            if (epochFlow) new Round6Contracts.Settings(steps, sedimentTicks, meanderTicks, historyTicks, densityTicks);
            else if (sedimentTicks != 100 || meanderTicks != 100 || historyTicks != 100 || densityTicks != 100) {
                throw new IllegalArgumentException("Round 6 tuning requires fixed age epoch flow");
            }
            if (epochFlow && (stepSchedule == null || !stepSchedule.isEmpty() || climatePulse != 0.0)) {
                throw new IllegalArgumentException("epoch replay takes one fixed-age schedule with dormant climate");
            }
            if (naturalReceivers && !(epochFlow && areaStable == Double.POSITIVE_INFINITY && dither > 0.0 && dither <= 1.0)) {
                throw new IllegalArgumentException("naturalReceivers needs epochFlow, an infinite areaStable and dither in (0, 1]");
            }
            if (lakeSettleRounds < 0) throw new IllegalArgumentException("lakeSettleRounds must be >= 0");
            if (!(epsilon > 0f)) throw new IllegalArgumentException("epsilon must be > 0");
            if (!(diffusion >= 0 && diffusion < 0.3)) throw new IllegalArgumentException("diffusion must be in [0, 0.3)");
            if (threads < 1) throw new IllegalArgumentException("threads must be >= 1");
            if (!(upliftFactor > 0.0 && upliftFactor <= 1.0)) throw new IllegalArgumentException("upliftFactor must be in (0, 1]");
            if (upliftSteps < 0 || upliftSteps > steps) throw new IllegalArgumentException("upliftSteps must be in [0, steps]");
            if (stepSchedule == null) throw new IllegalArgumentException("stepSchedule must not be null");
            if (!(alluviumMax >= 0.0 && alluviumMax <= 32.0)) throw new IllegalArgumentException("alluviumMax must be in [0, 32]");
            if (!(coverRatio >= 1.0 && coverRatio <= 16.0)) throw new IllegalArgumentException("coverRatio must be in [1, 16]");
            if (!(transportCoefficient >= 0.0)) throw new IllegalArgumentException("transportCoefficient must be >= 0");
            if (!(depositionLength > 0.0)) throw new IllegalArgumentException("depositionLength must be > 0");
            if (!(sedimentTolerance > 0.0)) throw new IllegalArgumentException("sedimentTolerance must be > 0");
            if (!(lakeFillDepth >= 0.0)) throw new IllegalArgumentException("lakeFillDepth must be >= 0");
            if (!(lakeDeltaLength > 0.0)) throw new IllegalArgumentException("lakeDeltaLength must be > 0");
            if (!(lakeFillShare >= 0.0 && lakeFillShare <= 1.0)) throw new IllegalArgumentException("lakeFillShare must be in [0, 1]");
            if (!(lakeKeepDepth >= 0.0)) throw new IllegalArgumentException("lakeKeepDepth must be >= 0");
            if (!(lakeKeepDepthShare >= 0.0 && lakeKeepDepthShare <= 1.0)) throw new IllegalArgumentException("lakeKeepDepthShare must be in [0, 1]");
            if (!(lakeKeepMargin >= 0.0 && lakeKeepMargin < 1.0)) throw new IllegalArgumentException("lakeKeepMargin must be in [0, 1)");
            if (!(seaDepositShare >= 0.0 && seaDepositShare <= 1.0)) throw new IllegalArgumentException("seaDepositShare must be in [0, 1]");
            if (!(seaShoalDepth > 0.0)) throw new IllegalArgumentException("seaShoalDepth must be > 0");
            if (seaShoalNodes < 1) throw new IllegalArgumentException("seaShoalNodes must be >= 1");
            if (!(seaShoalSlope >= 0.0)) throw new IllegalArgumentException("seaShoalSlope must be >= 0");
            if (!(hillslopeRhoMax >= 0.0 && hillslopeRhoMax < 1.0)) throw new IllegalArgumentException("hillslopeRhoMax must be in [0, 1)");
            if (!(hillslopeCliffSlope > 0.0)) throw new IllegalArgumentException("hillslopeCliffSlope must be > 0");
            if (hillslopeZoneMargin < 0) throw new IllegalArgumentException("hillslopeZoneMargin must be >= 0");
            // Explicit step: a node's pair weights sum to diffusion x 20 / 6 / (1 - rhoMax^2) at most, which must stay <= 1.
            if (hillslopeRhoMax > 0.0 && diffusion * 20.0 / 6.0 > 1.0 - hillslopeRhoMax * hillslopeRhoMax) {
                throw new IllegalArgumentException("hillslopeRhoMax too large for diffusion " + diffusion + " (explicit step unstable)");
            }
            if (captureBudget < 0 || capturesPerStep < 1 || captureCandidates < 1 || captureFromStep < 0) {
                throw new IllegalArgumentException("captureBudget >= 0, capturesPerStep >= 1, captureCandidates >= 1, captureFromStep >= 0");
            }
            if (!(captureMinDrop > 0.0) || !(captureMaxCut > 0.0) || !(captureMaxLength > 0.0) || !(captureVictimArea > 0.0) || !(captureHeadArea > 0.0)) {
                throw new IllegalArgumentException("captureMinDrop, captureMaxCut, captureMaxLength, captureVictimArea, captureHeadArea must be > 0");
            }
            if (thresholdRockExponent != 0.0 && thresholdRockExponent != 0.5 && thresholdRockExponent != 1.0) {
                throw new IllegalArgumentException("thresholdRockExponent must be 0, 0.5 or 1 (no pow in the solver)");
            }
            if (!(beltPlaneMax >= 0 && beltPlaneMax <= 4)) throw new IllegalArgumentException("beltPlaneMax must be in [0, 4]");
            if (!(climatePulse >= 0.0 && climatePulse <= 1.0)) {
                throw new IllegalArgumentException("climatePulse must be in [0, 1]");
            }
            return new ErosionParameters(this);
        }
    }
}
