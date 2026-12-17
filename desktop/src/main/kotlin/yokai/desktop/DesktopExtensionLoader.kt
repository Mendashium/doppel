/*
 * Adapted in part from Suwayomi-Server's PackageTools / BytecodeEditor (MPL 2.0)
 * and Yokai's ExtensionLoader.kt (GPLv3).
 */
package yokai.desktop

import android.os.Bundle
import com.android.apksig.ApkVerifier
import com.googlecode.d2j.DexConstants
import com.googlecode.d2j.DexLabel
import com.googlecode.d2j.Method
import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.node.DexCodeNode
import com.googlecode.d2j.node.DexFileNode
import com.googlecode.d2j.node.DexMethodNode
import com.googlecode.d2j.node.insn.ConstStmtNode
import com.googlecode.d2j.node.insn.DexLabelStmtNode
import com.googlecode.d2j.node.insn.FieldStmtNode
import com.googlecode.d2j.node.insn.FilledNewArrayStmtNode
import com.googlecode.d2j.node.insn.JumpStmtNode
import com.googlecode.d2j.node.insn.MethodStmtNode
import com.googlecode.d2j.node.insn.PackedSwitchStmtNode
import com.googlecode.d2j.node.insn.SparseSwitchStmtNode
import com.googlecode.d2j.node.insn.Stmt1RNode
import com.googlecode.d2j.node.insn.Stmt2R1NNode
import com.googlecode.d2j.node.insn.Stmt2RNode
import com.googlecode.d2j.node.insn.Stmt3RNode
import com.googlecode.d2j.node.insn.TypeStmtNode
import com.googlecode.d2j.reader.BaseDexFileReader
import com.googlecode.d2j.reader.MultiDexFileReader
import com.googlecode.d2j.reader.Op
import com.googlecode.d2j.visitors.DexFileVisitor
import com.googlecode.dex2jar.tools.BaksmaliBaseDexExceptionHandler
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import java.io.File
import java.net.URLClassLoader
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.streams.asSequence
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import net.dongliu.apk.parser.ApkFile
import net.dongliu.apk.parser.ApkParsers
import okhttp3.CacheControl
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.w3c.dom.Element
import org.w3c.dom.Node
import xyz.nulldev.androidcompat.io.AndroidFiles

data class LoadedExtension(
    val pkgName: String,
    val name: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: Double,
    val sources: List<Source>,
    val jarFile: File,
    val signatureFingerprint: String = "",
    val classLoader: URLClassLoader? = null,
) : AutoCloseable {
    override fun close() {
        runCatching { classLoader?.close() }
    }
}

data class InspectedApk(
    val pkgName: String,
    val name: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: Double,
    val signatureFingerprint: String,
    val apkFile: File,
)

