package io.github.lazybear8372.zoltraak.verifier;

import static io.github.lazybear8372.zoltraak.AgentYaml.optionalText;
import static io.github.lazybear8372.zoltraak.AgentYaml.requiredText;

import io.github.lazybear8372.zoltraak.identifier.IdentifierClient;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Claude;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.Gemini;
import io.github.lazybear8372.zoltraak.identifier.IdentifierClient.OpenAi;
import io.github.lazybear8372.zoltraak.identifier.OpenRouterIdentifierClient;
import io.github.lazybear8372.zoltraak.mapping.JadxMcpServer;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

public record VerifierAgent(String id, String provider, String model, String reasoningEffort, String additionalPrompt,
	String apiKey) {
	public VerifierAgent(String provider, String model, String reasoningEffort, String additionalPrompt, String apiKey) {
		this("verifier-1", provider, model, reasoningEffort, additionalPrompt, apiKey);
	}

	public static List<VerifierAgent> fromYaml(Map<?, ?> root) {
		if (!root.containsKey("verifier")) {
			return List.of();
		}
		if (!(root.get("verifier") instanceof Map<?, ?> verifier)
			|| !(verifier.get("agents") instanceof List<?> entries)) {
			throw new IllegalArgumentException("verifier.agents must be a YAML list.");
		}
		var agents = new ArrayList<VerifierAgent>(entries.size());
		var ids = new HashSet<String>();
		for (int index = 0; index < entries.size(); index++) {
			String location = "verifier.agents[" + index + "]";
			if (!(entries.get(index) instanceof Map<?, ?> entry)) {
				throw new IllegalArgumentException(location + " must be a YAML mapping.");
			}
			String id = optionalText(entry, "id", location).strip();
			if (id.isEmpty()) {
				id = "verifier-" + (index + 1);
			}
			if (!ids.add(id)) {
				throw new IllegalArgumentException(location + ".id must be unique.");
			}
			agents.add(new VerifierAgent(id, requiredText(entry, "provider", location), requiredText(entry, "model", location),
				requiredText(entry, "reasoningEffort", location), optionalText(entry, "additionalPrompt", location),
				optionalText(entry, "apiKey", location)));
		}
		return List.copyOf(agents);
	}

	public VerifierReport review(Path slicesFile, int flowNumber, String vulnerabilityType, Flow flow, JadxMcpServer server) {
		var reference = new VerifierReport.FlowRef(slicesFile.getFileName().toString(), flowNumber);
		var agent = new VerifierReport.AgentRef(id, provider, model);
		return VerifierReport.collect(reference, agent, flow.slices().size(), () -> verify(vulnerabilityType, flow, server));
	}

	public String verify(String vulnerabilityType, Flow flow, JadxMcpServer server) throws IOException {
		if (apiKey.isBlank()) {
			throw new IllegalArgumentException("Set apiKey for " + this + " in verifier.agents.");
		}
		var prompt = VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow);
		try (var client = IdentifierClient.create(provider, apiKey, "verifier.agents")) {
			if (!client.supportsReasoningEffort(reasoningEffort)) {
				throw new IllegalArgumentException("Unsupported reasoningEffort for " + this + ": " + reasoningEffort);
			}
			return VerifierHarness.run(server.endpoint(), lookup -> switch (client) {
				case OpenAi openAi -> VerifierProviders.openAi(prompt, lookup, openAi, model, reasoningEffort);
				case Claude claude -> VerifierProviders.claude(prompt, lookup, claude, model, reasoningEffort);
				case Gemini gemini -> VerifierProviders.gemini(prompt, lookup, gemini, model, reasoningEffort);
				case OpenRouterIdentifierClient openRouter ->
					VerifierProviders.openRouter(prompt, lookup, openRouter.chat(), model, reasoningEffort);
			});
		}
	}

	@Override
	public String toString() {
		return provider + "/" + model;
	}
}
