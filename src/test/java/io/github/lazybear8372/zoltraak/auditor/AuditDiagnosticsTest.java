package io.github.lazybear8372.zoltraak.auditor;

public final class AuditDiagnosticsTest {
	private AuditDiagnosticsTest() { }

	public static void main(String[] args) throws Exception {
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
