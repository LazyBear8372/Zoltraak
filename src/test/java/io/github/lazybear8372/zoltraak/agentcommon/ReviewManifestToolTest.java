package io.github.lazybear8372.zoltraak.agentcommon;

import static io.github.lazybear8372.zoltraak.agentcommon.AndroidFlagLookup.FLAG_TOOL;
import static java.lang.classfile.ClassFile.ACC_FINAL;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_STATIC;
import static pxb.android.axml.NodeVisitor.TYPE_FIRST_INT;
import static pxb.android.axml.NodeVisitor.TYPE_INT_BOOLEAN;
import static pxb.android.axml.NodeVisitor.TYPE_REFERENCE;
import static pxb.android.axml.NodeVisitor.TYPE_STRING;

import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewTools.Tool;
import java.io.IOException;
import java.io.StringReader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import pxb.android.axml.AxmlWriter;
import soot.jimple.infoflow.android.axml.AXmlHandler;

public final class ReviewManifestToolTest {
	private static final String ANDROID = AXmlHandler.ANDROID_NAMESPACE;

	private ReviewManifestToolTest() {
	}

	public static void main(String[] args) throws Exception {
		Path apk = Files.createTempFile("review-manifest-", ".apk");
		Path sdk = Files.createTempFile("review-sdk-", ".jar");
		try {
			writeApk(apk);
			try (var jar = new JarOutputStream(Files.newOutputStream(sdk))) {
				writeConstants(jar, "android.app.PendingIntent", Map.of("FLAG_UPDATE_CURRENT", 134217728));
				writeConstants(jar, "demo.OtherFlags$Nested", Map.of("FIRST", 2, "SECOND", 4, "HIGH", Long.MIN_VALUE));
			}
			try (var jadx = JadxOutput.decompile(apk)) {
				var lookup = new JadxReviewTools(jadx, args.length == 0 ? sdk : Path.of(args[0]));
				var tools = new ReviewTools(lookup, AndroidDevices.disabled());
				var names = tools.definitions().stream().map(Tool::name).toList();
				check(names.containsAll(List.of("get_java_method", "get_android_manifest", FLAG_TOOL)), "A review tool was not exposed.");
				var manifest = tools.call("get_android_manifest", "{}");
				check(!manifest.error(), "Manifest lookup failed: " + manifest.text());
				check(tools.call("get_android_manifest", "{\"path\":\"other.apk\"}").error(),
					"Manifest lookup accepted an argument.");
				var method = tools.call("get_java_method", "{\"originalClassName\":\"demo.App\",\"signature\":\"review()V\"}");
				check(!method.error() && method.text().contains("review("), "Java method lookup failed: " + method.text());
				verifyFlags(tools, args.length == 0);
				verifyLookups(jadx, tools);
				checkXml(manifest.text());
			}
		} finally {
			Files.deleteIfExists(apk);
			Files.deleteIfExists(sdk);
		}
		System.out.println("ReviewManifestToolTest passed");
	}

