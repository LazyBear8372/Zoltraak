package io.github.lazybear8372.zoltraak.identifier;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public record SourceSinkIdentifier(
	String vulnerabilityType,
	String additionalPrompt,
	String model,
	String reasoningEffort,
	IdentifierClient client
) {
	public List<BatchResponse> classify(ApkCandidates candidates) throws IOException {
		List<BatchResponse> responses = new ArrayList<>();
		for (IdentifierPrompt prompt : IdentifierPrompt.batches(vulnerabilityType, additionalPrompt, candidates)) {
			int batch = responses.size() + 1;
			String input = prompt.input();
			String response;
			try {
				response = client.classify(model, reasoningEffort, prompt.instructions(), input);
			} catch (IOException | RuntimeException failure) {
				throw new BatchFailure(batch, null, failure);
			}
			if (response == null || response.isBlank()) {
				throw new BatchFailure(batch, response, new IOException("Identifier returned no text."));
			}
			responses.add(new BatchResponse(prompt, response));
		}
		return List.copyOf(responses);
	}

	public static final class BatchFailure extends IOException {
		private final int batch;
		private final String rawResponse;
		public BatchFailure(int batch, String rawResponse, Throwable cause) {
			super("Identifier batch " + batch + " failed: " + cause.getMessage(), cause);
			this.batch = batch;
			this.rawResponse = rawResponse;
		}
		public int batch() { return batch; }
		public String rawResponse() { return rawResponse; }
	}

	public record BatchResponse(IdentifierPrompt prompt, String text) {
	}
}
