package raccoonman.reterraforged.data.worldgen.preset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainDiscovery.Scan;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainDiscovery.Stem;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Bounds;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Interval;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Plan;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Reason;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride.Kind;

class OverworldTerrainHeightsTest {
	private static final Bounds PRESET = new Bounds(-80, 1024, 1104);
	private static final Bounds SHORT = new Bounds(-64, 320, 384);
	private static final ResourceLocation TYPE = id("height_type");
	private static final ResourceLocation ALIAS = id("alias");
	private static final ResourceLocation SIBLING = id("sibling");
	private static final Stem ALIAS_STEM = new Stem(TYPE, false, true, OverworldTerrainHeights.OVERWORLD, false);

	@BeforeAll
	static void bootstrap() {
		raccoonman.reterraforged.world.worldgen.TestContexts.bootstrapMinecraft();
	}

	@Test
	void acceptsOnlyDirectNoiseSettingsWithTheVanillaKey() {
		var direct = OverworldTerrainDiscovery.stem(JsonParser.parseString("""
			{"type":"test:height_type","generator":{"type":"noise","settings":"overworld"}}
			"""));
		assertEquals(ALIAS_STEM, direct);
		assertTrue(direct.directOverworldNoise());
		var inline = OverworldTerrainDiscovery.stem(JsonParser.parseString("""
			{"type":{},"generator":{"type":"minecraft:noise","settings":{}}}
			"""));
		assertTrue(inline.inlineType());
		assertTrue(inline.inlineSettings());
		assertFalse(inline.directOverworldNoise());
	}

	@Test
	void widensAShorterTypeWithoutRaisingItsFloor() {
		var plan = plan(Map.of(ALIAS, ALIAS_STEM), Map.of());
		var widerBelow = new Bounds(-96, 384, 448);
		assertEquals(new Bounds(-96, 1024, 1104), plan.heightDecision(TYPE, widerBelow).bounds(), "widen the direct stem's own type");
	}

	@Test
	void keepsATypeThatAlreadyContainsThePreset() {
		var plan = plan(Map.of(ALIAS, ALIAS_STEM), Map.of());
		var wider = new Bounds(-96, 1200, 1280);
		assertEquals(wider, plan.heightDecision(TYPE, wider).bounds(), "keep the already taller type's bounds");
		assertEquals(Reason.OWN_TYPE_ALREADY_CONTAINS, plan.heightDecision(TYPE, wider).reason());
	}

	@Test
	void protectsAnUnrelatedOrExcludedRawConsumerOfAType() {
		var unrelated = new Stem(TYPE, false, true, id("foreign_settings"), false);
		var conflict = plan(Map.of(ALIAS, ALIAS_STEM, SIBLING, unrelated), Map.of()).heightDecision(TYPE, SHORT);
		assertEquals(Reason.SHARED_TYPE_CONFLICT, conflict.reason());
		assertEquals(SHORT, conflict.bounds());
		assertEquals(List.of(SIBLING), conflict.blockers());
		var exclusion = Map.of(SIBLING, new OverworldTerrainOverride(Kind.TERRAIN, true));
		assertEquals(conflict, plan(Map.of(ALIAS, ALIAS_STEM, SIBLING, ALIAS_STEM), exclusion).heightDecision(TYPE, SHORT));
		var allowed = plan(Map.of(ALIAS, ALIAS_STEM, SIBLING, ALIAS_STEM), Map.of()).heightDecision(TYPE, SHORT);
		assertEquals(Reason.OWN_TYPE_WIDENED, allowed.reason());
		assertEquals(PRESET, allowed.bounds());
	}

	@Test
	void givesAnEmptyFillIntervalWhenNoiseMissesTheType() {
		assertEquals(new Interval(400, 400), new Interval(400, 448).intersect(SHORT));
		assertEquals(new Interval(-64, 320), new Interval(-96, 352).intersect(SHORT));
		assertEquals(new Interval(-80, 352), new Interval(-96, 352).intersect(PRESET));
	}

	private static Plan plan(Map<ResourceLocation, Stem> stems, Map<ResourceLocation, OverworldTerrainOverride> overrides) {
		return new Plan(new Scan(stems, true, PRESET, null, false, overrides), PRESET, overrides);
	}

	private static ResourceLocation id(String path) {
		return ResourceLocation.fromNamespaceAndPath("test", path);
	}
}