	private static void verifyLookups(JadxOutput jadx, ReviewTools tools) throws Exception {
		var withoutSdk = new ReviewTools(new JadxReviewTools(jadx), AndroidDevices.disabled());
		check(withoutSdk.definitions().stream().map(Tool::name).toList()
			.equals(List.of("get_java_method", "get_android_manifest")), "SDK tool was exposed without android.jar.");
		check(withoutSdk.call(FLAG_TOOL, "{}").error(), "SDK lookup was available without android.jar.");
		check(tools.call("unknown_tool", "{}").error(), "Unknown tool was accepted.");
		for (String arguments : List.of("null", "[]", "{}", "{", "{\"originalClassName\":42,\"signature\":\"review()V\"}",
			"{\"originalClassName\":\"demo.App\",\"signature\":\" \"}",
			"{\"originalClassName\":\"demo.App\",\"signature\":\"review()V\",\"extra\":true}")) {
			check(tools.call("get_java_method", arguments).error(), "Method lookup accepted invalid arguments: " + arguments);
		}
		var missing = tools.call("get_java_method", "{\"originalClassName\":\"demo.Missing\",\"signature\":\"review()V\"}");
		check(missing.error() && missing.text().contains("NOT_FOUND"), "Missing method status was lost.");
		for (String arguments : List.of("[]", "42", "{\"extra\":true}")) {
			check(tools.call("get_android_manifest", arguments).error(), "Manifest lookup accepted arguments: " + arguments);
		}
		check(!tools.call("get_android_manifest", "null").error(), "Manifest lookup rejected null arguments.");
		for (String arguments : List.of("[]", "{}", "{\"className\":\"android.app.PendingIntent\",\"value\":2}",
			"{\"className\":\"android.app.PendingIntent\",\"value\":\"2\",\"extra\":true}")) {
			check(tools.call(FLAG_TOOL, arguments).error(), "Flag lookup accepted invalid arguments: " + arguments);
		}
		var unreadableSdk = new ReviewTools(new JadxReviewTools(jadx, jadx.apk().getParent()), AndroidDevices.disabled());
		var unreadable = unreadableSdk.call(FLAG_TOOL, "{\"className\":\"android.app.PendingIntent\",\"value\":\"2\"}");
		check(unreadable.error() && unreadable.text().contains("Could not read constants"), "SDK read failure was lost.");
		try (var workers = Executors.newFixedThreadPool(4)) {
			var calls = List.of(
				workers.submit(() -> tools.call("get_java_method", "{\"originalClassName\":\"demo.App\",\"signature\":\"review()V\"}")),
				workers.submit(() -> tools.call("get_android_manifest", "{}")),
				workers.submit(() -> tools.call(FLAG_TOOL, "{\"className\":\"android.app.PendingIntent\",\"value\":\"134217728\"}")));
			for (var call : calls) {
				var result = call.get();
				check(!result.error(), "Concurrent lookup failed: " + result.text());
			}
		}
	}

	private static void verifyFlags(ReviewTools tools, boolean fixture) throws IOException {
		var json = new ObjectMapper();
		var pending = tools.call(FLAG_TOOL, "{\"className\":\"android.app.PendingIntent\",\"value\":\"134217728\"}");
		check(!pending.error() && json.readTree(pending.text()).at("/exactMatches/0/name").asText().equals("FLAG_UPDATE_CURRENT"),
			"PendingIntent flag lookup failed: " + pending.text());
		if (fixture) {
			var combined = tools.call(FLAG_TOOL, "{\"className\":\"demo.OtherFlags$Nested\",\"value\":\"0x6\"}");
			var matches = json.readTree(combined.text()).path("bitMatches");
			check(!combined.error() && matches.size() == 2 && matches.path(0).path("name").asText().equals("FIRST")
				&& matches.path(1).path("name").asText().equals("SECOND"), "Combined flags were lost: " + combined.text());
			var high = tools.call(FLAG_TOOL, "{\"className\":\"demo.OtherFlags$Nested\",\"value\":\"0x8000000000000000\"}");
			check(!high.error() && json.readTree(high.text()).at("/exactMatches/0/name").asText().equals("HIGH"),
				"64-bit flag lookup failed: " + high.text());
		} else {
			var secure = tools.call(FLAG_TOOL, "{\"className\":\"android.view.WindowManager$LayoutParams\",\"value\":\"0x2000\"}");
			check(!secure.error() && json.readTree(secure.text()).at("/exactMatches/0/name").asText().equals("FLAG_SECURE"),
				"SDK lookup outside PendingIntent failed: " + secure.text());
			System.out.println("Verified FLAG_UPDATE_CURRENT and WindowManager.LayoutParams.FLAG_SECURE against the Android SDK.");
		}
		check(tools.call(FLAG_TOOL, "{\"className\":\"android.app.MissingFlagClass\",\"value\":\"0\"}").error(),
			"A missing SDK class was accepted.");
		check(tools.call(FLAG_TOOL, "{\"className\":\"android.app.PendingIntent\",\"value\":\"18446744073709551616\"}").error(),
			"An out-of-range integer was accepted.");
	}

