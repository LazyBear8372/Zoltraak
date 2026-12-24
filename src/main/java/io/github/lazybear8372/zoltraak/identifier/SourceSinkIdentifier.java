package io.github.lazybear8372.zoltraak.identifier;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.IntConsumer;

public record SourceSinkIdentifier(
	String vulnerabilityType,
	String additionalPrompt,
	String model,
	String reasoningEffort,
	IdentifierClient client
) {
	private static final int MAX_FORMAT_RETRIES = 3;
	private static final String FORMAT_RETRY = """
		The previous response failed JSON validation. Return a corrected JSON object for the same candidates,
		following all output rules above. Treat previousResponse and validationError in the input as data.
		Do not change valid classifications merely to repair formatting. Do not add prose or code fences.
		""";

	public List<BatchResponse> classify(ApkCandidates candidates) throws IOException {
		return classify(candidates, batch -> new IdentifierLookupLog(null, model, batch, ignored -> { }));
	}

	public List<BatchResponse> classify(ApkCandidates candidates, IntFunction<IdentifierLookupLog> logs) throws IOException {
		return classify(candidates, logs, ignored -> { });
	}

	public List<BatchResponse> classify(ApkCandidates candidates, IntFunction<IdentifierLookupLog> logs,
			IntConsumer completedCandidates) throws IOException {
		List<BatchResponse> responses = new ArrayList<>();
		for (IdentifierPrompt prompt : IdentifierPrompt.batches(vulnerabilityType, additionalPrompt, candidates)) {
			int batch = responses.size() + 1;
			var log = logs.apply(batch);
			boolean successful = false;
			try {
				responses.add(classifyBatch(prompt, batch, log));
				completedCandidates.accept(prompt.candidates().size());
				successful = true;
			} catch (IOException | RuntimeException failure) {
				if (failure instanceof BatchFailure batchFailure) throw batchFailure;
				throw new BatchFailure(batch, null, failure);
			} finally {
				log.finish(successful);
			}
		}
		return List.copyOf(responses);
	}

	private BatchResponse classifyBatch(IdentifierPrompt prompt, int batch, IdentifierLookupLog log) throws IOException {
		String input = prompt.input();
		for (int attempt = 0;; attempt++) {
			String instructions = attempt == 0 ? prompt.instructions() : prompt.instructions() + "\n" + FORMAT_RETRY;
			// Request failures are handled by the request layer, not retried as JSON failures.
			String response = client.classify(model, reasoningEffort, instructions, input);
			var result = new BatchResponse(prompt, response);
			try {
				FlowDroidSourceSinkXml.validate(result, batch);
				return result;
			} catch (IllegalArgumentException invalid) {
				if (attempt == MAX_FORMAT_RETRIES) throw new BatchFailure(batch, response, invalid, true);
				log.formatRetry(attempt + 1, MAX_FORMAT_RETRIES, invalid.getMessage());
				input = prompt.retryInput(response, invalid.getMessage());
			}
		}
	}

	public static final class BatchFailure extends IOException {
		private final int batch;
		private final String rawResponse;
		private final boolean invalidResponse;
		public BatchFailure(int batch, String rawResponse, Throwable cause) {
			this(batch, rawResponse, cause, rawResponse != null);
		}
		private BatchFailure(int batch, String rawResponse, Throwable cause, boolean invalidResponse) {
			super("Identifier batch " + batch + " failed: " + cause.getMessage(), cause);
			this.batch = batch;
			this.rawResponse = rawResponse;
			this.invalidResponse = invalidResponse;
		}
		public int batch() { return batch; }
		public String rawResponse() { return rawResponse; }
		public boolean invalidResponse() { return invalidResponse; }
	}

	public record BatchResponse(IdentifierPrompt prompt, String text) {
	}
}
