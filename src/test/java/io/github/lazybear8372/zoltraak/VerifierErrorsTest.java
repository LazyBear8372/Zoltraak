package io.github.lazybear8372.zoltraak;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport;
import java.nio.file.Files;
import java.util.List;

public final class VerifierErrorsTest {
	private VerifierErrorsTest() { }

	public static void main(String[] args) throws Exception {
		var directory = Files.createTempDirectory("verifier-errors-");
		var slices = directory.resolve("identifier-1.java-slices.json");
		var failure = new VerifierReport.Failure(VerifierReport.FailureType.INVALID_RESPONSE, "bad JSON", "$", "{broken");
		var report = new VerifierReport(new VerifierReport.FlowRef(slices.getFileName().toString(), 1),
			new VerifierReport.AgentRef("verifier-1", "test", "model"), VerifierReport.Status.FAILED, null, failure);
		var paths = ApkPipeline.writeVerifierErrors(slices, 1, "verifier-1 (test/model)", List.of(report, report));
		try {
			var mapper = new ObjectMapper();
			if (paths.size() != 2 || !paths.get(0).getFileName().toString().equals("identifier-1.verifier-1.error.json")
				|| !paths.get(1).getFileName().toString().equals("identifier-1.verifier-1.revision-1.error.json")
				|| !"{broken".equals(mapper.readTree(paths.get(1).toFile()).path("error").path("rawResponse").asText())) {
				throw new AssertionError("Verifier error details or revision identifier were lost.");
			}
		} finally {
			for (var path : paths) Files.deleteIfExists(path);
			Files.deleteIfExists(directory);
		}
	}
}
