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
import java.util.LinkedHashMap;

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
			var outputs = new ArrayList<Path>();
			for (var input : inputs.entrySet()) {
				outputs.add(writeReport(jadx.mapSlices(input.getKey(), input.getValue())));
			}
			return List.copyOf(outputs);
		}
	}

	public static Path write(Path apk, Path input, TaintPaths taintPaths) throws IOException {
		try (var jadx = JadxOutput.decompile(apk)) {
			return writeReport(jadx.mapSlices(input, taintPaths));
		}
	}

	static Report map(Path apk, Path input, TaintPaths taintPaths, JadxMethodIndex index) throws IOException {
		Path recordedApk = Path.of(taintPaths.apk());
		if (Files.isRegularFile(recordedApk) && !Files.isSameFile(recordedApk, apk)
			&& Files.mismatch(recordedApk, apk) >= 0) {
			throw new IOException("The selected APK does not match the taint report APK: " + recordedApk);
		}
		var flows = new ArrayList<Flow>();
		for (var group : MethodReviewGroups.collect(taintPaths.flows())) {
			var slices = new ArrayList<Slice>();
			for (String signature : group.methods.stream().sorted().toList()) {
				var match = index.find(signature);
				slices.add(new Slice(signature, match.status(), match.method(), List.of()));
			}
			var pairs = new LinkedHashMap<EndpointPair, List<Integer>>();
			for (int number : group.originalFlows) {
				var original = taintPaths.flows().get(number - 1);
				pairs.computeIfAbsent(new EndpointPair(original.source(), original.sink()), ignored -> new ArrayList<>()).add(number);
			}
			// Unknown signatures cannot be used to deduplicate or absorb another flow.
			var first = taintPaths.flows().get(group.originalFlows.getFirst() - 1);
			if (first.path().isEmpty() || first.path().stream().anyMatch(step -> step.methodSignature() == null
				|| step.methodSignature().isBlank())) slices = new ArrayList<>(slice(first.path(), index));
			var endpoints = pairs.entrySet().stream()
				.map(entry -> new SourceSinkPair(entry.getKey().source(), entry.getKey().sink(), entry.getValue())).toList();
			flows.add(new Flow(slices, endpoints));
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

	private record EndpointPair(Endpoint source, Endpoint sink) { }

	public record SourceSinkPair(Endpoint source, Endpoint sink, List<Integer> originalFlowNumbers) {
		public SourceSinkPair {
			originalFlowNumbers = List.copyOf(originalFlowNumbers);
		}
	}

	public record Flow(List<Slice> slices, List<SourceSinkPair> sourceSinkPairs) {
		public Flow {
			slices = List.copyOf(slices);
			sourceSinkPairs = List.copyOf(sourceSinkPairs);
		}

		public Flow(Endpoint source, Endpoint sink, List<Slice> slices) {
			this(slices, List.of(new SourceSinkPair(source, sink, List.of())));
		}
	}

	public record Report(String apk, String jadxVersion, String vulnerabilityType, String taintPaths, List<Flow> flows) {
		public Report {
			flows = List.copyOf(flows);
		}
	}
}
