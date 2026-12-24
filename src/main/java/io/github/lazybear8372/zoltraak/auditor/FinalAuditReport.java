package io.github.lazybear8372.zoltraak.auditor;

import io.github.lazybear8372.zoltraak.auditor.AuditWorkflow.Result;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.Endpoint;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class FinalAuditReport {
	private FinalAuditReport() {
	}

	public static Path writeBeside(Path slicesFile, String vulnerabilityType, Flow flow, AuditorAgent auditor, Result result)
		throws IOException {
		var report = result.report();
		String file = slicesFile.getFileName().toString();
		String suffix = JavaMethodSlices.JAVA_SLICES_SUFFIX;
		if (!file.equals(report.flow().file()) || !file.endsWith(suffix)) {
			throw new IllegalArgumentException("Expected the Java slices file referenced by the audit.");
		}
		String prefix = file.substring(0, file.length() - suffix.length());
		Path output = slicesFile.resolveSibling(prefix + "final-" + report.flow().number() + ".md");
		Path temporary = Files.createTempFile(output.toAbsolutePath().getParent(), ".audit-", ".tmp");
		try {
			Files.writeString(temporary, markdown(vulnerabilityType, flow, auditor, result));
			Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(temporary);
		}
		return output;
	}

	private static String markdown(String vulnerabilityType, Flow flow, AuditorAgent auditor, Result result) {
		var report = result.report();
		var verifier = report.verifier();
		var output = new StringBuilder("# Final report\n\n");
		bullet(output, "status", result.outcome().name());
		bullet(output, "Vulnerability hypothesis", vulnerabilityType);
		bullet(output, "Method group", report.flow().file() + " #" + report.flow().number());
		bullet(output, "Verifier", verifier.id() + " (" + verifier.provider() + "/" + verifier.model() + ")");
		bullet(output, "Auditor", auditor.toString());
		bullet(output, "Revision rounds", result.revisions() + " / " + AuditWorkflow.MAX_REVISIONS);
		for (int index = 0; index < flow.sourceSinkPairs().size(); index++) {
			var pair = flow.sourceSinkPairs().get(index);
			bullet(output, "Source-sink pair " + (index + 1), endpoint(pair.source()) + " → " + endpoint(pair.sink()));
			bullet(output, "Source call site", String.valueOf(pair.source()));
			bullet(output, "Sink call site", String.valueOf(pair.sink()));
			bullet(output, "Original taint flow numbers", pair.originalFlowNumbers().toString());
		}
		output.append("\n## Verifier assessment\n\n");
		if (report.review() != null) {
			var review = report.review();
			bullet(output, "Verdict", review.verdict().name());
			bullet(output, "Summary", review.summary());
			if (!review.evidence().isEmpty()) {
				output.append("\n### Evidence\n\n");
				review.evidence().forEach(item -> bullet(output, "Slice " + item.slicePosition(), item.finding()));
			}
			if (!review.limitations().isEmpty()) {
				output.append("\n### Limitations\n\n");
				review.limitations().forEach(item -> bullet(output, "Slice " + item.slicePosition(), item.reason()));
			}
		} else {
			bullet(output, "Verifier status", report.status().name());
			if (report.error() != null) {
				bullet(output, "Failure type", report.error().type().name());
			}
		}
		output.append("\n## Auditor assessment\n\n");
		var decision = result.decision();
		if (decision != null) {
			bullet(output, "Decision", decision.decision().name());
			bullet(output, "Summary", decision.summary());
			if (!decision.concerns().isEmpty()) {
				output.append("\n### Unresolved concerns\n\n");
				for (var concern : decision.concerns()) {
					bullet(output, concern.slicePosition() == null ? "Whole path" : "Slice " + concern.slicePosition(),
						concern.message());
				}
			}
		} else {
			bullet(output, "Audit error", result.diagnostic().type().name());
		}
		return output.toString();
	}

	private static String endpoint(Endpoint endpoint) {
		return endpoint == null || endpoint.methodSignature() == null ? "Unavailable" : endpoint.methodSignature();
	}

	private static void bullet(StringBuilder output, String name, String value) {
		output.append("- **").append(name).append("** ").append(escape(value)).append('\n');
	}

	private static String escape(String value) {
		return value.replaceAll("\\s+", " ").strip().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
			.replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]").replace("*", "\\*")
			.replace("_", "\\_").replace("`", "\\`");
	}
}
