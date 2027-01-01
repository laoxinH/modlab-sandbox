package de.robv.android.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import com.modlab.sandbox.engine.xposed.LegacyXposedRuntime;

import de.robv.android.xposed.callbacks.XC_InitPackageResources;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Legacy Xposed API (82-93) bridge backed by ModLab Sandbox's LSPlant hook engine
 * (see {@link LegacyXposedRuntime}). Public signatures mirror the original XposedBridge
 * so modules compiled against XposedBridgeApi 82-93 link unchanged.
 */
@SuppressWarnings("JniMissingFunction")
public final class XposedBridge {
	public static final ClassLoader BOOTCLASSLOADER = ClassLoader.getSystemClassLoader();
	public static final String TAG = "Xposed";
	@Deprecated
	public static int XPOSED_BRIDGE_VERSION = 93;
	public static boolean disableResources = false;

	private static final Object[] EMPTY_ARRAY = new Object[0];

	/*package*/ static final CopyOnWriteSortedSet<XC_LoadPackage> sLoadedPackageCallbacks = new CopyOnWriteSortedSet<>();
	/*package*/ static final CopyOnWriteSortedSet<XC_InitPackageResources> sInitPackageResourcesCallbacks = new CopyOnWriteSortedSet<>();

	private XposedBridge() {}

	public static int getXposedVersion() {
		return 102;
	}

	public static int getSdkVersion() {
		return android.os.Build.VERSION.SDK_INT;
	}

	public static void log(String text) {
		LegacyXposedRuntime.INSTANCE.log(text);
	}

	public static void log(Throwable t) {
		LegacyXposedRuntime.INSTANCE.logThrowable(t);
	}

	public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
		if (hookMethod == null) {
			throw new NullPointerException("member must not be null");
		}
		if (callback == null) {
			throw new NullPointerException("callback must not be null");
		}
		if (!(hookMethod instanceof Method) && !(hookMethod instanceof Constructor<?>)) {
			log(new IllegalArgumentException("Only methods and constructors can be hooked: " + hookMethod));
			return null;
		}
		if (java.lang.reflect.Modifier.isAbstract(hookMethod.getModifiers())) {
			log(new IllegalArgumentException("Cannot hook abstract methods: " + hookMethod));
			return null;
		}
		// Match LSPosed's legacy bridge: hooking our own framework internals is never allowed.
		if (hookMethod.getDeclaringClass().getClassLoader() == XposedBridge.class.getClassLoader()) {
			throw new IllegalArgumentException("Do not allow hooking inner methods");
		}
		// Legacy modules routinely hook java.lang.reflect.Method.invoke (e.g. to intercept
		// reflection-based System.exit). Proceeding inside such a hook must not re-enter
		// reflection, otherwise every reflective call in the process recurses through the hook
		// stub until StackOverflow/SIGSEGV. Reject the hook itself, matching LSPosed 7984's
		// legacy bridge (verified working on Android 17).
		if (hookMethod.getDeclaringClass() == Method.class && "invoke".equals(hookMethod.getName())) {
			throw new IllegalArgumentException("Cannot hook Method.invoke");
		}
		boolean registered = LegacyXposedRuntime.INSTANCE.hookMethod(hookMethod, callback);
		if (!registered) return null;
		return callback.new Unhook(hookMethod);
	}

	@Deprecated
	public static void unhookMethod(Member hookMethod, XC_MethodHook callback) {
		LegacyXposedRuntime.INSTANCE.unhookMethod(hookMethod, callback);
	}

	public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> hookClass, String methodName, XC_MethodHook callback) {
		Set<XC_MethodHook.Unhook> unhooks = new HashSet<>();
		for (Member method : hookClass.getDeclaredMethods())
			if (method.getName().equals(methodName))
				unhooks.add(hookMethod(method, callback));
		return unhooks;
	}

	public static Set<XC_MethodHook.Unhook> hookAllConstructors(Class<?> hookClass, XC_MethodHook callback) {
		Set<XC_MethodHook.Unhook> unhooks = new HashSet<>();
		for (Member constructor : hookClass.getDeclaredConstructors())
			unhooks.add(hookMethod(constructor, callback));
		return unhooks;
	}

	public static Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
			throws NullPointerException, IllegalAccessException, IllegalArgumentException, java.lang.reflect.InvocationTargetException {
		if (args == null) args = EMPTY_ARRAY;
		if (!(method instanceof Method) && !(method instanceof Constructor<?>)) {
			throw new IllegalArgumentException("method must be of type Method or Constructor");
		}
		if (method instanceof Constructor<?> && thisObject == null) {
			throw new IllegalArgumentException("thisObject must not be null for constructors");
		}
		return LegacyXposedRuntime.INSTANCE.invokeOriginalMethod(method, thisObject, args);
	}

	public static void hookLoadPackage(XC_LoadPackage callback) {
		synchronized (sLoadedPackageCallbacks) {
			sLoadedPackageCallbacks.add(callback);
		}
	}

	public static void hookInitPackageResources(XC_InitPackageResources callback) {
		synchronized (sInitPackageResourcesCallbacks) {
			sInitPackageResourcesCallbacks.add(callback);
		}
	}

	public static void unhookLoadPackage(XC_LoadPackage callback) {
		synchronized (sLoadedPackageCallbacks) {
			sLoadedPackageCallbacks.remove(callback);
		}
	}

	public static void unhookInitPackageResources(XC_InitPackageResources callback) {
		synchronized (sInitPackageResourcesCallbacks) {
			sInitPackageResourcesCallbacks.remove(callback);
		}
	}

	/** Dispatches manually registered {@link XC_LoadPackage} callbacks (hookLoadPackage API). */
	public static void dispatchLoadPackageCallbacks(String packageName, String processName, ClassLoader classLoader,
			android.content.pm.ApplicationInfo appInfo, boolean isFirstApplication) {
		XC_LoadPackage.LoadPackageParam param =
				new XC_LoadPackage.LoadPackageParam(new CopyOnWriteSortedSet<XC_LoadPackage>());
		param.packageName = packageName;
		param.processName = processName;
		param.classLoader = classLoader;
		param.appInfo = appInfo;
		param.isFirstApplication = isFirstApplication;
		for (Object cb : sLoadedPackageCallbacks.getSnapshot()) {
			try {
				((XC_LoadPackage) cb).handleLoadPackage(param);
			} catch (Throwable t) {
				log(t);
			}
		}
	}

	/** @hide */
	public static final class CopyOnWriteSortedSet<E> {
		private transient volatile Object[] elements = EMPTY_ARRAY;

		public synchronized boolean add(E e) {
			int index = indexOf(e);
			if (index >= 0) return false;
			Object[] newElements = new Object[elements.length + 1];
			System.arraycopy(elements, 0, newElements, 0, elements.length);
			newElements[elements.length] = e;
			Arrays.sort(newElements);
			elements = newElements;
			return true;
		}

		public synchronized boolean remove(E e) {
			int index = indexOf(e);
			if (index == -1) return false;
			Object[] newElements = new Object[elements.length - 1];
			System.arraycopy(elements, 0, newElements, 0, index);
			System.arraycopy(elements, index + 1, newElements, index, elements.length - index - 1);
			elements = newElements;
			return true;
		}

		private int indexOf(Object o) {
			for (int i = 0; i < elements.length; i++) {
				if (o.equals(elements[i])) return i;
			}
			return -1;
		}

		public Object[] getSnapshot() {
			return elements;
		}
	}
}
