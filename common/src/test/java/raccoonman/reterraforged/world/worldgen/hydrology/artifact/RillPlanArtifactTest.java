package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry.OwnedBox;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Role;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class RillPlanArtifactTest {
	private static final String DOMAIN = "0123456789abcdef0123456789abcdef";
	private static final ArtifactFingerprint PARENT = ArtifactFingerprint.hashUtf8("parent store");
	private static final Column FIRST = new Column(-7, -9, -12, -7);
	private static final Column SECOND = new Column(-7, 4, 100, 101);
	private static final Column THIRD = new Column(8, 0, 51, 52);
	private static final int COUNT_OFFSET = 72;
	private static final int FIRST_COLUMN_OFFSET = 76;
	private static final String CREEKS = "rtf.fluvial." + RiverPieces.CREEKS.key();

	@Test
	void codecCountsCoverReadbackAndMaterializedFrames() throws Exception {
		var tagged = new Column(1, 0, 88, 90, RillPlan.Role.PLUNGE);
		for (var plan : List.of(RillPlan.EMPTY, RillPlan.of(List.of(FIRST)), RillPlan.of(List.of(FIRST, tagged)))) {
			int count = plan.columns().size();
			boolean roles = plan.hasSpecialRoles();
			var grants = new ArrayList<Long>();
			var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT, grants::add);
			long fixed = 864L; // Wrappers and the retained key digest, outside the array observer.
			byte[] payload = codec.serialize(plan);
			assertEquals(payload.length, RillPlanArtifact.actualPayloadBytes(count, roles));
			assertEquals(fixed + grants.getFirst(), RillPlanArtifact.actualMaterializedBytes(count, roles, false));
			grants.clear();
			byte[] frame = codec.frame(plan, ArtifactLimits.TEST);
			assertEquals(ArtifactStreams.HEADER_BYTES + payload.length, frame.length);
			assertEquals(fixed + grants.getFirst(), RillPlanArtifact.actualMaterializedBytes(count, roles, true));
			grants.clear();
			assertEquals(plan, codec.deserialize(payload));
			long restored = grants.stream().mapToLong(Long::longValue).max().orElseThrow() + (count == 0 ? 0 : 112);
			assertEquals(fixed + restored, RillPlanArtifact.actualCodecBytes(count, roles));
			assertEquals(fixed + restored, RillPlanArtifact.actualReadBytes(count, roles));
		}
		assertEquals(10_880_076L, RillPlanArtifact.aprioriPayloadBytes());
		assertEquals(7_746_736L, RillPlanArtifact.aprioriCodecBytes());
		assertEquals(12_649_648L, RillPlanArtifact.aprioriReadBytes());
		assertEquals(RillPlanArtifact.actualMaterializedBytes(1 << 20, true, true), RillPlanArtifact.aprioriMaterializedBytes(true));
		assertThrows(IllegalArgumentException.class, () -> RillPlanArtifact.actualCodecBytes(640_001, false));
		assertThrows(IllegalArgumentException.class, () -> RillPlanArtifact.actualReadBytes((1 << 20) + 1, false));
		assertThrows(IllegalArgumentException.class, () -> RillPlanArtifact.actualPayloadBytes(0, true));
	}

	@Test
	void columnsAreImmutableAndCanonicalAcrossInputOrders() throws Exception {
		var mutable = new ArrayList<>(List.of(THIRD, FIRST, SECOND));
		RillPlan plan = RillPlan.of(mutable);
		mutable.clear();
		assertEquals(List.of(FIRST, SECOND, THIRD), plan.columns());
		assertEquals(FIRST, plan.at(-7, -9));
		assertNull(plan.at(-7, 0));
		assertThrows(UnsupportedOperationException.class, plan.columns()::clear);
		assertThrows(IllegalArgumentException.class, () -> RillPlan.of(List.of(FIRST, new Column(FIRST.x(), FIRST.z(), 0, 1))));
		assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 50, 56));
		assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 2031, 2032));
		assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE));

		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		assertEquals("153fe288b8d3a02792a22eae8c5fd0a8db8f1ce940e086f5ab15af66074b375f", key.fingerprint().value());
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] payload = codec.serialize(plan);
		assertArrayEquals(payload, codec.serialize(RillPlan.of(List.of(SECOND, THIRD, FIRST))));
		assertEquals(plan, codec.deserialize(payload));
	}

	@Test
	void streamedColumnsMatchOriginalPayloadAndNoneEnvelopeAcrossPageBoundary(@TempDir Path directory) throws Exception {
		int count = 4097;
		var columns = new ArrayList<Column>(count);
		var original = ByteBuffer.allocate(FIRST_COLUMN_OFFSET + count * 17);
		original.putInt(0x52494C4C).putInt(RillPlanArtifact.PAYLOAD_VERSION)
			.put(DOMAIN.getBytes(StandardCharsets.US_ASCII)).put(PARENT.bytes()).putInt(count);
		for (int index = 0; index < count; index++) {
			int code = Math.max(0, index - (count - 3));
			var role = code == 0 ? RillPlan.Role.CREEK : code == 1 ? RillPlan.Role.PLUNGE : RillPlan.Role.TARN_CREEK;
			var column = new Column(index - 2048, -index, -12, -7, role);
			columns.add(column);
			original.putInt(column.x()).putInt(column.z()).putInt(column.bedY()).putInt(column.waterY()).put((byte) code);
		}
		var plan = RillPlan.of(columns);
		var key = RillPlanArtifact.key(ArtifactFingerprint.hash(original.array()));
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		var expected = ArtifactEnvelope.encode(key, original.array(), new NoneArtifactCompression(), ArtifactLimits.TEST);
		assertArrayEquals(original.array(), codec.serialize(plan));
		assertArrayEquals(expected, codec.frame(plan, ArtifactLimits.TEST));

		var writes = new ArrayList<Integer>();
		var stream = new ByteArrayOutputStream() {
			@Override public void write(byte[] bytes, int offset, int length) {
				writes.add(length);
				super.write(bytes, offset, length);
			}
		};
		codec.writeTo(plan, stream);
		assertEquals(List.of(65526, 4199), writes);
		assertArrayEquals(original.array(), stream.toByteArray());
		var input = new ByteArrayInputStream(Arrays.copyOf(original.array(), original.capacity() + 1));
		assertEquals(plan, codec.readFrom(input, original.capacity()));
		assertEquals(1, input.available(), "leave the caller's following byte untouched");

		var grants = new ArrayList<Long>();
		assertEquals(49248L, plan.bytes());
		long codecBytes = 65696L + 49248L + 112L + 864L;
		long peak = codecBytes + StoredFormFiles.actualEnvelopeBytes(original.capacity(), original.capacity());
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW, (temporary, target) -> {
				assertEquals(List.of(peak), grants, "keep the restored columns charged through canonical re-encoding");
				Files.move(temporary, target);
			});
		assertThrows(CancellationException.class, () -> RillPlanArtifact.write(store, DOMAIN, PARENT, plan, bytes -> {
			grants.add(bytes);
			if (bytes > 0) throw new CancellationException();
		}));
		assertEquals(List.of(peak, 0L), grants);
		assertFalse(Files.exists(store.directory().resolve(key.fileName())));
		grants.clear();
		assertEquals(key, RillPlanArtifact.write(store, DOMAIN, PARENT, plan, grants::add));
		assertEquals(List.of(peak, 0L), grants);
		assertArrayEquals(expected, Files.readAllBytes(store.directory().resolve(key.fileName())));
		assertEquals(plan, RillPlanArtifact.read(store, key, DOMAIN, PARENT));
	}

	@Test
	void readbackRejectsEqualLengthVersionChangeBeforeAllocatingColumns() throws Exception {
		var plan = RillPlan.readOrdered(1488, true, i -> new Column(i, 0, 12, 13, RillPlan.Role.PLUNGE));
		var key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		var grants = new ArrayList<Long>();
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT, grants::add, plan);
		var original = new RillPlanArtifact(key, DOMAIN, PARENT);
		var header = ArtifactStreams.parseHeader(original.frame(plan, ArtifactLimits.TEST), key, ArtifactLimits.TEST);
		byte[] payload = original.serialize(plan);
		assertEquals(25372, payload.length);
		assertEquals(FIRST_COLUMN_OFFSET + 1581 * 16, payload.length);
		assertEquals(44432L, RillPlanArtifact.actualCodecBytes(1488, true));
		assertEquals(44592L, 25536L + RillPlan.bytes(1581));
		ByteBuffer.wrap(payload).putInt(Integer.BYTES, 2).putInt(COUNT_OFFSET, 1581);
		byte[] frame = ArtifactEnvelope.encode(key, payload, new NoneArtifactCompression(), ArtifactLimits.TEST);
		var failure = assertThrows(RequiredArtifactException.class, () -> ArtifactStreams.requireReadback(
			new ByteArrayInputStream(frame), header, HydrologyArtifactCodecs.production(), ArtifactLimits.TEST, codec));
		assertEquals("Rill artifact payload does not match its reference", failure.getMessage());
		assertEquals(List.of(25536L, 0L), grants, "only the page and identity fields may be allocated");
	}

	@Test
	void packedColumnsRetainSignedCoordinatesAndAllLegalHeightAndRoleExtremes() throws Exception {
		var first = new Column(Integer.MIN_VALUE, Integer.MAX_VALUE, -2032, -2031);
		var second = new Column(-1, Integer.MIN_VALUE, 2026, 2031, RillPlan.Role.TARN_CREEK);
		var third = new Column(-1, -1, -2032, -2027, RillPlan.Role.PLUNGE);
		var fourth = new Column(-1, 0, 2030, 2031, RillPlan.Role.TARN_CREEK);
		var last = new Column(Integer.MAX_VALUE, Integer.MIN_VALUE, -5, 0);
		var sorted = List.of(first, second, third, fourth, last);
		var plan = RillPlan.of(List.of(fourth, last, first, third, second));
		assertEquals(sorted, plan.columns());
		assertEquals(144L, plan.bytes());
		assertEquals(0L, RillPlan.EMPTY.bytes());
		assertEquals(7_680_064L, RillPlan.bytes(640_000));
		assertEquals(12_582_976L, RillPlan.bytes(RillPlanArtifact.MAXIMUM_COLUMNS));
		assertEquals(31 * sorted.hashCode() + Boolean.hashCode(true), plan.hashCode());
		for (Column column : sorted) assertEquals(column, plan.at(column.x(), column.z()));
		var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT);
		assertEquals(sorted, codec.deserialize(codec.serialize(plan)).columns());
		assertThrows(IllegalArgumentException.class, () -> RillPlan.readOrdered(2, true, i -> sorted.get(1 - i)));
	}

	@Test
	void taggedTarnRolesAndCanonicalWidthsSurviveCompanionReload() throws Exception {
		var plunge = new Column(1, 0, 88, 90, RillPlan.Role.PLUNGE);
		var creek = new Column(2, 0, 89, 90, RillPlan.Role.TARN_CREEK);
		var plan = RillPlan.of(List.of(FIRST, plunge, creek));
		var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT);
		byte[] bytes = codec.serialize(plan);
		assertEquals(3, ByteBuffer.wrap(bytes).getInt(4));
		assertEquals(FIRST_COLUMN_OFFSET + 3 * 17, bytes.length);
		assertArrayEquals(new byte[]{0, 1, 2}, new byte[]{bytes[92], bytes[109], bytes[126]}, "persist the three published role bytes");
		assertEquals(plan, codec.deserialize(bytes), "restore the exact tarn and plunge roles on reload");
		assertArrayEquals(bytes, codec.serialize(codec.deserialize(bytes)));
		assertThrows(IllegalArgumentException.class, () -> RillPlan.legacyDecoration(List.of(creek)));
		byte[] invalid = bytes.clone();
		invalid[109] = 3;
		assertThrows(RequiredArtifactException.class, () -> readRehashed(invalid), "unknown role byte");
		invalid[109] = invalid[126] = 0;
		assertThrows(RequiredArtifactException.class, () -> readRehashed(invalid), "plain creek plans retain version 2");
		byte[] wrongWidth = Arrays.copyOf(bytes, FIRST_COLUMN_OFFSET + 3 * 16);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(wrongWidth), "version 3 requires a role per column");
	}

	@Test
	void anOldDecorationPlanRetainsItsBytesWithoutAuthoringRiverColumns() throws Exception {
		var legacy = RillPlan.legacyDecoration(List.of(FIRST, SECOND, THIRD));
		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, legacy);
		assertEquals("ebef74283ef9e5adb4647d95b21d31da408934b4777bb7c20dbc82cd2bcd86ae", key.fingerprint().value());
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] payload = codec.serialize(legacy);
		var reopened = codec.deserialize(payload);
		assertFalse(reopened.isRiverColumnPlan(), "a decoration plan's columns must not become authoritatively wet on reload");
		assertEquals(List.of(FIRST, SECOND, THIRD), reopened.columns());
		assertArrayEquals(payload, codec.serialize(reopened));
	}

	@Test
	void rejectsCrossParentAndRehashedNoncanonicalPayloads() throws Exception {
		RillPlan plan = RillPlan.of(List.of(FIRST, SECOND));
		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] original = codec.serialize(plan);
		assertThrows(RequiredArtifactException.class, () -> new RillPlanArtifact(key, "0".repeat(32), PARENT).deserialize(original));
		assertThrows(RequiredArtifactException.class,
			() -> new RillPlanArtifact(key, DOMAIN, ArtifactFingerprint.hashUtf8("different stored form")).deserialize(original));

		byte[] duplicated = original.clone();
		System.arraycopy(duplicated, FIRST_COLUMN_OFFSET, duplicated, FIRST_COLUMN_OFFSET + 16, 16);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(duplicated));
		byte[] badCount = original.clone();
		ByteBuffer.wrap(badCount).putInt(COUNT_OFFSET, RillPlanArtifact.MAXIMUM_COLUMNS + 1);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(badCount));
		byte[] unboundedY = original.clone();
		ByteBuffer.wrap(unboundedY).putInt(FIRST_COLUMN_OFFSET + 8, 200_000).putInt(FIRST_COLUMN_OFFSET + 12, 200_001);
		assertThrows(RequiredArtifactException.class, () -> readRehashed(unboundedY));
		assertThrows(RequiredArtifactException.class, () -> readRehashed(Arrays.copyOf(original, original.length + 1)));
		byte[] future = original.clone();
		ByteBuffer.wrap(future).putInt(Integer.BYTES, RillPlanArtifact.STEPS_VERSION + 1);
		assertThrows(UnsupportedArtifactVersionException.class, () -> readRehashed(future));
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void headwaterStepsCrossPagesAndReopenWithCreeksOff(@TempDir Path directory) throws Exception {
		String prior = System.setProperty(CREEKS, "true");
		try {
			var columns = new ArrayList<Column>();
			columns.add(new Column(Integer.MIN_VALUE, Integer.MIN_VALUE, -2032, -2027, Role.PLUNGE));
			for (int z = -12_000; z < 12_000; z++) columns.add(new Column(Integer.MIN_VALUE, z, 80, 81));
			columns.add(new Column(Integer.MIN_VALUE, Integer.MAX_VALUE, 2026, 2031, Role.TARN_CREEK));
			columns.add(new Column(Integer.MAX_VALUE, Integer.MIN_VALUE, -2032, -2032, Role.DRY_GULLY));
			columns.add(new Column(Integer.MAX_VALUE, -1, 2026, 2031, Role.SPRING));
			columns.add(new Column(Integer.MAX_VALUE, 0, -2032, -2027, Role.WET_MEADOW));
			columns.add(new Column(Integer.MAX_VALUE, Integer.MAX_VALUE, 2031, 2031, Role.DRY_GULLY));
			var plan = RillPlan.of(columns);
			assertTrue(plan.usesSteps());
			assertTrue(plan.hasSpecialRoles());
			assertEquals(columns, plan.columns());
			assertFalse(plan.at(Integer.MAX_VALUE, Integer.MAX_VALUE).isWet());
			assertTrue(plan.at(Integer.MAX_VALUE, 0).isWet());
			assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 80, 81, Role.DRY_GULLY));
			assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 80, 80, Role.SPRING));
			var store = new HydrologyArtifactStore(directory, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
			ArtifactKey key = RillPlanArtifact.write(store, DOMAIN, PARENT, plan);
			var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
			byte[] bytes = codec.serialize(plan);
			assertEquals(RillPlanArtifact.STEPS_VERSION, ByteBuffer.wrap(bytes).getInt(Integer.BYTES));
			assertTrue(bytes.length > 65_536 && bytes.length < FIRST_COLUMN_OFFSET + 4 * columns.size());
			assertArrayEquals(codec.frame(plan, ArtifactLimits.TEST), Files.readAllBytes(store.directory().resolve(key.fileName())));
			System.setProperty(CREEKS, "false");
			var reopened = RillPlanArtifact.read(store, key, DOMAIN, PARENT);
			assertEquals(columns, reopened.columns());
			assertArrayEquals(bytes, codec.serialize(reopened));
			assertEquals(key, RillPlanArtifact.key(DOMAIN, PARENT, reopened));
		} finally {
			restoreCreeks(prior);
		}
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void decorationPlainAndTaggedPlansKeepTheirOriginalKeysWithCreeksOn() throws Exception {
		String prior = System.setProperty(CREEKS, "false");
		try {
			var tagged = new Column(0, 0, 80, 81, Role.PLUNGE);
			var plans = List.of(RillPlan.legacyDecoration(List.of(FIRST)), RillPlan.of(List.of(FIRST)),
				RillPlan.of(List.of(FIRST, tagged)), RillPlan.EMPTY);
			for (var plan : plans) {
				System.setProperty(CREEKS, "false");
				ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
				var codec = new RillPlanArtifact(key, DOMAIN, PARENT);
				byte[] legacy = codec.serialize(plan);
				System.setProperty(CREEKS, "true");
				var restored = codec.deserialize(legacy);
				assertEquals(plan, restored);
				assertEquals(plan, RillPlanArtifact.forLandmass(key, DOMAIN, PARENT, new OwnedBox(0, 0, 127, 127)).deserialize(legacy));
				assertFalse(restored.usesSteps());
				assertArrayEquals(legacy, codec.serialize(restored));
				assertEquals(key, RillPlanArtifact.key(DOMAIN, PARENT, restored));
				if (plan.isRiverColumnPlan() && !plan.isEmpty()) {
					var fresh = RillPlan.of(plan.columns());
					assertTrue(fresh.usesSteps());
					assertNotEquals(key, RillPlanArtifact.key(DOMAIN, PARENT, fresh));
				}
			}
		} finally {
			restoreCreeks(prior);
		}
	}

	@Test
	void landmassReadsRefuseAValidStepOutsideTheOwnedBox() throws Exception {
		var bounds = new OwnedBox(0, 0, 127, 127);
		var outside = RillPlan.readOrdered(1, true, true, i -> new Column(4096, 0, 0, 1));
		var key = RillPlanArtifact.key(DOMAIN, PARENT, outside);
		var standalone = new RillPlanArtifact(key, DOMAIN, PARENT);
		byte[] payload = standalone.serialize(outside);
		assertArrayEquals(new byte[] {(byte) 0x80, 0x40, 0, 0}, Arrays.copyOfRange(payload, FIRST_COLUMN_OFFSET, payload.length));
		assertEquals(outside, standalone.deserialize(payload));
		var bounded = RillPlanArtifact.forLandmass(key, DOMAIN, PARENT, bounds);
		assertThrows(RequiredArtifactException.class, () -> bounded.frame(outside, ArtifactLimits.TEST));
		var failure = assertThrows(RequiredArtifactException.class, () -> bounded.deserialize(payload));
		assertTrue(failure.getMessage().contains("(4096, 0)"), failure::getMessage);
		payload[payload.length - 1] ^= 1;
		var stale = assertThrows(RequiredArtifactException.class, () -> bounded.deserialize(payload));
		assertEquals("Rill artifact payload does not match its reference", stale.getMessage());
	}

	@Test
	void landmassBoundsIncludeSignedEdgesAndCheckEveryAccumulatedStep() throws Exception {
		var columns = List.of(new Column(-9, -4, 0, 1), new Column(-3, 8, 0, 1), new Column(5, -7, 0, 1), new Column(7, 1, 0, 1));
		var plan = RillPlan.readOrdered(columns.size(), true, true, columns::get);
		var key = RillPlanArtifact.key(DOMAIN, PARENT, plan);
		byte[] payload = new RillPlanArtifact(key, DOMAIN, PARENT).serialize(plan);
		var edges = new OwnedBox(-9, -7, 7, 8);
		assertEquals(plan, RillPlanArtifact.forLandmass(key, DOMAIN, PARENT, edges).deserialize(payload));
		assertTrue(plan.stepsWithin(edges.minX(), edges.minZ(), edges.maxX(), edges.maxZ()));
		for (var box : List.of(new OwnedBox(-8, -7, 7, 8), new OwnedBox(-9, -7, 6, 8),
			new OwnedBox(-9, -6, 7, 8), new OwnedBox(-9, -7, 7, 7))) {
			assertFalse(plan.stepsWithin(box.minX(), box.minZ(), box.maxX(), box.maxZ()));
			assertThrows(RequiredArtifactException.class, () -> RillPlanArtifact.forLandmass(key, DOMAIN, PARENT, box).deserialize(payload));
		}
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void rehashedDamagedStepsAreRefused() throws Exception {
		String prior = System.setProperty(CREEKS, "true");
		try {
			var plan = RillPlan.of(List.of(new Column(0, 0, 0, 1), new Column(0, 1, 0, 0, Role.DRY_GULLY)));
			var codec = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, plan), DOMAIN, PARENT);
			byte[] bytes = codec.serialize(plan);
			assertEquals(FIRST_COLUMN_OFFSET + 6, bytes.length);
			assertEquals(plan, readRehashed(bytes));
			int last = bytes.length - 1;
			byte[] badTag = bytes.clone();
			badTag[last] = 31;
			assertThrows(RequiredArtifactException.class, () -> readRehashed(badTag));
			byte[] order = bytes.clone();
			order[last - 1] = 0;
			assertThrows(RequiredArtifactException.class, () -> readRehashed(order), "duplicate");
			order[last - 1] = 1;
			assertThrows(RequiredArtifactException.class, () -> readRehashed(order), "descending z");
			byte[] continued = bytes.clone();
			continued[last] |= (byte) 128;
			assertThrows(RequiredArtifactException.class, () -> readRehashed(continued), "unfinished grade");
			assertThrows(RequiredArtifactException.class, () -> readRehashed(Arrays.copyOf(continued, bytes.length + 1)), "redundant zero");
			assertThrows(RequiredArtifactException.class, () -> readRehashed(Arrays.copyOf(bytes, bytes.length + 1)), "trailing byte");
			byte[] overlong = bytes.clone();
			Arrays.fill(overlong, FIRST_COLUMN_OFFSET, last, (byte) 128);
			assertThrows(RequiredArtifactException.class, () -> readRehashed(overlong));
			var edge = RillPlan.of(List.of(new Column(Integer.MAX_VALUE, 0, 2031, 2031, Role.DRY_GULLY),
				new Column(Integer.MAX_VALUE, 1, 2031, 2031, Role.DRY_GULLY)));
			byte[] overflow = new RillPlanArtifact(RillPlanArtifact.key(DOMAIN, PARENT, edge), DOMAIN, PARENT).serialize(edge);
			overflow[overflow.length - 3] = 2;
			assertThrows(RequiredArtifactException.class, () -> readRehashed(overflow), "x beyond the signed int range");
			overflow[overflow.length - 3] = 0;
			overflow[overflow.length - 1] = 0;
			assertThrows(RequiredArtifactException.class, () -> readRehashed(overflow), "water above the dimension");
		} finally {
			restoreCreeks(prior);
		}
	}

	private static void restoreCreeks(String prior) {
		if (prior == null) System.clearProperty(CREEKS);
		else System.setProperty(CREEKS, prior);
	}

	@Test
	void referencedEmptyIsAuthoritativeAndEnvelopeRehashCannotReplaceIt(@TempDir Path directory) throws Exception {
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		ArtifactKey key = RillPlanArtifact.key(DOMAIN, PARENT, RillPlan.EMPTY);
		assertThrows(RequiredArtifactException.class, () -> RillPlanArtifact.read(store, key, DOMAIN, PARENT));
		assertEquals(key, RillPlanArtifact.write(store, DOMAIN, PARENT, RillPlan.EMPTY));
		assertSame(RillPlan.EMPTY, RillPlanArtifact.read(store, key, DOMAIN, PARENT));

		RillPlan forged = RillPlan.of(List.of(FIRST));
		ArtifactKey different = RillPlanArtifact.key(DOMAIN, PARENT, forged);
		assertNotEquals(key, different);
		byte[] forgedPayload = new RillPlanArtifact(different, DOMAIN, PARENT).serialize(forged);
		byte[] rewrittenEnvelope = ArtifactEnvelope.encode(key, forgedPayload, new NoneArtifactCompression(), ArtifactLimits.TEST);
		Files.write(store.directory().resolve(key.fileName()), rewrittenEnvelope);
		assertThrows(RequiredArtifactException.class, () -> RillPlanArtifact.read(store, key, DOMAIN, PARENT),
			"self-consistent checksums do not replace the manifest's payload identity");
	}

	private static RillPlan readRehashed(byte[] payload) throws Exception {
		return new RillPlanArtifact(RillPlanArtifact.key(ArtifactFingerprint.hash(payload)), DOMAIN, PARENT).deserialize(payload);
	}
}
