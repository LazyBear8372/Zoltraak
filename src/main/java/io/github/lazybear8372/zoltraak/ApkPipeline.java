package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer;
import io.github.lazybear8372.zoltraak.auditor.AuditWorkflow;
import io.github.lazybear8372.zoltraak.auditor.AuditorAgent;
import io.github.lazybear8372.zoltraak.auditor.FinalAuditReport;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress.Agent;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress.Phase;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress.Role;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress.Stage.Work;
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
	private final PipelineProgress progress;

	ApkPipeline(List<VerifierAgent> verifiers, List<AuditorAgent> auditors, AndroidDevices devices, PipelineProgress progress) {
		this.verifiers = List.copyOf(verifiers);
		this.auditors = List.copyOf(auditors);
		this.devices = devices;
		this.progress = progress;
	}

	boolean run(Path apk, Path output, Path androidJar, ApkCandidates candidates,
			List<SourceSinkIdentifier> identifiers) throws IOException {
		try (var analysis = new Analysis(apk, output, new FlowDroidAnalysis(androidJar), candidates, identifiers)) {
			var first = analysis.next();
			return first != null && mapAndReview(apk, androidJar, first, analysis);
		}
	}

	private boolean mapAndReview(Path apk, Path androidJar, AnalysisResult first, Analysis analysis) throws IOException {
		var availableVerifiers = tickets(verifiers, progress.agents(Role.VERIFIER));
		var availableAuditors = tickets(auditors, progress.agents(Role.AUDITOR));
		var mapping = progress.stage(Phase.MAPPING);
		var verification = progress.stage(Phase.VERIFICATION);
		try (var jadx = mapping.track(() -> JadxOutput.decompile(apk));
				var server = verifiers.isEmpty() ? null : JadxMcpServer.start(jadx, androidJar);
				var workers = verifiers.isEmpty() ? null : Executors.newFixedThreadPool(verifiers.size(), Thread.ofVirtual().factory())) {
			var reviews = workers == null ? null : new ExecutorCompletionService<Boolean>(workers);
			int outstanding = 0;
			boolean failed = false;
			try {
				for (var current = first; current != null; current = analysis.next()) {
					JavaMethodSlices.Report slices;
					Path output;
					try (var task = mapping.queue(); var handoff = progress.handoff(Phase.FLOWDROID.name(), Phase.MAPPING.name())) {
						task.start();
						slices = jadx.mapSlices(current.path(), current.paths());
						output = JavaMethodSlices.writeReport(slices);
						progress.recordArtifact(Phase.MAPPING, output);
						task.finish(false);
					}
					System.out.println("Java method slices: " + output);
					if (reviews != null) {
						String type = slices.vulnerabilityType();
						for (int index = 0; index < slices.flows().size(); index++) {
							for (var finished = reviews.poll(); finished != null; finished = reviews.poll()) {
								outstanding--;
								failed |= result(finished);
							}
							int flowNumber = index + 1;
							String pathLabel = "Identifier " + current.identifierNumber() + " · path " + flowNumber;
							Flow flow = slices.flows().get(index);
							var task = verification.queue();
							reviews.submit(() -> review(apk, output, flowNumber, pathLabel, type, flow, server, availableVerifiers,
								availableAuditors, task));
							outstanding++;
						}
					}
				}
				mapping.seal();
				verification.seal();
				while (outstanding > 0) {
					failed |= await(reviews, "a review");
					outstanding--;
				}
				progress.stage(Phase.AUDIT_REPORTS).seal();
				return failed;
			} catch (IOException | RuntimeException | Error failure) {
				if (workers != null) {
					workers.shutdownNow();
				}
				throw failure;
			}
		}
	}

	private boolean review(Path apk, Path output, int flowNumber, String pathLabel, String type, Flow flow, JadxMcpServer server,
			BlockingQueue<Ticket<VerifierAgent>> availableVerifiers, BlockingQueue<Ticket<AuditorAgent>> availableAuditors,
			Work verification) throws IOException {
		try (verification) {
			var ticket = take(availableVerifiers);
			var verifier = ticket.agent();
			var agent = ticket.progress();
			boolean verified = false;
			agent.start("Reviewing " + pathLabel);
			verification.start();
			try {
				var session = verifier.openSession(server, devices);
				VerifierReport finding;
				try (var handoff = progress.handoff(Phase.MAPPING.name(), agent.nodeId())) {
					finding = verifier.review(output, flowNumber, type, flow, session);
				}
				AuditWorkflow.Result audit = null;
				AuditorAgent auditor = null;
				String reportsFrom = agent.nodeId();
				if (!auditors.isEmpty()) {
					agent.update("Awaiting audit · " + pathLabel);
					var assigned = take(availableAuditors);
					auditor = assigned.agent();
					reportsFrom = assigned.progress().nodeId();
					try {
						audit = audit(assigned, server, pathLabel, type, flow, finding, agent,
							(previous, feedback) -> verifier.revise(previous, feedback, type, flow, session));
						finding = audit.report();
					} finally {
						availableAuditors.add(assigned);
					}
				}
				verified = finding.status() != VerifierReport.Status.FAILED;
				verification.finish(!verified);
				agent.update("Saving reports · " + pathLabel);
				try (var reports = progress.stage(Phase.AUDIT_REPORTS).queue();
						var handoff = progress.handoff(reportsFrom, Phase.AUDIT_REPORTS.name())) {
					reports.start();
					Path saved = finding.writeBeside(output);
					progress.recordArtifact(Phase.VERIFICATION, saved);
					System.out.printf("[%s, %s] Verifier %s (%s) %s: %s%n", apk, type, verifier.id(), verifier, finding.status(), saved);
					if (audit != null) {
						Path markdown = FinalAuditReport.writeBeside(output, type, flow, auditor, audit);
						progress.recordArtifact(Phase.AUDIT_REPORTS, markdown);
						System.out.printf("[%s, %s] Auditor %s %s: %s%n", apk, type, auditor, audit.outcome(), markdown);
					}
					boolean auditFailed = audit != null && audit.outcome() == AuditWorkflow.Outcome.AUDIT_FAILED;
					reports.finish(false);
					return !verified || auditFailed;
				}
			} finally {
				agent.finish(verified, verified ? "Review complete" : "Review failed");
				availableVerifiers.add(ticket);
			}
		}
	}

	private AuditWorkflow.Result audit(Ticket<AuditorAgent> ticket, JadxMcpServer server, String pathLabel, String type, Flow flow,
			VerifierReport finding, Agent verifier, AuditWorkflow.Reviser revise) {
		var auditor = ticket.agent();
		var agent = ticket.progress();
		boolean successful = false;
		String auditTask = "Auditing " + pathLabel;
		agent.start(auditTask);
		try {
			var auditSession = auditor.openSession(server, devices);
			var result = AuditWorkflow.run(finding, report -> {
				agent.update(auditTask);
				try (var handoff = progress.handoff(verifier.nodeId(), agent.nodeId())) {
					return auditor.audit(type, flow, report, auditSession);
				}
			}, (previous, feedback) -> {
				agent.update("Awaiting revision · " + pathLabel);
				verifier.update("Revising " + pathLabel);
				try (var handoff = progress.handoff(agent.nodeId(), verifier.nodeId())) {
					var revised = revise.revise(previous, feedback);
					verifier.update("Awaiting audit · " + pathLabel);
					return revised;
				}
			});
			successful = result.outcome() != AuditWorkflow.Outcome.AUDIT_FAILED;
			return result;
		} finally {
			agent.finish(successful, successful ? "Audit complete" : "Audit failed");
		}
	}

	private static <T> BlockingQueue<Ticket<T>> tickets(List<T> agents, List<Agent> progress) {
		var queue = new ArrayBlockingQueue<Ticket<T>>(Math.max(1, agents.size()), true);
		for (int index = 0; index < agents.size(); index++) {
			queue.add(new Ticket<>(agents.get(index), progress.get(index)));
		}
		return queue;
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

	private record Classification(Agent agent, int number, String type, List<BatchResponse> batches) {
	}

	private record AnalysisResult(int identifierNumber, Path path, TaintPaths paths) {
	}

	private record Ticket<T>(T agent, Agent progress) {
	}

	private final class Analysis implements AutoCloseable {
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
			var identification = progress.stage(Phase.IDENTIFICATION);
			var agents = progress.agents(Role.IDENTIFIER);
			for (int index = 0; index < identifiers.size(); index++) {
				var identifier = identifiers.get(index);
				var agent = agents.get(index);
				int number = index + 1;
				var task = identification.queue();
				completed.submit(() -> {
					try (task) {
						task.start();
						agent.start("Classifying candidates");
						boolean successful = false;
						try (var handoff = progress.handoff(Phase.PREPARATION.name(), agent.nodeId())) {
							var batches = identifier.classify(candidates);
							successful = true;
							task.finish(false);
							return new Classification(agent, number, identifier.vulnerabilityType(), batches);
						} finally {
							agent.finish(successful, successful ? "Classification complete" : "Classification failed");
						}
					}
				});
			}
			identification.seal();
		}

		private AnalysisResult next() throws IOException {
			while (remaining > 0) {
				var classification = await(completed, "an Identifier");
				remaining--;
				String name = "identifier-" + classification.number();
				String type = classification.type();
				Path xml = output.resolve(name + ".xml");
				var definitions = FlowDroidSourceSinkXml.export(xml, classification.batches());
				definitions.ifPresent(ignored -> progress.recordArtifact(Phase.IDENTIFICATION, xml));
				for (var batch : classification.batches()) {
					System.out.printf("[%s, %s] %s%n", apk, type, batch.text());
				}
				System.out.printf("[%s, %s] %s%n", apk, type,
					definitions.isPresent() ? "FlowDroid XML: " + xml : "No source or sink positions to export.");
				if (definitions.isPresent()) {
					Path report = output.resolve(name + ".taint-paths.json");
					TaintPaths paths;
					try (var handoff = progress.handoff(classification.agent().nodeId(), Phase.FLOWDROID.name())) {
						paths = progress.stage(Phase.FLOWDROID).track(() -> flowDroid.analyze(apk, definitions.get(), xml, report, type));
					}
					progress.recordArtifact(Phase.FLOWDROID, report);
					System.out.printf("[%s, %s] FlowDroid reported %d flow(s): %s%n", apk, type, paths.flows().size(), report);
					return new AnalysisResult(classification.number(), report, paths);
				}
			}
			progress.stage(Phase.FLOWDROID).seal();
			return null;
		}

		@Override
		public void close() {
			workers.shutdownNow();
			workers.close();
		}
	}
}
