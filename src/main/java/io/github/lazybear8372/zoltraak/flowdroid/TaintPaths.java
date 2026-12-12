package io.github.lazybear8372.zoltraak.flowdroid;

import java.util.List;
import java.util.Objects;

public record TaintPaths(String apk, String vulnerabilityType, String sourceSinkXml, List<TaintFlow> flows) {
	public TaintPaths {
		Objects.requireNonNull(apk, "apk");
		flows = List.copyOf(flows);
	}

	public record TaintFlow(Endpoint source, Endpoint sink, List<PathStep> path) {
		public TaintFlow {
			path = List.copyOf(path);
		}
	}

	public record Endpoint(String methodSignature, PathStep statement) {
	}

	public record PathStep(String methodSignature, String jimple) {
	}
}
