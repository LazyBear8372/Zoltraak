package io.github.lazybear8372.zoltraak.identifier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.identifier.ApkCandidates.MethodSignature;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public record IdentifierPrompt(String vulnerabilityType, String additionalPrompt, List<Candidate> candidates) {
	private static final String INSTRUCTIONS = """
		You are an Android application security analyst specializing in static data-flow analysis.
		Your role is to identify which parameters and return values of the supplied API calls and app callbacks
		are candidate sources or sinks for static data-flow analysis.
		Use this analysis description as the classification criterion:
		%s%s

		Each candidate is a method call or an app callback.
		The method descriptor contains the parameter types followed by the return type.
		For method calls with declarationResolved set to false, the method is the DEX call reference.
		The referenced class may inherit the method from an unavailable declaration class.
		A source is a position where the data of interest enters the flow.
		A sink is a position where that data is used in the way described above.
		Prioritize recall over precision. Include plausible source and sink positions even if you are uncertain,
		as long as the analysis description and the method's role support the classification.
		Downstream taint analysis will check whether paths that include the selected positions represent vulnerable flows.
		Classify from the supplied signatures, descriptors, known API semantics, and analysis criterion.
		Actual vulnerability verification belongs to downstream reviewers.

		Return a JSON object with exactly one result for each supplied candidateId.
		Each result gives its positions, using lower-case role "source" or "sink".
		Use target "parameter" with a zero-based parameterIndex, or target "return" without parameterIndex.
		Use parameterIndex values from 0 to 128 that exist in the descriptor, and only label non-void returns.
		For callbacks, label parameters only as sources and return values only as sinks.
		Use an empty positions array when no position can be assigned.
		Return only JSON, for example:
		{"results":[{"candidateId":1,"positions":[{"role":"sink","target":"parameter","parameterIndex":1}]}]}
		""";

	private static final int BATCH_SIZE = 20;
	private static final ObjectMapper JSON = new ObjectMapper();

	static List<IdentifierPrompt> batches(String vulnerabilityType, String additionalPrompt, ApkCandidates extracted) {
		List<Candidate> candidates = new ArrayList<>();
		for (ApkCandidates.ExternalCall call : extracted.externalCalls()) {
			candidates.add(new Candidate(candidates.size() + 1, "methodCall", call.method(), List.of(), call.declarationResolved(),
				call.callers().stream().map(MethodLookup::of).toList()));
		}
		for (ApkCandidates.Callback callback : extracted.callbacks()) {
			candidates.add(new Candidate(candidates.size() + 1, "callback",
				callback.implementation(), callback.externalDeclarations(), true));
		}

		List<IdentifierPrompt> prompts = new ArrayList<>();
		for (int start = 0; start < candidates.size(); start += BATCH_SIZE) {
			int end = Math.min(start + BATCH_SIZE, candidates.size());
			prompts.add(new IdentifierPrompt(vulnerabilityType, additionalPrompt,
				List.copyOf(candidates.subList(start, end))));
		}
		return prompts;
	}

	String instructions() {
		String guidance = additionalPrompt.isBlank() ? ""
			: "\n\nApply this additional classification guidance while following the output rules below.\n" + additionalPrompt;
		return INSTRUCTIONS.formatted(vulnerabilityType, guidance);
	}

	String input() throws JsonProcessingException {
		var signatures = candidates.stream().map(candidate -> new SignatureCandidate(candidate.candidateId(),
			candidate.callType(), candidate.method(), candidate.externalDeclarations(), candidate.declarationResolved())).toList();
		return JSON.writeValueAsString(Map.of("candidates", signatures));
	}

	String retryInput(String response, String validationError) throws JsonProcessingException {
		var input = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(input());
		input.put("previousResponse", response);
		input.put("validationError", validationError);
		return JSON.writeValueAsString(input);
	}

	private record SignatureCandidate(int candidateId, String callType, MethodSignature method,
		List<MethodSignature> externalDeclarations, boolean declarationResolved) { }

	public record Candidate(int candidateId, String callType, MethodSignature method,
		List<MethodSignature> externalDeclarations, boolean declarationResolved, List<MethodLookup> callers) {
		public Candidate(int candidateId, String callType, MethodSignature method,
				List<MethodSignature> externalDeclarations, boolean declarationResolved) {
			this(candidateId, callType, method, externalDeclarations, declarationResolved, List.of());
		}

		@com.fasterxml.jackson.annotation.JsonProperty
		public MethodLookup javaMethod() {
			return MethodLookup.of(method);
		}
	}

	public record MethodLookup(String originalClassName, String signature) {
		static MethodLookup of(MethodSignature method) {
			String owner = method.owner();
			String className = owner.startsWith("L") && owner.endsWith(";") ? owner.substring(1, owner.length() - 1) : owner;
			return new MethodLookup(className.replace('/', '.'), method.name() + method.descriptor());
		}
	}
}
