package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxReviewTools;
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
import io.github.lazybear8372.zoltraak.identifier.IdentifierLookupLog;
import io.github.lazybear8372.zoltraak.identifier.FlowDroidSourceSinkXml;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier.BatchResponse;
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Flow;
import io.github.lazybear8372.zoltraak.verifier.VerifierAgent;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import soot.jimple.infoflow.android.source.parsers.xml.XMLSourceSinkParser;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinitionProvider;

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
			List<SourceSinkIdentifier> identifiers, Path sourceSinkXml) throws IOException {
		try (var jadx = new SharedJadx(apk)) {
			var tools = new JadxReviewTools(jadx::get, androidJar);
			try (var analysis = new Analysis(apk, output, new FlowDroidAnalysis(androidJar), candidates, identifiers, sourceSinkXml)) {
				var first = analysis.next();
				return first != null && mapAndReview(apk, first, analysis, jadx, tools);
			}
		}
	}

	private boolean mapAndReview(Path apk, AnalysisResult first, Analysis analysis, SharedJadx jadx, JadxReviewTools jadxTools)
			throws IOException {
		var availableVerifiers = tickets(verifiers, progress.agents(Role.VERIFIER));
		var availableAuditors = tickets(auditors, progress.agents(Role.AUDITOR));
		var mapping = progress.stage(Phase.MAPPING);
		var verification = progress.stage(Phase.VERIFICATION);
		try (var workers = verifiers.isEmpty() ? null : Executors.newFixedThreadPool(verifiers.size(), Thread.ofVirtual().factory())) {
			var reviews = workers == null ? null : new ExecutorCompletionService<Boolean>(workers);
			int outstanding = 0;
			boolean failed = false;
			try {
				for (var current = first; current != null; current = analysis.next()) {
					JavaMethodSlices.Report slices;
					Path output;
					try (var task = mapping.queue(); var handoff = progress.handoff(Phase.FLOWDROID.name(), Phase.MAPPING.name())) {
						task.start();
						slices = jadx.get().mapSlices(current.path(), current.paths());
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
							String pathLabel = "Identifier " + current.identifierNumber() + " · method group " + flowNumber;
							Flow flow = slices.flows().get(index);
							var task = verification.queue();
							reviews.submit(() -> review(apk, output, flowNumber, pathLabel, type, flow, jadxTools, availableVerifiers,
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

	private boolean review(Path apk, Path output, int flowNumber, String pathLabel, String type, Flow flow, JadxReviewTools jadxTools,
			BlockingQueue<Ticket<VerifierAgent>> availableVerifiers, BlockingQueue<Ticket<AuditorAgent>> availableAuditors,
			Work verification) throws IOException {
		try (verification) {
			var ticket = take(availableVerifiers);
			var verifier = ticket.agent();
			var agent = ticket.progress();
			boolean verified = false;
			boolean reportsSaved = false;
			agent.start("Reviewing " + pathLabel);
			verification.start();
			try {
				var session = verifier.openSession(jadxTools, devices);
				VerifierReport finding;
				try (var handoff = progress.handoff(Phase.MAPPING.name(), agent.nodeId())) {
					finding = verifier.review(output, flowNumber, type, flow, session);
				}
				var verifierAttempts = new java.util.ArrayList<VerifierReport>();
				verifierAttempts.add(finding);
				AuditWorkflow.Result audit = null;
				AuditorAgent auditor = null;
				String reportsFrom = agent.nodeId();
				if (!auditors.isEmpty()) {
					agent.update("Awaiting audit · " + pathLabel);
					var assigned = take(availableAuditors);
					auditor = assigned.agent();
					reportsFrom = assigned.progress().nodeId();
					try {
						audit = audit(assigned, jadxTools, pathLabel, type, flow, finding, agent,
							(previous, feedback) -> {
								var revised = verifier.revise(previous, feedback, type, flow, session);
								verifierAttempts.add(revised);
								return revised;
							});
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
					String prefix = output.getFileName().toString().replace(JavaMethodSlices.JAVA_SLICES_SUFFIX, "");
					for (Path diagnostic : writeVerifierErrors(output, flowNumber, verifier.id() + " (" + verifier + ")",
							verifierAttempts)) {
						progress.recordArtifact(Phase.VERIFICATION, diagnostic);
					}
					Path saved = finding.writeBeside(output);
					progress.recordArtifact(Phase.VERIFICATION, saved);
					System.out.printf("[%s, %s] Verifier %s (%s) %s: %s%n", apk, type, verifier.id(), verifier, finding.status(), saved);
					if (audit != null) {
						Path markdown = FinalAuditReport.writeBeside(output, type, flow, auditor, audit);
						progress.recordArtifact(Phase.AUDIT_REPORTS, markdown);
						System.out.printf("[%s, %s] Auditor %s %s: %s%n", apk, type, auditor, audit.outcome(), markdown);
					}
					boolean auditFailed = audit != null && audit.outcome() == AuditWorkflow.Outcome.AUDIT_FAILED;
					if (auditFailed) {
						Path diagnostic = output.resolveSibling(prefix + "auditor-" + flowNumber + ".error.json");
						JsonReports.write(diagnostic, new ErrorReport("auditor", auditor.toString(), java.time.Instant.now().toString(), null, audit.diagnostic()));
						progress.recordArtifact(Phase.AUDIT_REPORTS, diagnostic);
					}
					reports.finish(false);
					reportsSaved = true;
					return !verified || auditFailed;
				}
			} finally {
				agent.finish(verified && reportsSaved, verified && reportsSaved ? "Review complete" : "Review failed");
				availableVerifiers.add(ticket);
			}
		}
	}

	private AuditWorkflow.Result audit(Ticket<AuditorAgent> ticket, JadxReviewTools jadxTools, String pathLabel, String type, Flow flow,
			VerifierReport finding, Agent verifier, AuditWorkflow.Reviser revise) {
		var auditor = ticket.agent();
		var agent = ticket.progress();
		boolean successful = false;
		String auditTask = "Auditing " + pathLabel;
		agent.start(auditTask);
		try {
			var auditSession = auditor.openSession(jadxTools, devices);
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

	private record ErrorReport(String stage, String agent, String timestamp, Integer batch,
			VerifierReport.Failure error, String stackTrace) {
		private ErrorReport(String stage, String agent, String timestamp, Integer batch, VerifierReport.Failure error) {
			this(stage, agent, timestamp, batch, error, null);
		}
	}

	private record FlowDroidErrorReport(String stage, String timestamp, String apk, String sourceSinkXml,
			String exceptionType, String message, String stackTrace) { }

	private static String stackTrace(Throwable failure) {
		var text = new java.io.StringWriter();
		failure.printStackTrace(new java.io.PrintWriter(text));
		return text.toString();
	}

	static List<Path> writeVerifierErrors(Path slices, int flowNumber, String agent, List<VerifierReport> attempts)
			throws IOException {
		var paths = new java.util.ArrayList<Path>();
		String prefix = slices.getFileName().toString().replace(JavaMethodSlices.JAVA_SLICES_SUFFIX, "");
		for (int attempt = 0; attempt < attempts.size(); attempt++) {
			var failure = attempts.get(attempt).error();
			if (failure == null) continue;
			String revision = attempt == 0 ? "" : ".revision-" + attempt;
			Path diagnostic = slices.resolveSibling(prefix + "verifier-" + flowNumber + revision + ".error.json");
			JsonReports.write(diagnostic, new ErrorReport("verifier", agent, java.time.Instant.now().toString(), null, failure));
			paths.add(diagnostic);
		}
		return List.copyOf(paths);
	}

	private void writeIdentifierError(Path output, int number, String model, Throwable failure) {
		try {
			Path diagnostic = saveIdentifierError(output, number, model, failure);
			progress.recordArtifact(Phase.IDENTIFICATION, diagnostic);
			System.err.println("Identifier error log: " + diagnostic);
		} catch (IOException | RuntimeException loggingFailure) {
			failure.addSuppressed(loggingFailure);
			System.err.println("Could not save Identifier error log: " + loggingFailure);
		}
	}

	static Path saveIdentifierError(Path output, int number, String model, Throwable failure) throws IOException {
		java.nio.file.Files.createDirectories(output);
		var detail = io.github.lazybear8372.zoltraak.verifier.RequestFailureDiagnostics.describe("Identifier", failure);
		Integer batch = null;
		if (failure instanceof SourceSinkIdentifier.BatchFailure batchFailure) {
			batch = batchFailure.batch();
			if (batchFailure.invalidResponse()) {
				detail = new VerifierReport.Failure(VerifierReport.FailureType.INVALID_RESPONSE,
					batchFailure.getCause().getMessage(), null, batchFailure.rawResponse());
			}
		}
		Path diagnostic = output.resolve("identifier-" + number + ".error.json");
		JsonReports.write(diagnostic,
			new ErrorReport("identifier", model, java.time.Instant.now().toString(), batch, detail, stackTrace(failure)));
		return diagnostic;
	}

	static Path saveFlowDroidError(Path apk, Path sourceSinkXml, Throwable failure) throws IOException {
		Path diagnostic = sourceSinkXml.resolveSibling(sourceSinkXml.getFileName().toString().replaceFirst("\\.xml$", "")
			+ ".flowdroid.error.json");
		Files.createDirectories(diagnostic.toAbsolutePath().getParent());
		JsonReports.write(diagnostic, new FlowDroidErrorReport("flowdroid", java.time.Instant.now().toString(),
			apk.toString(), sourceSinkXml.toString(), failure.getClass().getName(), failure.getMessage(), stackTrace(failure)));
		return diagnostic;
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

	/** Shared lazy output stays open until both Identifier workers and review workers stop. */
	private static final class SharedJadx implements AutoCloseable {
		private final Path apk;
		private JadxOutput output;
		private IOException failure;
		private boolean closed;

		SharedJadx(Path apk) {
			this.apk = apk;
		}

		synchronized JadxOutput get() throws IOException {
			if (closed) throw new IOException("JADX output is closed.");
			if (failure != null) throw failure;
			if (output == null) {
				try {
					output = JadxOutput.decompile(apk);
				} catch (IOException failed) {
					failure = failed;
					throw failed;
				}
			}
			return output;
		}

		@Override
		public synchronized void close() throws IOException {
			closed = true;
			if (output != null) output.close();
		}
	}

	private final class Analysis implements AutoCloseable {
		private final Path apk;
		private final Path output;
		private final FlowDroidAnalysis flowDroid;
		private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
		private final ExecutorCompletionService<Classification> completed = new ExecutorCompletionService<>(workers);
		private int remaining;
		private final List<SourceSinkIdentifier> identifiers;
		private final Path sourceSinkXml;

		private Analysis(Path apk, Path output, FlowDroidAnalysis flowDroid, ApkCandidates candidates,
				List<SourceSinkIdentifier> identifiers, Path sourceSinkXml) {
			this.apk = apk;
			this.sourceSinkXml = sourceSinkXml;
			this.identifiers = identifiers;
			this.output = output;
			this.flowDroid = flowDroid;
			remaining = sourceSinkXml == null ? identifiers.size() : 1;
			var identification = progress.stage(Phase.IDENTIFICATION);
			var agents = progress.agents(Role.IDENTIFIER);
			for (int index = 0; sourceSinkXml == null && index < identifiers.size(); index++) {
				var identifier = identifiers.get(index);
				var agent = agents.get(index);
				agent.setTotalUnits(candidates.externalCalls().size() + candidates.callbacks().size());
				int number = index + 1;
				var task = identification.queue();
				completed.submit(() -> {
					try (task) {
						task.start();
						agent.start("Classifying candidates");
						boolean successful = false;
						try (var handoff = progress.handoff(Phase.PREPARATION.name(), agent.nodeId())) {
							List<BatchResponse> batches;
							try {
								batches = identifier.classify(candidates, batch -> new IdentifierLookupLog(
									output.resolve("identifier-" + number + ".batch-" + batch + ".lookups.jsonl"), identifier.model(), batch,
									path -> progress.recordArtifact(Phase.IDENTIFICATION, path)), agent::completeUnits);
							} catch (IOException | RuntimeException | Error failure) {
								writeIdentifierError(output, number, identifier.model(), failure);
								throw failure;
							}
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
			if (sourceSinkXml != null && remaining > 0) {
				remaining = 0;
				Path xml = output.resolve("identifier-1.xml");
				ISourceSinkDefinitionProvider definitions;
				try {
					Files.createDirectories(output);
					Files.copy(sourceSinkXml, xml);
					try (var input = Files.newInputStream(xml)) {
						definitions = XMLSourceSinkParser.fromStream(input);
					}
				} catch (IOException | RuntimeException | Error failure) {
					writeIdentifierError(output, 1, "External source/sink XML", failure);
					throw failure;
				}
				progress.recordArtifact(Phase.IDENTIFICATION, xml);
				Path report = output.resolve("identifier-1.taint-paths.json");
				String type = identifiers.isEmpty() ? "External source/sink XML" : identifiers.getFirst().vulnerabilityType();
				System.out.printf("[%s] External source/sink XML: %s%n", apk, xml);
				TaintPaths paths = analyze(definitions, xml, report, type);
				progress.recordArtifact(Phase.FLOWDROID, report);
				System.out.printf("[%s] FlowDroid reported %d flow(s): %s%n", apk, paths.flows().size(), report);
				return new AnalysisResult(1, report, paths);
			}
			while (remaining > 0) {
				var classification = await(completed, "an Identifier");
				remaining--;
				String name = "identifier-" + classification.number();
				String type = classification.type();
				Path xml = output.resolve(name + ".xml");
				java.util.Optional<soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinitionProvider> definitions;
				try {
					definitions = FlowDroidSourceSinkXml.export(xml, classification.batches());
				} catch (IOException | RuntimeException | Error failure) {
					writeIdentifierError(output, classification.number(), identifiers.get(classification.number() - 1).model(), failure);
					throw failure;
				}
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
						paths = analyze(definitions.get(), xml, report, type);
					}
					progress.recordArtifact(Phase.FLOWDROID, report);
					System.out.printf("[%s, %s] FlowDroid reported %d flow(s): %s%n", apk, type, paths.flows().size(), report);
					return new AnalysisResult(classification.number(), report, paths);
				}
			}
			progress.stage(Phase.FLOWDROID).seal();
			return null;
		}

		private TaintPaths analyze(ISourceSinkDefinitionProvider definitions, Path xml, Path report, String type)
				throws IOException {
			try {
				return progress.stage(Phase.FLOWDROID).track(() -> flowDroid.analyze(apk, definitions, xml, report, type));
			} catch (IOException | RuntimeException | Error failure) {
				try {
					Path diagnostic = saveFlowDroidError(apk, xml, failure);
					progress.recordArtifact(Phase.FLOWDROID, diagnostic);
					System.err.println("FlowDroid error log: " + diagnostic);
				} catch (IOException | RuntimeException loggingFailure) {
					failure.addSuppressed(loggingFailure);
					System.err.println("Could not save FlowDroid error log: " + loggingFailure);
				}
				throw failure;
			}
		}

		@Override
		public void close() {
			workers.shutdownNow();
			workers.close();
		}
	}
}
