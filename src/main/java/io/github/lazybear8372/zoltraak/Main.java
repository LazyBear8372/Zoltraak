package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.flowdroid.FlowDroidAnalysis;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidateExtractor;
import io.github.lazybear8372.zoltraak.identifier.FlowDroidSourceSinkXml;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifiers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public final class Main {
	private static final String USAGE = "Usage: Zoltraak [--apk <path>]";

	private Main() {
	}

	public static void main(String[] args) {
		try {
			Options options = parseOptions(args);
			List<Path> apks = selectApks(options.apkPath());
			Path configuration = Path.of("agents.yaml");
			if (Files.notExists(configuration)) {
				throw new IllegalArgumentException("Copy agents.example.yaml to agents.yaml and set apiKey.");
			}
			try (SourceSinkIdentifiers configured = SourceSinkIdentifiers.load(configuration)) {
				Path androidJar = findAndroidJar();
				ApkCandidateExtractor extractor = new ApkCandidateExtractor(androidJar);
				FlowDroidAnalysis flowDroid = new FlowDroidAnalysis(androidJar);
				Path outputRoot = Path.of("target", "source-sinks");
				Files.createDirectories(outputRoot);
				Path runDirectory = Files.createTempDirectory(outputRoot, "run-");
				System.out.printf("Prepared %d Identifier(s) for %d APK(s).%n",
					configured.identifiers().size(), apks.size());
				for (Path apk : apks) {
					var candidates = extractor.extract(apk);
					Path apkOutput = runDirectory.resolve(apk.getFileName());
					System.out.printf("%s: %d external API candidate(s), %d callback candidate(s).%n",
						apk, candidates.externalCalls().size(), candidates.callbacks().size());
					for (int index = 0; index < configured.identifiers().size(); index++) {
						var identifier = configured.identifiers().get(index);
						var batches = identifier.classify(candidates);
						String outputName = "identifier-" + (index + 1);
						Path xml = apkOutput.resolve(outputName + ".xml");
						boolean written = FlowDroidSourceSinkXml.write(xml, batches);
						for (var batch : batches) {
							System.out.printf("[%s, %s] %s%n", apk, identifier.vulnerabilityType(), batch.text());
						}
						System.out.printf("[%s, %s] %s%n", apk, identifier.vulnerabilityType(),
							written ? "FlowDroid XML: " + xml : "No source or sink positions to export.");
						if (written) {
							Path report = apkOutput.resolve(outputName + ".taint-paths.json");
							int flowCount = flowDroid.analyze(apk, xml, identifier.vulnerabilityType(), report);
							System.out.printf("[%s, %s] FlowDroid reported %d flow(s): %s%n",
								apk, identifier.vulnerabilityType(), flowCount, report);
						}
					}
				}
			}
		} catch (IOException | IllegalArgumentException failure) {
			System.err.println(failure.getMessage());
			System.exit(1);
		}
	}

	private static Options parseOptions(String[] args) {
		Path apkPath = null;
		for (int index = 0; index < args.length; index++) {
			switch (args[index]) {
				case "--apk" -> {
					if (apkPath != null || index + 1 == args.length) {
						throw new IllegalArgumentException(USAGE);
					}
					index++;
					apkPath = Path.of(args[index]);
				}
				default -> throw new IllegalArgumentException(USAGE);
			}
		}
		return new Options(apkPath);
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
			if (!hasApkExtension(apk) || !Files.isRegularFile(apk) || !Files.isReadable(apk)) {
				throw new IllegalArgumentException("Expected a readable APK file: " + apk);
			}
			return List.of(apk);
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

	private static boolean hasApkExtension(Path file) {
		Path name = file.getFileName();
		return name != null && name.toString().toLowerCase(Locale.ROOT).endsWith(".apk");
	}

	private record Options(Path apkPath) {
	}
}
