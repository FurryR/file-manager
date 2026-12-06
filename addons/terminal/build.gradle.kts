import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.terminal"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.terminal"
        minSdk = 26
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    lint { disable += "ExpiredTargetSdkVersion" }
}

// The terminal plugin owns the Termux surface, extra keys, session registry and
// the bytecode that turns Termux into a daemon-backed emulator.
dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(project(":addons:container-api"))
    compileOnly(project(":core"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly(platform("androidx.compose:compose-bom:2024.10.00"))
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.termux.termux-app:terminal-view:0.118.0")
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.instrumentation.transformClassesWith(
            JniStripClassVisitorFactory::class.java,
            InstrumentationScope.ALL
        ) {}
        variant.instrumentation.setAsmFramesComputationMode(
            FramesComputationMode.COMPUTE_FRAMES_FOR_INSTRUMENTED_METHODS
        )
    }
}

// ── ASM Bytecode Instrumentation ─────────────────────────────────────
// Strips JNI native methods from com.termux.terminal.JNI and redirects
// calls to io.furryr.file.util.ProcessHelper (daemon-backed). Also drops
// Termux's "[Process completed …]" screen append in the session handler:
// the app owns tab/connection state, so the banner must not overwrite the
// last transcript line on an SSH disconnect.

abstract class JniStripClassVisitorFactory :
    AsmClassVisitorFactory<InstrumentationParameters.None> {

    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor
    ): ClassVisitor = when (classContext.currentClassData.className) {
        "com.termux.terminal.TerminalSession\$MainThreadHandler" ->
            TerminalExitBannerVisitor(nextClassVisitor)
        "com.termux.view.textselection.TextSelectionCursorController\$1" ->
            TextSelectionActionModeVisitor(nextClassVisitor)
        "com.termux.terminal.TerminalSession\$1",
        "com.termux.terminal.TerminalSession\$2" ->
            TerminalStreamFactoryVisitor(nextClassVisitor)
        else -> JniClassVisitor(nextClassVisitor)
    }

    override fun isInstrumentable(classData: ClassData): Boolean =
        classData.className == "com.termux.terminal.JNI" ||
            classData.className == "com.termux.terminal.TerminalSession\$MainThreadHandler" ||
            classData.className == "com.termux.terminal.TerminalSession\$1" ||
            classData.className == "com.termux.terminal.TerminalSession\$2" ||
            classData.className == "com.termux.view.textselection.TextSelectionCursorController\$1"
}

/**
 * Replaces Termux's selection ActionMode menu (Copy/Paste/More) with the
 * app's browser-style actions. `onCreateActionMode` is replaced entirely so
 * Termux never asks the host context to resolve the plugin's string IDs.
 * `onPrepareActionMode` refreshes before returning, which Termux invalidates
 * on every selection change, so content-dependent rows follow the selection.
 */
class TextSelectionActionModeVisitor(next: ClassVisitor) : ClassVisitor(Opcodes.ASM9, next) {

    override fun visitMethod(
        access: Int, name: String, descriptor: String,
        signature: String?, exceptions: Array<String>?
    ): MethodVisitor? {
        val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
        if (name == "onCreateActionMode") {
            mv.visitCode()
            mv.visitSelectionMenu("populate")
            mv.visitInsn(Opcodes.ICONST_1)
            mv.visitInsn(Opcodes.IRETURN)
            mv.visitMaxs(0, 0)
            mv.visitEnd()
            return null
        }
        if (name != "onPrepareActionMode") return mv

        return object : MethodVisitor(Opcodes.ASM9, mv) {
            override fun visitInsn(opcode: Int) {
                if (opcode == Opcodes.IRETURN) {
                    visitSelectionMenu("refresh")
                }
                super.visitInsn(opcode)
            }
        }
    }

    private fun MethodVisitor.visitSelectionMenu(hook: String) {
        visitVarInsn(Opcodes.ALOAD, 0)
        visitFieldInsn(
            Opcodes.GETFIELD,
            "com/termux/view/textselection/TextSelectionCursorController\$1",
            "this\$0",
            "Lcom/termux/view/textselection/TextSelectionCursorController;",
        )
        visitMethodInsn(
            Opcodes.INVOKESTATIC,
            "com/termux/view/textselection/TextSelectionCursorController",
            "access\$000",
            "(Lcom/termux/view/textselection/TextSelectionCursorController;)Lcom/termux/view/TerminalView;",
            false,
        )
        visitVarInsn(Opcodes.ALOAD, 2)
        visitMethodInsn(
            Opcodes.INVOKESTATIC,
            "io/furryr/file/terminal/TerminalSelectionMenu",
            hook,
            "(Lcom/termux/view/TerminalView;Landroid/view/Menu;)V",
            false,
        )
    }
}

