package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.auditor.AuditWorkflow;
import io.github.lazybear8372.zoltraak.auditor.AuditorAgent;
import io.github.lazybear8372.zoltraak.auditor.FinalAuditReport;
import io.github.lazybear8372.zoltraak.flowdroid.FlowDroidAnalysis;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidateExtractor;
import io.github.lazybear8372.zoltraak.identifier.FlowDroidSourceSinkXml;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifiers;
import io.github.lazybear8372.zoltraak.mapping.JadxMcpServer;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import io.github.lazybear8372.zoltraak.verifier.VerifierAgent;
import io.github.lazybear8372.zoltraak.verifier.VerifierReport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Main {
	private static final String USAGE = "Usage: Zoltraak [--apk <path>] [--dynamic] [--taint-paths <taint-paths.json>] [--serve-jadx-mcp]";

	private Main() {
	}

	public static void main(String[] args) {
		try {
			Options options = parseOptions(args);
			if (options.taintPaths() != null || options.serveJadxMcp()) {
				replay(options);
				return;
			}
			List<Path> apks = selectApks(options.apkPath());
			Path configuration = Path.of("agents.yaml");
			if (Files.notExists(configuration)) {
				throw new IllegalArgumentException("Copy agents.example.yaml to agents.yaml and set apiKey.");
			}
			var agentYaml = AgentYaml.read(configuration);
			var verifiers = VerifierAgent.fromYaml(agentYaml);
			var auditors = AuditorAgent.fromYaml(agentYaml);
			if (verifiers.isEmpty() && !auditors.isEmpty()) {
				throw new IllegalArgumentException("Configure at least one Verifier to use Auditor agents.");
			}
			if (options.dynamic() && verifiers.isEmpty()) {
				throw new IllegalArgumentException("Configure at least one Verifier to use --dynamic.");
			}
			var devices = options.dynamic() ? AndroidDevices.discover() : AndroidDevices.disabled();
			boolean reviewFailed = false;
			try (SourceSinkIdentifiers configured = SourceSinkIdentifiers.fromYaml(agentYaml)) {
				Path androidJar = findAndroidJar();
				ApkCandidateExtractor extractor = new ApkCandidateExtractor(androidJar);
				FlowDroidAnalysis flowDroid = new FlowDroidAnalysis(androidJar);
				Path outputRoot = Path.of("target", "source-sinks");
				Files.createDirectories(outputRoot);
				Path runDirectory = Files.createTempDirectory(outputRoot, "run-");
				System.out.printf("Prepared %d Identifier(s) for %d APK(s).%n",
					configured.identifiers().size(), apks.size());
				for (Path apk : apks) {
					if (options.dynamic()) {
						devices.install(apk);
					}
					var candidates = extractor.extract(apk);
					Path apkOutput = runDirectory.resolve(apk.getFileName());
					var reports = new LinkedHashMap<Path, TaintPaths>();
					System.out.printf("%s: %d external API candidate(s), %d callback candidate(s).%n",
						apk, candidates.externalCalls().size(), candidates.callbacks().size());
					for (int index = 0; index < configured.identifiers().size(); index++) {
						var identifier = configured.identifiers().get(index);
						var batches = identifier.classify(candidates);
						String outputName = "identifier-" + (index + 1);
						Path xml = apkOutput.resolve(outputName + ".xml");
						var definitions = FlowDroidSourceSinkXml.export(xml, batches);
						for (var batch : batches) {
							System.out.printf("[%s, %s] %s%n", apk, identifier.vulnerabilityType(), batch.text());
						}
						System.out.printf("[%s, %s] %s%n", apk, identifier.vulnerabilityType(),
							definitions.isPresent() ? "FlowDroid XML: " + xml : "No source or sink positions to export.");
						if (definitions.isPresent()) {
							Path report = apkOutput.resolve(outputName + ".taint-paths.json");
							var taintPaths = flowDroid.analyze(apk, definitions.get(), xml, identifier.vulnerabilityType());
							JsonReports.write(report, taintPaths);
							reports.put(report, taintPaths);
							System.out.printf("[%s, %s] FlowDroid reported %d flow(s): %s%n",
								apk, identifier.vulnerabilityType(), taintPaths.flows().size(), report);
						}
					}
					reviewFailed |= mapAndVerify(apk, reports, verifiers, auditors, devices);
				}
			}
			if (reviewFailed) {
				System.exit(1);
			}
		} catch (IOException | IllegalArgumentException failure) {
			System.err.println(failure.getMessage());
			System.exit(1);
		}
	}

	private static boolean mapAndVerify(Path apk, Map<Path, TaintPaths> reports, List<VerifierAgent> verifiers,
		List<AuditorAgent> auditors, AndroidDevices devices)
		throws IOException {
		if (verifiers.isEmpty()) {
			for (Path output : JavaMethodSlices.write(apk, reports)) {
				System.out.println("Java method slices: " + output);
			}
			return false;
		}
		if (reports.isEmpty()) {
			return false;
		}
		boolean failed = false;
		try (var server = JadxMcpServer.startForMapping(apk)) {
			int nextVerifier = 0;
			int nextAuditor = 0;
			for (var report : reports.entrySet()) {
				var slices = server.mapSlices(report.getKey(), report.getValue());
				Path output = JavaMethodSlices.writeReport(slices);
				System.out.println("Java method slices: " + output);
				for (int index = 0; index < slices.flows().size(); index++) {
					var verifier = verifiers.get(nextVerifier);
					var flow = slices.flows().get(index);
					String type = slices.vulnerabilityType();
					var finding = verifier.review(output, index + 1, type, flow, server, devices);
					var auditor = auditors.isEmpty() ? null : auditors.get(nextAuditor);
					AuditWorkflow.Result result = null;
					if (auditor != null) {
						result = AuditWorkflow.run(finding, reportObject -> auditor.audit(type, flow, reportObject, server, devices),
							(previous, feedback) -> verifier.revise(previous, feedback, type, flow, server, devices));
						finding = result.report();
						nextAuditor = (nextAuditor + 1) % auditors.size();
					}
					Path saved = finding.writeBeside(output);
					System.out.printf("[%s, %s] Verifier %s (%s) %s: %s%n",
						apk, slices.vulnerabilityType(), verifier.id(), verifier, finding.status(), saved);
					failed |= finding.status() == VerifierReport.Status.FAILED;
					if (result != null) {
						Path markdown = FinalAuditReport.writeBeside(output, type, flow, auditor, result);
						System.out.printf("[%s, %s] Auditor %s %s: %s%n", apk, type, auditor, result.outcome(), markdown);
						failed |= result.outcome() == AuditWorkflow.Outcome.AUDIT_FAILED;
					}
					nextVerifier = (nextVerifier + 1) % verifiers.size();
				}
			}
		}
		return failed;
	}

	private static void replay(Options options) throws IOException {
		Path input = options.taintPaths();
		TaintPaths taintPaths = input == null ? null : JsonReports.read(input, TaintPaths.class);
		Path apk = options.apkPath();
		if (apk == null) {
			if (taintPaths == null) {
				throw new IllegalArgumentException("Supply --apk or --taint-paths with --serve-jadx-mcp.");
			}
			apk = Path.of(taintPaths.apk());
		}
		apk = requireApk(apk);
		if (!options.serveJadxMcp()) {
			System.out.println("Java method slices: " + JavaMethodSlices.write(apk, input, taintPaths));
			return;
		}
		try (var server = JadxMcpServer.start(apk)) {
			if (taintPaths != null) {
				System.out.println("Java method slices: " + server.writeSlices(input, taintPaths));
			}
			System.out.printf("JADX MCP for %s: %s%n", apk, server.endpoint());
			waitForMcpServer(server);
		}
	}

	private static void waitForMcpServer(JadxMcpServer server) {
		Thread shutdown = new Thread(() -> {
			try {
				server.close();
			} catch (IOException failure) {
				System.err.println(failure.getMessage());
			}
		}, "stop-jadx-mcp");
		Runtime runtime = Runtime.getRuntime();
		runtime.addShutdownHook(shutdown);
		try {
			server.awaitShutdown();
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
		} finally {
			try {
				runtime.removeShutdownHook(shutdown);
			} catch (IllegalStateException ignored) {
				// The JVM is already running its shutdown hooks.
			}
		}
	}

	private static Options parseOptions(String[] args) {
		Path apkPath = null;
		Path taintPaths = null;
		boolean serveJadxMcp = false;
		boolean dynamic = false;
		for (int index = 0; index < args.length; index++) {
			switch (args[index]) {
				case "--apk" -> {
					if (apkPath != null || index + 1 == args.length) {
						throw new IllegalArgumentException(USAGE);
					}
					index++;
					apkPath = Path.of(args[index]);
				}
				case "--taint-paths" -> {
					if (taintPaths != null || index + 1 == args.length) {
						throw new IllegalArgumentException(USAGE);
					}
					taintPaths = Path.of(args[++index]);
					if (!taintPaths.toString().endsWith(JavaMethodSlices.TAINT_PATHS_SUFFIX)) {
						throw new IllegalArgumentException("Expected a taint-paths.json report: " + taintPaths);
					}
				}
				case "--serve-jadx-mcp" -> serveJadxMcp = true;
				case "--dynamic" -> dynamic = true;
				default -> throw new IllegalArgumentException(USAGE);
			}
		}
		if (dynamic && (taintPaths != null || serveJadxMcp)) {
			throw new IllegalArgumentException("--dynamic requires the Verifier workflow.");
		}
		return new Options(apkPath, taintPaths, serveJadxMcp, dynamic);
	}

	private static Path findAndroidJar() throws IOException {
		String sdkLocation = System.getenv("ANDROID_HOME");
		if (sdkLocation == null || sdkLocation.isBlank()) {
			sdkLocation = System.getenv("ANDROID_SDK_ROOT");
		}
		Path sdk = sdkLocation == null || sdkLocation.isBlank()
			? Path.of(System.getProperty("user.home"), "Android", "Sdk")
			: Path.of(sdkLocation);
		Path platforms = sdk.resolve("platforms");
		String message = "No Android SDK platform found. Install an SDK platform and set ANDROID_HOME to the SDK path.";
		if (!Files.isDirectory(platforms)) {
			throw new IllegalArgumentException(message);
		}
		try (var directories = Files.list(platforms)) {
			return directories.filter(path -> path.getFileName().toString().matches("android-[0-9]{1,8}"))
				.filter(path -> Files.isRegularFile(path.resolve("android.jar")))
				.max(Comparator.comparingInt(path -> Integer.parseInt(path.getFileName().toString().substring(8))))
				.map(path -> path.resolve("android.jar"))
				.orElseThrow(() -> new IllegalArgumentException(message));
		}
	}

	private static List<Path> selectApks(Path apk) throws IOException {
		if (apk != null) {
			return List.of(requireApk(apk));
		}

		try (var files = Files.list(Path.of("apks"))) {
			List<Path> apks = files.filter(Main::hasApkExtension)
				.filter(Files::isRegularFile)
				.sorted()
				.toList();
			if (apks.isEmpty()) {
				throw new IllegalArgumentException("No APK files found in apks/. Add an APK or use --apk <path>.");
			}
			return apks;
		}
	}

	private static Path requireApk(Path apk) {
		if (!hasApkExtension(apk) || !Files.isRegularFile(apk) || !Files.isReadable(apk)) {
			throw new IllegalArgumentException("Expected a readable APK file: " + apk);
		}
		return apk;
	}

	private static boolean hasApkExtension(Path file) {
		Path name = file.getFileName();
		return name != null && name.toString().toLowerCase(Locale.ROOT).endsWith(".apk");
	}

	private record Options(Path apkPath, Path taintPaths, boolean serveJadxMcp, boolean dynamic) {
	}
}
