package io.github.lazybear8372.zoltraak.agentcommon;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.IntegerEntry;
import java.lang.classfile.constantpool.LongEntry;
import java.lang.reflect.AccessFlag;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

final class AndroidFlagLookup {
	static final String FLAG_TOOL = "get_android_flag_constants";
	private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+");
	private static final Pattern VALUE = Pattern.compile("[+-]?(?:0[xX][0-9a-fA-F]{1,16}|[0-9]{1,20})");
	private static final ObjectMapper JSON = new ObjectMapper();
	private final Path androidJar;

	AndroidFlagLookup(Path androidJar) {
		this.androidJar = androidJar;
	}

	static Tool definition(ToolAnnotations annotations) {
		var schema = Map.<String, Object>of("type", "object", "properties", Map.of(
			"className", Map.of("type", "string", "description", "Fully qualified class declaring the constants; use $ for nested classes."),
			"value", Map.of("type", "string", "description", "Integer as decimal text or hexadecimal text with a 0x prefix.")),
			"required", List.of("className", "value"), "additionalProperties", false);
		return Tool.builder(FLAG_TOOL, schema)
			.description("Look up exact and individual bit candidates among public integer constants declared in the selected Android SDK class.")
			.annotations(annotations).build();
	}

	String lookup(Map<String, Object> arguments) throws IOException {
		if (arguments == null || arguments.size() != 2 || !(arguments.get("className") instanceof String className)
			|| !CLASS_NAME.matcher(className).matches() || !(arguments.get("value") instanceof String value)) {
			throw new IllegalArgumentException("Supply a fully qualified className and a decimal or hexadecimal value as text.");
		}
		var number = parseValue(value);
		var exact = new ArrayList<Match>();
		var bits = new ArrayList<Match>();
		for (var constant : constants(className)) {
			boolean isInt = constant.type().equals("int");
			if (isInt && number.bitLength() > (number.signum() < 0 ? 31 : 32)) {
				continue;
			}
			long mask = isInt ? Integer.toUnsignedLong(number.intValue()) : number.longValue();
			long flag = constant.bits();
			var match = new Match(constant.name(), constant.type(), "0x" + Long.toHexString(flag));
			if (mask == flag) {
				exact.add(match);
			} else if (Long.bitCount(flag) == 1 && (mask & flag) != 0) {
				bits.add(match);
			}
		}
		return JSON.writeValueAsString(new Result(className, value, exact, bits));
	}

	private List<Constant> constants(String className) throws IOException {
		try (var jar = new JarFile(androidJar.toFile())) {
			var entry = jar.getJarEntry(className.replace('.', '/') + ".class");
			if (entry == null) {
				throw new IllegalArgumentException("Class is missing from the selected android.jar: " + className);
			}
			try (var input = jar.getInputStream(entry)) {
				var type = ClassFile.of().parse(input.readAllBytes());
				var constants = new ArrayList<Constant>();
				for (var field : type.fields()) {
					var access = field.flags();
					if (!access.has(AccessFlag.PUBLIC) || !access.has(AccessFlag.STATIC) || !access.has(AccessFlag.FINAL)
						|| !(field.fieldType().equalsString("I") || field.fieldType().equalsString("J"))) {
						continue;
					}
					var value = field.findAttribute(Attributes.constantValue()).orElse(null);
					if (value != null) {
						String name = field.fieldName().stringValue();
						switch (value.constant()) {
							case IntegerEntry integer -> constants.add(new Constant(name, "int", Integer.toUnsignedLong(integer.intValue())));
							case LongEntry longer -> constants.add(new Constant(name, "long", longer.longValue()));
							default -> { }
						}
					}
				}
				constants.sort(Comparator.comparing(Constant::name));
				return constants;
			}
		}
	}

	private static BigInteger parseValue(String value) {
		if (!VALUE.matcher(value).matches()) {
			throw new IllegalArgumentException("Use a decimal or hexadecimal integer within 64 bits.");
		}
		var number = value.replaceFirst("(?i)^([+-]?)0x", "$1");
		var parsed = new BigInteger(number, number.equals(value) ? 10 : 16);
		if (parsed.bitLength() > (parsed.signum() < 0 ? 63 : 64)) {
			throw new IllegalArgumentException("Use a decimal or hexadecimal integer within 64 bits.");
		}
		return parsed;
	}

	private record Constant(String name, String type, long bits) {
	}

	private record Match(String name, String type, String hexValue) {
	}

	private record Result(String className, String value, List<Match> exactMatches, List<Match> bitMatches) {
	}
}
