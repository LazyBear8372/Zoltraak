package io.github.lazybear8372.zoltraak.flowdroid;

import io.github.lazybear8372.zoltraak.JsonReports;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.Endpoint;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.PathStep;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.TaintFlow;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import soot.jimple.Stmt;
import soot.jimple.infoflow.AbstractInfoflow;
import soot.jimple.infoflow.InfoflowManager;
import soot.jimple.infoflow.InfoflowConfiguration.StaticFieldTrackingMode;
import soot.jimple.infoflow.InfoflowConfiguration.DataFlowDirection;
import soot.jimple.infoflow.InfoflowConfiguration.DataFlowSolver;
import soot.jimple.infoflow.InfoflowConfiguration.PathReconstructionMode;
import soot.jimple.infoflow.android.SetupApplication;
import soot.jimple.infoflow.android.SetupApplication.IInPlaceInfoflow;
import soot.jimple.infoflow.android.callbacks.AndroidCallbackDefinition;
import soot.jimple.infoflow.android.resources.LayoutFileParser;
import soot.jimple.infoflow.data.pathBuilders.BatchPathBuilder;
import soot.jimple.infoflow.data.pathBuilders.DefaultPathBuilderFactory;
import soot.jimple.infoflow.data.pathBuilders.IAbstractionPathBuilder;
import soot.jimple.infoflow.solver.executors.InterruptableExecutor;
import soot.jimple.infoflow.methodSummary.taintWrappers.SummaryTaintWrapper;
import soot.jimple.infoflow.results.AbstractResultSourceSinkInfo;
import soot.jimple.infoflow.results.DataFlowResult;
import soot.jimple.infoflow.results.InfoflowResults;
import soot.jimple.infoflow.solver.cfg.IInfoflowCFG;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinitionProvider;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;
import soot.jimple.infoflow.sourcesSinks.manager.ISourceSinkManager;

public final class FlowDroidAnalysis {
	private final Path androidJar;

	public FlowDroidAnalysis(Path androidJar) {
		this.androidJar = androidJar;
	}

	public TaintPaths analyze(Path apk, ISourceSinkDefinitionProvider definitions, Path sourceSinkXml, Path output,
			String vulnerabilityType) throws IOException {
		List<TaintFlow> flows = new ArrayList<>();
		InfoflowResults results;
		try {
			var application = new Application(androidJar, apk);
			application.setTaintWrapper(new SummaryTaintWrapper());
			var config = application.getConfig();
			config.setDataFlowDirection(DataFlowDirection.Forwards);
			config.getSolverConfiguration().setDataFlowSolver(DataFlowSolver.FineGrainedGC);
			config.getSourceSinkConfig().setEnableLifecycleSources(true);
			var pathConfig = config.getPathConfiguration();
			pathConfig.setPathReconstructionMode(PathReconstructionMode.Precise);
			pathConfig.setMaxPathLength(positiveProperty("zoltraak.flowdroid.maxPathLength", pathConfig.getMaxPathLength()));
			pathConfig.setMaxPathsPerAbstraction(positiveProperty("zoltraak.flowdroid.maxPathsPerAbstraction",
				pathConfig.getMaxPathsPerAbstraction()));
			pathConfig.setPathReconstructionBatchSize(positiveProperty("zoltraak.flowdroid.pathBatchSize",
				pathConfig.getPathReconstructionBatchSize()));
			config.setPathAgnosticResults(false);
			if (Boolean.getBoolean("zoltraak.flowdroid.lowMemory")) {
				config.setEnableExceptionTracking(false);
				config.setStaticFieldTrackingMode(StaticFieldTrackingMode.ContextFlowInsensitive);
				config.getAccessPathConfiguration().setAccessPathLength(1);
				config.getSolverConfiguration().setMaxJoinPointAbstractions(1);
				config.setPathAgnosticResults(true);
			}
			application.addResultsAvailableHandler((cfg, available) -> {
				if (available != null) {
					for (DataFlowResult flow : available.getResultSet()) {
						flows.add(toTaintFlow(cfg, flow));
					}
				}
			});
			results = application.runInfoflow(definitions);
		} catch (IOException | URISyntaxException | RuntimeException failure) {
			throw new IOException("FlowDroid failed for " + apk + " with " + sourceSinkXml + ": "
				+ failure.getMessage(), failure);
		}
		if (results == null) {
			throw new IOException("FlowDroid returned no analysis results for " + apk + " with " + sourceSinkXml + ".");
		}
		if (results.getExceptions() != null && !results.getExceptions().isEmpty()) {
			throw new IOException("FlowDroid reported analysis errors for " + apk + " with " + sourceSinkXml + ": "
				+ String.join(System.lineSeparator(), results.getExceptions()));
		}
		if (results.getTerminationState() != InfoflowResults.TERMINATION_SUCCESS) {
			throw new IOException("FlowDroid stopped before completing analysis for " + apk + " with " + sourceSinkXml
				+ " (termination state " + results.getTerminationState() + ").");
		}

		var taintPaths = new TaintPaths(apk.toString(), vulnerabilityType, sourceSinkXml.toString(), flows);
		JsonReports.write(output, taintPaths);
		return taintPaths;
	}