/**
 * Removes the `mEmulator.append(banner)` call from the process-exited handler.
 * The banner bytes, the emulator and the length are on the stack before the
 * call; discarding all three leaves `notifyScreenUpdate` and
 * `onSessionFinished` untouched, so the tab still closes/overlays correctly
 * while the previous transcript stays intact.
 */
class TerminalExitBannerVisitor(next: ClassVisitor) : ClassVisitor(Opcodes.ASM9, next) {

    override fun visitMethod(
        access: Int, name: String, descriptor: String,
        signature: String?, exceptions: Array<String>?
    ): MethodVisitor? {
        val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
        if (name != "handleMessage") return mv

        return object : MethodVisitor(Opcodes.ASM9, mv) {
            private var lastWasArrayLength = false

            override fun visitInsn(opcode: Int) {
                lastWasArrayLength = opcode == Opcodes.ARRAYLENGTH
                super.visitInsn(opcode)
            }

            override fun visitMethodInsn(
                opcode: Int, owner: String, name: String,
                descriptor: String, isInterface: Boolean
            ) {
                // The banner append is the one whose byte count comes from
                // `messageBytes.length`; the normal output append passes the
                // receive-buffer length local. Only drop the former.
                if (owner == "com/termux/terminal/TerminalEmulator" &&
                    name == "append" && descriptor == "([BI)V" && lastWasArrayLength
                ) {
                    visitInsn(Opcodes.POP) // byte count
                    visitInsn(Opcodes.POP) // banner bytes
                    visitInsn(Opcodes.POP) // emulator reference
                    lastWasArrayLength = false
                    return
                }
                lastWasArrayLength = false
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
            }
        }
    }
}

/**
 * Replaces the `new FileInputStream(fd)` / `new FileOutputStream(fd)` in
 * TerminalSession's reader/writer threads with [TerminalBridge] stream
 * adapters. The descriptor only carries the terminal-process token, so the
 * session never touches an OS fd for I/O.
 */
class TerminalStreamFactoryVisitor(next: ClassVisitor) : ClassVisitor(Opcodes.ASM9, next) {

    override fun visitMethod(
        access: Int, name: String, descriptor: String,
        signature: String?, exceptions: Array<String>?
    ): MethodVisitor? {
        val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
        if (name != "run") return mv

        return object : MethodVisitor(Opcodes.ASM9, mv) {
            private var skipNew: String? = null
            private var skipDup = false

            override fun visitTypeInsn(opcode: Int, type: String) {
                if (opcode == Opcodes.NEW &&
                    (type == "java/io/FileInputStream" || type == "java/io/FileOutputStream")
                ) {
                    skipNew = type
                    skipDup = true
                    return
                }
                super.visitTypeInsn(opcode, type)
            }

            override fun visitInsn(opcode: Int) {
                if (skipDup && opcode == Opcodes.DUP) {
                    skipDup = false
                    return
                }
                super.visitInsn(opcode)
            }

            override fun visitMethodInsn(
                opcode: Int, owner: String, name: String,
                descriptor: String, isInterface: Boolean
            ) {
                val skipped = skipNew
                if (opcode == Opcodes.INVOKESPECIAL &&
                    (owner == "java/io/FileInputStream" || owner == "java/io/FileOutputStream") &&
                    name == "<init>" && descriptor == "(Ljava/io/FileDescriptor;)V"
                ) {
                    skipNew = null
                    skipDup = false
                    val adapter = if (owner == "java/io/FileInputStream") "inputStream" else "outputStream"
                    mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        "io/furryr/file/terminal/TerminalBridge",
                        adapter,
                        "(Ljava/io/FileDescriptor;)Ljava/io/${if (owner == "java/io/FileInputStream") "FileInputStream" else "FileOutputStream"};",
                        false,
                    )
                    return
                }
                if (skipped != null) skipNew = null
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
            }
        }
    }
}

class JniClassVisitor(next: ClassVisitor) : ClassVisitor(Opcodes.ASM9, next) {

    override fun visitMethod(
        access: Int, name: String, descriptor: String,
        signature: String?, exceptions: Array<String>?
    ): MethodVisitor? {
        if (name == "<clinit>") return null
        if (access and Opcodes.ACC_NATIVE == 0) {
            return super.visitMethod(access, name, descriptor, signature, exceptions)
        }

        val newAccess = access and Opcodes.ACC_NATIVE.inv()
        val mv = super.visitMethod(newAccess, name, descriptor, signature, exceptions)
        mv.visitCode()

        val argTypes = Type.getArgumentTypes(descriptor)
        var idx = 0
        for (t in argTypes) {
            mv.visitVarInsn(t.getOpcode(Opcodes.ILOAD), idx)
            idx += t.size
        }
        mv.visitMethodInsn(
            Opcodes.INVOKESTATIC,
            "io/furryr/file/terminal/TerminalBridge",
            name,
            descriptor,
            false
        )
        mv.visitInsn(Type.getReturnType(descriptor).getOpcode(Opcodes.IRETURN))
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        return null
    }
}
