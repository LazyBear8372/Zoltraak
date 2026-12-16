package io.github.lazybear8372.zoltraak.auditor;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewAgent;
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
		var prompt = AuditorPrompt.create(vulnerabilityType, agent.additionalPrompt(), flow, report);
		return AuditDecision.parse(agent.request("auditor", prompt, server.endpoint(), devices), flow.slices().size());
	}

	@Override
	public String toString() {
		return agent.toString();
	}
}
