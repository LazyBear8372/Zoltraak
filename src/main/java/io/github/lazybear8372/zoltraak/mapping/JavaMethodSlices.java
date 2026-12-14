package io.github.lazybear8372.zoltraak.mapping;

import io.github.lazybear8372.zoltraak.JsonReports;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.Endpoint;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.PathStep;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class JavaMethodSlices {
	public static final String TAINT_PATHS_SUFFIX = "taint-paths.json";
	public static final String JAVA_SLICES_SUFFIX = "java-slices.json";

	private JavaMethodSlices() {
	}

	public static List<Path> write(Path apk, Map<Path, TaintPaths> inputs) throws IOException {
		if (inputs.isEmpty()) {
			return List.of();
		}
		try (var jadx = JadxOutput.decompile(apk)) {
			var index = new JadxMethodIndex(jadx.sources());
			var outputs = new ArrayList<Path>();
			for (var input : inputs.entrySet()) {
				outputs.add(writeReport(map(apk, input.getKey(), input.getValue(), index)));
			}
			return List.copyOf(outputs);
		}
	}

	public static Path write(Path apk, Path input, TaintPaths taintPaths) throws IOException {
		try (var jadx = JadxOutput.decompile(apk)) {
			return writeReport(map(apk, input, taintPaths, new JadxMethodIndex(jadx.sources())));
		}
	}

	static Report map(Path apk, Path input, TaintPaths taintPaths, JadxMethodIndex index) throws IOException {
		Path recordedApk = Path.of(taintPaths.apk());
		if (Files.isRegularFile(recordedApk) && !Files.isSameFile(recordedApk, apk)
			&& Files.mismatch(recordedApk, apk) >= 0) {
			throw new IOException("The selected APK does not match the taint report APK: " + recordedApk);
		}
		var flows = new ArrayList<Flow>();
		for (var flow : taintPaths.flows()) {
			flows.add(new Flow(flow.source(), flow.sink(), slice(flow.path(), index)));
		}
		return new Report(apk.toString(), JadxOutput.version(), taintPaths.vulnerabilityType(), input.toString(), flows);
	}

	public static Path writeReport(Report report) throws IOException {
		Path input = Path.of(report.taintPaths());
		String name = input.getFileName().toString();
		if (!name.endsWith(TAINT_PATHS_SUFFIX)) {
			throw new IllegalArgumentException("Expected a taint-paths.json report: " + input);
		}
		String prefix = name.substring(0, name.length() - TAINT_PATHS_SUFFIX.length());
		Path output = input.resolveSibling(prefix + JAVA_SLICES_SUFFIX);
		JsonReports.write(output, report);
		return output;
	}

	static List<Slice> slice(List<PathStep> path, JadxMethodIndex index) throws IOException {
		var slices = new ArrayList<Slice>();
		for (int start = 0; start < path.size();) {
			String signature = path.get(start).methodSignature();
			int end = start + 1;
			while (signature != null && !signature.isBlank() && end < path.size()
				&& signature.equals(path.get(end).methodSignature())) {
				end++;
			}
			var match = index.find(signature);
			slices.add(new Slice(signature, match.status(), match.method(), List.copyOf(path.subList(start, end))));
			start = end;
		}
		return List.copyOf(slices);
	}

	public enum Status {
		MAPPED, MISSING_SIGNATURE, INVALID_SIGNATURE, NOT_FOUND, AMBIGUOUS, NO_JAVA_CODE
	}

	public record JavaMethod(String className, String originalClassName, String signature) {
	}

	public record Slice(String methodSignature, Status status, JavaMethod javaMethod, List<PathStep> steps) {
	}

	public record Flow(Endpoint source, Endpoint sink, List<Slice> slices) {
	}

	public record Report(String apk, String jadxVersion, String vulnerabilityType, String taintPaths, List<Flow> flows) {
		public Report {
			flows = List.copyOf(flows);
		}
	}
}
