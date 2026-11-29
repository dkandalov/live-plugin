// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "UnstableApiUsage", "NonExtendableApiUsage")

package liveplugin.implementation.pluginrunner

import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.PluginModuleDescriptor
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.ide.plugins.cl.PluginClassLoader
import com.intellij.ide.plugins.contentModuleName
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.ShutDownTracker
import com.intellij.util.lang.*
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.io.Writer
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Implements filtering for a plugin class loader.
 * This is necessary to distinguish classes from different modules when they are packed to a single JAR file.
 */
@ApiStatus.Internal
interface ResolveScopeManager {
    /**
     * Returns
     * * `null` if the class loader should try loading the class from its own classpath first;
     * * `""` if the class loader should skip searching for `name` in its own classpath and try loading it from the parent classloaders;
     * * non-empty string describing an error if the class must not be requested from this class loader; an error will be thrown.
     */
    fun isDefinitelyAlienClass(name: String, packagePrefix: String, force: Boolean): String?
}

private val defaultResolveScopeManager = object : ResolveScopeManager {
    override fun isDefinitelyAlienClass(name: String, packagePrefix: String, force: Boolean): String? = null
}

private val KOTLIN_STDLIB_CLASSES_USED_IN_SIGNATURES = computeKotlinStdlibClassesUsedInSignatures()

private var logStream: Writer? = null

