package io.github.lazybear8372.zoltraak.verifier;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.JsonReports;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record VerifierReport(FlowRef flow, AgentRef verifier, Status status, Review review, Failure error) {
	private static final ObjectMapper JSON = new ObjectMapper()
		.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

	static VerifierReport collect(FlowRef flow, AgentRef verifier, int sliceCount, ReviewRequest request) {
		String response;
		try {
			response = request.run();
		} catch (IOException | RuntimeException failure) {
			return new VerifierReport(flow, verifier, Status.FAILED, null, new Failure(FailureType.REQUEST_FAILED,
				"Verifier request failed (" + failure.getClass().getSimpleName() + ")."));
		}
		try {
			return new VerifierReport(flow, verifier, Status.COMPLETED, parseReview(response, sliceCount), null);
		} catch (IOException failure) {
			return new VerifierReport(flow, verifier, Status.FAILED, null,
				new Failure(FailureType.INVALID_RESPONSE, failure.getMessage()));
		}
	}

	public Path writeBeside(Path slicesFile) throws IOException {
		String file = slicesFile.getFileName().toString();
		String suffix = JavaMethodSlices.JAVA_SLICES_SUFFIX;
		if (!file.equals(flow.file()) || !file.endsWith(suffix)) {
			throw new IllegalArgumentException("Expected the Java slices file referenced by the Verifier report.");
		}
		String prefix = file.substring(0, file.length() - suffix.length());
		Path output = slicesFile.resolveSibling(prefix + "verifier-" + flow.number() + ".json");
		JsonReports.write(output, this);
		return output;
	}

	private static Review parseReview(String response, int sliceCount) throws IOException {
		JsonNode root;
		try {
			root = response == null ? null : JSON.readTree(response);
		} catch (JsonProcessingException failure) {
			throw new IOException("Expected one JSON object for the Verifier review.", failure);
		}
		if (root == null || !root.isObject() || root.size() != 4) {
			throw new IOException("Expected exactly verdict, summary, evidence, and limitations.");
		}
		Verdict verdict;
		try {
			verdict = Verdict.valueOf(requiredText(root, "verdict"));
		} catch (IllegalArgumentException failure) {
			throw new IOException("Expected verdict SUPPORTED, NOT_SUPPORTED, or INSUFFICIENT_EVIDENCE.", failure);
		}
		String summary = requiredText(root, "summary");
		var evidence = new ArrayList<Evidence>();
		for (JsonNode item : requiredArray(root, "evidence")) {
			evidence.add(new Evidence(slicePosition(item, "evidence", sliceCount), requiredText(item, "finding")));
		}
		var limitations = new ArrayList<Limitation>();
		for (JsonNode item : requiredArray(root, "limitations")) {
			limitations.add(new Limitation(slicePosition(item, "limitations", sliceCount), requiredText(item, "reason")));
		}
		return new Review(verdict, summary, List.copyOf(evidence), List.copyOf(limitations));
	}

	private static JsonNode requiredArray(JsonNode node, String field) throws IOException {
		JsonNode value = node.path(field);
		if (!value.isArray()) {
			throw new IOException("Expected an array for " + field + ".");
		}
		return value;
	}

	private static String requiredText(JsonNode node, String field) throws IOException {
		String value = node.path(field).textValue();
		if (value == null || value.isBlank()) {
			throw new IOException("Expected non-empty text for " + field + ".");
		}
		return value;
	}

	private static int slicePosition(JsonNode item, String field, int sliceCount) throws IOException {
		JsonNode position = item.path("slicePosition");
		if (!item.isObject() || item.size() != 2 || !position.isIntegralNumber() || !position.canConvertToInt()
			|| position.intValue() < 1 || position.intValue() > sliceCount) {
			throw new IOException("Expected a " + field + " entry with two fields and a valid 1-based slicePosition.");
		}
		return position.intValue();
	}

	@FunctionalInterface
	interface ReviewRequest {
		String run() throws IOException;
	}

	public enum Status {
		COMPLETED, FAILED
	}

	public enum Verdict {
		SUPPORTED, NOT_SUPPORTED, INSUFFICIENT_EVIDENCE
	}

	public enum FailureType {
		REQUEST_FAILED, INVALID_RESPONSE
	}

	public record FlowRef(String file, int number) {
	}

	public record AgentRef(String id, String provider, String model) {
	}

	public record Review(Verdict verdict, String summary, List<Evidence> evidence, List<Limitation> limitations) {
	}

	public record Evidence(int slicePosition, String finding) {
	}

	public record Limitation(int slicePosition, String reason) {
	}

	public record Failure(FailureType type, String message) {
	}
}
