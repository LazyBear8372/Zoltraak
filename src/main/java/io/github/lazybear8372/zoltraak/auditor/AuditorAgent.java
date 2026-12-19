package io.github.lazybear8372.zoltraak.auditor;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxReviewTools;
import io.github.lazybear8372.zoltraak.agentcommon.JsonFormatRetry;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewAgent;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewPrompt;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport;
import java.io.IOException;
import java.util.List;
import java.util.Map;

public record AuditorAgent(ReviewAgent agent) {
	public static List<AuditorAgent> fromYaml(Map<?, ?> root) {
		return ReviewAgent.fromYaml(root, "auditor").stream().map(AuditorAgent::new).toList();
	}

	public AuditDecision audit(String vulnerabilityType, Flow flow, VerifierReport report, JadxReviewTools jadxTools) throws IOException {
		return audit(vulnerabilityType, flow, report, jadxTools, AndroidDevices.disabled());
	}

	public AuditDecision audit(String vulnerabilityType, Flow flow, VerifierReport report, JadxReviewTools jadxTools,
		AndroidDevices devices) throws IOException {
		return audit(vulnerabilityType, flow, report, openSession(jadxTools, devices));
	}

	public ReviewAgent.Session openSession(JadxReviewTools jadxTools, AndroidDevices devices) {
		return agent.openSession("auditor", jadxTools, devices);
	}

	public AuditDecision audit(String vulnerabilityType, Flow flow, VerifierReport report, ReviewAgent.Session session)
			throws IOException {
		var prompt = AuditorPrompt.create(vulnerabilityType, agent.additionalPrompt(), flow, report);
		var continuation = new ReviewPrompt(prompt.systemPrompt(), List.of(prompt.userMessages().getLast()));
		return parseWithRetry(session.followUp(prompt, continuation), flow.slices().size(),
			() -> session.request(JsonFormatRetry.prompt(prompt.systemPrompt())));
	}

	static AuditDecision parseWithRetry(String response, int sliceCount, RetryRequest retry) throws IOException {
		for (int attempt = 0;; attempt++) {
			try {
				return AuditDecision.parse(response, sliceCount);
			} catch (AuditDecision.InvalidAudit failure) {
				if (attempt == JsonFormatRetry.MAX_RETRIES) {
					throw new AuditDecision.InvalidAudit(failure.getMessage(), response);
				}
				response = retry.run();
			}
		}
	}

	@FunctionalInterface
	interface RetryRequest {
		String run() throws IOException;
	}

	@Override
	public String toString() {
		return agent.toString();
	}
}