	private static void writeConstants(JarOutputStream jar, String name, Map<String, Number> constants) throws IOException {
		byte[] bytes = ClassFile.of().build(ClassDesc.of(name), builder -> constants.forEach((field, value) -> {
			var constant = value instanceof Long wide ? ConstantValueAttribute.of(wide) : ConstantValueAttribute.of(value.intValue());
			var type = value instanceof Long ? ConstantDescs.CD_long : ConstantDescs.CD_int;
			builder.withField(field, type, definition -> definition.withFlags(ACC_PUBLIC | ACC_STATIC | ACC_FINAL).with(constant));
		}));
		jar.putNextEntry(new JarEntry(name.replace('.', '/') + ".class"));
		jar.write(bytes);
		jar.closeEntry();
	}

	private static void checkXml(String xml) throws Exception {
		var document = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder()
			.parse(new InputSource(new StringReader(xml)));
		check("demo".equals(document.getDocumentElement().getAttribute("package")), "Manifest package was lost.");
		var sdk = (Element) document.getElementsByTagName("uses-sdk").item(0);
		check("27".equals(sdk.getAttributeNS(ANDROID, "targetSdkVersion")), "Target SDK was lost.");
		var permission = (Element) document.getElementsByTagName("uses-permission").item(0);
		check("android.permission.INTERNET".equals(permission.getAttributeNS(ANDROID, "name")), "Permission was lost.");
		var app = (Element) document.getElementsByTagName("application").item(0);
		check("@0x7f0b0001".equals(app.getAttributeNS(ANDROID, "label")), "Resource reference was lost.");
		var service = (Element) document.getElementsByTagName("service").item(0);
		check("false".equals(service.getAttributeNS(ANDROID, "exported")), "Export policy was lost.");
		var action = (Element) service.getElementsByTagName("action").item(0);
		check("demo.A&B".equals(action.getAttributeNS(ANDROID, "name")), "Intent filter was lost or improperly escaped.");
	}

	private static void writeApk(Path apk) throws Exception {
		var binary = new AxmlWriter();
		binary.ns("android", ANDROID, 1);
		var manifest = binary.child(null, "manifest");
		manifest.attr(null, "package", -1, TYPE_STRING, "demo");
		var sdk = manifest.child(null, "uses-sdk");
		sdk.attr(ANDROID, "targetSdkVersion", -1, TYPE_FIRST_INT, 27);
		var permission = manifest.child(null, "uses-permission");
		permission.attr(ANDROID, "name", -1, TYPE_STRING, "android.permission.INTERNET");
		var app = manifest.child(null, "application");
		app.attr(ANDROID, "label", -1, TYPE_REFERENCE, 0x7f0b0001);
		var service = app.child(null, "service");
		service.attr(ANDROID, "exported", -1, TYPE_INT_BOOLEAN, false);
		var action = service.child(null, "intent-filter").child(null, "action");
		action.attr(ANDROID, "name", -1, TYPE_STRING, "demo.A&B");

		var instructions = List.of(new ImmutableInstruction10x(Opcode.RETURN_VOID));
		var body = new ImmutableMethodImplementation(0, instructions, List.of(), List.of());
		var method = new ImmutableMethod("Ldemo/App;", "review", List.of(), "V", ACC_PUBLIC | ACC_STATIC,
			Set.of(), Set.of(), body);
		var clazz = new ImmutableClassDef("Ldemo/App;", ACC_PUBLIC, "Ljava/lang/Object;", List.of(), null,
			Set.of(), List.of(), List.of(method));
		var buffer = new MemoryDataStore();
		DexPool.writeTo(buffer, new ImmutableDexFile(Opcodes.forApi(27), List.of(clazz)));

		try (var archive = new ZipOutputStream(Files.newOutputStream(apk))) {
			archive.putNextEntry(new ZipEntry("AndroidManifest.xml"));
			archive.write(binary.toByteArray());
			archive.closeEntry();
			archive.putNextEntry(new ZipEntry("classes.dex"));
			archive.write(buffer.getData());
			archive.closeEntry();
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
