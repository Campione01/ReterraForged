package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * The core's SolveControl.violation throws by default, and so does SolveControl.NONE: a finishing stage that could not keep its
 * guarantee would fail the solve. Every control in the mod overrides it, and the mod never passes NONE.
 */
class SolveControlViolationGuardTest {
	private static final Set<String> CONTROL_TYPES = Set.of("SolveControl", "LiveSolveControl");
	private static final Path FROZEN = Path.of("raccoonman/reterraforged/world/worldgen/hydrology/v2");

	@Test
	void everyControlOfTheModOverridesViolation() throws Exception {
		Path source = Path.of("src/main/java");
		List<Path> sources;
		try (var paths = Files.walk(source)) {
			sources = paths.filter(path -> path.toString().endsWith(".java") && !source.relativize(path).startsWith(FROZEN)).toList();
		}
		assertTrue(sources.size() > 100, "run with the common project as working directory");
		Set<String> controls = new TreeSet<>(), missing = new TreeSet<>(), none = new TreeSet<>();
		var compiler = ToolProvider.getSystemJavaCompiler();
		try (var files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
			var parser = (JavacTask) compiler.getTask(null, files, null, List.of("-proc:none"), null, files.getJavaFileObjectsFromPaths(sources));
			var positions = Trees.instance(parser).getSourcePositions();
			for (CompilationUnitTree unit : parser.parse()) {
				String file = Path.of(unit.getSourceFile().toUri()).getFileName().toString();
				new TreeScanner<Void, Void>() {
					private final List<String> names = new ArrayList<>();

					@Override
					public Void visitClass(ClassTree type, Void unused) {
						names.add(type.getSimpleName().toString());
						try {
							List<Tree> supers = new ArrayList<>(type.getImplementsClause());
							if (type.getExtendsClause() != null) supers.add(type.getExtendsClause());
							if (supers.stream().anyMatch(SolveControlViolationGuardTest::isControl)) check(type, String.join(".", names));
							return super.visitClass(type, unused);
						} finally {
							names.removeLast();
						}
					}

					@Override
					public Void visitNewClass(NewClassTree created, Void unused) {
						if (created.getClassBody() != null && isControl(created.getIdentifier())) {
							long line = unit.getLineMap().getLineNumber(positions.getStartPosition(unit, created));
							check(created.getClassBody(), file + ":" + line + " anonymous " + created.getIdentifier());
						}
						return super.visitNewClass(created, unused);
					}

					@Override
					public Void visitMemberSelect(MemberSelectTree select, Void unused) {
						if (select.getIdentifier().contentEquals("NONE") && isControl(select.getExpression())) {
							none.add(file + ":" + unit.getLineMap().getLineNumber(positions.getStartPosition(unit, select)) + " " + select);
						}
						return super.visitMemberSelect(select, unused);
					}

					private void check(ClassTree body, String name) {
						controls.add(name);
						boolean overrides = body.getMembers().stream().anyMatch(member -> member instanceof MethodTree method
							&& method.getName().contentEquals("violation") && method.getParameters().size() == 1
							&& Set.of("String", "java.lang.String").contains(method.getParameters().getFirst().getType().toString())
							&& !method.getModifiers().getFlags().contains(Modifier.STATIC) && method.getBody() != null);
						if (!overrides) missing.add(name);
					}
				}.scan(unit, null);
			}
		}
		assertTrue(controls.containsAll(Set.of("SolveControlAdapter", "SolveControlAdapter.Controlled")), "controls found: " + controls);
		assertEquals(Set.of(), missing, "controls that keep the throwing default of violation");
		assertEquals(Set.of(), none, "the mod passes the throwing SolveControl.NONE");
	}

	@Test
	void theCompiledControlsDeclareViolation() throws Exception {
		for (Class<?> type : List.of(SolveControlAdapter.class, SolveControlAdapter.Controlled.class)) {
			assertEquals(type, type.getMethod("violation", String.class).getDeclaringClass(), type.getName());
		}
		assertThrows(IllegalStateException.class, () -> SolveControl.NONE.violation("the core's default"));
	}

	@Test
	void aClearedStageIsReportedOncePerStage() {
		Map<String, Object> cleared = Map.of("13_sediment", Map.of("beltRestoration", Map.of("outletLiftCleared", true, "outletRounds", 65)),
			"18_terraceDrainage", Map.of("treadsCleared", true, "rounds", 4));
		var messages = ClearedStageWarnings.of(cleared, "2d1c722a30208c0bbecf22bb987410f8");
		assertEquals(2, messages.size(), messages.toString());
		assertTrue(messages.get(0).contains("belt restoration") && messages.get(0).contains("after 65 measures"), messages.get(0));
		assertTrue(messages.get(1).contains("terrace attenuation") && messages.get(1).contains("after 4 measures"), messages.get(1));
		Map<String, Object> kept = Map.of("13_sediment", Map.of("beltRestoration", Map.of("outletLiftCleared", false, "outletRounds", 3)),
			"18_terraceDrainage", Map.of("treadsCleared", false, "rounds", 2));
		assertEquals(List.of(), ClearedStageWarnings.of(kept, "x"));
		assertEquals(List.of(), ClearedStageWarnings.of(Map.of("statistics", "not requested"), "x"));
	}

