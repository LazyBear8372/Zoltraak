package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices;
import io.github.lazybear8372.zoltraak.agentcommon.JadxMcpServer;
import io.github.lazybear8372.zoltraak.auditor.AuditorAgent;
import io.github.lazybear8372.zoltraak.flowdroid.FlowDroidAnalysis;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidateExtractor;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifiers;
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices;
import io.github.lazybear8372.zoltraak.verifier.VerifierAgent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Main {
	private static final String USAGE = "Usage: Zoltraak [--apk <path>] [--android-jar <path>] [--dynamic]"
		+ " [--taint-paths <taint-paths.json>] [--serve-jadx-mcp]";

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
			Map<Path, AndroidPlatform> platforms = new LinkedHashMap<>();
			for (Path apk : apks) {
				platforms.put(apk, AndroidPlatform.select(apk, options.androidJar()));
			}
			var devices = options.dynamic() ? AndroidDevices.discover() : AndroidDevices.disabled();
			var pipeline = new ApkPipeline(verifiers, auditors, devices);
			boolean reviewFailed = false;
			try (SourceSinkIdentifiers configured = SourceSinkIdentifiers.fromYaml(agentYaml)) {
				Map<Path, ApkCandidateExtractor> extractors = new HashMap<>();
				Path outputRoot = Path.of("target", "source-sinks");
				Files.createDirectories(outputRoot);
				Path runDirectory = Files.createTempDirectory(outputRoot, "run-");
				System.out.printf("Prepared %d Identifier(s) for %d APK(s).%n",
					configured.identifiers().size(), apks.size());
				for (var entry : platforms.entrySet()) {
					Path apk = entry.getKey();
					AndroidPlatform platform = entry.getValue();
					Path jar = platform.jar();
					System.out.printf("[%s] Android SDK JAR: %s (%s)%n", apk, jar, platform.reason());
					var extractor = extractors.get(jar);
					if (extractor == null) {
						extractor = new ApkCandidateExtractor(jar);
						extractors.put(jar, extractor);
					}
					var flowDroid = new FlowDroidAnalysis(jar);
					if (options.dynamic()) {
						devices.install(apk);
					}
					var candidates = extractor.extract(apk);
					Path apkOutput = runDirectory.resolve(apk.getFileName());
					System.out.printf("%s: %d external API candidate(s), %d callback candidate(s).%n",
						apk, candidates.externalCalls().size(), candidates.callbacks().size());
					reviewFailed |= pipeline.run(apk, apkOutput, flowDroid, candidates, configured.identifiers());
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
		try (var jadx = JadxOutput.decompile(apk)) {
			if (taintPaths != null) {
				System.out.println("Java method slices: " + JavaMethodSlices.writeReport(jadx.mapSlices(input, taintPaths)));
			}
			JadxMcpServer.serve(jadx);
		}
	}

	private static Options parseOptions(String[] args) {
		Path apkPath = null;
		Path androidJar = null;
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
				case "--android-jar" -> {
					if (androidJar != null || index + 1 == args.length || args[index + 1].startsWith("--")) {
						throw new IllegalArgumentException(USAGE);
					}
					androidJar = Path.of(args[++index]);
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
		boolean replay = taintPaths != null || serveJadxMcp;
		if (dynamic && replay) {
			throw new IllegalArgumentException("--dynamic requires the Verifier workflow.");
		}
		if (androidJar != null && replay) {
			throw new IllegalArgumentException("--android-jar requires the APK analysis workflow.");
		}
		return new Options(apkPath, androidJar, taintPaths, serveJadxMcp, dynamic);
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

	private record Options(Path apkPath, Path androidJar, Path taintPaths, boolean serveJadxMcp, boolean dynamic) {
	}
}
