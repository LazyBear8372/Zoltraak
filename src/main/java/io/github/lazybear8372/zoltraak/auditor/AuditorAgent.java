package io.github.lazybear8372.zoltraak.auditor;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxReviewTools;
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
		String response = session.followUp(prompt, continuation);
		try {
			return AuditDecision.parse(response, flow.slices().size());
		} catch (AuditDecision.InvalidAudit failure) {
			throw new AuditDecision.InvalidAudit(failure.getMessage(), response);
		}
	}

	@Override
	public String toString() {
		return agent.toString();
	}
}
