package io.github.lazybear8372.zoltraak;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.zip.ZipFile;
import soot.jimple.infoflow.android.axml.AXmlHandler;
import soot.jimple.infoflow.android.axml.parsers.AXML20Parser;

record AndroidPlatform(Path jar, String reason) {
	private static final String JAR_NAME = "android.jar";
	private static final String PLATFORM_METADATA = "source.properties";
	private static final String NO_PLATFORM = "No Android SDK platform found. Install an SDK platform and set ANDROID_HOME to the SDK path.";

	static AndroidPlatform select(Path apk, Path suppliedJar) throws IOException {
		OptionalInt compileSdk = readCompileSdk(apk);
		if (suppliedJar != null) {
			if (!readableFile(suppliedJar)) {
				throw new IOException("Expected a readable Android platform JAR for --android-jar: " + suppliedJar);
			}
			Path jar = suppliedJar.toRealPath();
			if (compileSdk.isPresent()) {
				int apiLevel = compileSdk.getAsInt();
				verifyApiLevel(apk, jar, apiLevel);
				return new AndroidPlatform(jar, "--android-jar, verified API " + apiLevel);
			}
			return new AndroidPlatform(jar, "--android-jar, APK has no compileSdkVersion");
		}

		Path platforms = sdkPlatforms();
		if (compileSdk.isPresent()) {
			int apiLevel = compileSdk.getAsInt();
			Path jar = platforms.resolve("android-" + apiLevel).resolve(JAR_NAME);
			if (!readableFile(jar)) {
				throw new IOException("APK " + apk + " requires Android SDK API " + apiLevel + ": " + jar
					+ " is missing or unreadable. Install platforms;android-" + apiLevel
					+ " with the SDK Manager, or supply a matching --android-jar.");
			}
			if (Files.exists(jar.resolveSibling(PLATFORM_METADATA))) {
				verifyApiLevel(apk, jar, apiLevel);
			}
			return new AndroidPlatform(jar.toRealPath(), "APK compileSdkVersion " + apiLevel);
		}

		if (!Files.isDirectory(platforms)) {
			throw new IOException(NO_PLATFORM);
		}
		try (var directories = Files.list(platforms)) {
			Path platform = directories.filter(path -> path.getFileName().toString().matches("android-[1-9][0-9]{0,8}"))
				.filter(path -> readableFile(path.resolve(JAR_NAME)))
				.max(Comparator.comparingInt(AndroidPlatform::platformApiLevel))
				.orElseThrow(() -> new IOException(NO_PLATFORM));
			return new AndroidPlatform(platform.resolve(JAR_NAME).toRealPath(),
				"APK has no compileSdkVersion, highest installed API " + platformApiLevel(platform));
		}
	}

	private static OptionalInt readCompileSdk(Path apk) throws IOException {
		try (var archive = new ZipFile(apk.toFile())) {
			var manifest = archive.getEntry("AndroidManifest.xml");
			if (manifest == null) {
				throw new IOException("AndroidManifest.xml is missing.");
			}
			try (var input = archive.getInputStream(manifest)) {
				var parser = new AXML20Parser();
				parser.parseFile(input.readAllBytes());
				var root = parser.getDocument().getRootNode();
				if (root == null || !"manifest".equals(root.getTag())) {
					throw new IOException("Expected a manifest root element.");
				}
				var attribute = root.getAttribute("compileSdkVersion");
				if (attribute == null || !AXmlHandler.ANDROID_NAMESPACE.equals(attribute.getNamespace())) {
					return OptionalInt.empty();
				}
				return OptionalInt.of(parseApiLevel(String.valueOf(attribute.getValue()), "android:compileSdkVersion"));
			}
		} catch (IOException | RuntimeException failure) {
			throw new IOException("Could not read the Android manifest in " + apk + ": " + failure.getMessage(), failure);
		}
	}

	private static void verifyApiLevel(Path apk, Path jar, int expected) throws IOException {
		var metadata = jar.resolveSibling(PLATFORM_METADATA);
		var properties = new Properties();
		int actual;
		try (var input = Files.newInputStream(metadata)) {
			properties.load(input);
			actual = parseApiLevel(properties.getProperty("AndroidVersion.ApiLevel"), "AndroidVersion.ApiLevel");
		} catch (IOException | IllegalArgumentException failure) {
			throw new IOException("Cannot verify Android SDK API " + expected + " for APK " + apk + " with JAR " + jar
				+ ". Check AndroidVersion.ApiLevel in " + metadata + ".", failure);
		}
		if (actual != expected) {
			throw new IOException("APK " + apk + " declares compileSdkVersion " + expected + ", but " + jar
				+ " is Android SDK API " + actual + ".");
		}
	}

	private static int parseApiLevel(String value, String field) throws IOException {
		if (value == null || !value.matches("[1-9][0-9]{0,8}")) {
			throw new IOException("Invalid Android API level in " + field + ": " + value);
		}
		return Integer.parseInt(value);
	}

	private static int platformApiLevel(Path platform) {
		return Integer.parseInt(platform.getFileName().toString().substring("android-".length()));
	}

	private static boolean readableFile(Path path) {
		return Files.isRegularFile(path) && Files.isReadable(path);
	}

	private static Path sdkPlatforms() {
		String sdkLocation = System.getenv("ANDROID_HOME");
		if (sdkLocation == null || sdkLocation.isBlank()) {
			sdkLocation = System.getenv("ANDROID_SDK_ROOT");
		}
		Path sdk = sdkLocation == null || sdkLocation.isBlank()
			? Path.of(System.getProperty("user.home"), "Android", "Sdk")
			: Path.of(sdkLocation);
		return sdk.resolve("platforms");
	}
}
