package io.github.lazybear8372.zoltraak.verifier;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;

public final class VerifierReportStorageTest {
	private VerifierReportStorageTest() { }

	public static void main(String[] args) throws Exception {
		var directory = Files.createTempDirectory("verifier-storage-");
		var slices = directory.resolve("identifier-1.java-slices.json");
		var failure = new VerifierReport.Failure(VerifierReport.FailureType.INVALID_RESPONSE,
			"JSON parsing failed", "$.summary", "invalid raw response");
		var report = new VerifierReport(new VerifierReport.FlowRef(slices.getFileName().toString(), 2),
			new VerifierReport.AgentRef("verifier-1", "test", "model"), VerifierReport.Status.FAILED, null, failure);
		var output = report.writeBeside(slices);
		try {
			var json = new ObjectMapper().readTree(output.toFile());
			if (!"FAILED".equals(json.path("status").asText())
				|| !"INVALID_RESPONSE".equals(json.path("error").path("type").asText())
				|| json.path("error").size() != 1 || !"invalid raw response".equals(report.error().rawResponse())) {
				throw new AssertionError("Verifier summary leaked or lost failure information: " + json);
			}
		} finally {
			Files.deleteIfExists(output);
			Files.deleteIfExists(directory);
		}
	}
}
