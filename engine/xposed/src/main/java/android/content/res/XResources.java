package android.content.res;

/**
 * Compile-time stub of the legacy Xposed XResources API. Resource replacement
 * (setReplacement / hookLayout) is intentionally not implemented by the sandbox legacy bridge;
 * modules that only use method hooks never touch this class.
 */
public class XResources {
	public static class ResourceNames {
		public String pkg;
		public String type;
		public String name;
		public String id;
	}
}
