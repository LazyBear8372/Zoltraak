package io.github.lazybear8372.zoltraak.mapping;

import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.mapping.JavaMethodSlices.Status;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.ResourceBundle;

public final class JadxOutput implements AutoCloseable {
	private final Path apk;
	private final Path directory;
	private final JadxMethodIndex methods;
	private boolean closed;

	private JadxOutput(Path apk, Path directory) throws IOException {
		this.apk = apk;
		this.directory = directory;
		methods = new JadxMethodIndex(directory.resolve("sources"));
	}

	public static JadxOutput decompile(Path apk) throws IOException {
		String version = version();
		Path jar = Path.of("target", "jadx-" + version, "lib", "jadx-" + version + "-all.jar");
		if (!Files.isRegularFile(jar)) {
			throw new IOException("JADX was not found at " + jar + ". Run ./mvnw generate-resources.");
		}
		Path directory = Files.createTempDirectory("zoltraak-jadx-");
		try {
			run(apk, jar, directory);
			return new JadxOutput(apk, directory);
		} catch (IOException | RuntimeException failure) {
			try {
				deleteDirectory(directory);
			} catch (IOException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	public static String version() {
		return ResourceBundle.getBundle("zoltraak-jadx", Locale.ROOT).getString("version");
	}

	public Path apk() {
		return apk;
	}

	public JavaMethodSlices.Report mapSlices(Path input, TaintPaths taintPaths) throws IOException {
		return JavaMethodSlices.map(apk, input, taintPaths, methods);
	}

	public MethodCode findJavaMethod(String originalClassName, String signature) throws IOException {
		var match = methods.find(originalClassName, signature);
		return new MethodCode(match.status(), match.code());
	}

	public record MethodCode(Status status, String code) {
	}

	private static void run(Path apk, Path jar, Path directory) throws IOException {
		String executable = File.separatorChar == '\\' ? "java.exe" : "java";
		Path java = Path.of(System.getProperty("java.home"), "bin", executable);
		Path log = directory.resolve("jadx.log");
		var builder = new ProcessBuilder(java.toString(), "-cp", jar.toAbsolutePath().toString(), "jadx.cli.JadxCLI",
			"--config", "none", "--no-res", "--output-format", "json", "--log-level", "error",
			"--no-inline-methods", "--no-inline-anonymous", "--no-inline-kotlin-lambda", "--no-move-inner-classes",
			"--output-dir", directory.toString(), apk.toAbsolutePath().toString());
		builder.environment().put("JADX_CONFIG_DIR", directory.resolve("config").toString());
		builder.environment().put("JADX_CACHE_DIR", directory.resolve("cache").toString());
		builder.environment().put("JADX_TMP_DIR", directory.resolve("tmp").toString());
		var process = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
		int exit;
		try {
			exit = process.waitFor();
		} catch (InterruptedException failure) {
			process.destroyForcibly().onExit().join();
			Thread.currentThread().interrupt();
			throw new IOException("JADX was interrupted for " + apk, failure);
		}
		if (!Files.isRegularFile(directory.resolve("sources").resolve("mapping.json"))) {
			try (var lines = Files.lines(log)) {
				String details = String.join(System.lineSeparator(), lines.limit(8).toList());
				throw new IOException("JADX did not produce mapping.json for " + apk + " (exit " + exit + ")"
					+ System.lineSeparator() + details);
			}
		}
		if (exit != 0) {
			System.err.printf("JADX reported errors for %s (exit %d). Using the available method output.%n", apk, exit);
		}
	}

	@Override
	public synchronized void close() throws IOException {
		if (!closed) {
			deleteDirectory(directory);
			closed = true;
		}
	}

	private static void deleteDirectory(Path directory) throws IOException {
		try (var files = Files.walk(directory)) {
			for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(path);
			}
		}
	}
}
