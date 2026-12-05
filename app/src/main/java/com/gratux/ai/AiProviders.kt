package com.gratux.ai

/** Wire formats. Almost every vendor speaks the OpenAI-compatible one. */
enum class AiProtocol { OPENAI, ANTHROPIC, GEMINI }

data class AiProviderSpec(
    val id: String,
    val label: String,
    val protocol: AiProtocol,
    val baseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val needsKey: Boolean = true,
    val note: String = "",
)

/**
 * Built-in provider presets. Base URL and model are editable per provider in
 * AI settings, so new models or self-hosted gateways work without an app update.
 */
object AiProviders {
    val all: List<AiProviderSpec> = listOf(
        AiProviderSpec(
            id = "anthropic",
            label = "Anthropic (Claude)",
            protocol = AiProtocol.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            defaultModel = "claude-sonnet-5-5",
            suggestedModels = listOf("claude-sonnet-5-5", "claude-opus-5-5", "claude-haiku-5-5"),
            note = "Haiku is a good fast model for inline autocomplete.",
        ),
        AiProviderSpec(
            id = "openai",
            label = "OpenAI (ChatGPT)",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o",
            suggestedModels = listOf("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "o4-mini"),
            note = "Use a non-reasoning model (e.g. gpt-4o-mini) for autocomplete.",
        ),
        AiProviderSpec(
            id = "gemini",
            label = "Google Gemini",
            protocol = AiProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            defaultModel = "gemini-2.5-flash",
            suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
            note = "Free API keys are available from Google AI Studio.",
        ),
        AiProviderSpec(
            id = "xai",
            label = "xAI (Grok)",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.x.ai/v1",
            defaultModel = "grok-4",
            suggestedModels = listOf("grok-4", "grok-3", "grok-3-mini", "grok-code-fast-1"),
        ),
        AiProviderSpec(
            id = "deepseek",
            label = "DeepSeek",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
            suggestedModels = listOf("deepseek-chat", "deepseek-reasoner"),
        ),
        AiProviderSpec(
            id = "mistral",
            label = "Mistral / Codestral",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.mistral.ai/v1",
            defaultModel = "mistral-large-latest",
            suggestedModels = listOf("mistral-large-latest", "codestral-latest", "mistral-small-latest"),
        ),
        AiProviderSpec(
            id = "groq",
            label = "Groq",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.groq.com/openai/v1",
            defaultModel = "llama-3.3-70b-versatile",
            suggestedModels = listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant"),
            note = "Very low latency: great for autocomplete.",
        ),
        AiProviderSpec(
            id = "cerebras",
            label = "Cerebras",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.cerebras.ai/v1",
            defaultModel = "llama-3.3-70b",
            suggestedModels = listOf("llama-3.3-70b", "llama3.1-8b"),
        ),
        AiProviderSpec(
            id = "openrouter",
            label = "OpenRouter (any model)",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "openai/gpt-4o-mini",
            suggestedModels = listOf(
                "openai/gpt-4o-mini",
                "anthropic/claude-sonnet-4.5",
                "google/gemini-2.5-flash",
                "deepseek/deepseek-chat",
                "meta-llama/llama-3.3-70b-instruct",
            ),
            note = "One key, hundreds of models from every vendor.",
        ),
        AiProviderSpec(
            id = "together",
            label = "Together AI",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.together.xyz/v1",
            defaultModel = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
            suggestedModels = listOf(
                "meta-llama/Llama-3.3-70B-Instruct-Turbo",
                "Qwen/Qwen2.5-Coder-32B-Instruct",
                "deepseek-ai/DeepSeek-V3",
            ),
        ),
        AiProviderSpec(
            id = "fireworks",
            label = "Fireworks AI",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.fireworks.ai/inference/v1",
            defaultModel = "accounts/fireworks/models/llama-v3p3-70b-instruct",
            suggestedModels = listOf("accounts/fireworks/models/llama-v3p3-70b-instruct"),
        ),
        AiProviderSpec(
            id = "perplexity",
            label = "Perplexity",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://api.perplexity.ai",
            defaultModel = "sonar-pro",
            suggestedModels = listOf("sonar-pro", "sonar"),
        ),
        AiProviderSpec(
            id = "ollama",
            label = "Ollama (local)",
            protocol = AiProtocol.OPENAI,
            baseUrl = "http://127.0.0.1:11434/v1",
            defaultModel = "qwen2.5-coder:7b",
            suggestedModels = listOf("qwen2.5-coder:7b", "llama3.2:3b", "deepseek-coder-v2"),
            needsKey = false,
            note = "Runs on your device or LAN. Start it with: ollama serve",
        ),
        AiProviderSpec(
            id = "lmstudio",
            label = "LM Studio (LAN)",
            protocol = AiProtocol.OPENAI,
            baseUrl = "http://192.168.1.10:1234/v1",
            defaultModel = "local-model",
            suggestedModels = listOf("local-model"),
            needsKey = false,
            note = "Change the URL to your computer's address.",
        ),
        AiProviderSpec(
            id = "custom",
            label = "Custom (OpenAI-compatible)",
            protocol = AiProtocol.OPENAI,
            baseUrl = "https://example.com/v1",
            defaultModel = "model-name",
            suggestedModels = emptyList(),
            needsKey = false,
            note = "Any server exposing /chat/completions (vLLM, LiteLLM, llama.cpp, Azure proxy...).",
        ),
    )

    fun byId(id: String): AiProviderSpec? = all.firstOrNull { it.id == id }
}

/** One-tap prompts shown in the assistant and contributed as palette commands. */
data class AiQuickPrompt(val id: String, val label: String, val prompt: String, val agent: Boolean)

object AiPrompts {
    val quick = listOf(
        AiQuickPrompt(
            "explain", "Explain current file",
            "Explain what the open file does, section by section, in plain language.",
            agent = false,
        ),
        AiQuickPrompt(
            "fix", "Find and fix bugs in current file",
            "Review the open file for bugs, edge cases and bad practices. Fix what you find directly in the file.",
            agent = true,
        ),
        AiQuickPrompt(
            "tests", "Write tests for current file",
            "Write tests for the open file using the testing framework this project already uses, " +
                "save them next to the code, then run them and fix any failures.",
            agent = true,
        ),
        AiQuickPrompt(
            "refactor", "Refactor current file",
            "Refactor the open file for readability and maintainability without changing behaviour. Apply the changes.",
            agent = true,
        ),
        AiQuickPrompt(
            "docs", "Add documentation comments",
            "Add concise documentation comments to the public functions and classes of the open file. Apply the changes.",
            agent = true,
        ),
    )
}
