package de.robv.android.xposed;

/**
 * Package-private accessor helpers so the Kotlin legacy runtime can invoke the protected
 * beforeHookedMethod / afterHookedMethod callbacks and inspect MethodHookParam internals.
 */
public final class LegacyInvoker {
	private LegacyInvoker() {}

	public static void callBefore(XC_MethodHook cb, XC_MethodHook.MethodHookParam param) throws Throwable {
		cb.beforeHookedMethod(param);
	}

	public static void callAfter(XC_MethodHook cb, XC_MethodHook.MethodHookParam param) throws Throwable {
		cb.afterHookedMethod(param);
	}

	public static boolean isReturnEarly(XC_MethodHook.MethodHookParam param) {
		return param.returnEarly;
	}

	public static void clearReturnEarly(XC_MethodHook.MethodHookParam param) {
		param.returnEarly = false;
	}

	public static void restoreResult(XC_MethodHook.MethodHookParam param, Object lastResult, Throwable lastThrowable) {
		if (lastThrowable == null) param.setResult(lastResult);
		else param.setThrowable(lastThrowable);
	}

	public static void resetAfterBeforeFailure(XC_MethodHook.MethodHookParam param) {
		param.modlabResetAfterBeforeFailure();
	}

	public static void setResultFromProceed(XC_MethodHook.MethodHookParam param, Object result) {
		param.modlabSetResultFromProceed(result);
	}

	public static void setThrowableFromProceed(XC_MethodHook.MethodHookParam param, Throwable throwable) {
		param.modlabSetThrowableFromProceed(throwable);
	}

	public static XC_MethodHook.MethodHookParam newParam() {
		return new XC_MethodHook.MethodHookParam();
	}
}
