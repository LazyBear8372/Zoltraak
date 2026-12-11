package io.github.lazybear8372.zoltraak;

import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifiers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
				System.out.printf("Prepared %d Identifier(s) for %d APK(s).%n",
					configured.identifiers().size(), apks.size());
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
