package io.github.lazybear8372.zoltraak.verifier;

import io.github.lazybear8372.zoltraak.mapping.JadxMcpServer;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewAgent;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewPrompt;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public record VerifierAgent(String id, String provider, String model, String reasoningEffort, String additionalPrompt,
	String apiKey) {
	public VerifierAgent(String provider, String model, String reasoningEffort, String additionalPrompt, String apiKey) {
		this("verifier-1", provider, model, reasoningEffort, additionalPrompt, apiKey);
	}

	public static List<VerifierAgent> fromYaml(Map<?, ?> root) {
		return ReviewAgent.fromYaml(root, "verifier").stream()
			.map(agent -> new VerifierAgent(agent.id(), agent.provider(), agent.model(), agent.reasoningEffort(),
				agent.additionalPrompt(), agent.apiKey()))
			.toList();
	}

	public VerifierReport review(Path slicesFile, int flowNumber, String vulnerabilityType, Flow flow, JadxMcpServer server) {
		var reference = new VerifierReport.FlowRef(slicesFile.getFileName().toString(), flowNumber);
		var agent = new VerifierReport.AgentRef(id, provider, model);
		return VerifierReport.collect(reference, agent, flow.slices().size(), () -> verify(vulnerabilityType, flow, server));
	}

	public VerifierReport revise(VerifierReport previous, String feedback, String vulnerabilityType, Flow flow, JadxMcpServer server) {
		if (!id.equals(previous.verifier().id())) {
			throw new IllegalArgumentException("Audit feedback must be routed to the Verifier that wrote the report.");
		}
		return VerifierReport.collect(previous.flow(), previous.verifier(), flow.slices().size(), () ->
			request(VerifierPrompt.revision(vulnerabilityType, additionalPrompt, flow, previous.context(), feedback), server));
	}

	public String verify(String vulnerabilityType, Flow flow, JadxMcpServer server) throws IOException {
		return request(VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow), server);
	}

	private String request(VerifierPrompt prompt, JadxMcpServer server) throws IOException {
		var agent = new ReviewAgent(id, provider, model, reasoningEffort, additionalPrompt, apiKey);
		return agent.request("verifier", new ReviewPrompt(prompt.systemPrompt(), prompt.userMessages()), server.endpoint());
	}

	@Override
	public String toString() {
		return provider + "/" + model;
	}
}
