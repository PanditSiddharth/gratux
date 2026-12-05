package com.gratux.extensions.runtime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.gratux.BuildConfig
import com.gratux.extensions.ExtensionPlatform
import com.gratux.extensions.ExtensionRuntime.ApiException
import com.gratux.extensions.ExtensionUiState
import com.gratux.linux.TermuxEnv
import org.json.JSONObject

/** `android.*` API plus the `env.info` snapshot. */
internal class RuntimeAndroidApi(
    private val context: Context,
    private val env: TermuxEnv,
    private val ui: ExtensionUiState,
    private val workspaceRoot: () -> String,
) {

    fun envInfo(): JSONObject = JSONObject()
        .put("appVersion", BuildConfig.VERSION_NAME)
        .put("sdkVersion", ExtensionPlatform.SDK_VERSION)
        .put("platform", ExtensionPlatform.PLATFORM)
        .put("arch", env.arch)
        .put("prefix", env.prefix.absolutePath)
        .put("home", env.home.absolutePath)
        .put("workspace", workspaceRoot())
        .put("isTermuxInstalled", env.isInstalled)

    fun deviceInfo(): JSONObject = JSONObject()
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("androidVersion", Build.VERSION.RELEASE)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("abi", env.arch)
        .put("appVersion", BuildConfig.VERSION_NAME)
        .put("packageName", context.packageName)

    suspend fun handle(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "android.showNotification" -> {
            showNotification(extensionId, p)
            okResult()
        }
        "android.copyToClipboard" -> {
            clipboard().setPrimaryClip(ClipData.newPlainText("Gratux", p.optString("text")))
            okResult()
        }
        "android.readClipboard" -> clipboard().primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
        "android.share" -> {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                p.optString("text").takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_TEXT, it) }
                p.optString("subject").takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(Intent.createChooser(intent, p.optString("subject", "Share")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            okResult()
        }
        "android.openUrl" -> {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(p.optString("url")))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            okResult()
        }
        "android.pickDocument" -> ui.requestDocumentPick(
            extensionId,
            p.optString("mimeType", "*/*"),
            p.optBoolean("multiple", false),
        )
        "android.readDocument" -> {
            val uri = Uri.parse(p.optString("uri"))
            context.contentResolver.openInputStream(uri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: throw ApiException("io", "Could not open document")
        }
        "android.readDocumentBytes" -> {
            val uri = Uri.parse(p.optString("uri"))
            context.contentResolver.openInputStream(uri)?.use(RuntimeFileOps::readBase64)
                ?: throw ApiException("io", "Could not open document")
        }
        "android.writeDocument" -> {
            val uri = Uri.parse(p.optString("uri"))
            context.contentResolver.openOutputStream(uri, "wt")?.use {
                it.write(p.optString("content").toByteArray(Charsets.UTF_8))
            } ?: throw ApiException("io", "Could not write document")
            okResult()
        }
        else -> unknownApi(method)
    }

    private fun clipboard(): ClipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private suspend fun showNotification(extensionId: String, p: JSONObject) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val granted = ui.requestAndroidPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            if (!granted) {
                throw ApiException("permission_denied", "Android notification permission was not granted")
            }
        }
        val id = p.optInt("id", extensionId.hashCode())
        val notification = NotificationCompat.Builder(context, "gratux_extensions")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(p.optString("title", "Gratux"))
            .setContentText(p.optString("body", ""))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (error: SecurityException) {
            throw ApiException("permission_denied", "Android notification permission is unavailable: ${error.message}")
        }
    }
}
