package io.github.lazybear8372.zoltraak.flowdroid;

import java.nio.file.Path;
import java.util.Collection;
import soot.SootMethod;
import soot.jimple.infoflow.Infoflow;
import soot.jimple.infoflow.InfoflowConfiguration.SootIntegrationMode;
import soot.jimple.infoflow.android.SetupApplication.IInPlaceInfoflow;
import soot.jimple.infoflow.results.InfoflowResults;
import soot.jimple.infoflow.sourcesSinks.manager.ISourceSinkManager;

public final class InternalFailureFixture {
	private InternalFailureFixture() { }

	public static RuntimeException propagatedFailure() {
		// Exercise FlowDroid's real catch block, not a replacement that simply throws.
		var swallowed = new FailingInfoflow();
		swallowed.runAnalysis(null, (SootMethod) null);
		var application = new FailingApplication();
		try {
			application.createInfoflow().runAnalysis(null, null);
			throw new AssertionError("FlowDroid swallowed its internal failure.");
		} catch (RuntimeException failure) {
			if (failure != application.engine.failure) {
				throw new AssertionError("The original internal exception was lost.", failure);
			}
			return failure;
		}
	}

	private static final class FailingApplication extends FlowDroidAnalysis.Application {
		private final FailingInfoflow engine = new FailingInfoflow();

		private FailingApplication() {
			// Only the platform path's existence is checked; the probe reads no APK or SDK files.
			super(Path.of("."), Path.of("missing.apk"));
			getConfig().setSootIntegrationMode(SootIntegrationMode.UseExistingCallgraph);
		}

		@Override
		protected IInPlaceInfoflow createInfoflowInternal(Collection<SootMethod> lifecycleMethods) {
			return engine;
		}
	}

	private static final class FailingInfoflow extends Infoflow implements IInPlaceInfoflow {
		private final RuntimeException failure = new RuntimeException("Internal analysis failed",
			new NullPointerException("Access path is null"));

		@Override
		protected InfoflowResults createResultsObject() {
			throw failure;
		}

		@Override
		public void runAnalysis(ISourceSinkManager sourcesSinks, SootMethod entryPoint) {
			super.runAnalysis(sourcesSinks);
		}
	}
}
