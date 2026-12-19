package io.github.lazybear8372.zoltraak.auditor;

import io.github.lazybear8372.zoltraak.auditor.AuditDecision.Decision;
import io.github.lazybear8372.zoltraak.verifier.RequestFailureDiagnostics;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport;
import java.io.IOException;

public final class AuditWorkflow {
	public static final int MAX_REVISIONS = 3;

	private AuditWorkflow() {
	}

	public static Result run(VerifierReport initial, Auditor auditor, Reviser reviser) {
		VerifierReport report = initial;
		for (int revisions = 0;; revisions++) {
			AuditDecision decision;
			try {
				decision = auditor.audit(report);
				if (decision.decision() == Decision.APPROVE && report.status() != VerifierReport.Status.COMPLETED) {
					throw new AuditDecision.InvalidAudit("The Auditor approved a failed Verifier report.");
				}
			} catch (AuditDecision.InvalidAudit failure) {
				return new Result(report, null, Outcome.AUDIT_FAILED, revisions, failure.getMessage(), new VerifierReport.Failure(VerifierReport.FailureType.INVALID_RESPONSE,
					failure.getMessage(), null, failure.rawResponse()));
			} catch (IOException | RuntimeException failure) {
				return new Result(report, null, Outcome.AUDIT_FAILED, revisions,
					RequestFailureDiagnostics.describe("Auditor", failure).message(),
					RequestFailureDiagnostics.describe("Auditor", failure));
			}
			if (decision.decision() == Decision.APPROVE) {
				return new Result(report, decision, Outcome.APPROVED, revisions, null, null);
			}
			if (revisions == MAX_REVISIONS) {
				return new Result(report, decision, Outcome.REVISION_LIMIT_REACHED, revisions, null, null);
			}
			report = reviser.revise(report, decision.feedback());
		}
	}

	@FunctionalInterface
	public interface Auditor {
		AuditDecision audit(VerifierReport report) throws IOException;
	}

	@FunctionalInterface
	public interface Reviser {
		VerifierReport revise(VerifierReport report, String feedback);
	}

	public enum Outcome {
		APPROVED, REVISION_LIMIT_REACHED, AUDIT_FAILED
	}

	public record Result(VerifierReport report, AuditDecision decision, Outcome outcome, int revisions, String auditError, VerifierReport.Failure diagnostic) {
	}
}
