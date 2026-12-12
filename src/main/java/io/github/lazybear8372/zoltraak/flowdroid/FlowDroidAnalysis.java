package io.github.lazybear8372.zoltraak.flowdroid;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;

public final class FlowDroidAnalysis {
	private static final ObjectMapper JSON = new ObjectMapper();
	private final Path androidJar;

	public FlowDroidAnalysis(Path androidJar) {
		this.androidJar = androidJar;
	}

	public int analyze(Path apk, Path sourceSinkXml, String vulnerabilityType, Path output) throws IOException {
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
			results = application.runInfoflow(sourceSinkXml.toFile());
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

		var report = new Report(apk.toString(), vulnerabilityType, sourceSinkXml.toString(), List.copyOf(flows));
		writeReport(output, report);
		return flows.size();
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

	private static void writeReport(Path output, Report report) throws IOException {
		Path temporary = Files.createTempFile(output.toAbsolutePath().getParent(), ".taint-paths-", ".tmp");
		try {
			JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), report);
			Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private record Report(String apk, String vulnerabilityType, String sourceSinkXml, List<TaintFlow> flows) {
	}

	private record TaintFlow(Endpoint source, Endpoint sink, List<PathStep> path) {
	}

	private record Endpoint(String methodSignature, PathStep statement) {
	}

	private record PathStep(String methodSignature, String jimple) {
	}
}
