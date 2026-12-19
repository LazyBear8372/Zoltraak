package io.github.lazybear8372.zoltraak.verifier;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxReviewTools;
import io.github.lazybear8372.zoltraak.agentcommon.JsonFormatRetry;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewAgent;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewPrompt;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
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

	public VerifierReport review(Path slicesFile, int flowNumber, String vulnerabilityType, Flow flow, JadxReviewTools jadxTools) {
		return review(slicesFile, flowNumber, vulnerabilityType, flow, jadxTools, AndroidDevices.disabled());
	}

	public VerifierReport review(Path slicesFile, int flowNumber, String vulnerabilityType, Flow flow, JadxReviewTools jadxTools,
		AndroidDevices devices) {
		return review(slicesFile, flowNumber, vulnerabilityType, flow, openSession(jadxTools, devices));
	}

	public ReviewAgent.Session openSession(JadxReviewTools jadxTools, AndroidDevices devices) {
		return new ReviewAgent(id, provider, model, reasoningEffort, additionalPrompt, apiKey)
			.openSession("verifier", jadxTools, devices);
	}

	public VerifierReport review(Path slicesFile, int flowNumber, String vulnerabilityType, Flow flow, ReviewAgent.Session session) {
		var reference = new VerifierReport.FlowRef(slicesFile.getFileName().toString(), flowNumber);
		var agent = new VerifierReport.AgentRef(id, provider, model);
		return VerifierReport.collect(reference, agent, flow.slices().size(), () ->
			session.request(prompt(VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow))), () ->
			session.request(JsonFormatRetry.prompt(VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow).systemPrompt())));
	}

	public VerifierReport revise(VerifierReport previous, String feedback, String vulnerabilityType, Flow flow, JadxReviewTools jadxTools) {
		return revise(previous, feedback, vulnerabilityType, flow, jadxTools, AndroidDevices.disabled());
	}

	public VerifierReport revise(VerifierReport previous, String feedback, String vulnerabilityType, Flow flow, JadxReviewTools jadxTools,
		AndroidDevices devices) {
		return revise(previous, feedback, vulnerabilityType, flow, openSession(jadxTools, devices));
	}

	public VerifierReport revise(VerifierReport previous, String feedback, String vulnerabilityType, Flow flow,
			ReviewAgent.Session session) {
		if (!id.equals(previous.verifier().id())) {
			throw new IllegalArgumentException("Audit feedback must be routed to the Verifier that wrote the report.");
		}
		return VerifierReport.collect(previous.flow(), previous.verifier(), flow.slices().size(), () -> {
			var revision = VerifierPrompt.revision(vulnerabilityType, additionalPrompt, flow, previous.context(), feedback);
			var continuation = new ReviewPrompt(revision.systemPrompt(), List.of(revision.userMessages().getLast()));
			return session.followUp(prompt(revision), continuation);
		}, () -> session.request(JsonFormatRetry.prompt(VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow).systemPrompt())));
	}

	public String verify(String vulnerabilityType, Flow flow, JadxReviewTools jadxTools) throws IOException {
		return openSession(jadxTools, AndroidDevices.disabled()).request(prompt(VerifierPrompt.create(vulnerabilityType, additionalPrompt, flow)));
	}

	private static ReviewPrompt prompt(VerifierPrompt prompt) {
		return new ReviewPrompt(prompt.systemPrompt(), prompt.userMessages());
	}

	@Override
	public String toString() {
		return provider + "/" + model;
	}
}