@ApiStatus.Internal
class PluginClassLoader_Fork(
    classPath: ClassPath,
    private val parents: Array<PluginModuleDescriptor>,
    private val pluginDescriptor: PluginDescriptor,
    private val coreLoader: ClassLoader,
    resolveScopeManager: ResolveScopeManager?,
    packagePrefix: String?,
    private val libDirectories: List<Path>,
) : UrlClassLoader(classPath), PluginAwareClassLoader, MultiParentClassLoaderSupport {
    private val multiParentClassLoaderHelper = MultiParentClassLoaderHelper({ extractDirectParentClassLoaders(parents, coreLoader) }, coreLoader)

    // to simplify analyzing of heap dump (dynamic plugin reloading)
    private val pluginId: PluginId = pluginDescriptor.pluginId
    private val packagePrefix: String? = if (packagePrefix == null || packagePrefix.endsWith('.')) packagePrefix else "$packagePrefix."
    private val edtTime = AtomicLong()
    private val backgroundTime = AtomicLong()
    private val loadedClassCounter = AtomicInteger()

    @Suppress("SSBasedInspection")
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + CoroutineName(pluginId.idString))
    private val _resolveScopeManager = resolveScopeManager ?: defaultResolveScopeManager

    companion object {
        init {
            val isParallelCapable = registerAsParallelCapable()
            assert(isParallelCapable)
        }

        init {
            var logStreamCandidate: Writer? = null
            var debugFilePath = System.getProperty("plugin.classloader.debug", "")
            if (!debugFilePath.isEmpty()) {
                try {
                    if (debugFilePath.startsWith("~/") || debugFilePath.startsWith("~\\")) {
                        debugFilePath = System.getProperty("user.home") + debugFilePath.substring(1)
                    }
                    logStreamCandidate = Files.newBufferedWriter(Paths.get(debugFilePath))
                    ShutDownTracker.getInstance().registerShutdownTask {
                        try {
                            logStream?.close()
                        } catch (e: IOException) {
                            logger<PluginClassLoader>().error(e)
                        }
                    }
                } catch (e: IOException) {
                    logger<PluginClassLoader>().error(e)
                }
            }
            logStream = logStreamCandidate
        }
    }

    fun getLibDirectories(): List<Path> = libDirectories

    override fun getPackagePrefix(): String? = packagePrefix

    override fun getPluginCoroutineScope(): CoroutineScope = scope

    @ApiStatus.Internal
    override fun getState(): Int {
        val job = scope.coroutineContext.job
        return if (job.isActive) PluginAwareClassLoader.ACTIVE else PluginAwareClassLoader.UNLOAD_IN_PROGRESS
    }

    @ApiStatus.Internal
    fun setState(state: Int) {
        if (state == PluginAwareClassLoader.UNLOAD_IN_PROGRESS) {
            // job.isActive returns `false` after this call
            scope.coroutineContext.job.cancel(null)
            return
        }

        throw IllegalStateException("Unexpected state: $state")
    }

    override fun getEdtTime(): Long = edtTime.get()

    override fun getBackgroundTime(): Long = backgroundTime.get()

    override fun getLoadedClassCount(): Long = loadedClassCounter.get().toLong()

    public override fun loadClass(name: String, resolve: Boolean): Class<*> {
        tryLoadingClass(name = name, forceLoadFromSubPluginClassloader = false)?.let {
            return it
        }

        flushDebugLog()
        throw ClassNotFoundException("$name $this")
    }

    /**
     * See [https://stackoverflow.com/a/5428795](https://stackoverflow.com/a/5428795) about resolve flag.
     */
    override fun tryLoadingClass(name: String, forceLoadFromSubPluginClassloader: Boolean): Class<*>? {
        if (mustBeLoadedByPlatform(name)) {
            return coreLoader.loadClass(name)
        }

        val fileNameWithoutExtension = name.replace('.', '/')
        val fileName = fileNameWithoutExtension + ClasspathCache.CLASS_EXTENSION
        val packageNameHash = ClasspathCache.getPackageNameHash(fileNameWithoutExtension, fileNameWithoutExtension.lastIndexOf('/'))
        val startTime = if (StartUpMeasurer.measuringPluginStartupCosts) System.nanoTime() else -1
        var c: Class<*>?
        var error: PluginException? = null
        try {
            val consistencyError = packagePrefix?.let {
                _resolveScopeManager.isDefinitelyAlienClass(name = name, packagePrefix = it, force = forceLoadFromSubPluginClassloader)
            }
            if (consistencyError == null) {
                c = loadClassInsideSelf(name = name, fileName = fileName, packageNameHash = packageNameHash)
            } else {
                if (!consistencyError.isEmpty()) {
                    error = PluginException(consistencyError, pluginId)
                }
                c = null
            }
        } catch (e: IOException) {
            throw ClassNotFoundException(name, e)
        }

        @Suppress("TestOnlyProblems")
        val parentClassLoaders = if (c == null) getAllParentsClassLoaders() else emptyArray()

        if (c == null) {
            // Prefer a class which has already been loaded (i.e. defined) by one of the parent classloaders.
            // This is not in the original PluginClassLoader but it matters for live plugins because the same class
            // can be on the classpath of several plugin classloaders, and defining it again below
            // would create a class which is not compatible with the one already used by the IDE,
            // see https://github.com/dkandalov/live-plugin/issues/225
            for (classloader in parentClassLoaders) {
                if (classloader is UrlClassLoader && classloader.hasLoadedClass(name)) {
                    c = try {
                        classloader.loadClass(name)
                    } catch (_: ClassNotFoundException) {
                        null
                    }
                    if (c != null) break
                }
            }
        }

        if (c == null) {
            for (classloader in parentClassLoaders) {
                if (classloader is PluginClassLoader_Fork) {
                    try {
                        val consistencyError = classloader.packagePrefix?.let {
                            classloader._resolveScopeManager.isDefinitelyAlienClass(name = name, packagePrefix = it, force = forceLoadFromSubPluginClassloader)
                        }
                        if (consistencyError != null) {
                            if (!consistencyError.isEmpty() && error == null) {
                                // yes, we blame requestor plugin
                                error = PluginException(consistencyError, pluginId)
                            }
                            continue
                        }
                        c = classloader.loadClassInsideSelf(name = name, fileName = fileName, packageNameHash = packageNameHash)
                    } catch (e: IOException) {
                        throw ClassNotFoundException(name, e)
                    }
                    if (c != null) {
                        break
                    }
                } else if (classloader is PluginAwareClassLoader) {
                    // This branch is not in the original PluginClassLoader because there the check above
                    // (`classloader is PluginClassLoader`) matches all IDE plugin classloaders and can access
                    // their private `packagePrefix` and `ResolveScopeManager` to filter out "alien" classes.
                    // That's not possible here because `PluginClassLoader_Fork` is a different class,
                    // and `UrlClassLoader.resolveScopeManager` is always null for `PluginClassLoader`,
                    // i.e. the `UrlClassLoader` branch below would load classes from a plugin classloader
                    // bypassing the filtering. In particular, a class can be defined by a classloader of a plugin module
                    // which doesn't own the package (but has the containing jar on its classpath) resulting in
                    // a duplicate class and LinkageError, see https://github.com/dkandalov/live-plugin/issues/225
                    // Therefore, delegate to `tryLoadingClass` which applies the filtering internally.
                    c = try {
                        classloader.tryLoadingClass(name, forceLoadFromSubPluginClassloader)
                    } catch (_: PluginException) {
                        // Thrown if the class must not be requested from this classloader, so keep looking in other classloaders.
                        null
                    } catch (_: ClassNotFoundException) {
                        null
                    }
                    if (c != null) {
                        break
                    }
                } else if (classloader is UrlClassLoader) {
                    try {
                        val resolveScopeManager = classloader.resolveScopeManager
                        val consistencyError = resolveScopeManager?.apply(name, forceLoadFromSubPluginClassloader)
                        if (consistencyError != null) {
                            if (!consistencyError.isEmpty() && error == null) {
                                // yes, we blame requestor plugin
                                error = PluginException(consistencyError, pluginId)
                            }
                            continue
                        }
                        c = classloader.loadClassWithPrecomputedMeta(name, fileName, fileNameWithoutExtension, packageNameHash)
                    } catch (e: IOException) {
                        throw ClassNotFoundException(name, e)
                    }
                    if (c != null) {
                        break
                    }
                } else {
                    try {
                        c = classloader.loadClass(name)
                        if (c != null) {
                            break
                        }
                    } catch (_: ClassNotFoundException) {
                        // ignore and continue
                    }
                }
            }
            if (error != null) {
                throw error
            }
        }

        if (startTime != -1L) {
            // EventQueue.isDispatchThread() is expensive
            (if (EDT.isCurrentThreadEdt()) edtTime else backgroundTime).addAndGet(System.nanoTime() - startTime)
        }
        return c
    }

    @TestOnly
    @ApiStatus.Internal
    fun getAllParentsClassLoaders(): Array<ClassLoader> {
        return multiParentClassLoaderHelper.getAllParents()
    }

    fun clearParentListCache() {
        multiParentClassLoaderHelper.clearCache()
    }

    override fun collectDirectParents(queue: Deque<ClassLoader>) {
        multiParentClassLoaderHelper.collectClassLoaders(queue)
    }

    override fun hasLoadedClass(name: String): Boolean {
        val consistencyError = packagePrefix?.let {
            _resolveScopeManager.isDefinitelyAlienClass(name = name, packagePrefix = it, force = false)
        }
        return consistencyError == null && super.hasLoadedClass(name)
    }

    override fun loadClassInsideSelf(name: String): Class<*>? {
        val fileNameWithoutExtension = name.replace('.', '/')
        val fileName = fileNameWithoutExtension + ClasspathCache.CLASS_EXTENSION
        val packageNameHash = ClasspathCache.getPackageNameHash(fileNameWithoutExtension, fileNameWithoutExtension.lastIndexOf('/'))
        return loadClassInsideSelf(name = name, fileName = fileName, packageNameHash = packageNameHash)
    }

    private fun loadClassInsideSelf(name: String, fileName: String, packageNameHash: Long): Class<*>? {
        synchronized(getClassLoadingLock(name)) {
            var c = findLoadedClass(name)
            if (c?.classLoader === this) {
                return c
            }

            c = try {
                classPath.findClass(name, fileName, packageNameHash, classDataConsumer)
            } catch (e: LinkageError) {
                logStream?.let { logClass(name = name, logStream = it, exception = e) }
                flushDebugLog()
                throw PluginException("Cannot load class $name (\n  error: ${e.message},\n  classLoader=$this\n)", e, pluginId)
            }
            if (c == null) {
                return null
            }

            loadedClassCounter.incrementAndGet()
            logStream?.let { logClass(name = name, logStream = it, exception = null) }
            return c
        }
    }

    private fun logClass(name: String, logStream: Writer, exception: LinkageError?) {
        try {
            // must be as one write call since write is performed from multiple threads
            val descriptorPath = (pluginDescriptor as IdeaPluginDescriptor).descriptorPath
            val specifier = if (descriptorPath == null) "m" else "sub = $descriptorPath"
            logStream.write(
                """$name [$specifier] ${pluginId.idString}${if (packagePrefix == null) "" else ":$packagePrefix"}
${if (exception == null) "" else exception.message}""")
    }
    catch (_: IOException) {
        }
    }

    override fun findResource(name: String): URL? {
        val canonicalPath = toCanonicalPath(name)
        val result = multiParentClassLoaderHelper.findResource(classPath, canonicalPath)

        // Check for malformed path with leading slash
        if (result == null && canonicalPath.startsWith('/') && classPath.findResource(canonicalPath.substring(1)) != null) {
            val message = "Calling `ClassLoader#getResource` with leading slash doesn't work; strip"
            logger<PluginClassLoader>().error(message, PluginException(name, pluginId))
        }
        return result
    }

    override fun getResourceAsBytes(name: String, checkParents: Boolean): ByteArray? {
        return multiParentClassLoaderHelper.getResourceAsBytes(classPath, name, checkParents)
    }

    override fun getResourceAsStream(name: String): InputStream? {
        val canonicalPath = toCanonicalPath(name)
        try {
            val result = multiParentClassLoaderHelper.getResourceAsStream(classPath, canonicalPath)

            // Check for malformed path with leading slash
            if (result == null && canonicalPath.startsWith('/') && classPath.findResource(canonicalPath.substring(1)) != null) {
                val message = "Calling `ClassLoader#getResource` with leading slash doesn't work; strip"
                logger<PluginClassLoader>().error(message, PluginException(name, pluginId))
            }
            return result
        } catch (e: UncheckedIOException) {
            logger<PluginClassLoader>().error(e.cause ?: e)
            return null
        }
    }

    override fun findResources(name: String): Enumeration<URL> {
        return multiParentClassLoaderHelper.findResources(classPath, name)
    }

    override fun findLibrary(libName: String): String? {
        if (!libDirectories.isEmpty()) {
            val libFileName = System.mapLibraryName(libName)
            val iterator = libDirectories.listIterator(libDirectories.size)
            while (iterator.hasPrevious()) {
                val libFile = iterator.previous().resolve(libFileName)
                if (Files.exists(libFile)) {
                    return libFile.toString()
                }
            }
        }
        return null
    }

    override fun getPluginId(): PluginId = pluginId

    override fun getModuleId(): String? = (pluginDescriptor as IdeaPluginDescriptor).contentModuleName

    override fun getPluginDescriptor(): PluginDescriptor = pluginDescriptor

    override fun toString(): String {
        return "${javaClass.simpleName}(" +
           "state=${if (state == PluginAwareClassLoader.ACTIVE) "active" else "unload in progress"}, " +
            "plugin=$pluginDescriptor, " +
            "packagePrefix=$packagePrefix, " +
           "parents=${parents.joinToString()}" +
            ")"
    }

    @Suppress("FunctionName")
    @TestOnly
    fun _getParents(): List<IdeaPluginDescriptor> = parents.toList()
}

