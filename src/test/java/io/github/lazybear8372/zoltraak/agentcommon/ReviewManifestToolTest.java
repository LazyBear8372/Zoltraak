package io.github.lazybear8372.zoltraak.agentcommon;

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
import io.github.lazybear8372.zoltraak.mapping.JadxOutput;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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
		try {
			writeApk(apk);
			try (var jadx = JadxOutput.decompile(apk); var server = JadxMcpServer.start(jadx)) {
				String xml = JadxReviewTools.run(server.endpoint(), lookup -> {
					var tools = new ReviewTools(lookup, AndroidDevices.disabled());
					var names = tools.definitions().stream().map(Tool::name).toList();
					check(names.containsAll(List.of("get_java_method", "get_android_manifest")), "A review tool was not exposed.");
					var manifest = tools.call("get_android_manifest", "{}");
					check(!manifest.error(), "Manifest lookup failed: " + manifest.text());
					check(tools.call("get_android_manifest", "{\"path\":\"other.apk\"}").error(),
						"Manifest lookup accepted an argument.");
					var method = tools.call("get_java_method", "{\"originalClassName\":\"demo.App\",\"signature\":\"review()V\"}");
					check(!method.error() && method.text().contains("review("), "Java method lookup failed: " + method.text());
					return manifest.text();
				});
				checkXml(xml);
			}
		} finally {
			Files.deleteIfExists(apk);
		}
		System.out.println("ReviewManifestToolTest passed");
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
