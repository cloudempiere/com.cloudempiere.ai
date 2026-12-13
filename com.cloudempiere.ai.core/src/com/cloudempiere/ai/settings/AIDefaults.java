package com.cloudempiere.ai.settings;

/**
 * Every fallback value of the AI plugin, in one place (CLD-3146, ADR-069).
 *
 * <p>A value here applies only when the setting is not configured: per provider in the AD_Dataset document
 * {@code ai.provider} ({@link ProviderSettings}), per role, organization or tenant in {@code ai.settings}
 * ({@link AISettings}). The defaults of {@code ai.settings} equal its schema's, which ProviderSettingsTest checks. Other classes do not declare
 * their own defaults; they read the setting, which falls back to the value here. docs/reference/SETTINGS.md lists
 * every setting with its default.
 */
public final class AIDefaults {

    private AIDefaults() {
    }

    // ---- models, when AIG_Provider.ModelName is empty ------------------------------------------------------------

    /** Anthropic API (provider type ANT): Claude Opus 5.5 (CLD-3145) */
    public static final String ANTHROPIC_MODEL = "claude-opus-5-5";
    /** AWS Bedrock (ABE): the global inference profile of Claude Opus 5.5, served from any region (CLD-3145) */
    public static final String BEDROCK_MODEL = "global.anthropic.claude-opus-5-5";
    /** Ollama (OLL) and the mock AI Hub (MCK) */
    public static final String LOCAL_MODEL = "llama3.2";

    /**
     * @param providerType AIG_Provider.AIGProviderType (ANT, ABE, SAT, OLL, MOA)
     * @return the chat model used when the provider has no Model Name; "unknown" for another type and for the AI Hub
     *         (SAT), which needs a Model Name: the plugin cannot know which backend the hub forwards to (CLD-3145)
     */
    public static String chatModel(String providerType) {
        if (providerType == null) {
            return "unknown";
        }
        return switch (providerType) {
            case "ANT" -> ANTHROPIC_MODEL;
            case "ABE" -> BEDROCK_MODEL;
            case "OLL", "MOA" -> LOCAL_MODEL;
            default -> "unknown";
        };
    }

    /** Embedding model of AWS Bedrock and of Anthropic providers, which have none of their own */
    public static final String BEDROCK_EMBEDDING_MODEL = "amazon.titan-embed-text-v2:0";
    /** Embedding model behind the AI Hub */
    public static final String AI_HUB_EMBEDDING_MODEL = "text-embedding-3-small";
    /** Embedding model of Ollama and the mock AI Hub */
    public static final String LOCAL_EMBEDDING_MODEL = "nomic-embed-text";

    // ---- endpoints, when AIG_Provider.URL is empty ---------------------------------------------------------------

    public static final String OLLAMA_URL = "http://localhost:11434";
    public static final String MOCK_AI_HUB_URL = "http://localhost:8081/v1";
    /** AWS region when neither the settings nor the API key name one */
    public static final String BEDROCK_REGION = "us-east-1";

    // ---- request settings (ai.provider) ----------------------------------------------------------------------------------

    /** Longest answer, in tokens ({@code maxTokens}) */
    public static final int MAX_TOKENS = 4096;
    /** Randomness for models that accept it ({@code temperature}) */
    public static final double TEMPERATURE = 0.7;
    /** How long to wait for the model ({@code timeoutSeconds}) */
    public static final int TIMEOUT_SECONDS = 300;
    /** Connecting to the model's endpoint */
    public static final int CONNECT_TIMEOUT_SECONDS = 30;

    /** Budget default for a new AIG_Budget row: largest answer of one request, in tokens */
    public static final int BUDGET_TOKENS_PER_REQUEST = 4000;
    /** Budget default for a new AIG_Budget row: requests per minute and user */
    public static final int BUDGET_REQUESTS_PER_MINUTE = 20;

    /** Temperature while the model thinks: Anthropic and Bedrock accept only 1 with extended thinking */
    public static final double THINKING_TEMPERATURE = 1.0;
    /** Thinking budget in tokens when thinking is on and no effort is set */
    public static final int THINKING_BUDGET = 4096;
    /** Thinking budget in tokens per effort, for models that think within a budget (until CLD-3145) */
    public static final java.util.Map<String, Integer> THINKING_BUDGET_BY_EFFORT = java.util.Map.of(
        "low", 2048, "medium", 4096, "high", 8192, "xhigh", 16384, "max", 32768);

    // ---- AI settings (ai.settings) ---------------------------------------------------------------------------------

    /** {@code queryDatabaseEnabled} */
    public static final boolean QUERY_DATABASE_ENABLED = true;
    /** {@code queryMaxRows}: rows of one free SQL query or chart context */
    public static final int QUERY_MAX_ROWS = 100;
    /** {@code queryTimeoutSeconds} */
    public static final int QUERY_TIMEOUT_SECONDS = 5;
    /** {@code queryMaxFailures}: failed data tool calls in a row before the agent stops */
    public static final int QUERY_MAX_FAILURES = 6;
    /** {@code readTableDefaultRows} */
    public static final int READTABLE_DEFAULT_ROWS = 50;
    /** {@code readTableMaxRows} */
    public static final int READTABLE_MAX_ROWS = 500;
    /** {@code ragMinScore} */
    public static final double RAG_MIN_SCORE = 0.7;
    /** {@code ragMaxResults} */
    public static final int RAG_MAX_RESULTS = 5;
    /** {@code chatMemoryMessages}: messages of a conversation the model sees */
    public static final int CHAT_MEMORY_MESSAGES = 20;
    /** {@code chatStreaming} */
    public static final boolean CHAT_STREAMING = true;
    /** {@code mcpServerEnabled} */
    public static final boolean MCP_SERVER_ENABLED = true;
    /** {@code mcpMaxRequestBytes} */
    public static final int MCP_MAX_REQUEST_BYTES = 1_048_576;
    /** {@code mcpMaxEmbeddedKb} */
    public static final int MCP_MAX_EMBEDDED_KB = 2048;
}
