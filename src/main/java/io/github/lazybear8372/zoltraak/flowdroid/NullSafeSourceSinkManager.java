package io.github.lazybear8372.zoltraak.flowdroid;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import soot.jimple.NullConstant;
import soot.jimple.Stmt;
import soot.jimple.infoflow.InfoflowManager;
import soot.jimple.infoflow.android.InfoflowAndroidConfiguration;
import soot.jimple.infoflow.android.callbacks.AndroidCallbackDefinition;
import soot.jimple.infoflow.android.resources.controls.AndroidLayoutControl;
import soot.jimple.infoflow.android.source.AccessPathBasedSourceSinkManager;
import soot.jimple.infoflow.data.AccessPath;
import soot.jimple.infoflow.sourcesSinks.definitions.AccessPathTuple;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinition;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition.CallType;
import heros.solver.Pair;

final class NullSafeSourceSinkManager extends AccessPathBasedSourceSinkManager {
	NullSafeSourceSinkManager(Collection<? extends ISourceSinkDefinition> sources,
			Collection<? extends ISourceSinkDefinition> sinks, Set<AndroidCallbackDefinition> callbacks,
			InfoflowAndroidConfiguration config, Map<Integer, AndroidLayoutControl> controls) {
		super(sources, sinks, callbacks, config, controls);
	}

	@Override
	protected Collection<Pair<AccessPath, ISourceSinkDefinition>> createSourceInfoPairs(Stmt statement,
			InfoflowManager manager, Collection<ISourceSinkDefinition> definitions) {
		return super.createSourceInfoPairs(statement, manager, withoutNullArguments(statement, definitions));
	}

	@Override
	protected Collection<ISourceSinkDefinition> getSinkDefinitions(Stmt statement, InfoflowManager manager, AccessPath path) {
		return withoutNullArguments(statement, super.getSinkDefinitions(statement, manager, path));
	}

	private static Collection<ISourceSinkDefinition> withoutNullArguments(Stmt statement,
			Collection<ISourceSinkDefinition> definitions) {
		if (!statement.containsInvokeExpr() || definitions.isEmpty()) return definitions;
		var result = new ArrayList<ISourceSinkDefinition>(definitions.size());
		for (var definition : definitions) {
			if (!(definition instanceof MethodSourceSinkDefinition method) || method.getCallType() != CallType.MethodCall
					|| method.getParameters() == null) {
				result.add(definition);
				continue;
			}
			Set<AccessPathTuple>[] parameters = method.getParameters();
			boolean changed = false;
			for (int index = 0; index < Math.min(parameters.length, statement.getInvokeExpr().getArgCount()); index++) {
				if (statement.getInvokeExpr().getArg(index) instanceof NullConstant
						&& parameters[index] != null && !parameters[index].isEmpty()) {
					if (!changed) parameters = parameters.clone();
					parameters[index] = Set.of();
					changed = true;
				}
			}
			if (!changed) {
				result.add(definition);
				continue;
			}
			// Definitions are shared across call sites. Only this invocation gets a filtered copy.
			var filtered = new MethodSourceSinkDefinition(method.getMethod(), method.getBaseObjects(), parameters,
				method.getReturnValues(), method.getCallType(), method.getCategory());
			filtered.setConditions(method.getConditions());
			// An empty definition would trigger FlowDroid's conservative fallback and taint the base/return value.
			if (!filtered.isEmpty()) result.add(filtered);
		}
		return result;
	}
}