	@Test
	void releasedOutletColumnsAreReportedOnceAtInfo() {
		Map<String, Object> released = Map.of("13_sediment", Map.of("beltRestoration", Map.of("outletsReleased", 17, "outletLiftCleared", false)));
		Map<String, Object> none = Map.of("13_sediment", Map.of("beltRestoration", Map.of("outletsReleased", 0)));
		assertEquals("17 outlet columns released on landmass 2d1c722a30208c0bbecf22bb987410f8",
			ReleasedOutlets.of(released, "2d1c722a30208c0bbecf22bb987410f8"));
		assertEquals("1 outlet column released on landmass x",
			ReleasedOutlets.of(Map.of("13_sediment", Map.of("beltRestoration", Map.of("outletsReleased", 1))), "x"));
		assertNull(ReleasedOutlets.of(none, "x"));
		assertNull(ReleasedOutlets.of(Map.of("statistics", "not requested"), "x"));
		var logger = (org.apache.logging.log4j.core.Logger) LogManager.getLogger("ReTerraForged");
		List<String> lines = new ArrayList<>();
		var appender = new AbstractAppender("ReleasedOutletsCapture", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				lines.add(event.getLevel() + " " + event.getMessage().getFormattedMessage());
			}
		};
		appender.start();
		Level level = logger.getLevel();
		logger.addAppender(appender);
		logger.setLevel(Level.ALL);
		try {
			ReleasedOutlets.log(released, "2d1c722a30208c0bbecf22bb987410f8");
			ReleasedOutlets.log(none, "x");
		} finally {
			logger.removeAppender(appender);
			logger.setLevel(level);
			appender.stop();
		}
		assertEquals(List.of("INFO REALISTIC hydrology: 17 outlet columns released on landmass 2d1c722a30208c0bbecf22bb987410f8"), lines);
	}

	@Test
	void largestOutletRaiseIsReportedOnlyWhenPositive() {
		Map<String, Object> raised = Map.of("13_sediment", Map.of("beltRestoration",
			Map.of("outletsReleased", 17, "outletLargestRaise", 0.216)));
		Map<String, Object> zero = Map.of("13_sediment", Map.of("beltRestoration",
			Map.of("outletsReleased", 17, "outletLargestRaise", 0.0)));
		Map<String, Object> absent = Map.of("13_sediment", Map.of("beltRestoration", Map.of("outletsReleased", 17)));
		Map<String, Object> noRelease = Map.of("13_sediment", Map.of("beltRestoration",
			Map.of("outletsReleased", 0, "outletLargestRaise", 0.216)));
		assertEquals("17 outlet columns released on landmass x, largest raise left 0.22 blocks", ReleasedOutlets.of(raised, "x"));
		assertEquals("17 outlet columns released on landmass x", ReleasedOutlets.of(zero, "x"));
		assertEquals("17 outlet columns released on landmass x", ReleasedOutlets.of(absent, "x"));
		assertNull(ReleasedOutlets.of(noRelease, "x"));
	}

	@Test
	void bothPreparationPathsReportEverySolve() throws Exception {
		Path preparation = Path.of("src/main/java/raccoonman/reterraforged/world/worldgen/hydrology/preparation");
		for (String file : List.of("FluvialPreparationService.java", "LandmassPreparation.java")) {
			String source = Files.readString(preparation.resolve(file));
			int finished = source.indexOf("finishSolve();");
			assertTrue(finished > 0 && finished == source.lastIndexOf("finishSolve();"), file + ": one finishSolve call");
			for (String report : List.of("ClearedStageWarnings.log(solved.statistics, ", "ReleasedOutlets.log(solved.statistics, ")) {
				int at = source.indexOf(report);
				assertTrue(at > finished && at == source.lastIndexOf(report), file + " reports each solve once, after it finished: " + report);
			}
		}
	}

	private static boolean isControl(Tree type) {
		String name = type.toString();
		int generic = name.indexOf('<');
		if (generic >= 0) name = name.substring(0, generic);
		return CONTROL_TYPES.contains(name.substring(name.lastIndexOf('.') + 1));
	}
}
