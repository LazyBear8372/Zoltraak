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
			} catch (IOException failure) {
				throw new IOException("Identifier request failed for " + model + " (batch " + batch + "). "
					+ failure.getMessage(), failure);
			} catch (RuntimeException failure) {
				throw new IOException("Identifier request failed for " + model + " (batch " + batch + ").", failure);
			}
			if (response == null || response.isBlank()) {
				throw new IOException("Identifier returned no text for " + model + " (batch " + batch + ").");
			}
			responses.add(new BatchResponse(prompt, response));
		}
		return List.copyOf(responses);
	}

	public record BatchResponse(IdentifierPrompt prompt, String text) {
	}
}
