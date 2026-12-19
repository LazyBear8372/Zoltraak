package io.github.lazybear8372.zoltraak.verifier;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.lazybear8372.zoltraak.JsonReports;
import io.github.lazybear8372.zoltraak.RequestException.Kind;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewJson;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record VerifierReport(FlowRef flow, AgentRef verifier, Status status, Review review, Failure error) {
	private static final Set<String> REVIEW_FIELDS = Set.of("verdict", "summary", "evidence", "limitations");
	private static final Set<String> EVIDENCE_FIELDS = Set.of("slicePosition", "finding");
	private static final Set<String> LIMITATION_FIELDS = Set.of("slicePosition", "reason");

	static VerifierReport collect(FlowRef flow, AgentRef verifier, int sliceCount, ReviewRequest request) {
		return collect(flow, verifier, sliceCount, request, null);
	}

	static VerifierReport collect(FlowRef flow, AgentRef verifier, int sliceCount, ReviewRequest request, ReviewRequest retry) {
		String response;
		try {
			response = request.run();
		} catch (IOException | RuntimeException failure) {
			return new VerifierReport(flow, verifier, Status.FAILED, null, RequestFailureDiagnostics.describe(failure));
		}
		for (int attempt = 0;; attempt++) {
			try {
				return new VerifierReport(flow, verifier, Status.COMPLETED, parseReview(response, sliceCount), null);
			} catch (InvalidReview failure) {
				if (retry == null || attempt == io.github.lazybear8372.zoltraak.agentcommon.JsonFormatRetry.MAX_RETRIES) {
					return new VerifierReport(flow, verifier, Status.FAILED, null,
						new Failure(FailureType.INVALID_RESPONSE, failure.getMessage(), failure.field, response));
				}
				try {
					response = retry.run();
				} catch (IOException | RuntimeException requestFailure) {
					return new VerifierReport(flow, verifier, Status.FAILED, null, RequestFailureDiagnostics.describe(requestFailure));
				}
			}
		}
	}

	public Context context() {
		return new Context(flow, verifier, status, review, error == null ? null : error.type());
	}

	public Path writeBeside(Path slicesFile) throws IOException {
		String file = slicesFile.getFileName().toString();
		String suffix = JavaMethodSlices.JAVA_SLICES_SUFFIX;
		if (!file.equals(flow.file()) || !file.endsWith(suffix)) {
			throw new IllegalArgumentException("Expected the Java slices file referenced by the Verifier report.");
		}
		String prefix = file.substring(0, file.length() - suffix.length());
		Path output = slicesFile.resolveSibling(prefix + "verifier-" + flow.number() + ".json");
		JsonReports.write(output, new StoredReport(flow, verifier, status, review,
			error == null ? null : new FailureSummary(error.type())));
		return output;
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	private record StoredReport(FlowRef flow, AgentRef verifier, Status status, Review review, FailureSummary error) {
	}

	private record FailureSummary(FailureType type) {
	}

	private static Review parseReview(String response, int sliceCount) throws InvalidReview {
		if (response == null || response.isBlank()) {
			throw new InvalidReview("$", "Expected a JSON object. The response text was empty.");
		}
		JsonNode root;
		try {
			root = ReviewJson.read(response);
		} catch (JsonProcessingException failure) {
			var location = failure.getLocation();
			String position = location == null || location.getLineNr() < 1 ? ""
				: " at line " + location.getLineNr() + ", column " + location.getColumnNr();
			throw new InvalidReview("$", "JSON parsing failed" + position + ". " + failure.getOriginalMessage());
		}
		requireObject(root, "$", REVIEW_FIELDS);
		String verdictText = requiredText(root, "verdict", "$");
		Verdict verdict;
		try {
			verdict = Verdict.valueOf(verdictText);
		} catch (IllegalArgumentException failure) {
			throw new InvalidReview("$.verdict", "Expected SUPPORTED, NOT_SUPPORTED, or INSUFFICIENT_EVIDENCE.");
		}
		String summary = requiredText(root, "summary", "$");
		var evidence = new ArrayList<Evidence>();
		for (JsonNode item : requiredArray(root, "evidence")) {
			String path = "$.evidence[" + evidence.size() + "]";
			requireObject(item, path, EVIDENCE_FIELDS);
			evidence.add(new Evidence(slicePosition(item, path, sliceCount), requiredText(item, "finding", path)));
		}
		var limitations = new ArrayList<Limitation>();
		for (JsonNode item : requiredArray(root, "limitations")) {
			String path = "$.limitations[" + limitations.size() + "]";
			requireObject(item, path, LIMITATION_FIELDS);
			limitations.add(new Limitation(slicePosition(item, path, sliceCount), requiredText(item, "reason", path)));
		}
		return new Review(verdict, summary, List.copyOf(evidence), List.copyOf(limitations));
	}

	private static void requireObject(JsonNode node, String path, Set<String> fields) throws InvalidReview {
		if (node == null || !node.isObject()) {
			throw new InvalidReview(path, "Expected a JSON object.");
		}
		for (var property : node.properties()) {
			if (!fields.contains(property.getKey())) {
				throw new InvalidReview(path + "." + property.getKey(), "Unexpected field.");
			}
		}
	}

	private static JsonNode requiredField(JsonNode node, String field, String path) throws InvalidReview {
		JsonNode value = node.get(field);
		if (value == null) {
			throw new InvalidReview(path + "." + field, "Required field is missing.");
		}
		return value;
	}

	private static JsonNode requiredArray(JsonNode node, String field) throws InvalidReview {
		JsonNode value = requiredField(node, field, "$");
		if (!value.isArray()) {
			throw new InvalidReview("$." + field, "Expected a JSON array.");
		}
		return value;
	}

	private static String requiredText(JsonNode node, String field, String path) throws InvalidReview {
		String value = requiredField(node, field, path).textValue();
		if (value == null) {
			throw new InvalidReview(path + "." + field, "Expected a JSON string.");
		}
		if (value.isBlank()) {
			throw new InvalidReview(path + "." + field, "String must not be blank.");
		}
		return value;
	}

	private static int slicePosition(JsonNode item, String path, int sliceCount) throws InvalidReview {
		JsonNode position = requiredField(item, "slicePosition", path);
		String field = path + ".slicePosition";
		if (!position.isIntegralNumber()) {
			throw new InvalidReview(field, "Expected a JSON integer.");
		}
		if (!position.canConvertToInt() || position.intValue() < 1 || position.intValue() > sliceCount) {
			String reason = sliceCount == 0 ? "The path has no slices." : "Expected a slice number from 1 to " + sliceCount + ".";
			throw new InvalidReview(field, reason);
		}
		return position.intValue();
	}

	@FunctionalInterface
	interface ReviewRequest {
		String run() throws IOException;
	}

	private static final class InvalidReview extends IOException {
		private final String field;

		private InvalidReview(String field, String message) {
			super(message);
			this.field = field;
		}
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

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Context(FlowRef flow, AgentRef verifier, Status status, Review review, FailureType failureType) {
	}

	public record Evidence(int slicePosition, String finding) {
	}

	public record Limitation(int slicePosition, String reason) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Failure(FailureType type, String message, String field, String rawResponse, Kind code, Integer httpStatus, java.util.Map<String, String> details, String timestamp) {
		public Failure(FailureType type, String message, String field, String rawResponse, Kind code, Integer httpStatus,
				java.util.Map<String, String> details) {
			this(type, message, field, rawResponse, code, httpStatus, details, java.time.Instant.now().toString());
		}
		public Failure(FailureType type, String message) {
			this(type, message, null, null);
		}

		public Failure(FailureType type, String message, String field, String rawResponse) {
			this(type, message, field, rawResponse, null, null, null);
		}
	}
}
