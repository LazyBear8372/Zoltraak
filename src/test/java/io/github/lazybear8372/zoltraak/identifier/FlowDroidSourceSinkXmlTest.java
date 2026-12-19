package io.github.lazybear8372.zoltraak.identifier;

import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.MethodSignature;
import io.github.lazybear8372.zoltraak.identifier.IdentifierPrompt.Candidate;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier.BatchResponse;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;

public final class FlowDroidSourceSinkXmlTest {
	private static final Candidate CALLBACK = new Candidate(22, "callback",
		new MethodSignature("Ldemo/App;", "onEvent", "(Ljava/lang/String;)V"), List.of(), true);
	private static final String PARAMETER_SOURCE = "{\"role\":\"source\",\"target\":\"parameter\",\"parameterIndex\":0}";
	private static final String PARAMETER_SINK = "{\"role\":\"sink\",\"target\":\"parameter\",\"parameterIndex\":0}";

	private FlowDroidSourceSinkXmlTest() {
	}

	public static void main(String[] args) throws Exception {
		Path directory = Files.createTempDirectory("identifier-callback-sinks-");
		Path mixedOutput = directory.resolve("mixed.xml");
		Path emptyOutput = directory.resolve("empty.xml");
		try {
			preservesValidPositions(mixedOutput);
			String invalid = "{broken";
			try {
				FlowDroidSourceSinkXml.export(emptyOutput, List.of(new BatchResponse(
					new IdentifierPrompt("test", "", List.of(CALLBACK)), invalid)));
				throw new AssertionError("Invalid JSON was accepted.");
			} catch (SourceSinkIdentifier.BatchFailure failure) {
				check(failure.batch() == 1 && invalid.equals(failure.rawResponse())
					&& failure.getMessage().contains("line 1"), "Missing batch diagnostics.");
			}
			check(FlowDroidSourceSinkXml.export(emptyOutput, List.of(response(CALLBACK, PARAMETER_SINK))).isEmpty()
				&& Files.notExists(emptyOutput), "An ignored callback sink produced an empty XML definition.");
		} finally {
			Files.deleteIfExists(mixedOutput);
			Files.deleteIfExists(emptyOutput);
			Files.deleteIfExists(directory);
		}
		System.out.println("FlowDroidSourceSinkXmlTest passed");
	}

	private static void preservesValidPositions(Path output) throws Exception {
		var unclassified = new Candidate(1, "methodCall", new MethodSignature("Ldemo/Api;", "read", "()V"), List.of(), true);
		var methodCall = new Candidate(43, "methodCall",
			new MethodSignature("Ldemo/Api;", "use", "(Ljava/lang/String;)V"), List.of(), true);
		var batches = List.of(response(unclassified, ""), response(CALLBACK, PARAMETER_SINK + "," + PARAMETER_SOURCE),
			response(methodCall, PARAMETER_SINK));
		var log = new ByteArrayOutputStream();
		var originalError = System.err;
		try (var capturedError = new PrintStream(log, true, StandardCharsets.UTF_8)) {
			System.setErr(capturedError);
			var definitions = FlowDroidSourceSinkXml.export(output, batches).orElseThrow();
			var sources = definitions.getSources();
			check(sources.size() == 1 && sources.iterator().next() instanceof MethodSourceSinkDefinition source
				&& source.getMethod().getSignature().equals("<demo.App: void onEvent(java.lang.String)>"),
				"The callback's valid source was lost.");
			var sinks = definitions.getSinks();
			check(sinks.size() == 1 && sinks.iterator().next() instanceof MethodSourceSinkDefinition sink
				&& sink.getMethod().getSignature().equals("<demo.Api: void use(java.lang.String)>"),
				"The callback sink was exported or the later API sink was lost.");
		} finally {
			System.setErr(originalError);
		}
		String message = log.toString(StandardCharsets.UTF_8);
		check(message.contains("batch 2") && message.contains("candidate 22"),
			"The skipped position log did not identify the batch and candidate.");
	}

	private static BatchResponse response(Candidate candidate, String positions) {
		return new BatchResponse(new IdentifierPrompt("Test classification", "", List.of(candidate)),
			"{\"results\":[{\"candidateId\":%d,\"positions\":[%s]}]}".formatted(candidate.candidateId(), positions));
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