class DesktopExtensionLoader(
    private val androidFiles: AndroidFiles,
    private val network: NetworkHelper,
) {
    companion object {
        private const val EXTENSION_FEATURE = "tachiyomi.extension"
        private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
        private const val METADATA_NAME = "tachiyomix.name"
        private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"
        private const val LIB_VERSION_MIN = 1.3
        private const val LIB_VERSION_MAX = 1.6
        private const val TRANSLATOR_VERSION = "2"

        private val CONCRETE_FILTER_TARGETS: Map<String, List<String>> = mapOf(
            "eu/kanade/tachiyomi/source/model/Filter\$Group" to listOf(
                "(Ljava/lang/String;Ljava/util/List;)V",
            ),
            "eu/kanade/tachiyomi/source/model/Filter\$Select" to listOf(
                "(Ljava/lang/String;[Ljava/lang/Object;I)V",
                "(Ljava/lang/String;[Ljava/lang/Object;IILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            ),
            "eu/kanade/tachiyomi/source/model/Filter\$Text" to listOf(
                "(Ljava/lang/String;Ljava/lang/String;)V",
                "(Ljava/lang/String;Ljava/lang/String;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            ),
            "eu/kanade/tachiyomi/source/model/Filter\$CheckBox" to listOf(
                "(Ljava/lang/String;Z)V",
                "(Ljava/lang/String;ZILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            ),
            "eu/kanade/tachiyomi/source/model/Filter\$TriState" to listOf(
                "(Ljava/lang/String;I)V",
                "(Ljava/lang/String;IILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            ),
            "eu/kanade/tachiyomi/source/model/Filter\$Sort" to listOf(
                "(Ljava/lang/String;[Ljava/lang/String;Leu/kanade/tachiyomi/source/model/Filter\$Sort\$Selection;)V",
                "(Ljava/lang/String;[Ljava/lang/String;Leu/kanade/tachiyomi/source/model/Filter\$Sort\$Selection;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            ),
        )

        private fun concreteFilterInternalName(abstractFilterInternalName: String): String {
            val simple = abstractFilterInternalName.substringAfterLast('$')
            return "yokai/desktop/compat/ConcreteFilter\$$simple"
        }
    }

    suspend fun downloadApkToFile(apkUrl: String, destFile: File) {
        destFile.parentFile?.mkdirs()
        val tmpFile = File(destFile.parentFile, "${destFile.name}.download")
        val response = network.client
            .newCall(GET(apkUrl, cache = CacheControl.FORCE_NETWORK))
            .awaitSuccess()
        response.body.byteStream().use { input ->
            tmpFile.outputStream().buffered().use { out ->
                input.copyTo(out)
            }
        }
        Files.move(tmpFile.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    fun inspectApk(apkFile: File): InspectedApk {
        val meta = ApkParsers.getMetaInfo(apkFile)
        val pkgName = meta.packageName
        val versionName = meta.versionName ?: error("Missing versionName in $pkgName")
        val versionCode = meta.versionCode ?: 0L

        val usesExtensionFeature = meta.usesFeatures.any { it.name == EXTENSION_FEATURE }
        require(usesExtensionFeature) { "APK $pkgName does not declare feature $EXTENSION_FEATURE" }

        val metaBundle = parseManifestMetaData(apkFile)
        val extName = metaBundle.getString(METADATA_NAME) ?: meta.name.substringAfter("Tachiyomi: ")
        val libVersion = metaBundle.getString(METADATA_EXTENSION_LIB)?.toDoubleOrNull()
            ?: versionName.substringBeforeLast('.').toDoubleOrNull()
            ?: error("Could not determine extension libVersion for $pkgName ($versionName)")

        require(libVersion in LIB_VERSION_MIN..LIB_VERSION_MAX) {
            "Extension $pkgName libVersion=$libVersion outside supported $LIB_VERSION_MIN..$LIB_VERSION_MAX"
        }

        val fingerprint = verifyAndGetSignatureFingerprint(apkFile)
        return InspectedApk(
            pkgName = pkgName,
            name = extName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            signatureFingerprint = fingerprint,
            apkFile = apkFile,
        )
    }

    fun verifyAndGetSignatureFingerprint(apkFile: File): String {
        val verification = ApkVerifier.Builder(apkFile)
            .setMinCheckedPlatformVersion(26)
            .build()
            .verify()
        require(verification.isVerified) {
            val errs = verification.errors.joinToString("; ") { it.toString() }
            "APK signature verification failed for ${apkFile.name}: $errs"
        }
        val cert = verification.signerCertificates.firstOrNull()
            ?: error("No signing certificate found in ${apkFile.name}")
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun packageDir(pkgName: String): File = File(androidFiles.packagesDir, pkgName)

    fun uninstallPackage(pkgName: String) {
        packageDir(pkgName).deleteRecursively()
    }

    suspend fun downloadAndLoad(pkgName: String, apkUrl: String, forceRedownload: Boolean = false): LoadedExtension {
        val pkgDir = packageDir(pkgName).apply { mkdirs() }
        val apkFile = File(pkgDir, "package.apk")
        val jarFile = File(pkgDir, "translated.jar")

        if (forceRedownload || !apkFile.exists() || apkFile.length() == 0L) {
            println("  Downloading APK from $apkUrl ...")
            downloadApkToFile(apkUrl, apkFile)
            if (jarFile.exists()) jarFile.delete()
        } else {
            println("  Using cached APK: ${apkFile.absolutePath}")
        }

        return loadFromApk(apkFile, jarFile)
    }

    fun loadFromApk(apkFile: File, jarFile: File): LoadedExtension {
        val meta = ApkParsers.getMetaInfo(apkFile)
        val pkgName = meta.packageName
        val versionName = meta.versionName ?: error("Missing versionName in $pkgName")
        val versionCode = meta.versionCode ?: 0L

        val usesExtensionFeature = meta.usesFeatures.any { it.name == EXTENSION_FEATURE }
        require(usesExtensionFeature) { "APK $pkgName does not declare feature $EXTENSION_FEATURE" }

        val metaBundle = parseManifestMetaData(apkFile)
        val extName = metaBundle.getString(METADATA_NAME) ?: meta.name.substringAfter("Tachiyomi: ")
        val libVersion = metaBundle.getString(METADATA_EXTENSION_LIB)?.toDoubleOrNull()
            ?: versionName.substringBeforeLast('.').toDoubleOrNull()
            ?: error("Could not determine extension libVersion for $pkgName ($versionName)")

        require(libVersion in LIB_VERSION_MIN..LIB_VERSION_MAX) {
            "Extension $pkgName libVersion=$libVersion outside supported $LIB_VERSION_MIN..$LIB_VERSION_MAX"
        }

        val rawSourceClasses = metaBundle.getString(METADATA_SOURCE_CLASS)
            ?: error("Missing $METADATA_SOURCE_CLASS metadata in $pkgName")

        val fingerprint = runCatching { verifyAndGetSignatureFingerprint(apkFile) }.getOrDefault("")

        val jarVersionFile = File(apkFile.parentFile, "translated.version")
        val cacheValid = jarFile.exists() &&
            jarFile.length() > 0L &&
            jarVersionFile.exists() &&
            jarVersionFile.readText().trim() == TRANSLATOR_VERSION

        if (!cacheValid) {
            println("  Translating classes.dex -> ${jarFile.name} ...")
            dexToJar(apkFile.toPath(), jarFile.toPath())
            jarVersionFile.writeText(TRANSLATOR_VERSION)
        } else {
            println("  Using cached JAR: ${jarFile.absolutePath}")
        }

        val classLoader = ExtensionClassLoader(
            arrayOf(jarFile.toURI().toURL()),
            this::class.java.classLoader,
        )

        val sources = try {
            rawSourceClasses
                .split(";")
                .map { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.startsWith(".")) "$pkgName$trimmed" else trimmed
                }
                .flatMap { className ->
                    val clazz = Class.forName(className, false, classLoader)
                    when (val instance = clazz.getDeclaredConstructor().newInstance()) {
                        is Source -> listOf(instance)
                        is SourceFactory -> instance.createSources()
                        else -> error("Unknown source class type: ${instance.javaClass.name}")
                    }
                }
        } catch (t: Throwable) {
            runCatching { classLoader.close() }
            throw t
        }

        return LoadedExtension(
            pkgName = pkgName,
            name = extName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            sources = sources,
            jarFile = jarFile,
            signatureFingerprint = fingerprint,
            classLoader = classLoader,
        )
    }

    private fun parseManifestMetaData(apkFile: File): Bundle {
        val bundle = Bundle()
        ApkFile(apkFile).use { parsed ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(parsed.manifestXml.byteInputStream())
            val appNode = doc.getElementsByTagName("application").item(0) ?: return bundle
            val children = appNode.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node.nodeType != Node.ELEMENT_NODE) continue
                val elem = node as Element
                if (elem.tagName != "meta-data") continue
                val key = elem.attributes.getNamedItem("android:name")?.nodeValue ?: continue
                val value = elem.attributes.getNamedItem("android:value")?.nodeValue
                    ?: elem.attributes.getNamedItem("android:resource")?.nodeValue
                    ?: continue
                bundle.putString(key, value)
            }
        }
        return bundle
    }

    private fun dexToJar(apkPath: Path, jarPath: Path) {
        val rawReader = MultiDexFileReader.open(Files.readAllBytes(apkPath))
        val dexFileNode = DexFileNode()
        rawReader.accept(dexFileNode)
        repairR8InlinedConstructors(dexFileNode)

        val repairedReader = object : BaseDexFileReader {
            override fun getDexVersion(): Int = dexFileNode.dexVersion

            override fun accept(dv: DexFileVisitor) {
                dexFileNode.accept(dv)
            }

            override fun accept(dv: DexFileVisitor, config: Int) {
                dexFileNode.accept(dv)
            }

            override fun accept(dv: DexFileVisitor, classIdx: Int, config: Int) {
                dexFileNode.clzs?.getOrNull(classIdx)?.accept(dv)
            }

            override fun getClassNames(): List<String> =
                dexFileNode.clzs?.map { it.className }.orEmpty()
        }

        val handler = BaksmaliBaseDexExceptionHandler()
        Dex2jar
            .from(repairedReader)
            .withExceptionHandler(handler)
            .reUseReg(false)
            .topoLogicalSort()
            .skipDebug(true)
            .optimizeSynchronized(false)
            .printIR(false)
            .noCode(false)
            .skipExceptions(false)
            .dontSanitizeNames(true)
            .computeFrames(true)
            .to(jarPath)

        if (handler.hasException()) {
            val errorFile = jarPath.resolveSibling("${apkPath.fileName}-dex2jar-error.txt")
            handler.dump(errorFile, emptyArray())
            error("dex2jar failed for $apkPath; see $errorFile")
        }

        patchTranslatedJar(jarPath)
        copyAssetsFromApkToJar(apkPath, jarPath)
    }

    private fun copyAssetsFromApkToJar(apkPath: Path, jarPath: Path) {
        val assetEntries = ArrayList<Pair<String, ByteArray>>()
        ZipInputStream(Files.newInputStream(apkPath).buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory && entry.name.startsWith("assets/")) {
                    assetEntries += entry.name to zis.readBytes()
                }
                zis.closeEntry()
            }
        }
        if (assetEntries.isEmpty()) return

        FileSystems.newFileSystem(jarPath, null as ClassLoader?).use { fs ->
            for ((name, bytes) in assetEntries) {
                val target = fs.getPath("/", name)
                target.parent?.let { Files.createDirectories(it) }
                Files.write(
                    target,
                    bytes,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )
            }
        }
    }

    /**
     * Provides JVM-verifiable stub classes for newer optional `tachiyomix 1.6` nested types
     * (e.g. `SManga$ContentRating`) that extensions check via reflection before calling,
     * without modifying `:source:api`.
     */
    private class ExtensionClassLoader(
        urls: Array<java.net.URL>,
        parent: ClassLoader,
    ) : URLClassLoader(urls, parent) {
        override fun findClass(name: String): Class<*> {
            return try {
                super.findClass(name)
            } catch (e: ClassNotFoundException) {
                val bytes = generateOptionalSourceStub(name) ?: throw e
                defineClass(name, bytes, 0, bytes.size)
            }
        }

        private fun generateOptionalSourceStub(name: String): ByteArray? = when {
            name == "eu.kanade.tachiyomi.source.model.SManga\$ContentRating" ||
                name == "eu.kanade.tachiyomi.source.model.SManga\$ReadingMode" ||
                name == "eu.kanade.tachiyomi.source.model.SManga\$Tracker"
            -> buildEnumStub(name.replace('.', '/'))
            name == "eu.kanade.tachiyomi.source.model.SChapter\$Thumbnail" -> buildThumbnailStub(name.replace('.', '/'))
            name.startsWith("yokai.desktop.compat.ConcreteFilter\$") -> {
                val simple = name.substringAfterLast('$')
                val superInternal = "eu/kanade/tachiyomi/source/model/Filter\$$simple"
                val ctors = CONCRETE_FILTER_TARGETS[superInternal] ?: return null
                buildConcreteFilterStub(name.replace('.', '/'), superInternal, ctors)
            }
            else -> null
        }

        private fun buildConcreteFilterStub(
            internalName: String,
            superInternalName: String,
            ctorDescriptors: List<String>,
        ): ByteArray {
            val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
            cw.visit(
                Opcodes.V17,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER,
                internalName,
                null,
                superInternalName,
                null,
            )
            for (desc in ctorDescriptors) {
                cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", desc, null, null).apply {
                    visitCode()
                    visitVarInsn(Opcodes.ALOAD, 0)
                    var slot = 1
                    val argTypes = Type.getArgumentTypes(desc)
                    for (t in argTypes) {
                        visitVarInsn(t.getOpcode(Opcodes.ILOAD), slot)
                        slot += t.size
                    }
                    visitMethodInsn(Opcodes.INVOKESPECIAL, superInternalName, "<init>", desc, false)
                    visitInsn(Opcodes.RETURN)
                    visitMaxs(slot, slot)
                    visitEnd()
                }
            }
            cw.visitEnd()
            return cw.toByteArray()
        }

        private fun buildEnumStub(internalName: String): ByteArray {
            val cw = ClassWriter(0)
            cw.visit(
                Opcodes.V17,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER or Opcodes.ACC_ENUM,
                internalName,
                "Ljava/lang/Enum<L$internalName;>;",
                "java/lang/Enum",
                null,
            )
            cw.visitEnd()
            return cw.toByteArray()
        }

        private fun buildThumbnailStub(internalName: String): ByteArray {
            val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
            cw.visit(
                Opcodes.V17,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
                internalName,
                null,
                "java/lang/Object",
                null,
            )
            cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(Ljava/lang/String;D)V", null, null).apply {
                visitCode()
                visitVarInsn(Opcodes.ALOAD, 0)
                visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
                visitInsn(Opcodes.RETURN)
                visitMaxs(1, 4)
                visitEnd()
            }
            cw.visitMethod(Opcodes.ACC_PUBLIC, "getUrl", "()Ljava/lang/String;", null, null).apply {
                visitCode()
                visitLdcInsn("")
                visitInsn(Opcodes.ARETURN)
                visitMaxs(1, 1)
                visitEnd()
            }
            cw.visitMethod(Opcodes.ACC_PUBLIC, "getAspectRatio", "()D", null, null).apply {
                visitCode()
                visitInsn(Opcodes.DCONST_0)
                visitInsn(Opcodes.DRETURN)
                visitMaxs(2, 1)
                visitEnd()
            }
            cw.visitEnd()
            return cw.toByteArray()
        }
    }

    /**
     * R8 full mode can strip an empty subclass `<init>(...)V` and emit
     * `new-instance vR, LSub;` followed by `invoke-direct {vR, ...}, LSuper;.<init>:(...)V`.
     * Valid on Android ART, but dex2jar lowers it to `new Super` -> VerifyError on JVM.
     * Repair those calls in the DEX AST and synthesize matching forwarding `<init>` methods.
     */
    private fun repairR8InlinedConstructors(dexFileNode: DexFileNode) {
        val classes = dexFileNode.clzs ?: return
        val classesByName = classes.associateBy { it.className }
        val constructorsToSynthesize = LinkedHashSet<Pair<String, List<String>>>()

        var rewrittenCount = 0
        for (cls in classes) {
            for (method in cls.methods.orEmpty()) {
                val codeNode = method.codeNode ?: continue
                val stmts = codeNode.stmts ?: continue
                val branchTargets = HashSet<DexLabel>().apply {
                    for (tc in codeNode.tryStmts.orEmpty()) {
                        add(tc.start)
                        add(tc.end)
                        tc.handler?.forEach { add(it) }
                    }
                    for (s in stmts) {
                        when (s) {
                            is JumpStmtNode -> add(s.label)
                            is PackedSwitchStmtNode -> s.labels?.forEach { add(it) }
                            is SparseSwitchStmtNode -> s.labels?.forEach { add(it) }
                        }
                    }
                }
                val newInstanceTypes = HashMap<Int, String>()

                for (i in stmts.indices) {
                    when (val stmt = stmts[i]) {
                        is DexLabelStmtNode -> {
                            if (stmt.label in branchTargets) newInstanceTypes.clear()
                        }
                        is TypeStmtNode -> {
                            if (stmt.op == Op.NEW_INSTANCE) {
                                newInstanceTypes[stmt.a] = stmt.type
                                classesByName[stmt.type]?.let { instantiatedCls ->
                                    if ((instantiatedCls.access and DexConstants.ACC_ABSTRACT) != 0) {
                                        instantiatedCls.access = instantiatedCls.access and DexConstants.ACC_ABSTRACT.inv()
                                    }
                                }
                            } else {
                                newInstanceTypes.remove(stmt.a)
                            }
                        }
                        is ConstStmtNode -> newInstanceTypes.remove(stmt.a)
                        is Stmt1RNode -> newInstanceTypes.remove(stmt.a)
                        is Stmt2R1NNode -> newInstanceTypes.remove(stmt.distReg)
                        is Stmt3RNode -> newInstanceTypes.remove(stmt.a)
                        is FieldStmtNode -> newInstanceTypes.remove(stmt.a)
                        is FilledNewArrayStmtNode -> Unit
                        is Stmt2RNode -> {
                            if (stmt.op == Op.MOVE_OBJECT ||
                                stmt.op == Op.MOVE_OBJECT_FROM16 ||
                                stmt.op == Op.MOVE_OBJECT_16
                            ) {
                                val srcType = newInstanceTypes[stmt.b]
                                if (srcType != null) {
                                    newInstanceTypes[stmt.a] = srcType
                                } else {
                                    newInstanceTypes.remove(stmt.a)
                                }
                            } else {
                                newInstanceTypes.remove(stmt.a)
                            }
                        }
                        is MethodStmtNode -> {
                            val isDirectInit = stmt.op == Op.INVOKE_DIRECT || stmt.op == Op.INVOKE_DIRECT_RANGE
                            val m = stmt.method
                            if (isDirectInit && m.name == "<init>" && stmt.args.isNotEmpty()) {
                                val targetReg = stmt.args[0]
                                val targetType = newInstanceTypes.remove(targetReg)
                                if (targetType != null && targetType != m.owner) {
                                    val chain = collectSuperChainTo(targetType, m.owner, classesByName)
                                    if (chain != null) {
                                        stmts[i] = MethodStmtNode(
                                            stmt.op,
                                            stmt.args,
                                            Method(targetType, "<init>", m.parameterTypes, "V"),
                                        )
                                        val paramList = m.parameterTypes.toList()
                                        for (clsInChain in chain) {
                                            constructorsToSynthesize += clsInChain to paramList
                                        }
                                        rewrittenCount++
                                    }
                                } else if (targetType == null &&
                                    method.method.name == "<init>" &&
                                    m.owner != cls.className &&
                                    m.owner != cls.superClass &&
                                    cls.superClass != null
                                ) {
                                    val chain = collectSuperChainTo(cls.superClass, m.owner, classesByName)
                                    if (chain != null) {
                                        stmts[i] = MethodStmtNode(
                                            stmt.op,
                                            stmt.args,
                                            Method(cls.superClass, "<init>", m.parameterTypes, "V"),
                                        )
                                        val paramList = m.parameterTypes.toList()
                                        for (clsInChain in chain) {
                                            constructorsToSynthesize += clsInChain to paramList
                                        }
                                        rewrittenCount++
                                    }
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
        println("  [DEX-REPAIR] Rewrote $rewrittenCount super.<init>() calls across ${constructorsToSynthesize.size} constructor signature(s)")

        for ((className, paramTypes) in constructorsToSynthesize) {
            val targetClass = classesByName[className] ?: continue
            val methods = targetClass.methods ?: ArrayList<DexMethodNode>().also { targetClass.methods = it }
            val hasMatchingInit = methods.any {
                it.method.name == "<init>" && it.method.parameterTypes.toList() == paramTypes
            }
            if (!hasMatchingInit) {
                val paramArray = paramTypes.toTypedArray()
                val argRegs = ArrayList<Int>(1 + paramTypes.size * 2)
                argRegs += 0 // `this`
                var nextReg = 1
                for (p in paramTypes) {
                    argRegs += nextReg
                    if (p == "J" || p == "D") {
                        argRegs += nextReg + 1
                        nextReg += 2
                    } else {
                        nextReg += 1
                    }
                }
                val initMethod = Method(className, "<init>", paramArray, "V")
                val initNode = DexMethodNode(DexConstants.ACC_PUBLIC or DexConstants.ACC_CONSTRUCTOR, initMethod).apply {
                    codeNode = DexCodeNode().apply {
                        visitRegister(nextReg)
                        val invokeOp = if (argRegs.size <= 5) Op.INVOKE_DIRECT else Op.INVOKE_DIRECT_RANGE
                        visitMethodStmt(
                            invokeOp,
                            argRegs.toIntArray(),
                            Method(targetClass.superClass, "<init>", paramArray, "V"),
                        )
                        visitStmt0R(Op.RETURN_VOID)
                    }
                }
                methods.add(initNode)
            }
        }
    }

    private fun collectSuperChainTo(
        startClass: String,
        targetSuper: String,
        classesByName: Map<String, com.googlecode.d2j.node.DexClassNode>,
    ): List<String>? {
        val chain = ArrayList<String>()
        var current: String? = startClass
        while (current != null && current != targetSuper) {
            val node = classesByName[current] ?: return null
            chain += current
            current = node.superClass
        }
        return if (current == targetSuper && chain.isNotEmpty()) chain else null
    }

    /**
     * Post-dex2jar ASM pass:
     * 1. Collects all classes instantiated directly via `NEW` and clears `ACC_ABSTRACT` on any non-interface
     *    JAR class in that set (fixing R8/dex2jar artifacts like Mangabat `l2`).
     * 2. Rewrites `java/text/SimpleDateFormat` references to AndroidCompat's ICU4J-backed replacement
     *    (adapted from Suwayomi-Server BytecodeEditor, MPL 2.0).
     * 3. Rewrites direct `new Filter$Group(...)` (and other instantiations of abstract Filter subclasses
     *    from extensions-lib 1.6) to concrete subclasses generated in `ExtensionClassLoader`, leaving
     *    `super.<init>()` inside genuine subclasses untouched.
     */
    private fun patchTranslatedJar(jarFile: Path) {
        val targetSdf = "java/text/SimpleDateFormat"
        val replacementSdf = "xyz/nulldev/androidcompat/replace/java/text/SimpleDateFormat"
        fun String?.replaceExact(): String? = if (this == targetSdf) replacementSdf else this
        fun String?.replaceInDesc(): String? = this?.replace(targetSdf, replacementSdf)

        FileSystems.newFileSystem(jarFile, null as ClassLoader?).use { fs ->
            val classPaths = Files.walk(fs.getPath("/")).use { stream ->
                stream.asSequence()
                    .filter { !Files.isDirectory(it) && it.toString().endsWith(".class") }
                    .toList()
            }

            // Pass 1: find all internal class names instantiated via `NEW`.
            val directlyInstantiated = HashSet<String>()
            for (classPath in classPaths) {
                val bytes = Files.readAllBytes(classPath)
                if (bytes.size < 4) continue
                ClassReader(bytes).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        override fun visitMethod(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            exceptions: Array<out String>?,
                        ): MethodVisitor {
                            return object : MethodVisitor(Opcodes.ASM9) {
                                override fun visitTypeInsn(opcode: Int, type: String?) {
                                    if (opcode == Opcodes.NEW && type != null) {
                                        directlyInstantiated += type
                                    }
                                }
                            }
                        }
                    },
                    ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
                )
            }

            // Pass 2: rewrite classes cleanly.
            for (classPath in classPaths) {
                val bytes = Files.readAllBytes(classPath)
                if (bytes.size < 4) continue
                val cr = ClassReader(bytes)
                val cw = ClassWriter(cr, 0)
                var currentSuperName: String? = null
                cr.accept(
                    object : ClassVisitor(Opcodes.ASM9, cw) {
                        override fun visit(
                            version: Int,
                            access: Int,
                            name: String?,
                            signature: String?,
                            superName: String?,
                            interfaces: Array<out String>?,
                        ) {
                            currentSuperName = superName
                            val fixedAccess = if (
                                name != null &&
                                name in directlyInstantiated &&
                                (access and Opcodes.ACC_INTERFACE) == 0 &&
                                (access and Opcodes.ACC_ABSTRACT) != 0
                            ) {
                                access and Opcodes.ACC_ABSTRACT.inv()
                            } else {
                                access
                            }
                            super.visit(
                                version,
                                fixedAccess,
                                name,
                                signature.replaceInDesc(),
                                superName.replaceExact(),
                                interfaces?.map { it.replaceExact() ?: it }?.toTypedArray(),
                            )
                        }

                        override fun visitField(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            value: Any?,
                        ): FieldVisitor? {
                            return super.visitField(
                                access,
                                name,
                                descriptor.replaceInDesc(),
                                signature.replaceInDesc(),
                                value,
                            )
                        }

                        override fun visitMethod(
                            access: Int,
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            exceptions: Array<out String>?,
                        ): MethodVisitor {
                            val mv = super.visitMethod(
                                access,
                                name,
                                descriptor.replaceInDesc(),
                                signature.replaceInDesc(),
                                exceptions,
                            )
                            val isConstructor = name == "<init>"
                            val superAtVisit = currentSuperName
                            val pendingFilterNews = HashMap<String, Int>()
                            var superInitCompleted = !(isConstructor && superAtVisit in CONCRETE_FILTER_TARGETS)

                            return object : MethodVisitor(Opcodes.ASM9, mv) {
                                override fun visitTypeInsn(opcode: Int, type: String?) {
                                    if (opcode == Opcodes.NEW && type != null && type in CONCRETE_FILTER_TARGETS) {
                                        pendingFilterNews[type] = (pendingFilterNews[type] ?: 0) + 1
                                        super.visitTypeInsn(opcode, concreteFilterInternalName(type))
                                        return
                                    }
                                    super.visitTypeInsn(opcode, type.replaceExact())
                                }

                                override fun visitMethodInsn(
                                    opcode: Int,
                                    owner: String?,
                                    name: String?,
                                    descriptor: String?,
                                    isInterface: Boolean,
                                ) {
                                    if (opcode == Opcodes.INVOKESPECIAL &&
                                        name == "<init>" &&
                                        owner != null &&
                                        owner in CONCRETE_FILTER_TARGETS
                                    ) {
                                        val pending = pendingFilterNews[owner] ?: 0
                                        if (pending > 0) {
                                            pendingFilterNews[owner] = pending - 1
                                            super.visitMethodInsn(
                                                opcode,
                                                concreteFilterInternalName(owner),
                                                name,
                                                descriptor.replaceInDesc(),
                                                isInterface,
                                            )
                                            return
                                        }
                                        if (!superInitCompleted && owner == superAtVisit) {
                                            superInitCompleted = true
                                            super.visitMethodInsn(
                                                opcode,
                                                owner,
                                                name,
                                                descriptor.replaceInDesc(),
                                                isInterface,
                                            )
                                            return
                                        }
                                    }
                                    super.visitMethodInsn(
                                        opcode,
                                        owner.replaceExact(),
                                        name,
                                        descriptor.replaceInDesc(),
                                        isInterface,
                                    )
                                }

                                override fun visitFieldInsn(
                                    opcode: Int,
                                    owner: String?,
                                    name: String?,
                                    descriptor: String?,
                                ) {
                                    super.visitFieldInsn(opcode, owner.replaceExact(), name, descriptor.replaceInDesc())
                                }
                            }
                        }
                    },
                    0,
                )
                Files.write(
                    classPath,
                    cw.toByteArray(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )
            }
        }
    }
}
