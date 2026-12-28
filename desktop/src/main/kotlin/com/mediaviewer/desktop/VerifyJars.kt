package com.mediaviewer.desktop

import java.io.File
import java.net.URLClassLoader
import java.util.jar.JarFile
import kotlin.system.exitProcess

/**
 * Links every class of the jars in a folder, the release build's ProGuard output, so bytecode the JVM
 * rejects fails the build instead of a click in the app (ProGuard's optimiser once broke FolderScreen).
 * Usage: VerifyJars DIR
 */
fun main(args: Array<String>) {
    val dir = File(args.single())
    val jars = dir.listFiles { f -> f.name.endsWith(".jar") }.orEmpty().sorted()
    require(jars.isNotEmpty()) { "No jars in $dir" }
    // The platform loader as parent: every class comes from these jars, none from this tool's own classpath.
    val loader = URLClassLoader(jars.map { it.toURI().toURL() }.toTypedArray(), ClassLoader.getPlatformClassLoader())
    var checked = 0
    var unlinked = 0
    val rejected = mutableListOf<String>()
    for (jar in jars) JarFile(jar).use { file ->
        for (entry in file.entries()) {
            val name = entry.name
            if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")) continue
            checked++
            try {
                // Reflection links the class, which verifies its bytecode, without running its static initialiser.
                Class.forName(name.removeSuffix(".class").replace('/', '.'), false, loader).declaredMethods
            } catch (e: VerifyError) {
                rejected += "$name in ${jar.name}: ${e.message?.lineSequence()?.take(5)?.joinToString(" ")}"
            } catch (e: ClassFormatError) {
                rejected += "$name in ${jar.name}: ${e.message}"
            } catch (e: LinkageError) {
                // Classes of optional dependencies that aren't shipped (rules.pro's -dontwarn).
                unlinked++
            }
        }
    }
    println("VerifyJars: $checked classes in ${jars.size} jars, $unlinked refer to classes that aren't shipped, ${rejected.size} rejected")
    if (rejected.isNotEmpty()) {
        rejected.forEach { System.err.println("VerifyJars: rejected $it") }
        exitProcess(1)
    }
}
