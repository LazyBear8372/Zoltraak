package io.github.lazybear8372.zoltraak;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress;
import io.github.lazybear8372.zoltraak.flowdroid.InternalFailureFixture;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class AnalysisErrorsTest {
	private static final ObjectMapper JSON = new ObjectMapper();

	private AnalysisErrorsTest() { }

	public static void main(String[] args) throws Exception {
		Path directory = Files.createTempDirectory("analysis-errors-");
		try {
			identifierDetails(directory.resolve("details"));
			classificationFailure(directory.resolve("classification"));
			externalXmlFailure(directory.resolve("xml"));
			flowDroidFailure(directory.resolve("flowdroid"));
			internalFlowDroidFailure(directory.resolve("internal-flowdroid"));
			loggingFailurePreservesCause(directory.resolve("unwritable"));
		} finally {
			try (var paths = Files.walk(directory)) {
				for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
			}
		}
		System.out.println("AnalysisErrorsTest passed");
	}

	private static void identifierDetails(Path output) throws Exception {
		var http = new RequestException(403, "access denied", Map.of("provider", "test"));
		Path saved = ApkPipeline.saveIdentifierError(output, 2, "test-model",
			new SourceSinkIdentifier.BatchFailure(3, null, http));
		var report = JSON.readTree(saved.toFile());
		check(report.path("batch").asInt() == 3 && report.path("error").path("httpStatus").asInt() == 403
			&& report.path("error").path("details").path("provider").asText().equals("test")
			&& report.path("stackTrace").asText().contains("access denied"), "HTTP diagnostics were lost.");
		saved = ApkPipeline.saveIdentifierError(output, 2, "test-model",
			new SourceSinkIdentifier.BatchFailure(4, "{broken", new IllegalArgumentException("bad JSON")));
		report = JSON.readTree(saved.toFile());
		check(report.path("error").path("rawResponse").asText().equals("{broken")
			&& report.path("error").path("type").asText().equals("INVALID_RESPONSE")
			&& report.path("stackTrace").asText().contains("Caused by: java.lang.IllegalArgumentException: bad JSON"),
			"Invalid response diagnostics were lost.");
	}

	private static PipelineProgress progress(Path output, List<String> identifiers) throws Exception {
		Files.createDirectories(output);
		var progress = new PipelineProgress(List.of(Path.of("missing.apk")));
		progress.setArtifactRoot(output);
		progress.startApk(0, identifiers, List.of(), List.of());
		return progress;
	}

	private static void classificationFailure(Path output) throws Exception {
		var progress = progress(output, List.of("test-model"));
		var candidates = new ApkCandidates(List.of(new ApkCandidates.ExternalCall(
			new ApkCandidates.MethodSignature("Ldemo/Api;", "read", "()Ljava/lang/String;"), true)), List.of());
		var identifier = new SourceSinkIdentifier("test", "", "test-model", "default", null);
		try {
			new ApkPipeline(List.of(), List.of(), AndroidDevices.disabled(), progress).run(
				Path.of("missing.apk"), output, Path.of("missing.jar"), candidates, List.of(identifier), null);
			throw new AssertionError("Classification unexpectedly succeeded.");
		} catch (SourceSinkIdentifier.BatchFailure expected) {
			var report = JSON.readTree(output.resolve("identifier-1.error.json").toFile());
			check(report.path("batch").asInt() == 1 && report.path("stackTrace").asText().contains("NullPointerException")
				&& hasArtifact(progress, "identifier-1.error.json"), "Classification error log was not registered.");
			var lookupLog = output.resolve("identifier-1.batch-1.lookups.jsonl");
			var entries = Files.readAllLines(lookupLog);
			check(entries.size() == 2 && JSON.readTree(entries.getLast()).path("event").asText().equals("batch_failed")
				&& hasArtifact(progress, lookupLog.getFileName().toString()), "Failed batch lookup log was not registered.");
		}
	}

	private static void externalXmlFailure(Path output) throws Exception {
		var progress = progress(output, List.of());
		try {
			new ApkPipeline(List.of(), List.of(), AndroidDevices.disabled(), progress).run(Path.of("missing.apk"), output,
				Path.of("missing.jar"), null, List.of(), output.resolve("missing.xml"));
			throw new AssertionError("Missing XML unexpectedly succeeded.");
		} catch (IOException expected) {
			check(Files.exists(output.resolve("identifier-1.error.json")) && hasArtifact(progress, "identifier-1.error.json"),
				"External XML error log was not registered.");
		}
	}

	private static void flowDroidFailure(Path output) throws Exception {
		var progress = progress(output, List.of());
		Path xml = output.resolve("input.xml");
		Files.writeString(xml, "<sinkSources><category id=\"NO_CATEGORY\"><method signature=\"&lt;demo.Api: java.lang.String read()&gt;\">"
			+ "<return><accessPath isSource=\"true\" isSink=\"false\"/></return></method></category></sinkSources>");
		try {
			new ApkPipeline(List.of(), List.of(), AndroidDevices.disabled(), progress).run(Path.of("missing.apk"), output,
				Path.of("missing.jar"), null, List.of(), xml);
			throw new AssertionError("Missing APK unexpectedly succeeded.");
		} catch (IOException expected) {
			var report = JSON.readTree(output.resolve("identifier-1.flowdroid.error.json").toFile());
			check(report.path("stage").asText().equals("flowdroid") && report.path("apk").asText().equals("missing.apk")
				&& report.path("sourceSinkXml").asText().endsWith("identifier-1.xml")
				&& report.path("stackTrace").asText().contains(expected.getMessage()) && hasArtifact(progress, "identifier-1.flowdroid.error.json"),
				"FlowDroid diagnostics were lost.");
		}
	}

	private static void internalFlowDroidFailure(Path output) throws Exception {
		var failure = InternalFailureFixture.propagatedFailure();
		Path saved = ApkPipeline.saveFlowDroidError(Path.of("test.apk"), output.resolve("identifier-1.xml"),
			new IOException("FlowDroid failed", failure));
		var report = JSON.readTree(saved.toFile());
		check(report.path("stackTrace").asText().contains("Internal analysis failed")
			&& report.path("stackTrace").asText().contains("Caused by: java.lang.NullPointerException: Access path is null"),
			"Internally handled FlowDroid failure was not preserved in the error JSON.");
	}

	private static void loggingFailurePreservesCause(Path output) throws Exception {
		Files.writeString(output, "not a directory");
		var progress = progress(output.getParent(), List.of());
		try {
			new ApkPipeline(List.of(), List.of(), AndroidDevices.disabled(), progress).run(Path.of("missing.apk"), output,
				Path.of("missing.jar"), null, List.of(), Path.of("missing.xml"));
			throw new AssertionError("Invalid output unexpectedly succeeded.");
		} catch (IOException expected) {
			check(expected.getSuppressed().length == 1, "Logging failure replaced the original failure.");
		}
	}

	private static boolean hasArtifact(PipelineProgress progress, String filename) throws Exception {
		var artifacts = PipelineProgress.class.getDeclaredField("artifacts");
		artifacts.setAccessible(true);
		return artifacts.get(progress).toString().contains(filename);
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
