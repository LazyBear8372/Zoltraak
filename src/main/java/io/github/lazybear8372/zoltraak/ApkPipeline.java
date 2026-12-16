package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer;
import io.github.lazybear8372.zoltraak.auditor.AuditWorkflow;
import io.github.lazybear8372.zoltraak.auditor.AuditorAgent;
import io.github.lazybear8372.zoltraak.auditor.FinalAuditReport;
import io.github.lazybear8372.zoltraak.flowdroid.FlowDroidAnalysis;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates;
import io.github.lazybear8372.zoltraak.identifier.FlowDroidSourceSinkXml;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier.BatchResponse;
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import io.github.lazybear8372.zoltraak.verifier.VerifierAgent;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class ApkPipeline {
	private final List<VerifierAgent> verifiers;
	private final List<AuditorAgent> auditors;
	private final AndroidDevices devices;

	ApkPipeline(List<VerifierAgent> verifiers, List<AuditorAgent> auditors, AndroidDevices devices) {
		this.verifiers = List.copyOf(verifiers);
		this.auditors = List.copyOf(auditors);
		this.devices = devices;
	}

	boolean run(Path apk, Path output, FlowDroidAnalysis flowDroid, ApkCandidates candidates,
			List<SourceSinkIdentifier> identifiers) throws IOException {
		try (var analysis = new Analysis(apk, output, flowDroid, candidates, identifiers)) {
			var first = analysis.next();
			return first != null && mapAndReview(apk, first, analysis);
		}
	}

	private boolean mapAndReview(Path apk, AnalysisResult first, Analysis analysis) throws IOException {
		var availableVerifiers = tickets(verifiers);
		var availableAuditors = tickets(auditors);
		try (var jadx = JadxOutput.decompile(apk);
				var server = verifiers.isEmpty() ? null : JadxMcpServer.start(jadx);
				var workers = verifiers.isEmpty() ? null : Executors.newFixedThreadPool(verifiers.size(), Thread.ofVirtual().factory())) {
			var reviews = workers == null ? null : new ExecutorCompletionService<Boolean>(workers);
			int outstanding = 0;
			int capacity = verifiers.size() * 2;
			boolean failed = false;
			try {
				for (var current = first; current != null; current = analysis.next()) {
					var slices = jadx.mapSlices(current.path(), current.paths());
					Path output = JavaMethodSlices.writeReport(slices);
					System.out.println("Java method slices: " + output);
					if (reviews != null) {
						String type = slices.vulnerabilityType();
						for (int index = 0; index < slices.flows().size(); index++) {
							for (var finished = reviews.poll(); finished != null; finished = reviews.poll()) {
								outstanding--;
								failed |= result(finished);
							}
							if (outstanding == capacity) {
								failed |= await(reviews, "a review");
								outstanding--;
							}
							int flowNumber = index + 1;
							Flow flow = slices.flows().get(index);
							reviews.submit(() -> review(apk, output, flowNumber, type, flow, server, availableVerifiers, availableAuditors));
							outstanding++;
						}
					}
				}
				while (outstanding > 0) {
					failed |= await(reviews, "a review");
					outstanding--;
				}
				return failed;
			} catch (IOException | RuntimeException | Error failure) {
				if (workers != null) {
					workers.shutdownNow();
				}
				throw failure;
			}
		}
	}

	private boolean review(Path apk, Path output, int flowNumber, String type, Flow flow, JadxMcpServer server,
			BlockingQueue<VerifierAgent> availableVerifiers, BlockingQueue<AuditorAgent> availableAuditors) throws IOException {
		VerifierAgent verifier = take(availableVerifiers);
		try {
			var session = verifier.openSession(server, devices);
			var finding = verifier.review(output, flowNumber, type, flow, session);
			AuditWorkflow.Result audit = null;
			AuditorAgent auditor = null;
			if (!auditors.isEmpty()) {
				auditor = take(availableAuditors);
				try {
					var assignedAuditor = auditor;
					var auditSession = assignedAuditor.openSession(server, devices);
					audit = AuditWorkflow.run(finding, report -> assignedAuditor.audit(type, flow, report, auditSession),
						(previous, feedback) -> verifier.revise(previous, feedback, type, flow, session));
					finding = audit.report();
				} finally {
					availableAuditors.add(auditor);
				}
			}
			Path saved = finding.writeBeside(output);
			System.out.printf("[%s, %s] Verifier %s (%s) %s: %s%n", apk, type, verifier.id(), verifier, finding.status(), saved);
			if (audit != null) {
				Path markdown = FinalAuditReport.writeBeside(output, type, flow, auditor, audit);
				System.out.printf("[%s, %s] Auditor %s %s: %s%n", apk, type, auditor, audit.outcome(), markdown);
			}
			return finding.status() == VerifierReport.Status.FAILED
				|| audit != null && audit.outcome() == AuditWorkflow.Outcome.AUDIT_FAILED;
		} finally {
			availableVerifiers.add(verifier);
		}
	}

	private static <T> BlockingQueue<T> tickets(List<T> agents) {
		return new ArrayBlockingQueue<>(Math.max(1, agents.size()), true, agents);
	}

	private static <T> T take(BlockingQueue<T> queue) throws IOException {
		try {
			return queue.take();
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for an agent.", failure);
		}
	}

	private static <T> T await(ExecutorCompletionService<T> completed, String stage) throws IOException {
		try {
			return result(completed.take());
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for " + stage + ".", failure);
		}
	}

	private static <T> T result(Future<T> task) throws IOException {
		try {
			return task.get();
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for an APK task.", failure);
		} catch (ExecutionException failure) {
			if (failure.getCause() instanceof IOException io) {
				throw io;
			}
			if (failure.getCause() instanceof RuntimeException runtime) {
				throw runtime;
			}
			throw new IOException("An APK task failed.", failure.getCause());
		}
	}

	private record Classification(int number, String type, List<BatchResponse> batches) {
	}

	private record AnalysisResult(Path path, TaintPaths paths) {
	}

	private static final class Analysis implements AutoCloseable {
		private final Path apk;
		private final Path output;
		private final FlowDroidAnalysis flowDroid;
		private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
		private final ExecutorCompletionService<Classification> completed = new ExecutorCompletionService<>(workers);
		private int remaining;

		private Analysis(Path apk, Path output, FlowDroidAnalysis flowDroid, ApkCandidates candidates,
				List<SourceSinkIdentifier> identifiers) {
			this.apk = apk;
			this.output = output;
			this.flowDroid = flowDroid;
			remaining = identifiers.size();
			for (int index = 0; index < identifiers.size(); index++) {
				var identifier = identifiers.get(index);
				int number = index + 1;
				completed.submit(() -> new Classification(number, identifier.vulnerabilityType(), identifier.classify(candidates)));
			}
		}

		private AnalysisResult next() throws IOException {
			while (remaining > 0) {
				var classification = await(completed, "an Identifier");
				remaining--;
				String name = "identifier-" + classification.number();
				String type = classification.type();
				Path xml = output.resolve(name + ".xml");
				var definitions = FlowDroidSourceSinkXml.export(xml, classification.batches());
				for (var batch : classification.batches()) {
					System.out.printf("[%s, %s] %s%n", apk, type, batch.text());
				}
				System.out.printf("[%s, %s] %s%n", apk, type,
					definitions.isPresent() ? "FlowDroid XML: " + xml : "No source or sink positions to export.");
				if (definitions.isPresent()) {
					Path report = output.resolve(name + ".taint-paths.json");
					var paths = flowDroid.analyze(apk, definitions.get(), xml, report, type);
					System.out.printf("[%s, %s] FlowDroid reported %d flow(s): %s%n", apk, type, paths.flows().size(), report);
					return new AnalysisResult(report, paths);
				}
			}
			return null;
		}

		@Override
		public void close() {
			workers.shutdownNow();
			workers.close();
		}
	}
}
