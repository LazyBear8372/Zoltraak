package io.github.lazybear8372.zoltraak.auditor;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer;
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

	public AuditDecision audit(String vulnerabilityType, Flow flow, VerifierReport report, JadxMcpServer server) throws IOException {
		return audit(vulnerabilityType, flow, report, server, AndroidDevices.disabled());
	}

	public AuditDecision audit(String vulnerabilityType, Flow flow, VerifierReport report, JadxMcpServer server,
		AndroidDevices devices) throws IOException {
		return audit(vulnerabilityType, flow, report, openSession(server, devices));
	}

	public ReviewAgent.Session openSession(JadxMcpServer server, AndroidDevices devices) {
		return agent.openSession("auditor", server.endpoint(), devices);
	}

	public AuditDecision audit(String vulnerabilityType, Flow flow, VerifierReport report, ReviewAgent.Session session)
			throws IOException {
		var prompt = AuditorPrompt.create(vulnerabilityType, agent.additionalPrompt(), flow, report);
		var continuation = new ReviewPrompt(prompt.systemPrompt(), List.of(prompt.userMessages().getLast()));
		return AuditDecision.parse(session.followUp(prompt, continuation), flow.slices().size());
	}

	@Override
	public String toString() {
		return agent.toString();
	}
}