private fun extractDirectParentClassLoaders(parents: Array<PluginModuleDescriptor>, coreLoader: ClassLoader): List<ClassLoader> {
    if (parents.isEmpty()) {
        return emptyList()
    }

    val result = ArrayList<ClassLoader>(parents.size)
    for (parent in parents) {
        val classLoader = parent.pluginClassLoader
        if (classLoader != null && classLoader !== coreLoader) {
            result.add(classLoader)
        }
    }
    return result
}

// only `kotlin.` and not `kotlinx.` classes here (see mustBeLoadedByPlatform - name.startsWith("kotlin."))
private fun computeKotlinStdlibClassesUsedInSignatures(): Set<String> {
    val result = mutableListOf(
        "kotlin.Function",
        "kotlin.sequences.Sequence",
        "kotlin.ranges.IntRange",
        $$"kotlin.ranges.IntRange$Companion",
        "kotlin.ranges.IntProgression",
        "kotlin.ranges.ClosedRange",
        "kotlin.ranges.IntProgressionIterator",
        $$"kotlin.ranges.IntProgression$Companion",
        "kotlin.ranges.IntProgression",
        "kotlin.collections.IntIterator",
        "kotlin.Lazy", "kotlin.Unit",
        "kotlin.Pair", "kotlin.Triple",
        "kotlin.jvm.internal.DefaultConstructorMarker",
        "kotlin.jvm.internal.ClassBasedDeclarationContainer",
        "kotlin.properties.ReadWriteProperty",
        "kotlin.properties.ReadOnlyProperty",
        "kotlin.coroutines.ContinuationInterceptor",
        "kotlin.coroutines.Continuation",

        "kotlin.coroutines.CoroutineContext",
        $$"kotlin.coroutines.CoroutineContext$Element",
        $$"kotlin.coroutines.CoroutineContext$Key",
        "kotlin.coroutines.EmptyCoroutineContext",

        "kotlin.Result",
        $$"kotlin.Result$Failure",
        $$"kotlin.Result$Companion",  // even though it's an internal class, it can leak (and it does) into API surface because it's exposed by public
        // `kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED` property
        "kotlin.coroutines.intrinsics.CoroutineSingletons",
        "kotlin.coroutines.AbstractCoroutineContextElement",
        "kotlin.coroutines.AbstractCoroutineContextKey",
        "kotlin.coroutines.jvm.internal.ContinuationImpl", // IDEA-295189
        "kotlin.coroutines.jvm.internal.BaseContinuationImpl", // IDEA-295189
        "kotlin.coroutines.jvm.internal.CoroutineStackFrame", // IDEA-295189
        "kotlin.time.Duration",
        $$"kotlin.time.Duration$Companion",
        "kotlin.jvm.internal.ReflectionFactory",
        "kotlin.jvm.internal.Reflection",
        "kotlin.jvm.internal.Lambda",
    )
    System.getProperty("idea.kotlin.classes.used.in.signatures")?.let {
        result.addAll(it.splitToSequence(',').map(String::trim))
    }
    return result.toSet() // Replacement for Java11Shim.INSTANCE.copyOf(result)
}

