package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GateFixtures;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Review B M2 and its delta MD1: the stored content of synthetic landmasses is pinned together with
 * {@link StoredFormFiles#PROD_ALGORITHM_VERSION}. Stored content that changes without a new version would let a store written by
 * an earlier build be recalled as if this build had written it; so a changed hash means: bump the version first, then move these
 * pins with it. The fixtures cover foreign land in the own region with its band, an unowned raw islet, a separate land region
 * across a strait, both of the first two together, a river over varying rain and erodibility, and another region's land at a
 * river mouth on the named draft lattice, a lake that production's forcing re-levels (core revision 5a, delta 1), and the lab's
 * synthetic island 13, rescaled horizontally to keep a certifiable channel approach. The lifted-bed case uses the exact
 * forcing fixture, which requires a lifted lake node to dry and gain a downhill receiver.
 * The historical versions retain their original pins.
 * The read side is pinned too (the review's m-b): the reader's output over every column of a drawn stored form whose streams and
 * rock exercise its rules, since a store written by an earlier build is read by this build's reader. That pin moves with no version.
 */
class StoredContentVersionGuardTest {
	private static final long SEED = 42L;
	private static final int BASELINE_VERSION = StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION;
	/** How producers 24 and 25 are read. Worlds of the release 0.0.9 keep such landmasses, which name none of the later read parameters. */
	private static final String RELEASED_READ = "9bcdcfdc2a65a8631c4f4ed3649da0e968c8576d62e97d10a91d61361c0f70cc";
	private record VersionPins(Map<String, String> stored, String read) {}

	// Segmentation changes only the vectors transport. Both producers must keep the same stored and read hashes.
	private static final VersionPins MATERIAL_PINS = new VersionPins(Map.of(
		"foreign", "30723b39701e10fde8ba40eee624f32f2a861acc502ec450584931a2df3360df",
		"foreignAndUnowned", "3aaed1d1e8e9ccfa100586ccab88ff76d9366e10c8f9c56261ce165b45427a22",
		"islandLakes", "0f18512bde51cf63fc796f0036afc90b620f9c5c5c6fafb7733a4262f23b8dd6",
		"lake", "78d63432a0cf412c8a1eac447ea3f36555e271b9e6846ca3c78b5a95f45487d2",
		"mouth", "a0faf379c260160d5865f696b8e593b5ec58e714e96c28af288f8f5495faffcb",
		"river", "264908428559f939a7ac242b8d3fe0bbb01ecd48a84bffd6f5fa2ef929bafadf",
		"separated", "7ce8869271a1a8acc7b533c4443796575fc6cda46f0fadcdff5808a7523e6b07",
		"unowned", "8c848bcab7b6219976d0df17581155a842171ab0708029f4d5711ed47160282f"),
		"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6");

	// The river rules are parameters in every stored header, so also the landmasses without a river have new hashes. Filled shore is
	// lake again (LakeFillReturn), which only the two landmasses with lakes show. The ground beside a falling river falls
	// with its banks, and a floor beside the sea has no mark (StoredForm.keepsFloor), which only islandLakes shows.
	// River deltas are named and stored only where one grows. None of these landmasses has one, so 26 and 27 store them alike.
	// 28 changes only how the files hold the same content.
	private static final VersionPins NATURAL_RIVERS_PINS = new VersionPins(Map.of(
		"foreign", "6303f668e97dc40996e6e595f5cd556b46c7a69be5ffb9bb940ebc653d928710",
		"foreignAndUnowned", "f258c732d19645a17760db6b22027f59aed8994e10cd6c8f9a6888058c95bfe6",
		"islandLakes", "b74eb06665ec9491718d7783be4288c931c58119398286f59b1cd95b2c30fde8",
		"lake", "4a35bbe5f63d7b1764fea96aa4f311be796cfe8c95e4289d97177e1d08bfc143",
		"mouth", "1a40bb40223c93e7e6ec619df175028f70d6ca40a3971936365ae00a4d7593a3",
		"river", "27367c74a054ae7d963d04f4ba716c65360971b38668cc7844125be958d70f9c",
		"separated", "65f0a927324b3ed016dc092bc565f46bc7aa4556739a46b7ced6deda9af0c9c7",
		"unowned", "7f9e425d6a5a330b9774c70991863610f104a343c33dd8f9ef9a2917a5402365"),
		RELEASED_READ);

	private static final Map<Integer, VersionPins> PINS = Map.ofEntries(
		Map.entry(9, new VersionPins(Map.of(
			"foreign", "e20606baa1824653e81db4cb201080f96da6b51c149ecbd5e0240ce3a382bcc9",
			"separated", "1e1cc2e445eb4b90bf540272bf03a8e9e947793f78dee8c10887047a7abe4ebc",
			"unowned", "826f0eaf0f9a20e15a40e56a593a7fc3c64eefeba685c7d533b758c32bed3ca4",
			"foreignAndUnowned", "27b187b92fd66fb32f71edeb025e6174a1ab9b75d0d69d4e0198d6c6e830b309",
			"river", "be6e65c8a4d8ef6d779232ffdd0bb7959b2cd257c45ed63ef8198bed37395faa",
			"mouth", "ea431dd04193055d847f073339a33c4556106e25523f79570c7e47fdfc3dfd75",
			"lake", "d6b4e88fbfe9ad97c7ac578b07ef9e9bed00c97108beb2251b786a7756d865b6",
			"islandLakes", "8a28ce90ba40442d4587369d8ac09e127de8625ced3c22870f956638ca784cac"),
			"1f7be36865feac5e73008541f270851a259ef0e77af65f6b938b5943ab34ef23")),
		Map.entry(10, new VersionPins(Map.of(
			"foreign", "e20606baa1824653e81db4cb201080f96da6b51c149ecbd5e0240ce3a382bcc9",
			"separated", "1e1cc2e445eb4b90bf540272bf03a8e9e947793f78dee8c10887047a7abe4ebc",
			"unowned", "826f0eaf0f9a20e15a40e56a593a7fc3c64eefeba685c7d533b758c32bed3ca4",
			"foreignAndUnowned", "27b187b92fd66fb32f71edeb025e6174a1ab9b75d0d69d4e0198d6c6e830b309",
			"river", "be6e65c8a4d8ef6d779232ffdd0bb7959b2cd257c45ed63ef8198bed37395faa",
			"mouth", "ea431dd04193055d847f073339a33c4556106e25523f79570c7e47fdfc3dfd75",
			"lake", "79f43326a00b255e365e63fcd460877aa32f0cdba8c5dbfa4e94fc0cf06dd751",
			"islandLakes", "1df22debb4ff2eb3f92d0772bfa08d7327b69a9c31725983dd3db9d4b5ba5258"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6")),
		Map.entry(11, new VersionPins(Map.of(
			"foreign", "8413532e086fb3aa4166d5e727ffe1c4f66b8d556bbe65c1b9d53d434c5379d3",
			"separated", "1f1c781aacec714d313248a221848fa499079318c1618963729188194666f789",
			"unowned", "8149ea6516111f833390c6244fe958ab46523240c3d7de9a32b796a72fa9b6e8",
			"foreignAndUnowned", "1961da27251a6a49ac5739ad13feeb1880e9404cb17a1879885b528255c99da5",
			"river", "788f1e53b7a2e870e5ab1a05e2e856c07e0804ffbfde2f4160e8b8adcd220e26",
			"mouth", "f598e64b77cf18f360fc3489c1f63f1c00e64385649886c6d9c3c4307a4d8f0d",
			"lake", "1e25b03cf7eca764c1681a0ed6c9fccdd85968403c8bd20b3599ecac1cc6a42f",
			"islandLakes", "b182acd38be98c162441461670e1add31b77791c8258ca7e0941c1123f757423"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6")),
		Map.entry(StoredFormFiles.COVERAGE_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "30723b39701e10fde8ba40eee624f32f2a861acc502ec450584931a2df3360df",
			"foreignAndUnowned", "3aaed1d1e8e9ccfa100586ccab88ff76d9366e10c8f9c56261ce165b45427a22",
			"islandLakes", "db20852f7fa2af9f29b2acf0f3c2666d4cc772b49126309e5a372232dff5c310",
			"lake", "78d63432a0cf412c8a1eac447ea3f36555e271b9e6846ca3c78b5a95f45487d2",
			"mouth", "a0faf379c260160d5865f696b8e593b5ec58e714e96c28af288f8f5495faffcb",
			"river", "264908428559f939a7ac242b8d3fe0bbb01ecd48a84bffd6f5fa2ef929bafadf",
			"separated", "7ce8869271a1a8acc7b533c4443796575fc6cda46f0fadcdff5808a7523e6b07",
			"unowned", "8c848bcab7b6219976d0df17581155a842171ab0708029f4d5711ed47160282f"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6")),
		Map.entry(StoredFormFiles.MATERIAL_PROD_ALGORITHM_VERSION, MATERIAL_PINS),
		Map.entry(StoredFormFiles.SEGMENTED_PROD_ALGORITHM_VERSION, MATERIAL_PINS),
		Map.entry(StoredFormFiles.CONFLUENCE_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "30723b39701e10fde8ba40eee624f32f2a861acc502ec450584931a2df3360df",
			"foreignAndUnowned", "3aaed1d1e8e9ccfa100586ccab88ff76d9366e10c8f9c56261ce165b45427a22",
			"islandLakes", "95cf707f75b347eeb7cdb95eabf3d3cd6383fed15c833642b5aec93bce7cea65",
			"lake", "78d63432a0cf412c8a1eac447ea3f36555e271b9e6846ca3c78b5a95f45487d2",
			"mouth", "a0faf379c260160d5865f696b8e593b5ec58e714e96c28af288f8f5495faffcb",
			"river", "264908428559f939a7ac242b8d3fe0bbb01ecd48a84bffd6f5fa2ef929bafadf",
			"separated", "7ce8869271a1a8acc7b533c4443796575fc6cda46f0fadcdff5808a7523e6b07",
			"unowned", "8c848bcab7b6219976d0df17581155a842171ab0708029f4d5711ed47160282f"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6")),
		// The valley wall slope retreat widens the WRITE_SUPPORT flags of the lake, island lake and river fixtures.
		Map.entry(StoredFormFiles.RETREAT_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "30723b39701e10fde8ba40eee624f32f2a861acc502ec450584931a2df3360df",
			"foreignAndUnowned", "3aaed1d1e8e9ccfa100586ccab88ff76d9366e10c8f9c56261ce165b45427a22",
			"islandLakes", "064ccb9d97a27097baa0903eb2311a767f3c4594b286f66f291a6d2387529c55",
			"lake", "9c6eef15f258bcc386a182d80be416ee9a6fe50eb6987752ac490f51ab430daa",
			"mouth", "a0faf379c260160d5865f696b8e593b5ec58e714e96c28af288f8f5495faffcb",
			"river", "140f9f36f508b52b292bbcf93e7b071ad5c7b40fe1ca79307ebc6be32f913edd",
			"separated", "7ce8869271a1a8acc7b533c4443796575fc6cda46f0fadcdff5808a7523e6b07",
			"unowned", "8c848bcab7b6219976d0df17581155a842171ab0708029f4d5711ed47160282f"),
			"56255f32ee8a05efc09b15d4782f3796a43d23a5b0efab355e3333627b0ef1c6")),
		Map.entry(StoredFormFiles.LAYERED_BANKS_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "ac0143631f119d2a5dc58d729bcbf47d9ded5b50d53c34bcdc0f0e9a5eb5f99d",
			"foreignAndUnowned", "4320f7e0fedfea9741dc10e460c184b21d1c8bd65041b13dbd2995de41e6ad2c",
			"islandLakes", "2b4d2f497226a1897efff9ed859de08e3dd5ffc5a7f3d71412acdc378957ba8d",
			"lake", "2abc05be529a48248ab3a1b18e9b28e4f261441af51e9b75a8c89c449132373a",
			"mouth", "75f478eb3382c7a0fa227cee97a20d1968689a41a762b50d0a34953fa2da6496",
			"river", "5d6dd80c309122cb534af46864a74fd79f6db524f95107a22f6490daeb128657",
			"separated", "28369401b8b6344c0804cfb8db54b67826bbf191e684675d161b616ed8fa98e4",
			"unowned", "fa63f5e02278a9808607d4c97a9cc523bec0d712640660e3f57845ad9fc1ad49"),
			RELEASED_READ)),
		Map.entry(StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "ac0143631f119d2a5dc58d729bcbf47d9ded5b50d53c34bcdc0f0e9a5eb5f99d",
			"foreignAndUnowned", "4320f7e0fedfea9741dc10e460c184b21d1c8bd65041b13dbd2995de41e6ad2c",
			"islandLakes", "5faca3df099bcf20154f17c7884369ba6f37b7357be7449d83ceca0262ab41f5",
			"lake", "2abc05be529a48248ab3a1b18e9b28e4f261441af51e9b75a8c89c449132373a",
			"mouth", "75f478eb3382c7a0fa227cee97a20d1968689a41a762b50d0a34953fa2da6496",
			"river", "5d6dd80c309122cb534af46864a74fd79f6db524f95107a22f6490daeb128657",
			"separated", "28369401b8b6344c0804cfb8db54b67826bbf191e684675d161b616ed8fa98e4",
			"unowned", "fa63f5e02278a9808607d4c97a9cc523bec0d712640660e3f57845ad9fc1ad49"),
			RELEASED_READ)),
		Map.entry(StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION, NATURAL_RIVERS_PINS),
		Map.entry(StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, NATURAL_RIVERS_PINS),
		Map.entry(StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, NATURAL_RIVERS_PINS),
		Map.entry(StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "74b13a434f55343e7080deb072f81ee8e054b6e581d229ee09ced00e707266ea",
			"foreignAndUnowned", "06364a4fb67579b7695882aa5ac89cec54ad8f102e8a3e56917e56dcb8d9e4e3",
			"islandLakes", "78a350a9a15a338fd5aa8d2d694efe5c39ef302c81c5a389e7ce62d2b87391c4",
			"lake", "ac6dbc0bcedff2811c2563f42cde448287163da9e0190fe57e3078d281c8d9ec",
			"mouth", "a20a8776964b5dbdb1e1cace804e43b72808d37147778cac842caba93802e491",
			"river", "078bd2e89d56249f6fbe57b19226d1365aed77f9290bacb7af41a63cd4c9e0b0",
			"separated", "c374166c1b151f069048ed3f913d702e6707269e86fdf1d5b4320492fa048bd8",
			"unowned", "c46257e636de92093e1517602fd580ef7196025910fde21f1c774ab364ed0dc0"),
			RELEASED_READ)),
		// The pool mark is recorded even when the table holds no deep pool.
		Map.entry(StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "6cd8a65c0a4e01b1781ceab1a8c8fd712ccea044324de5426179241ef76a2443",
			"foreignAndUnowned", "a1f9e43a73c922d86e3825a56bc38dfc0fe223762970613449799211379c6029",
			"islandLakes", "ec2c3858d06af483e0c21fbc445dba3840dc0ac0c37638875a8edd61810d1ffe",
			"lake", "dad6138acb668181b8b52158c34dbd5ba54d169dfc19d8f55fc1b93c90785728",
			"mouth", "545a4ba2cbe6885ad931b670e9b09d943ce3e703a41f1fad35711da39e5498eb",
			"river", "cfb6ff6a3a51ed8d8341fe82ea00d42ad69c838070e32ae69056f8aadf17b807",
			"separated", "32c7b181dcbec9ba2bb59f475b341b634e5e36a8388113419e3b74c4c4ef615d",
			"unowned", "0ee1fef641eba9ea5bc6feec7b9b194d2d6f05569d716a0074aaf8e286c703a9"),
			RELEASED_READ)),
		// The stored table now records the bay grass and short rim placement rules.
		Map.entry(StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "8bb110d0c266ba6df95fe9763bbad50370f23a721e7434c274ae753b9531cc82",
			"foreignAndUnowned", "70c9d149c883a0da81105e9d4a86a76bf11503dd18527d46c032975f05710b66",
			"islandLakes", "71d5d0424eeeded4bdf8425be1e7f8b5d9e4ddd318f7ae0929f4bad071fa249e",
			"lake", "94db739d7a81207236a821a55e471ccf053454d55b2a39ed921d56b765f28e38",
			"mouth", "d137b1ef4f577df352bf4f89ee758fa65f5c0943bc39f82a3ca55ee4d0747e41",
			"river", "4549cccbf3e19f9743cf689f612d5fabdcb5a7ca1c4c46189d3253155c26d89a",
			"separated", "0ecd4d1fd196fa87112b2db1af721091467f5bf0480640bc126e0965b6eacb53",
			"unowned", "494bc7d624aba31db1168a19a641eecf551a9a2ca34e5e89277fbd480ac7a7ba"),
			RELEASED_READ)),
		// The table names head hollows, riffle fronts, loose banks and varied bars.
		// Only islandLakes also changes exact columns at bent falls, their bank survey ring and submerged pool lips.
		Map.entry(StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "2f8fde4f627ff2df0778735447ad2320f53c13bc02713cc1c9c356b9f87e8626",
			"foreignAndUnowned", "5fe1868b529602d5ce5775b2573eac0ceb655dfe6c15a3e861e3d8c7a557bcc9",
			"islandLakes", "bee388eb8efa9895e2848cb8e5e6feee7a95f317233a15dd064e5193941a1875",
			"lake", "cf4d94c498acfbd32c77ed9144ba8a696ae018a2ce57e9f18b616a10cc9c5d5b",
			"mouth", "272a4177c3008615f8fbf9f8fbc59b75d8c88b5df8c28c63083f596adf2a8a38",
			"river", "15eaee19ceb4f1c240dd3114669db1fb70384024958109541385bce1caada5d2",
			"separated", "a549c63e138c411fd5082dc90f160d46a38a550b842bf2e8d1e615246bec56fe",
			"unowned", "dc3dc65a66e0a96852e17d05c50bfc77c78537115b6d37fbbd8946f93b96ee27"),
			RELEASED_READ)),
		Map.entry(StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, new VersionPins(Map.of(
			"foreign", "2f8fde4f627ff2df0778735447ad2320f53c13bc02713cc1c9c356b9f87e8626",
			"foreignAndUnowned", "5fe1868b529602d5ce5775b2573eac0ceb655dfe6c15a3e861e3d8c7a557bcc9",
			"islandLakes", "bee388eb8efa9895e2848cb8e5e6feee7a95f317233a15dd064e5193941a1875",
			"lake", "cf4d94c498acfbd32c77ed9144ba8a696ae018a2ce57e9f18b616a10cc9c5d5b",
			"mouth", "272a4177c3008615f8fbf9f8fbc59b75d8c88b5df8c28c63083f596adf2a8a38",
			"river", "15eaee19ceb4f1c240dd3114669db1fb70384024958109541385bce1caada5d2",
			"separated", "a549c63e138c411fd5082dc90f160d46a38a550b842bf2e8d1e615246bec56fe",
			"unowned", "dc3dc65a66e0a96852e17d05c50bfc77c78537115b6d37fbbd8946f93b96ee27"),
			RELEASED_READ)),
		// The header names soft waters. The tapers of the ends and the fans before the mouths have a place of their own.
		Map.entry(BASELINE_VERSION, new VersionPins(Map.of(
			"foreign", "dd2d7498003a6c77468ff8d3528903e11cea971f4ebcef5a3e1866bf3c2a522e",
			"foreignAndUnowned", "3e4fa25862b363ffee1e0bce79eaabe566144e7069a46690f1453e7ef61bad57",
			"islandLakes", "2b03d630e65f8fde725516739bea55e96b22a6e536f87b90d2485dc1efd0bbc0",
			"lake", "3934b19115e41475e7bb1bb064c6f787ea8d09ba91d703a84c65c41e18f0cebc",
			"mouth", "bafdc897fb901c39d395fa6b3a9f10154ba50b92b8262e99d98458269815ddcb",
			"river", "365885fd8943661813e38593fb99b254fcce96485b46c6456bac044668b9cf13",
			"separated", "90144e45adf27f4067075efe4a167483985c1b830affcf76cf9848f809b64ac5",
			"unowned", "246eb8302088179877fbd500db46580a46928a5c25f10bea07aebaf533c5f5b4"),
			RELEASED_READ)));
	private static final String RULE = "a change of stored content is a new PROD_ALGORITHM_VERSION, moved together with the pins";
	private static final Terrain[] BANDS = {TerrainType.BADLANDS, TerrainType.FLATS, TerrainType.HILLS, TerrainType.PLATEAU};

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static boolean square(int x, int z) { return Math.abs(x) <= 48 && Math.abs(z) <= 48; }

	/** B's square joins A's through a detour beyond the 768-block window: one 16-grid region, two landmasses. */
	static boolean foreign(int x, int z) {
		return square(x, z) || x >= 208 && x <= 304 && Math.abs(z) <= 48 || x >= 32 && x <= 48 && z >= 0 && z <= 800
			|| z >= 784 && z <= 800 && x >= 32 && x <= 224 || x >= 208 && x <= 224 && z >= 0 && z <= 800;
	}

	/** A raw islet with no 16-grid sample (x 66..78 holds no multiple of 16), 18 blocks off A's coast. */
	static boolean islet(int x, int z) { return x >= 66 && x <= 78 && Math.abs(z) <= 6; }

	static boolean unowned(int x, int z) { return square(x, z) || islet(x, z); }

	/**
	 * The foreign fixture with A's fine land reaching x = -56 and, west of the 16-grid sea at x = -64, another region's island
	 * from x = -66: unowned land two lattice nodes from A's land, beside the foreign band in A's own region.
	 */
	static boolean foreignAndUnowned(int x, int z) {
		return foreign(x, z) || Math.abs(x) <= 56 && Math.abs(z) <= 48 || x >= -300 && x <= -66 && Math.abs(z) <= 40;
	}

	/** Another island, with its own coarse node (256, 0), 24 blocks across a strait: another land region. */
	static boolean separated(int x, int z) { return square(x, z) || x >= 72 && x <= 264 && Math.abs(z) <= 40; }

	/**
	 * Land falling east to a mouth at x = 248 on z = 0, in bands of four terrain types (erodibility 2.2, 1.3, 1.0, 0.6), across
	 * seed 42's climate, whose rain changes within this square (from 0.87 to 1.42 around (128, -128)).
	 */
	static boolean river(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		if (Math.abs(x) > 248 || Math.abs(z) > 248) {
			cell.height = water - .05F;
			return false;
		}
		cell.height = water + .01F + (248 - x) * .0003F + Math.abs(z) * .00025F;
		cell.terrain = BANDS[Math.min(3, Math.floorDiv(x + 248, 128))];
		return true;
	}

	/** Separated land boundary test's strait: landmass B, another region, lies diagonally across A's mouth. */
	static boolean mouth(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		if (Math.abs(x) <= 124 && Math.abs(z) <= 124) {
			cell.height = water + .01F + (120 - x) * .0002F + Math.abs(z) * .0003F;
			return true;
		}
		// The near shore is two draft-lattice nodes away, with a wet fixed-16 column between the islands.
		boolean other = x >= 136 && x <= 420 && z >= 20 && z <= 420;
		cell.height = water + (other ? .05F : -.05F);
		return other;
	}

	// The heightmap's vertical scale for these synthetic surfaces: heights below are given in blocks.
	private static final float BLOCK = 1.5F / TestContexts.preset().world().properties.worldHeight;

	/**
	 * A dome island (radius 600, 70 blocks) with a bowl at (150, 0), 45 blocks deep, 140 across, deeper toward the dome and with a
	 * 20-block rim: a lake whose bed slopes, so production's additive rescale tilts its surface and LakeEvolution.relevel re-floods it.
	 */
	static boolean lake(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		double r = Math.sqrt((double) x * x + (double) z * z);
		double h = r < 600 ? 70.0 * (1.0 - r / 600.0) + 0.5 : -5.0;
		double d = Math.sqrt((x - 150.0) * (x - 150.0) + (double) z * z);
		if (r < 600 && d < 140) {
			double q = 1.0 - (d / 140.0) * (d / 140.0);
			h -= 45.0 * q * (1.0 - 0.6 * (x - 150.0) / 140.0);
		} else if (r < 600 && d < 180) {
			h += 20.0 * (1.0 - (d - 140.0) / 40.0);
		}
		cell.height = water + (float) (h * BLOCK);
		return h > 0;
	}

	private static final raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland ISLAND_13 =
		new raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland(13, 62.0, 0.0, 0.0, 2700.0);

	/** Island 13 at half horizontal scale. The full-sized island cannot certify an active join under delta 14. */
	static boolean islandLakes(int x, int z, raccoonman.reterraforged.world.worldgen.cell.Cell cell, float water) {
		double h = ISLAND_13.height(2.0 * x, 2.0 * z);
		cell.height = water + (float) ((h - 62.0) * BLOCK);
		return h > 62.0;
	}

	static Map<String, Solved> solveFixtures() {
		Map<String, Solved> solved = new TreeMap<>();
		solved.put("foreign", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::foreign)));
		solved.put("unowned", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::unowned)));
		// Low, flat islands exercise the new marks without a drop or a glacial valley.
		solved.put("separated", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::separated), true));
		solved.put("foreignAndUnowned", stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::foreignAndUnowned)));
		solved.put("river", stored(StoredContentVersionGuardTest::river));
		solved.put("mouth", stored(StoredContentVersionGuardTest::mouth));
		solved.put("lake", stored(StoredContentVersionGuardTest::lake));
		solved.put("islandLakes", stored(StoredContentVersionGuardTest::islandLakes));
		return solved;
	}

	@Test
	void earlierRulesAndFlatHydrologyOmitTheWaterMarks() {
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var read = ReadParameters.stored();
		for (int rules = WorldRules.ORIGINAL; rules < WorldRules.WATERFALLS; rules++) {
			SolveBackends.waterMarks(read, preset);
			assertTrue(read.waterfalls && read.tallFalls && read.glaciers);
			SolveBackends.waterMarks(read, TestContexts.withRules(preset, rules));
			assertEquals(ReadParameters.stored().asMap(), read.asMap(), "rules " + rules);
		}
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		SolveBackends.waterMarks(read, preset);
		assertEquals(ReadParameters.stored().asMap(), read.asMap());
	}

	@Test
	void storedContentIsPinnedWithTheAlgorithmVersion() {
		var solved = solveFixtures();
		Map<String, String> actual = new TreeMap<>();
		var previous = PINS.get(StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION).stored();
		solved.forEach((name, value) -> actual.put(name, value.hash()));
		// Only islandLakes also stores graded ends of high banks and exact columns at the uneven edges of its rivers.
		assertNotEquals(previous.get("islandLakes"), solved.get("islandLakes").openMouthsHash());
		for (String name : solved.keySet()) {
			if (name.equals("islandLakes")) continue;
			assertEquals(previous.get(name), solved.get(name).openMouthsHash(), name + " changed beyond the mark of soft waters");
		}
		// What each fixture is there for.
		String plain = stored(CanonicalWorldFixture.flat(StoredContentVersionGuardTest::square)).hash();
		var distinct = new HashSet<>(actual.values());
		distinct.add(plain);
		var river = solved.get("river");
		var mouth = solved.get("mouth");
		var both = solved.get("foreignAndUnowned");
		var lake = solved.get("lake");
		var island = solved.get("islandLakes");
		assertAll(
			() -> assertEquals(StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, StoredFormFiles.PROD_ALGORITHM_VERSION, RULE),
			() -> assertEquals(new TreeMap<>(PINS.get(BASELINE_VERSION).stored()), actual, RULE),
			() -> assertEquals(actual.size() + 1, distinct.size(), "each fixture's extra land reaches the solved lattice: " + actual + ", plain " + plain),
			() -> assertTrue(river.rainRange() > 0f && river.erodibilityRange() > 0f, "the river crosses varying rain and erodibility: " + river),
			() -> assertEquals(PreparationLattice.MIN_BUDGET_SPACING, mouth.spacing(), "the mouth uses the finest draft spacing"),
			() -> assertTrue(mouth.unownedNodes() > 0, "another region's land lies on the mouth's lattice: " + mouth),
			() -> assertTrue(both.unownedNodes() > 0 && both.frozenOwned() > 0, "unowned land and a foreign band on one lattice: " + both),
			() -> assertTrue(lake.relevels() > 0, "production's forcing re-levels a lake of the lake fixture: " + lake),
			() -> assertEquals(20, island.relevels(), "production's forcing re-levels the scaled island's lakes: " + island),
			() -> assertEquals(0, island.lakeNodesDropped(), "the scaled island's lakes keep their beds: " + island),
			GateFixtures::assertLiftedLakeBed);
	}

	@Test
	void aStoredFormWithoutLaterReadParametersIsReadAsInTheRelease() throws Exception {
		Read read = read();
		if (!read.digest().equals(PINS.get(BASELINE_VERSION).read())) {
			fail("the stored landmasses in worlds of the release 0.0.9 would be read differently, whatever version this build writes; "
				+ "make the change depend on a parameter in the stored header (read " + read + ")");
		}
		// What the fixture is there for.
		assertTrue(read.lakeColumns() > 0 && read.shoreColumns() > 0, "the read crosses a lake and its shore: " + read);
		assertTrue(read.rockSideColumns() > 0, "valley sides stand on hard rock: " + read);
		assertTrue(read.raisedBesideReach() > 0, "blocks beside the steep reach below the tributary stand on a bank floor: " + read);
		assertTrue(read.sedimentColumns() > 0, "columns cross the deposited floor: " + read);
		assertTrue(read.bareChangedColumns() > 0, "the bare reader removes the laid deposit: " + read);
	}

	record Read(String digest, int columns, int lakeColumns, int shoreColumns, int rockSideColumns, int raisedBesideReach, int sedimentColumns, int bareChangedColumns) {}

	private static final String V2 = "raccoonman.reterraforged.world.worldgen.hydrology.v2.";

	static double readGround(int x, int z) {
		if (z < 350) return 160.0 + 25.0 * Math.sin(x / 37.0) * Math.cos(z / 23.0);
		return x < 480 ? 70.0 : 50.0;
	}

	/**
	 * The lab's flat stored form (128 x 128 nodes at 8 blocks, every node owned) with hard rock everywhere (180 of 255) and a lake
	 * (nodes 70 .. 90 x 55 .. 75, bed 90, level 100), read over every column. Its streams: the lab's D65 reach falling 3 per block
	 * along z = 500 with a tributary joining it at x = 112, over ground at 70 (the blocks beside the reach take the tributary's
	 * bank floor, bounded by the reach's level); the lab's two streams in and beside the lake's east shore, over ground at 50;
	 * and a valley stream along z = 200 through ground at 160 +- 25, whose sides stand as cliffs on the rock. The lab's drawing
	 * helpers are package-private in the frozen v2 fixtures and are called as they are.
	 */
	static Read read() throws ReflectiveOperationException, java.security.NoSuchAlgorithmException {
		Class<?> fixtures = Class.forName(V2 + "GateFixtures");
		Class<?> drawn = Class.forName(V2 + "GateFixtures$Drawn");
		Method flat = fixtures.getDeclaredMethod("flatForm", int.class, int[].class, double.class, float.class, String[].class);
		Method vectors = fixtures.getDeclaredMethod("drawnVectors", StoredForm.class, drawn.arrayType());
		Method at = drawn.getDeclaredMethod("at", double.class, double.class, double.class, double.class);
		Method to = drawn.getDeclaredMethod("to", double.class, double.class, double.class, double.class, double.class);
		var make = drawn.getDeclaredConstructor();
		for (var m : new java.lang.reflect.AccessibleObject[] { flat, vectors, at, to, make }) m.setAccessible(true);
		StoredForm f = (StoredForm) flat.invoke(null, 180, new int[] { 70, 55, 90, 75 }, 90.0, 100f, new String[0]);
		double[][][] lines = {
			{ { 100, 500, 260, 11 }, { 160, 500, 80, 11, 3 }, { 400, 500, 70, 11, 3 } },
			{ { 112, 545, 236, 6 }, { 112, 500, 224, 6, 3 } },
			{ { 718.5, 450, 105, 4 }, { 718.5, 590, 105, 4, 4 } },
			{ { 726, 430, 95, 4 }, { 726, 610, 95, 4, 4 } },
			{ { 60, 200, 120, 8 }, { 960, 200, 110, 8, 4 } } };
		Object streams = Array.newInstance(drawn, lines.length);
		for (int k = 0; k < lines.length; k++) {
			Object d = make.newInstance();
			double[] a = lines[k][0];
			at.invoke(d, a[0], a[1], a[2], a[3]);
			for (int i = 1; i < lines[k].length; i++) {
				double[] b = lines[k][i];
				to.invoke(d, b[0], b[1], b[2], b[3], b[4]);
			}
			Array.set(streams, k, d);
		}
		StoredForm.Tile flatTile = f.tiles[0];
		short[] dz = flatTile.dz.clone();
		short[] top = flatTile.zFinal.clone();
		byte[] cover = new byte[dz.length], sediment = new byte[dz.length];
		float[] laid = new float[dz.length];
		// An isolated deposit on dry ground, away from the lake and the streams.
		for (int z = 70; z <= 78; z++) {
			for (int x = 20; x <= 28; x++) {
				int i = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
				dz[i] = (short) Math.round(3.0 / StoredForm.DZ_QUANTUM);
				top[i] = (short) Math.round(73.0 / StoredForm.Z_QUANTUM);
				cover[i] = 24;
				sediment[i] = StoredForm.DEPOSIT | StoredForm.RAISED;
				laid[i] = 3.1875f;
			}
		}
		f.tiles[0] = new StoredForm.Tile(0, 0, dz, top, flatTile.flags, flatTile.lake, flatTile.rock, cover, sediment, laid);
		FluvialReader on = new FluvialReader(f.header, f.source(), (ChannelVectors) vectors.invoke(null, f, streams));
		int extent = (int) Math.round((f.header.width - 1) * f.header.spacing);
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		ByteBuffer row = ByteBuffer.allocate((extent + 1) * 90 + (extent + 1) * Double.BYTES);
		Method sampleBare = FluvialReader.class.getDeclaredMethod("sampleBare", int.class, int.class, double.class, BlockSample.class);
		sampleBare.setAccessible(true);
		BlockSample s = new BlockSample(), bare = new BlockSample();
		byte[] previous = new byte[extent + 1];
		byte[] current = new byte[extent + 1];
		boolean[] dryCurrent = new boolean[extent + 1];
		int columns = 0, lake = 0, shore = 0, rockSide = 0, raised = 0, deposits = 0, bareChanged = 0;
		for (int z = 0; z <= extent; z++) {
			row.clear();
			for (int x = 0; x <= extent; x++) {
				double base = readGround(x, z);
				on.sample(x, z, base, s);
				row.put((byte) ((s.owned ? 1 : 0) | (s.absolute ? 2 : 0))).put(s.landform).putInt(s.stream).putInt(s.lake);
				row.putDouble(s.height).putDouble(s.correction).putDouble(s.water).putDouble(s.bed).putDouble(s.channelWidth)
					.putDouble(s.relative).putDouble(s.floor).putDouble(s.distanceToWater).putDouble(s.sideCut).putDouble(s.alluvium);
				sampleBare.invoke(on, x, z, base, bare);
				row.putDouble(bare.height);
				if (s.landform == BlockSample.DEPOSIT && bare.height != s.height) bareChanged++;
				columns++;
				current[x] = s.landform;
				dryCurrent[x] = Double.isNaN(s.water);
				if (s.landform == BlockSample.LAKE) lake++;
				if (s.landform == BlockSample.DEPOSIT && s.alluvium > 0.0) deposits++;
				if (s.sideCut > 0.0 && on.sideHardness(x, z) > 0.0) rockSide++;
				if (dryCurrent[x] && z >= 501 && z <= 510 && x >= 114 && x <= 150 && s.height > base) raised++;
			}
			for (int x = 1; x < extent; x++) {
				boolean besideLake = current[x - 1] == BlockSample.LAKE || current[x + 1] == BlockSample.LAKE || z > 0 && previous[x] == BlockSample.LAKE;
				if (dryCurrent[x] && besideLake) shore++;
			}
			digest.update(row.array(), 0, row.position());
			byte[] t = previous;
			previous = current;
			current = t;
		}
		return new Read(HexFormat.of().formatHex(digest.digest()), columns, lake, shore, rockSide, raised, deposits, bareChanged);
	}

	record Solved(String hash, String openMouthsHash, int spacing, float rainRange, float erodibilityRange, int unownedNodes, int frozenOwned,
		int relevels, int lakeNodesDropped) {}

	private static Solved stored(CanonicalWorldFixture.Surface surface) {
		return stored(surface, false);
	}

	private static Solved stored(CanonicalWorldFixture.Surface surface, boolean compareMarks) {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 2L << 30, surface, new AtomicInteger());
		var work = PreparationWork.fixed(2, Thread.NORM_PRIORITY - 1, () -> false);
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(new BlockPos(0, 64, 0), work));
		var plan = assertInstanceOf(LandmassPreparation.Plan.class, preparation.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT)));
		var input = new AtomicReference<HydrologyInput>();
		preparation.solveInputForTest(input::set);
		var outcome = preparation.compute(plan, work);
		if (!(outcome instanceof LandmassPreparation.Computed computed)) throw new AssertionError("not computed: " + outcome);
		HydrologyInput solved = input.get();
		float rainLow = Float.MAX_VALUE, rainHigh = -Float.MAX_VALUE, rockLow = Float.MAX_VALUE, rockHigh = -Float.MAX_VALUE;
		int unowned = 0;
		for (int n = 0; n < solved.nodeKind.length; n++) {
			if (solved.nodeKind[n] == HydrologyInput.UNOWNED_LAND) unowned++;
			if (solved.nodeKind[n] != HydrologyInput.LAND || solved.owned[n] == 0) continue;
			rainLow = Math.min(rainLow, solved.rain[n]);
			rainHigh = Math.max(rainHigh, solved.rain[n]);
			rockLow = Math.min(rockLow, solved.erodibility[n]);
			rockHigh = Math.max(rockHigh, solved.erodibility[n]);
		}
		int frozen = (Integer) ((Map<?, ?>) computed.coreResult().statistics.get("12_partition")).get("frozenOwnedLandNodes");

		var diagnostic = new AtomicReference<HydrologyResult>();
		preparation.solveInputForTest(sampled -> {
			// Reprepare the native domain so each solve owns its adaptive state and exact block source.
			// Keep the historical input fixed. Promoting the world itself would also change which ground and rock it samples.
			if (compareMarks) SolveBackends.waterMarks(sampled.read, preset.forNewWorld());
			diagnostic.set(HydrologySolver.solveDetailed(sampled, true).result.withCurrentStoredFormVersion());
			throw new CancellationException("The diagnostic solve completed");
		});
		assertInstanceOf(LandmassPreparation.Cancelled.class, preparation.compute(plan, work));
		var detailed = diagnostic.get();
		String hash = computed.storedFormHash().value();
		if (compareMarks) {
			var read = detailed.stored.header.read;
			assertTrue(read.waterfalls && read.tallFalls && read.glaciers);
			assertNotEquals(hash, detailed.contentHash);
			assertEquals(hash, ContentHash.of(RiverLine.withSoftWatersHeader(detailed.stored)));
		} else {
			assertEquals(hash, detailed.contentHash);
		}
		int relevels = (Integer) ((Map<?, ?>) detailed.statistics.get("13_lakeExits")).get("relevels");
		int dropped = (Integer) ((Map<?, ?>) detailed.statistics.get("14_lakeBeds")).get("droppedAtRelevel");
		var form = computed.coreResult().stored;
		for (var read : java.util.List.of(solved.read, form.header.read)) {
			assertEquals(preset.waterfallsEnabled(), read.waterfalls);
			assertEquals(preset.tallFallsEnabled(), read.tallFalls);
			assertEquals(preset.glaciersEnabled(), read.glaciers);
		}
		var previous = RiverLine.withOpenMouthsHeader(form);
		return new Solved(hash, ContentHash.of(previous), computed.lattice().spacing(),
			rainHigh - rainLow, rockHigh - rockLow, unowned, frozen, relevels, dropped);
	}
}
