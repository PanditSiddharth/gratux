package com.gratux.editor

import android.content.Context
import com.gratux.ai.AiPrompts
import com.gratux.linux.ExtensionManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Ships the catalog in assets/bundled-extensions.json (themes, snippet packs and
 * command packs) as normal Gratux extensions, so they show up in the Extensions
 * screen and can be enabled / disabled / removed like user-installed ones.
 * The AI Assistant extension is generated in code (see [aiAssistantEntry]).
 *
 * Manifests are refreshed on every start (so catalog updates arrive with app
 * updates) while the user's enabled/disabled choice is preserved.
 */
class BundledExtensions(
    private val context: Context,
    private val extensions: ExtensionManager,
) {
    fun ensureManifests() {
        extensions.ensureRoot()
        val entries = mutableListOf<JSONObject>()

        val text = runCatching {
            context.assets.open("bundled-extensions.json").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
        val catalog = text?.let { runCatching { JSONArray(it) }.getOrNull() }
        if (catalog != null) {
            for (i in 0 until catalog.length()) catalog.optJSONObject(i)?.let { entries += it }
        }
        entries += aiAssistantEntry()

        for (entry in entries) {
            val id = entry.optString("id").replace(Regex("[^A-Za-z0-9_.-]"), "_")
            if (id.isBlank()) continue

            val dir = File(extensions.rootPath(), id)
            val file = File(dir, "manifest.json")
            val enabled = if (file.isFile) {
                runCatching { JSONObject(file.readText()).optBoolean("enabled", true) }.getOrDefault(true)
            } else {
                true
            }
            dir.mkdirs()

            val manifest = JSONObject()
                .put("id", id)
                .put("name", entry.optString("name", id))
                .put("version", "1.0.0")
                .put("description", entry.optString("description", ""))
                .put("enabled", enabled)
                .put("contributes", entry.optJSONObject("contributes") ?: JSONObject())
            runCatching { file.writeText(manifest.toString(2)) }
        }
    }

    /** Palette commands handled by MainScreen via "builtin:ai:<id>" actions. */
    private fun aiAssistantEntry(): JSONObject {
        fun command(id: String, title: String, action: String) =
            JSONObject().put("id", id).put("title", title).put("action", action)

        val commands = JSONArray()
            .put(command("ai.chat", "AI: Open chat assistant", "builtin:ai:chat"))
            .put(command("ai.agent", "AI: Open coding agent", "builtin:ai:agent"))
        AiPrompts.quick.forEach {
            commands.put(command("ai.${it.id}", "AI: ${it.label}", "builtin:ai:${it.id}"))
        }
        commands.put(command("ai.settings", "AI: Providers, API keys & autocomplete", "builtin:ai:settings"))

        return JSONObject()
            .put("id", "ext-ai-assistant")
            .put("name", "AI Assistant")
            .put(
                "description",
                "Chat, coding agent and inline autocomplete. Works with Anthropic, OpenAI, Gemini, Grok, " +
                    "DeepSeek, Mistral, Groq, OpenRouter, Ollama and any OpenAI-compatible server.",
            )
            .put("contributes", JSONObject().put("commands", commands))
    }
}
