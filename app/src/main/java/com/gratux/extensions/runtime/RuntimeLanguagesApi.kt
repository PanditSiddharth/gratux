package com.gratux.extensions.runtime

import com.gratux.editor.LanguageServerSpec
import com.gratux.editor.LspManager
import com.gratux.extensions.*
import com.gratux.extensions.ExtensionRuntime.ApiException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** `languages.*` and `lsp.*` APIs. */
internal class RuntimeLanguagesApi(
    private val lsp: LspManager,
    private val providers: RuntimeProviders,
    private val diagnostics: RuntimeDiagnostics,
    private val ui: ExtensionUiState,
    private val io: CoroutineDispatcher,
) {

    suspend fun handle(extensionId: String, manifest: ExtensionManifest, method: String, p: JSONObject): Any? =
        when (method) {
            // --------------------------------------------------------- languages
            "languages.registerProvider" -> providers.register(extensionId, p)
            "languages.unregisterProvider" -> providers.unregister(extensionId, p)
            "languages.registerLanguage" -> {
                lsp.registerLanguageAlias(p.optString("id"), p.optJSONArray("extensions"))
                okResult()
            }
            "languages.unregisterLanguage" -> okResult()
            "languages.list" -> lsp.languageList()
            "languages.setDiagnostics" -> {
                diagnostics.set(extensionId, p.optString("uri"), p.optJSONArray("diagnostics") ?: JSONArray())
                okResult()
            }
            "languages.getDiagnostics" -> diagnostics.get(p.optString("uri", ""))

            // --------------------------------------------------------------- lsp
            "lsp.registerServer" -> {
                val spec = LanguageServerSpec(
                    id = p.optString("id"),
                    label = p.optString("label", p.optString("id")),
                    languages = p.optJSONArray("languages")?.toStringList()?.toSet() ?: emptySet(),
                    languageId = p.optString("languageId", ""),
                    executable = p.optString("command", ""),
                    args = p.optJSONArray("args")?.toStringList() ?: listOf("--stdio"),
                    installCommand = p.optString("installCommand", ""),
                    description = "Provided by ${manifest.name}",
                )
                if (spec.id.isBlank() || spec.executable.isBlank()) {
                    throw ApiException("invalid", "registerServer needs id and command")
                }
                lsp.registerExtensionServer(spec, extensionId)
                okResult()
            }
            "lsp.unregisterServer" -> {
                lsp.unregisterExtensionServer(p.optString("id"))
                okResult()
            }
            "lsp.install" -> {
                val id = p.optString("id")
                val spec = lsp.spec(id) ?: throw ApiException("unknown_server", "Unknown language server '$id'")
                val code = lsp.install(spec) { line ->
                    ui.log(extensionId, "info", line)
                }
                JSONObject().put("ok", code == 0)
            }
            "lsp.start" -> JSONObject().put("ok", lsp.startServerById(p.optString("id")))
            "lsp.stop" -> JSONObject().put("ok", lsp.stopServerById(p.optString("id")))
            "lsp.status" -> status()
            "lsp.complete" -> {
                val items = withContext(io) {
                    lsp.complete(
                        p.optString("language"),
                        p.optString("uri"),
                        p.optString("text"),
                        p.optInt("line"),
                        p.optInt("character"),
                    )
                }
                JSONArray(items.map { item ->
                    JSONObject()
                        .put("label", item.label)
                        .put("insertText", item.insertText)
                        .put("detail", item.detail)
                        .put("kind", item.kind)
                        .put("editStart", item.editStart)
                        .put("editEnd", item.editEnd)
                })
            }
            "lsp.hover" -> {
                val text = withContext(io) {
                    lsp.hover(
                        p.optString("language"),
                        p.optString("uri"),
                        p.optString("text"),
                        p.optInt("line"),
                        p.optInt("character"),
                    )
                }
                if (text.isNullOrBlank()) JSONObject.NULL else JSONObject().put("contents", text)
            }
            "lsp.definition" -> withContext(io) {
                lsp.definition(
                    p.optString("language"),
                    p.optString("uri"),
                    p.optString("text"),
                    p.optInt("line"),
                    p.optInt("character"),
                )
            }
            "lsp.diagnostics" -> withContext(io) {
                lsp.diagnostics(
                    p.optString("language"),
                    p.optString("uri"),
                    p.optString("text"),
                )
            }
            else -> unknownApi(method)
        }

    private fun status(): JSONArray {
        val out = JSONArray()
        lsp.statuses().forEach { status ->
            out.put(
                JSONObject()
                    .put("id", status.spec.id)
                    .put("label", status.spec.label)
                    .put("installed", status.installed)
                    .put("running", status.running),
            )
        }
        return out
    }
}
