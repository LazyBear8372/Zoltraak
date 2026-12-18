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
import soot.jimple.Stmt;
import soot.jimple.infoflow.InfoflowConfiguration.DataFlowDirection;
import soot.jimple.infoflow.InfoflowConfiguration.PathReconstructionMode;
import soot.jimple.infoflow.android.SetupApplication;
import soot.jimple.infoflow.methodSummary.taintWrappers.SummaryTaintWrapper;
import soot.jimple.infoflow.results.AbstractResultSourceSinkInfo;
import soot.jimple.infoflow.results.DataFlowResult;
import soot.jimple.infoflow.results.InfoflowResults;
import soot.jimple.infoflow.solver.cfg.IInfoflowCFG;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinitionProvider;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;

public final class FlowDroidAnalysis {
	private final Path androidJar;
	private final PendingIntentFlags pendingIntentFlags;

	public FlowDroidAnalysis(Path androidJar) throws IOException {
		this.androidJar = androidJar;
		pendingIntentFlags = new PendingIntentFlags(androidJar);
	}

	public TaintPaths analyze(Path apk, ISourceSinkDefinitionProvider definitions, Path sourceSinkXml, Path output,
			String vulnerabilityType) throws IOException {
		List<TaintFlow> flows = new ArrayList<>();
		InfoflowResults results;
		try {
			var application = new SetupApplication(androidJar.toFile(), apk.toFile());
			application.setTaintWrapper(new SummaryTaintWrapper());
			var config = application.getConfig();
			config.setDataFlowDirection(DataFlowDirection.Forwards);
			config.getSourceSinkConfig().setEnableLifecycleSources(true);
			config.getPathConfiguration().setPathReconstructionMode(PathReconstructionMode.Precise);
			config.setPathAgnosticResults(false);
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
				+ results.getExceptions().getFirst());
		}
		if (results.getTerminationState() != InfoflowResults.TERMINATION_SUCCESS) {
			throw new IOException("FlowDroid stopped before completing analysis for " + apk + " with " + sourceSinkXml
				+ " (termination state " + results.getTerminationState() + ").");
		}

		var taintPaths = new TaintPaths(apk.toString(), vulnerabilityType, sourceSinkXml.toString(), flows);
		JsonReports.write(output, taintPaths);
		return taintPaths;
	}

	private TaintFlow toTaintFlow(IInfoflowCFG cfg, DataFlowResult flow) {
		Stmt[] reconstructed = flow.getSource().getPath();
		List<PathStep> path = reconstructed == null ? List.of() : Arrays.stream(reconstructed)
			.map(statement -> toStep(cfg, statement))
			.toList();
		return new TaintFlow(toEndpoint(cfg, flow.getSource()), toEndpoint(cfg, flow.getSink()), path);
	}

	private Endpoint toEndpoint(IInfoflowCFG cfg, AbstractResultSourceSinkInfo endpoint) {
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

	private PathStep toStep(IInfoflowCFG cfg, Stmt statement) {
		var method = cfg == null ? null : cfg.getMethodOf(statement);
		return new PathStep(method == null ? null : method.getSignature(), statement.toString(), pendingIntentFlags.resolve(statement));
	}
}
