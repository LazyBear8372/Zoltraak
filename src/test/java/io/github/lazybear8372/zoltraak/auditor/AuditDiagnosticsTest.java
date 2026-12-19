package io.github.lazybear8372.zoltraak.auditor;

public final class AuditDiagnosticsTest {
	private AuditDiagnosticsTest() { }

	public static void main(String[] args) throws Exception {
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		var decision = AuditorAgent.parseWithRetry("prose {broken", 1, () -> {
			calls.incrementAndGet();
			return "{\"decision\":\"APPROVE\",\"summary\":\"ok\",\"concerns\":[]}";
		});
		if (decision.decision() != AuditDecision.Decision.APPROVE || calls.get() != 1) {
			throw new AssertionError("Auditor did not recover after invalid JSON.");
		}
		calls.set(0);
		try {
			AuditorAgent.parseWithRetry("bad", 1, () -> {
				calls.incrementAndGet();
				throw new java.io.IOException("HTTP error");
			});
			throw new AssertionError("Request failure was ignored.");
		} catch (java.io.IOException failure) {
			if (calls.get() != 1 || !"HTTP error".equals(failure.getMessage())) {
				throw new AssertionError("Request failure was retried or hidden.");
			}
		}
		calls.set(0);
		try {
			AuditorAgent.parseWithRetry("bad0", 1, () -> "bad" + calls.incrementAndGet());
			throw new AssertionError("Invalid audit was accepted.");
		} catch (AuditDecision.InvalidAudit failure) {
			if (calls.get() != 2 || !("bad" + calls.get()).equals(failure.rawResponse())) {
				throw new AssertionError("Audit retry limit or final response was lost.");
			}
		}
		try {
			AuditDecision.parse("{broken", 1);
			throw new AssertionError("Invalid JSON was accepted.");
		} catch (AuditDecision.InvalidAudit failure) {
			if (!failure.getMessage().contains("line 1") || !"{broken".equals(failure.rawResponse())) {
				throw new AssertionError("Audit parsing diagnostics were lost.");
			}
		}
	}
}
