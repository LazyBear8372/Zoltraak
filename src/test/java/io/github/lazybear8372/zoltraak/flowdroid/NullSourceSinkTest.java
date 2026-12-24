package io.github.lazybear8372.zoltraak.flowdroid;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import soot.G;
import soot.Modifier;
import soot.RefType;
import soot.Scene;
import soot.SootClass;
import soot.SootMethod;
import soot.jimple.Jimple;
import soot.jimple.NullConstant;
import soot.jimple.Stmt;
import soot.jimple.infoflow.InfoflowManager;
import soot.jimple.infoflow.android.InfoflowAndroidConfiguration;
import soot.jimple.infoflow.android.source.AccessPathBasedSourceSinkManager;
import soot.jimple.infoflow.data.SootMethodAndClass;
import soot.jimple.infoflow.solver.cfg.IInfoflowCFG;
import soot.jimple.infoflow.sourcesSinks.definitions.AccessPathTuple;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition.CallType;

public final class NullSourceSinkTest {
	private NullSourceSinkTest() { }

	public static void main(String[] args) {
		G.reset();
		try {
			var object = new SootClass("java.lang.Object", Modifier.PUBLIC);
			Scene.v().addClass(object);
			var api = new SootClass("example.Api", Modifier.PUBLIC);
			api.setSuperclass(object);
			Scene.v().addClass(api);
			var type = RefType.v("java.lang.Object");
			var method = new SootMethod("transfer", List.of(type, type), type, Modifier.PUBLIC | Modifier.STATIC);
			api.addMethod(method);
			var config = new InfoflowAndroidConfiguration();
			var cfg = (IInfoflowCFG) Proxy.newProxyInstance(IInfoflowCFG.class.getClassLoader(),
				new Class<?>[] { IInfoflowCFG.class }, (proxy, member, values) -> switch (member.getName()) {
					case "getMethodOf" -> method;
					default -> throw new UnsupportedOperationException(member.getName());
				});
			var manager = new InfoflowManager(config, null, cfg);
			var variable = Jimple.v().newLocal("input", type);
			Stmt allNull = Jimple.v().newInvokeStmt(Jimple.v().newStaticInvokeExpr(method.makeRef(), NullConstant.v(), NullConstant.v()));
			Stmt mixed = Jimple.v().newInvokeStmt(Jimple.v().newStaticInvokeExpr(method.makeRef(), NullConstant.v(), variable));
			Stmt valid = Jimple.v().newInvokeStmt(Jimple.v().newStaticInvokeExpr(method.makeRef(), variable, variable));
			boolean runSource = args.length == 0 || args[0].equals("source");
			boolean runSink = args.length == 0 || args[0].equals("sink");
			if (runSource) {
				var definition = definition(method, AccessPathTuple.getBlankSourceTuple());
				var sources = sourceSinkManager(config, definition, true);
				check(sources.getSourceInfo(allNull, manager) == null, "A null-only call was accepted as a source.");
				var mixedInfo = sources.getSourceInfo(mixed, manager);
				check(mixedInfo != null && mixedInfo.getAccessPaths().size() == 1
					&& mixedInfo.getAccessPaths().iterator().next().getPlainValue() == variable,
					"The valid source argument was lost or a null access path survived.");
				check(sources.getSourceInfo(valid, manager) != null, "Another invocation of the same method was removed.");
				check(!definition.getParameters()[0].isEmpty(), "The shared source definition was mutated.");
				var result = Jimple.v().newLocal("result", type);
				var withReturn = new MethodSourceSinkDefinition(new SootMethodAndClass(method), null,
					definition.getParameters(), Set.of(AccessPathTuple.getBlankSourceTuple()), CallType.MethodCall);
				var returned = sourceSinkManager(config, withReturn, true).getSourceInfo(
					Jimple.v().newAssignStmt(result, allNull.getInvokeExpr()), manager);
				check(returned != null && returned.getAccessPaths().size() == 1
					&& returned.getAccessPaths().iterator().next().getPlainValue() == result,
					"A valid return source was lost because its arguments were null.");
			}
			if (runSink) {
				var definition = definition(method, AccessPathTuple.getBlankSinkTuple());
				var sinks = sourceSinkManager(config, definition, false);
				check(sinks.getSinkInfo(allNull, manager, null) == null, "A null-only call was accepted as a sink candidate.");
				check(sinks.getSinkInfo(mixed, manager, null) != null, "A valid sink candidate was removed.");
				var accessPath = manager.getAccessPathFactory().createAccessPath(variable, true);
				var sinkInfo = sinks.getSinkInfo(mixed, manager, accessPath);
				check(sinkInfo != null, "A valid sink argument was removed.");
				var filtered = (MethodSourceSinkDefinition) sinkInfo.getDefinitions().iterator().next();
				check((filtered.getParameters()[0] == null || filtered.getParameters()[0].isEmpty())
					&& !filtered.getParameters()[1].isEmpty(),
					"A null sink position survived when another position used the same access path tuple.");
				check(sinks.getSinkInfo(valid, manager, accessPath) != null && !definition.getParameters()[0].isEmpty(),
					"The shared sink definition was mutated.");
			}
		} finally {
			G.reset();
		}
		System.out.println("NullSourceSinkTest passed");
	}

	@SuppressWarnings("unchecked")
	private static MethodSourceSinkDefinition definition(SootMethod method, AccessPathTuple tuple) {
		Set<AccessPathTuple>[] parameters = (Set<AccessPathTuple>[]) new Set<?>[] { Set.of(tuple), Set.of(tuple) };
		return new MethodSourceSinkDefinition(new SootMethodAndClass(method), null, parameters, null, CallType.MethodCall);
	}

	private static AccessPathBasedSourceSinkManager sourceSinkManager(InfoflowAndroidConfiguration config,
			MethodSourceSinkDefinition definition, boolean source) {
		var result = new NullSafeSourceSinkManager(source ? List.of(definition) : List.of(),
			source ? List.of() : List.of(definition), Set.of(), config, null);
		result.initialize();
		return result;
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
