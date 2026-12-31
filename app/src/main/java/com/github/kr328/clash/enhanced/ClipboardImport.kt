package com.github.kr328.clash.enhanced

import android.content.ClipboardManager
import androidx.appcompat.app.AlertDialog
import androidx.core.content.getSystemService
import com.github.kr328.clash.MainActivity
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.util.pendingDir
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun MainActivity.importClipboard(design: MainDesign) {
    // 仅在用户点击后读取纯文本，避免触发剪贴板 URI 的隐式访问。
    val content = runCatching {
        getSystemService<ClipboardManager>()?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
    }.getOrNull().orEmpty()
    val url = content.startsWith("https://", true) || content.startsWith("http://", true)
    if (content.isEmpty() || (url && (content.any { it.isWhitespace() } || content.toHttpUrlOrNull() == null)) ||
        (!url && !Regex("""(?m)(?:^|[,{])\s*["']?(?:proxies|proxy-providers)["']?\s*:""").containsMatchIn(content))) {
        launch { design.showToast(R.string.en_invalid, ToastDuration.Long) }
        return
    }
    AlertDialog.Builder(this)
        .setTitle(if (url) R.string.en_import_url else R.string.en_import_yaml)
        .setMessage(R.string.en_import_note)
        .setNegativeButton(R.string.en_cancel, null)
        .setPositiveButton(R.string.en_import) { _, _ ->
            launch {
                design.dashboard.importClip.isEnabled = false
                try {
                    design.showToast(R.string.en_importing, ToastDuration.Short)
                    withProfile {
                        val type = if (url) Profile.Type.Url else Profile.Type.File
                        val uuid = create(type, getString(R.string.en_clip), if (url) content else "")
                        try {
                            if (!url) pendingDir.resolve(uuid.toString()).resolve("config.yaml").writeText(content)
                            // 交给已有的订阅下载与校验流程，成功后由用户选择启用。
                            commit(uuid)
                        } catch (e: Exception) {
                            withContext(NonCancellable) { runCatching { release(uuid) } }
                            throw e
                        }
                    }
                    design.showToast(R.string.en_imported, ToastDuration.Long)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    design.showToast(importError(e, url), ToastDuration.Long)
                } finally {
                    design.dashboard.importClip.isEnabled = true
                }
            }
        }.show()
}

internal fun importError(e: Exception, url: Boolean): Int {
    val message = e.message.orEmpty().lowercase()
    return when {
        "timeout" in message || "timed out" in message || "deadline" in message -> R.string.en_timeout
        "certificate" in message || "tls" in message -> R.string.en_cert
        "yaml" in message || "proxies" in message || "unmarshal" in message -> R.string.en_bad_config
        url -> R.string.en_bad_url
        e is java.io.IOException -> R.string.en_io
        else -> R.string.en_bad_config
    }
}