private fun mustBeLoadedByPlatform(name: @NonNls String): Boolean {
    if (name.startsWith("java.")) {
        return true
    }

    // Some commonly used classes from kotlin-runtime must be loaded by the platform classloader.
    // Otherwise, if a plugin bundles its own version
    // of kotlin-runtime.jar, it won't be possible to call the platform's methods with these types in a signature from such a plugin.
    // We assume that these classes don't change between Kotlin versions, so it's safe to always load them from the platform's kotlin-runtime.
    return name.startsWith("kotlin.") &&
        (name.startsWith("kotlin.jvm.functions.") ||
            // Those are kotlin-reflect related classes, but unfortunately, they are placed in kotlin-stdlib.
            // Since we always want to load reflect lib from platform, we should force those classes with platform classloader as well.
            name.startsWith("kotlin.reflect.") ||
            name.startsWith("kotlin.jvm.internal.CallableReference") ||
            name.startsWith("kotlin.jvm.internal.ClassReference") ||
            name.startsWith("kotlin.jvm.internal.FunInterfaceConstructorReference") ||
            name.startsWith("kotlin.jvm.internal.FunctionReference") ||
            name.startsWith("kotlin.jvm.internal.MutablePropertyReference") ||
            name.startsWith("kotlin.jvm.internal.PropertyReference") ||
            name.startsWith("kotlin.jvm.internal.TypeReference") ||
            name.startsWith("kotlin.jvm.internal.LocalVariableReference") ||
            name.startsWith("kotlin.jvm.internal.MutableLocalVariableReference") ||
            KOTLIN_STDLIB_CLASSES_USED_IN_SIGNATURES.contains(name))
}

private fun flushDebugLog() {
    val logStream = logStream ?: return
    try {
        logStream.flush()
    } catch (_: IOException) {
    }
}