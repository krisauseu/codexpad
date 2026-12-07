package dev.codexpad

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import dev.codexpad.ui.PadViewModel
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Opt-in. Sends one real turn in testprojekt and checks the clipboard on the device. */
class TransferTabletTestRunner : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            lateinit var vm: PadViewModel
            runOnMainSync { vm = ViewModelProvider(activity)[PadViewModel::class.java] }
            click("testprojekt")
            click("Neuer Thread")
            await { vm.session?.state?.value?.connected == true }
            val dir = File(targetContext.cacheDir, "artifacts/transfer-check").apply { mkdirs() }
            val zip = File(dir, "probe.zip")
            val code = java.util.UUID.randomUUID().toString().take(8)
            ZipOutputStream(zip.outputStream()).use {
                it.putNextEntry(ZipEntry("wert.txt"))
                it.write(code.toByteArray())
                it.closeEntry()
            }
            val files = listOf("Nord", "West", "Süd").mapIndexed { index, value ->
                File(dir, "probe-$index.txt").apply { writeText(value) }
            } + zip
            val uris = files.map { FileProvider.getUriForFile(targetContext, "dev.codexpad.artifacts", it) }
            runOnMainSync {
                vm.addAttachments(uris)
                check(vm.pendingFiles.size == 4) { vm.attachmentError.orEmpty() }
                vm.editDraft("Codex Pad Anhangstest. Lies nur wert.txt in der ZIP mit Python zipfile ohne Entpacken. " +
                    "Antworte mit dem Wert in der ersten Zeile und den drei Wörtern aus den Textanhängen " +
                    "in der zweiten Zeile. Keine weiteren Erklärungen oder Änderungen.")
            }
            awaitNode { it.text?.toString() == zip.name }
            click("Senden")
            await(1500) {
                check(vm.attachmentError == null && vm.sendError == null) { vm.attachmentError ?: vm.sendError.orEmpty() }
                vm.session?.state?.value?.timeline?.turns?.lastOrNull()?.terminal == true
            }
            val thread = checkNotNull(vm.threadId)
            fun verifyCopy() {
                val answer = vm.session!!.state.value.timeline.turns.last().items.last { it.type == "agentMessage" }.text
                check(listOf(code, "Nord", "West", "Süd").all { it in answer })
                val node = awaitNode { it.text?.toString() == answer }
                var card = node
                while (find(card) { it.text?.toString() == "Kopieren" } == null)
                    card = checkNotNull(card.parent)
                var button = checkNotNull(find(card) { it.text?.toString() == "Kopieren" })
                while (!button.isClickable) button = checkNotNull(button.parent)
                check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitNode { it.text?.toString() == "✓ Kopiert" }
                val clipboard = checkNotNull(targetContext.getSystemService(ClipboardManager::class.java))
                check(clipboard.primaryClip?.getItemAt(0)?.text?.toString() == answer)
            }
            verifyCopy()
            runOnMainSync { vm.back() }
            await { vm.threads.any { it.id == thread } }
            runOnMainSync { vm.openThread(thread) }
            await { vm.session?.state?.value?.timeline?.turns?.lastOrNull()?.terminal == true }
            verifyCopy()
            result.putString("stream", "PASS ZIP, three texts, exact clipboard and reopened history. Thread $thread\n")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", "FAIL ${failure.message} ${failure.stackTrace.take(5)}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, predicate)?.let { found -> return found } }
        return null
    }
    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        repeat(300) {
            uiAutomation.rootInActiveWindow?.let { find(it, predicate)?.let { found -> return found } }
            Thread.sleep(100)
        }
        error("Expected accessibility node missing")
    }
    private fun await(attempts: Int = 300, condition: () -> Boolean) {
        repeat(attempts) {
            var ready = false
            runOnMainSync { ready = condition() }
            if (ready) return
            Thread.sleep(100)
        }
        error("State condition timed out")
    }
    private fun click(text: String) {
        var node = awaitNode { it.text?.toString() == text && it.isEnabled }
        while (!node.isClickable) node = node.parent ?: error("Missing clickable parent: $text")
        check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        Thread.sleep(400)
    }
}