	static class Application extends SetupApplication {
		Application(Path androidJar, Path apk) {
			super(androidJar.toFile(), apk.toFile());
		}

		@Override
		protected ISourceSinkManager createSourceSinkManager(LayoutFileParser parser, Set<AndroidCallbackDefinition> callbacks) {
			var manager = new NullSafeSourceSinkManager(sourceSinkProvider.getSources(), sourceSinkProvider.getSinks(),
				callbacks, config, parser == null ? null : parser.getUserControlsByID());
			manager.setAppPackageName(manifest.getPackageName());
			manager.setResourcePackages(resources.getPackages());
			return manager;
		}

		@Override
		protected IInPlaceInfoflow createInfoflow() {
			var infoflow = super.createInfoflow();
			// FlowDroid otherwise logs internal failures and can return empty aggregated results.
			((AbstractInfoflow) infoflow).setThrowExceptions(true);
			infoflow.setPathBuilderFactory(new DefaultPathBuilderFactory(getConfig().getPathConfiguration()) {
				@Override
				public IAbstractionPathBuilder createPathBuilder(InfoflowManager manager, InterruptableExecutor executor) {
					var builder = super.createPathBuilder(manager, executor);
					if (builder instanceof BatchPathBuilder batch) {
						batch.setBatchSize(manager.getConfig().getPathConfiguration().getPathReconstructionBatchSize());
					}
					return builder;
				}
			});
			return infoflow;
		}
	}

	private static int positiveProperty(String name, int defaultValue) {
		String value = System.getProperty(name);
		if (value == null) {
			return defaultValue;
		}
		try {
			int number = Integer.parseInt(value);
			if (number > 0) {
				return number;
			}
		} catch (NumberFormatException ignored) {
			// Report a single error for malformed and non-positive values.
		}
		throw new IllegalArgumentException(name + " must be a positive integer: " + value);
	}

	private static TaintFlow toTaintFlow(IInfoflowCFG cfg, DataFlowResult flow) {
		Stmt[] reconstructed = flow.getSource().getPath();
		List<PathStep> path = reconstructed == null ? List.of() : Arrays.stream(reconstructed)
			.map(statement -> toStep(cfg, statement))
			.toList();
		return new TaintFlow(toEndpoint(cfg, flow.getSource()), toEndpoint(cfg, flow.getSink()), path);
	}

	private static Endpoint toEndpoint(IInfoflowCFG cfg, AbstractResultSourceSinkInfo endpoint) {
		Stmt statement = endpoint.getStmt();
		PathStep step = toStep(cfg, statement);
		String signature = step.methodSignature();
		if (endpoint.getDefinition() instanceof MethodSourceSinkDefinition definition && definition.getMethod() != null) {
			signature = definition.getMethod().getSignature();
		} else if (statement.containsInvokeExpr()) {
			signature = statement.getInvokeExpr().getMethodRef().getSignature();
		}
		return new Endpoint(signature, step);
	}

	private static PathStep toStep(IInfoflowCFG cfg, Stmt statement) {
		var method = cfg == null ? null : cfg.getMethodOf(statement);
		return new PathStep(method == null ? null : method.getSignature(), statement.toString());
	}
}
