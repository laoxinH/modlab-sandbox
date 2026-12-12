package com.modlab.sandbox.engine.binder

/**
 * Type-based argument rewriter avoiding fragile hardcoded parameter indices across Android 15-17+.
 */
object TypeBasedArgRewriter {
    fun rewritePackageNameArgs(args: Array<Any?>, guestPackage: String, hostPackage: String): Int {
        var rewritten = 0
        for (index in args.indices) {
            if (args[index] == guestPackage) {
                args[index] = hostPackage
                rewritten++
            }
        }
        return rewritten
    }
}
