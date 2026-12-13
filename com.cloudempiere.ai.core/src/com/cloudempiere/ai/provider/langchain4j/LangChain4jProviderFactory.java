package com.cloudempiere.ai.provider.langchain4j;

import java.time.Duration;
import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.settings.ModelRules;
import com.cloudempiere.ai.settings.ProviderSettings;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import org.compiere.util.CLogger;
import org.compiere.util.Env;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.model.X_AIG_Provider;
import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;

import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.anthropic.AnthropicStreamingChatModel;
import dev.langchain4j.model.bedrock.BedrockChatModel;
import dev.langchain4j.model.bedrock.BedrockChatRequestParameters;
import dev.langchain4j.model.bedrock.BedrockStreamingChatModel;
import dev.langchain4j.model.bedrock.BedrockTitanEmbeddingModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import dev.langchain4j.model.ollama.OllamaStreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;

/**
 * Factory for creating LangChain4j model instances from iDempiere AIG_Provider configuration.
 *
 * <p>Supported provider types (from AD_Ref_List):
 * <ul>
 *   <li><strong>SAT</strong> - iDempiere AI Hub (recommended primary path, OpenAI-compatible)</li>
 *   <li><strong>ANT</strong> - Anthropic Claude (direct API)</li>
 *   <li><strong>ABE</strong> - AWS Bedrock (direct API)</li>
 *   <li><strong>OLL</strong> - Ollama (local LLMs)</li>
 *   <li><strong>MOA</strong> - Mock AI Hub (testing/development)</li>
 * </ul>
 *
 * <p>The AI Hub (SAT) is the recommended path: iDempiere sends OpenAI-compatible
 * requests to the Quarkus AI Hub service which handles provider routing, LangChain4j 1.x
 * features, MCP, and centralized cost tracking. Direct providers (ANT, ABE, OLL) are
 * available as fallback or for offline/development scenarios.
 *
 * @author Cloudempiere
 * @version 10.0.0
 * @since ADR-002 LangChain4j Strategic Adoption
 * @since ADR-042 AI Hub Provider Integration
 * @since ADR-052 OSGi Modernization
 */
@Component(
    service = ILangChain4jProviderFactory.class,
    immediate = true,
    property = {"service.ranking:Integer=100"}
)
public class LangChain4jProviderFactory implements ILangChain4jProviderFactory {

    private static final CLogger log = CLogger.getCLogger(LangChain4jProviderFactory.class);

    /** Provider type constants matching AD_Ref_List values */
    public static final String PROVIDER_ANTHROPIC = X_AIG_Provider.AIGPROVIDERTYPE_AnthropicClaude;
    public static final String PROVIDER_BEDROCK = X_AIG_Provider.AIGPROVIDERTYPE_AWSBedrock;
    public static final String PROVIDER_MOCK_OPENAI = X_AIG_Provider.AIGPROVIDERTYPE_MockAIHub;
    public static final String PROVIDER_AI_HUB = X_AIG_Provider.AIGPROVIDERTYPE_IDempiereAIHub;
    public static final String PROVIDER_OLLAMA = X_AIG_Provider.AIGPROVIDERTYPE_Ollama;

    /** Model caches by provider ID */
    private static final Map<Integer, ChatModel> modelCache = new ConcurrentHashMap<>();
    private static final Map<Integer, StreamingChatModel> streamingModelCache = new ConcurrentHashMap<>();
    private static final Map<Integer, EmbeddingModel> embeddingModelCache = new ConcurrentHashMap<>();
    /** What each cached model was built from: {@link #buildStamp(MAIProvider)} per cache and provider */
    private static final Map<String, Object> builtFrom = new ConcurrentHashMap<>();

    /**
     * What a model of this provider is built from: the provider row (Updated) and its settings document
     * ({@code ai.provider}, CLD-3146). A cached model whose stamp differs is built again, so a change of either takes
     * effect without a restart.
     *
     * @param config the provider
     * @return a value that is equal for an unchanged provider
     */
    public static Object buildStamp(MAIProvider config) {
        return java.util.Arrays.asList(config.getUpdated(), config.getProviderSettings());
    }

    /** The cached model, built again when the provider or its settings changed */
    private static <T> T cached(String cache, Map<Integer, T> models, MAIProvider config,
            java.util.function.Function<Integer, T> create) {
        int id = config.getAIG_Provider_ID();
        Object stamp = buildStamp(config);
        synchronized (models) {
            if (!java.util.Objects.equals(builtFrom.put(cache + id, stamp), stamp)) {
                models.remove(id);
            }
            return models.computeIfAbsent(id, create);
        }
    }

    /**
     * Resolved (apiKey, modelName, baseUrl) and the provider's settings (ai.provider, CLD-3146), passed to a
     * provider's factory functions so the registry can call any of them uniformly.
     */
    private record ResolvedConfig(String apiKey, String modelName, String baseUrl, ProviderSettings settings) {
    }

    /**
     * Everything the factory needs to know about one provider type: how to build each
     * of its 3 model kinds, whether it has native embeddings (vs. falling back to a
     * different provider's - see Anthropic below), and its tool/streaming capabilities.
     *
     * <p>Single source of truth for provider dispatch - previously this was 3 separate
     * switch statements (create/createStreaming/createEmbeddingModel) plus a hand-maintained
     * hasNativeEmbeddings() OR-chain in this class, plus 2 more hardcoded capability sets
     * in AIService.java, all needing to be updated in lockstep (with no compiler check)
     * whenever a provider was added. AIService.supportsTools()/supportsStreamingTools()/
     * supportsStreaming() now read from this same registry via the static accessors below.
     */
    private record ProviderDefinition(
        java.util.function.Function<ResolvedConfig, ChatModel> chatModel,
        java.util.function.Function<ResolvedConfig, StreamingChatModel> streamingChatModel,
        java.util.function.Function<ResolvedConfig, EmbeddingModel> embeddingModel,
        boolean nativeEmbeddings,
        boolean supportsTools,
        boolean supportsStreamingTools,
        boolean supportsStreaming
    ) {
    }

    // NOTE on the Ollama exclusions below: these predate this session's langchain4j
    // 0.35.0 -> 1.20.0 upgrade (see ADR-035) and were never re-verified against a live
    // Ollama instance afterward - relocated here verbatim, not re-evaluated. Worth
    // revisiting now that the plugin is off the 0.35.0-era bugs these worked around,
    // but that needs live testing this pass didn't do.
    private static final Map<String, ProviderDefinition> PROVIDER_REGISTRY = Map.of(
        PROVIDER_AI_HUB, new ProviderDefinition(
            LangChain4jProviderFactory::createAIHubModel,
            LangChain4jProviderFactory::createAIHubStreamingModel,
            LangChain4jProviderFactory::createAIHubEmbeddingModel,
            true, true, true, true
        ),
        PROVIDER_ANTHROPIC, new ProviderDefinition(
            LangChain4jProviderFactory::createAnthropicModel,
            LangChain4jProviderFactory::createAnthropicStreamingModel,
            // Anthropic has no embedding models of its own - falls back to AWS Bedrock
            // Titan. nativeEmbeddings=false reflects that fallback, not unavailability.
            LangChain4jProviderFactory::createBedrockEmbeddingModel,
            false, true, true, true
        ),
        PROVIDER_BEDROCK, new ProviderDefinition(
            LangChain4jProviderFactory::createBedrockModel,
            LangChain4jProviderFactory::createBedrockStreamingModel,
            LangChain4jProviderFactory::createBedrockEmbeddingModel,
            true, true, true, true
        ),
        PROVIDER_OLLAMA, new ProviderDefinition(
            LangChain4jProviderFactory::createOllamaModel,
            LangChain4jProviderFactory::createOllamaStreamingModel,
            LangChain4jProviderFactory::createOllamaEmbeddingModel,
            true, false, false, false
        ),
        PROVIDER_MOCK_OPENAI, new ProviderDefinition(
            LangChain4jProviderFactory::createMockOpenAiModel,
            LangChain4jProviderFactory::createMockOpenAiStreamingModel,
            LangChain4jProviderFactory::createMockOpenAiEmbeddingModel,
            true, true, true, true
        )
    );

    private static ProviderDefinition requireDefinition(String providerType, String purpose) {
        ProviderDefinition def = PROVIDER_REGISTRY.get(providerType);
        if (def == null) {
            throw new IllegalArgumentException(purpose + " not supported for provider: " + providerType);
        }
        return def;
    }

    /** Whether the provider supports tool/function calling (non-streaming). */
    public static boolean supportsTools(String providerType) {
        ProviderDefinition def = PROVIDER_REGISTRY.get(providerType);
        return def != null && def.supportsTools();
    }

    /** Whether the provider supports tool/function calling in streaming mode. */
    public static boolean supportsStreamingTools(String providerType) {
        ProviderDefinition def = PROVIDER_REGISTRY.get(providerType);
        return def != null && def.supportsStreamingTools();
    }

    /** Whether the provider supports streaming at all. */
    public static boolean supportsStreaming(String providerType) {
        ProviderDefinition def = PROVIDER_REGISTRY.get(providerType);
        return def != null && def.supportsStreaming();
    }

    // ========================================================================
    // OSGi Lifecycle
    // ========================================================================

    @Activate
    protected void activate(BundleContext context) {
        log.warning("[STARTUP TIMING] LangChain4jProviderFactory activated");
    }

    @Deactivate
    protected void deactivate() {
        clearAllCaches();
        log.info("LangChain4jProviderFactory deactivated");
    }

    // ========================================================================
    // ILangChain4jProviderFactory Interface Implementation
    // ========================================================================

    @Override
    public ChatModel createModel(MAIProvider config) {
        return create(config);
    }

    @Override
    public ChatModel createModel(MAIProvider config, String modelName, String baseUrl) {
        return create(config, modelName, baseUrl);
    }

    @Override
    public StreamingChatModel createStreamingModel(MAIProvider config) {
        return createStreaming(config);
    }

    @Override
    public StreamingChatModel createStreamingModel(MAIProvider config, String modelName, String baseUrl) {
        return createStreaming(config, modelName, baseUrl);
    }

    @Override
    public ChatModel getOrCreateModel(MAIProvider config) {
        return cached("chat", modelCache, config, id -> createModel(config));
    }

    @Override
    public EmbeddingModel createEmbedding(MAIProvider config) {
        return createEmbeddingModel(config);
    }

    @Override
    public EmbeddingModel createEmbedding(MAIProvider config, String modelName, String baseUrl) {
        return createEmbeddingModel(config, modelName, baseUrl);
    }

    @Override
    public EmbeddingModel getOrCreateEmbedding(MAIProvider config) {
        return cached("embedding", embeddingModelCache, config, id -> createEmbedding(config));
    }

    @Override
    public boolean supportsNativeEmbeddings(String providerType) {
        return hasNativeEmbeddings(providerType);
    }

    @Override
    public void clearAllCaches() {
        modelCache.clear();
        streamingModelCache.clear();
        embeddingModelCache.clear();
        builtFrom.clear();
        log.info("LangChain4j model caches cleared");
    }

    @Override
    public void evict(int providerId) {
        modelCache.remove(providerId);
        streamingModelCache.remove(providerId);
        embeddingModelCache.remove(providerId);
    }

    // ========================================================================
    // Static Factory Methods
    // ========================================================================

    /**
     * Create a ChatModel from MAIProvider configuration.
     *
     * @param config MAIProvider database configuration
     * @return ChatModel instance
     * @throws IllegalArgumentException if provider type is unknown
     */
    public static ChatModel create(MAIProvider config) {
        return create(config, resolveModelName(config), null);
    }

    /**
     * Create a ChatModel with optional model name and base URL override.
     *
     * @param config MAIProvider database configuration
     * @param modelName Optional model name (uses config or default if null)
     * @param baseUrl Optional base URL override (uses config.getURL() or default if null)
     * @return ChatModel instance
     */
    public static ChatModel create(MAIProvider config, String modelName, String baseUrl) {
        String providerType = config.getAIGProviderType();
        String apiKey = config.getAPIKey();

        if (modelName == null) {
            modelName = resolveModelName(config);
        }
        if (baseUrl == null) {
            baseUrl = resolveBaseUrl(config);
        }

        log.info("Creating LangChain4j model for provider: " + providerType +
                (modelName != null ? ", model: " + modelName : " (using default model)"));

        return requireDefinition(providerType, "Chat model")
            .chatModel().apply(new ResolvedConfig(apiKey, modelName, baseUrl, config.getProviderSettings()));
    }

    /**
     * Create a StreamingChatModel from MAIProvider configuration.
     *
     * @param config MAIProvider database configuration
     * @return StreamingChatModel instance
     */
    public static StreamingChatModel createStreaming(MAIProvider config) {
        return createStreaming(config, resolveModelName(config), null);
    }

    /**
     * Create a StreamingChatModel with optional overrides.
     */
    public static StreamingChatModel createStreaming(MAIProvider config, String modelName, String baseUrl) {
        String providerType = config.getAIGProviderType();
        String apiKey = config.getAPIKey();

        if (modelName == null) {
            modelName = resolveModelName(config);
        }
        if (baseUrl == null) {
            baseUrl = resolveBaseUrl(config);
        }

        log.info("Creating LangChain4j streaming model for provider: " + providerType +
                (modelName != null ? ", model: " + modelName : " (using default model)"));

        // Thinking only in streaming: the streaming chat shows it in the timeline, the other paths would pay for it unseen
        ProviderSettings settings = config.getProviderSettings();
        if (settings.thinking()) {
            log.warning("Streaming model for provider " + config.getAIG_Provider_ID() + " with thinking, budget "
                + settings.thinkingBudget() + " tokens");
        }
        return requireDefinition(providerType, "Streaming")
            .streamingChatModel().apply(new ResolvedConfig(apiKey, modelName, baseUrl, settings));
    }

    /**
     * Get or create a cached ChatModel instance.
     */
    public static ChatModel getOrCreate(MAIProvider config) {
        return cached("chat", modelCache, config, id -> create(config));
    }

    /**
     * Clear model cache (e.g., when provider configuration changes).
     */
    public static void clearCache() {
        modelCache.clear();
        streamingModelCache.clear();
        embeddingModelCache.clear();
        builtFrom.clear();
        log.info("LangChain4j model cache cleared");
    }

    /**
     * Remove a specific provider from cache.
     */
    public static void evictFromCache(int providerId) {
        modelCache.remove(providerId);
        streamingModelCache.remove(providerId);
        embeddingModelCache.remove(providerId);
    }

    // ========================================================================
    // Embedding Model Factory Methods (ADR-012 RAG Support)
    // ========================================================================

    /**
     * Create an EmbeddingModel from MAIProvider configuration.
     *
     * <p>Provider mapping:
     * <ul>
     *   <li>AI Hub → Routes through Quarkus service (OpenAI-compatible)</li>
     *   <li>Anthropic → Falls back to AWS Bedrock Titan (no native embeddings)</li>
     *   <li>AWS Bedrock → Amazon Titan Embed Text v2</li>
     *   <li>Ollama → nomic-embed-text (local, 768 dimensions: not usable for RAG)</li>
     * </ul>
     *
     * <p>AI Hub and Bedrock are asked for {@link AIGEmbeddingStore#DEFAULT_DIMENSION} dimensions, the size of
     * {@code AIG_Embedding.Embedding}. RAG uses the System provider's model ({@code UsageCountingEmbeddingModel.forRag}).
     * Not cached; {@link #getOrCreateEmbeddingModel(MAIProvider)} is.
     *
     * @param config MAIProvider database configuration
     * @return EmbeddingModel instance
     */
    public static EmbeddingModel createEmbeddingModel(MAIProvider config) {
        return createEmbeddingModel(config, null, null);
    }

    /**
     * Create an EmbeddingModel with optional model name and base URL override.
     */
    public static EmbeddingModel createEmbeddingModel(MAIProvider config, String modelName, String baseUrl) {
        String providerType = config.getAIGProviderType();
        String apiKey = config.getAPIKey();

        if (baseUrl == null) {
            baseUrl = resolveBaseUrl(config);
        }

        log.info("Creating LangChain4j embedding model for provider: " + providerType);

        return requireDefinition(providerType, "Embeddings")
            .embeddingModel().apply(new ResolvedConfig(apiKey, modelName, baseUrl, config.getProviderSettings()));
    }

    /**
     * Get or create a cached EmbeddingModel instance.
     */
    public static EmbeddingModel getOrCreateEmbeddingModel(MAIProvider config) {
        return cached("embedding", embeddingModelCache, config, id -> createEmbeddingModel(config));
    }

    /**
     * Check if the provider supports embeddings natively.
     */
    public static boolean hasNativeEmbeddings(String providerType) {
        ProviderDefinition def = PROVIDER_REGISTRY.get(providerType);
        return def != null && def.nativeEmbeddings();
    }

    // ========================================================================
    // Config helpers
    // ========================================================================

    /**
     * Resolve model name from config, returning null if empty.
     */
    private static String resolveModelName(MAIProvider config) {
        String modelName = config.getModelName();
        if (modelName != null && modelName.trim().isEmpty()) {
            return null;
        }
        return modelName;
    }

    /**
     * Resolve base URL from config (AIG_Provider.URL field), returning null if empty.
     */
    private static String resolveBaseUrl(MAIProvider config) {
        String url = config.getURL();
        if (url != null && url.trim().isEmpty()) {
            return null;
        }
        return url;
    }

    // ========================================================================
    // AI Hub (SAT) - OpenAI-compatible proxy to Quarkus AI Hub service
    // ========================================================================

    /**
     * Create a ChatModel that routes through iDempiere AI Hub Service.
     *
     * <p>The AI Hub exposes an OpenAI-compatible API, so we use OpenAiChatModel
     * pointed at the hub's URL. The hub handles provider routing, LangChain4j 1.x
     * features, MCP, and centralized cost tracking.
     *
     * @param baseUrl AI Hub service URL (from AIG_Provider.URL)
     * @param modelName Target model name (hub routes to upstream provider)
     * @param apiKey Bearer token for AI Hub authentication
     * @return ChatModel proxying through AI Hub
     */
    private static ChatModel createAIHubModel(ResolvedConfig rc) {
        requireAIHub(rc);
        ProviderSettings ps = rc.settings();
        return OpenAiChatModel.builder()
            .baseUrl(normalizeUrl(rc.baseUrl()))
            .apiKey(rc.apiKey())
            .modelName(rc.modelName())
            .temperature(temperature(rc.modelName(), ps))
            .maxTokens(ps.answerMaxTokens())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .build();
    }

    private static void requireAIHub(ResolvedConfig rc) {
        if (rc.baseUrl() == null || rc.baseUrl().isEmpty()) {
            throw new IllegalArgumentException(
                "AI Hub URL not configured. Set URL in AIG_Provider (e.g., http://ai-hub:8080/v1).");
        }
        if (rc.apiKey() == null || rc.apiKey().isEmpty()) {
            throw new IllegalArgumentException(
                "AI Hub API key not configured. Set APIKey (bearer token) in AIG_Provider.");
        }
        requireAIHubModel(rc.modelName());
    }

    /**
     * The AI Hub has no default model (CLD-3145): it forwards the name to its backend (Anthropic, Bedrock, ...), whose
     * IDs differ, so the provider must name one, e.g. eu.anthropic.claude-opus-5-5 for a hub in front of Bedrock.
     */
    private static void requireAIHubModel(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            throw new IllegalArgumentException("AI Hub model not configured. Set Model Name in AIG_Provider to a model"
                + " the hub's backend accepts (e.g. eu.anthropic.claude-opus-5-5 for AWS Bedrock).");
        }
    }

    /**
     * Create a per-request StreamingChatModel for AI Hub with iDempiere context headers.
     * Not cached — creates a new instance per request so headers carry the caller's identity.
     */
    public static StreamingChatModel createStreamingWithContext(
            MAIProvider config, String modelName, String baseUrl, Properties ctx) {
        if (!PROVIDER_AI_HUB.equals(config.getAIGProviderType())) {
            return createStreaming(config, modelName, baseUrl);
        }
        String resolvedUrl   = baseUrl   != null ? baseUrl   : resolveBaseUrl(config);
        String resolvedModel = modelName != null ? modelName : resolveModelName(config);
        String apiKey        = config.getAPIKey();
        requireAIHubModel(resolvedModel);

        Map<String, String> headers = new HashMap<>();
        if (ctx != null) {
            int clientId = Env.getAD_Client_ID(ctx);
            int orgId    = Env.getAD_Org_ID(ctx);
            int userId   = Env.getAD_User_ID(ctx);
            int roleId   = Env.getAD_Role_ID(ctx);
            if (clientId > 0) headers.put("X-iDempiere-Client-ID", String.valueOf(clientId));
            if (orgId    >= 0) headers.put("X-iDempiere-Org-ID",    String.valueOf(orgId));
            if (userId   > 0) headers.put("X-iDempiere-User-ID",   String.valueOf(userId));
            if (roleId   > 0) headers.put("X-iDempiere-Role-ID",   String.valueOf(roleId));
        }

        ProviderSettings ps = config.getProviderSettings();
        return OpenAiStreamingChatModel.builder()
            .baseUrl(normalizeUrl(resolvedUrl))
            .apiKey(apiKey)
            .modelName(resolvedModel)
            .temperature(temperature(resolvedModel, ps))
            .maxTokens(ps.answerMaxTokens())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .customHeaders(headers)
            .build();
    }

    private static StreamingChatModel createAIHubStreamingModel(ResolvedConfig rc) {
        requireAIHub(rc);
        ProviderSettings ps = rc.settings();
        return OpenAiStreamingChatModel.builder()
            .baseUrl(normalizeUrl(rc.baseUrl()))
            .apiKey(rc.apiKey())
            .modelName(rc.modelName())
            .temperature(temperature(rc.modelName(), ps))
            .maxTokens(ps.answerMaxTokens())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .build();
    }

    private static EmbeddingModel createAIHubEmbeddingModel(ResolvedConfig rc) {
        requireAIHub(rc);
        return OpenAiEmbeddingModel.builder()
            .baseUrl(normalizeUrl(rc.baseUrl()))
            .apiKey(rc.apiKey())
            .modelName(embeddingModel(rc, AIDefaults.AI_HUB_EMBEDDING_MODEL))
            .dimensions(AIGEmbeddingStore.DEFAULT_DIMENSION)   // the size of AIG_Embedding.Embedding (CLD-3136)
            .timeout(timeout(rc.settings()))
            .build();
    }

    /**
     * Normalize URL to ensure it ends with /v1 for OpenAI-compatible endpoints.
     * Handles cases like "http://host:8080", "http://host:8080/", "http://host:8080/v1".
     */
    private static String normalizeUrl(String url) {
        if (url.endsWith("/v1") || url.endsWith("/v1/")) {
            return url;
        }
        if (url.endsWith("/")) {
            return url + "v1";
        }
        return url + "/v1";
    }

    // ========================================================================
    // Anthropic (ANT) - Direct API
    // ========================================================================

    private static ChatModel createAnthropicModel(ResolvedConfig rc) {
        requireAnthropicKey(rc);
        ProviderSettings ps = rc.settings();
        String model = orDefault(rc.modelName(), AIDefaults.ANTHROPIC_MODEL);
        ModelRules rules = ModelRules.of(model);
        AnthropicChatModel.AnthropicChatModelBuilder builder = AnthropicChatModel.builder()
            .apiKey(rc.apiKey())
            .modelName(model)
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            // Prompt caching (ADR-013): pure cost optimization, no behavior change -
            // safe to enable unconditionally. System prompt + tool definitions are
            // identical across requests within a session, so this is a guaranteed win.
            .cacheSystemMessages(true)
            .cacheTools(true);
        if (rules.adaptiveThinking()) {
            // Current models (ADR-070): adaptive thinking and effort. The thinking is not shown in this model (only the
            // streaming one shows it), but its blocks go back with tool results, as the API asks
            if (ps.thinking()) {
                builder.thinkingType("adaptive");
            }
            Map<String, Object> effort = anthropicEffort(ps);
            if (effort != null) {
                builder.customParameters(effort);
            }
            builder.returnThinking(true).sendThinking(true)
                .maxTokens(ps.answerMaxTokens() + ps.thinkingBudget())
                .temperature(ps.thinking() ? null : temperature(model, ps));
        } else {
            // Thinking of older models only in the streaming model, which shows it: createAnthropicStreamingModel
            builder.maxTokens(ps.answerMaxTokens()).temperature(temperature(model, ps));
        }
        return builder.build();
    }

    /** output_config.effort of the Anthropic API, null when the provider sets no effort */
    public static Map<String, Object> anthropicEffort(ProviderSettings ps) {
        return ps.effort() == null ? null : Map.of("output_config", Map.of("effort", ps.effort()));
    }

    /** The provider's temperature, or null (left out) when the model rejects one (ADR-070) */
    public static Double temperature(String model, ProviderSettings ps) {
        return ModelRules.of(model).acceptsTemperature() ? ps.temperatureOrDefault() : null;
    }

    private static void requireAnthropicKey(ResolvedConfig rc) {
        if (rc.apiKey() == null || rc.apiKey().isEmpty()) {
            throw new IllegalArgumentException("Anthropic API key is not configured. Please set the API Key in the AI Provider configuration.");
        }
    }

    private static StreamingChatModel createAnthropicStreamingModel(ResolvedConfig rc) {
        requireAnthropicKey(rc);
        ProviderSettings ps = rc.settings();
        String model = orDefault(rc.modelName(), AIDefaults.ANTHROPIC_MODEL);
        ModelRules rules = ModelRules.of(model);
        AnthropicStreamingChatModel.AnthropicStreamingChatModelBuilder builder = AnthropicStreamingChatModel.builder()
            .apiKey(rc.apiKey())
            .modelName(model)
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            // Prompt caching (ADR-013) - see createAnthropicModel() for rationale.
            .cacheSystemMessages(true)
            .cacheTools(true);
        int budget = ps.thinkingBudget();
        if (rules.adaptiveThinking()) {
            // Current models (ADR-070): adaptive thinking, shown as a summary in the timeline (the default display
            // is "omitted", an empty block); effort instead of a budget; blocks go back with tool results
            if (ps.thinking()) {
                builder.thinkingType("adaptive").thinkingDisplay("summarized");
            }
            Map<String, Object> effort = anthropicEffort(ps);
            if (effort != null) {
                builder.customParameters(effort);
            }
            builder.returnThinking(true).sendThinking(true)
                .maxTokens(ps.answerMaxTokens() + budget)
                .temperature(ps.thinking() ? null : temperature(model, ps));
        } else if (budget > 0) {
            // Thinking (ADR-033, ADR-069): streamed to the timeline. Anthropic requires temperature 1 and
            // max_tokens above the budget; thinking blocks go back with tool results (sendThinking) as the API asks
            builder.thinkingType("enabled")
                .thinkingBudgetTokens(budget)
                .returnThinking(true)
                .sendThinking(true)
                .maxTokens(budget + ps.answerMaxTokens())
                .temperature(AIDefaults.THINKING_TEMPERATURE);
        } else {
            builder.maxTokens(ps.answerMaxTokens()).temperature(temperature(model, ps));
        }
        return builder.build();
    }

    // ========================================================================
    // Ollama (OLL) - Local LLMs
    // ========================================================================

    private static ChatModel createOllamaModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        return OllamaChatModel.builder()
            .baseUrl(orDefault(rc.baseUrl(), AIDefaults.OLLAMA_URL))
            .modelName(orDefault(rc.modelName(), AIDefaults.LOCAL_MODEL))
            .temperature(ps.temperatureOrDefault())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .build();
    }

    private static StreamingChatModel createOllamaStreamingModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        return OllamaStreamingChatModel.builder()
            .baseUrl(orDefault(rc.baseUrl(), AIDefaults.OLLAMA_URL))
            .modelName(orDefault(rc.modelName(), AIDefaults.LOCAL_MODEL))
            .temperature(ps.temperatureOrDefault())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .build();
    }

    private static EmbeddingModel createOllamaEmbeddingModel(ResolvedConfig rc) {
        return OllamaEmbeddingModel.builder()
            .baseUrl(orDefault(rc.baseUrl(), AIDefaults.OLLAMA_URL))
            .modelName(embeddingModel(rc, AIDefaults.LOCAL_EMBEDDING_MODEL))
            .timeout(timeout(rc.settings()))
            .build();
    }

    // ========================================================================
    // Mock OpenAI (MOA) - Testing/Development
    // ========================================================================

    private static String mockKey(ResolvedConfig rc) {
        return rc.apiKey() != null && !rc.apiKey().isEmpty() ? rc.apiKey() : "test";
    }

    private static ChatModel createMockOpenAiModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        return OpenAiChatModel.builder()
            .baseUrl(orDefault(rc.baseUrl(), AIDefaults.MOCK_AI_HUB_URL))
            .apiKey(mockKey(rc))
            .modelName(orDefault(rc.modelName(), AIDefaults.LOCAL_MODEL))
            .temperature(ps.temperatureOrDefault())
            .maxTokens(ps.answerMaxTokens())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .build();
    }

    private static StreamingChatModel createMockOpenAiStreamingModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        return OpenAiStreamingChatModel.builder()
            .baseUrl(orDefault(rc.baseUrl(), AIDefaults.MOCK_AI_HUB_URL))
            .apiKey(mockKey(rc))
            .modelName(orDefault(rc.modelName(), AIDefaults.LOCAL_MODEL))
            .temperature(ps.temperatureOrDefault())
            .maxTokens(ps.answerMaxTokens())
            .timeout(timeout(ps))
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests())
            .build();
    }

    private static EmbeddingModel createMockOpenAiEmbeddingModel(ResolvedConfig rc) {
        return OpenAiEmbeddingModel.builder()
            .baseUrl(orDefault(rc.baseUrl(), AIDefaults.MOCK_AI_HUB_URL))
            .apiKey(mockKey(rc))
            .modelName(embeddingModel(rc, AIDefaults.LOCAL_EMBEDDING_MODEL))
            .timeout(timeout(rc.settings()))
            .build();
    }

    // ========================================================================
    // AWS Bedrock (ABE) - Direct API with OSGi workaround
    // ========================================================================

    private static ChatModel createBedrockModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        BedrockCredentials creds = parseBedrockCredentials(rc.apiKey(), ps.region(), "Bedrock");
        Region region = Region.of(creds.region);
        String model = orDefault(rc.modelName(), AIDefaults.BEDROCK_MODEL);
        BedrockChatModel.Builder builder = BedrockChatModel.builder()
            .client(BedrockClients.createSyncClient(region, toCredentialsProvider(creds), ps.timeoutOrDefault()))
            .region(region)
            .modelId(model)
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests());
        if (ModelRules.of(model).adaptiveThinking()) {
            // Current Claude models (ADR-070); the thinking is not shown here, its blocks go back with tool results
            builder.defaultRequestParameters(bedrockAdaptive(model, ps)).returnThinking(true).sendThinking(true);
        } else {
            builder.defaultRequestParameters(ChatRequestParameters.builder()
                .maxOutputTokens(ps.answerMaxTokens())
                .temperature(temperature(model, ps))
                .build());
        }
        return builder.build();
    }

    private static StreamingChatModel createBedrockStreamingModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        BedrockCredentials creds = parseBedrockCredentials(rc.apiKey(), ps.region(), "Bedrock streaming");
        Region region = Region.of(creds.region);
        String model = orDefault(rc.modelName(), AIDefaults.BEDROCK_MODEL);
        BedrockStreamingChatModel.Builder builder = BedrockStreamingChatModel.builder()
            .client(BedrockClients.createAsyncClient(region, toCredentialsProvider(creds), ps.timeoutOrDefault()))
            .region(region)
            .modelId(model)
            .logRequests(ps.logRequests())
            .logResponses(ps.logRequests());
        int budget = ps.thinkingBudget();
        if (ModelRules.of(model).adaptiveThinking()) {
            // Current Claude models (ADR-070): adaptive thinking and effort, streamed to the timeline
            builder.defaultRequestParameters(bedrockAdaptive(model, ps)).returnThinking(true).sendThinking(true);
        } else if (budget > 0) {
            // Thinking of Claude on Bedrock (ADR-033, ADR-069): same rules as the Anthropic API
            builder.defaultRequestParameters(BedrockChatRequestParameters.builder()
                    .enableReasoning(budget)
                    .maxOutputTokens(budget + ps.answerMaxTokens())
                    .temperature(AIDefaults.THINKING_TEMPERATURE)
                    .build())
                .returnThinking(true)
                .sendThinking(true);
        } else {
            builder.defaultRequestParameters(ChatRequestParameters.builder()
                .maxOutputTokens(ps.answerMaxTokens())
                .temperature(temperature(model, ps))
                .build());
        }
        return builder.build();
    }

    /**
     * Request parameters of a current Claude model on Bedrock (ADR-070): adaptive reasoning with the provider's effort
     * when thinking is on or an effort is set; no temperature while thinking or where the model rejects one.
     */
    public static ChatRequestParameters bedrockAdaptive(String model, ProviderSettings ps) {
        BedrockChatRequestParameters.Builder p = BedrockChatRequestParameters.builder()
            .maxOutputTokens(ps.answerMaxTokens() + ps.thinkingBudget())
            .temperature(ps.thinking() ? null : temperature(model, ps));
        if (ps.thinking() || ps.effort() != null) {
            p.enableAdaptiveReasoning(ps.effort());
        }
        return p.build();
    }

    private static EmbeddingModel createBedrockEmbeddingModel(ResolvedConfig rc) {
        ProviderSettings ps = rc.settings();
        BedrockCredentials creds = parseBedrockCredentials(rc.apiKey(), ps.region(), "Bedrock embedding");
        Region region = Region.of(creds.region);
        return BedrockTitanEmbeddingModel.builder()
            .client(BedrockClients.createSyncClient(region, toCredentialsProvider(creds), ps.timeoutOrDefault()))
            .region(region)
            .model(embeddingModel(rc, AIDefaults.BEDROCK_EMBEDDING_MODEL))
            .dimensions(AIGEmbeddingStore.DEFAULT_DIMENSION)   // the size of AIG_Embedding.Embedding (CLD-3136)
            .build();
    }

    private static String orDefault(String value, String fallback) {
        return value != null ? value : fallback;
    }

    /** The embedding model: the caller's, else the provider's setting, else the fallback */
    private static String embeddingModel(ResolvedConfig rc, String fallback) {
        if (rc.modelName() != null) {
            return rc.modelName();
        }
        return orDefault(rc.settings().embeddingModel(), fallback);
    }

    private static Duration timeout(ProviderSettings ps) {
        return Duration.ofSeconds(ps.timeoutOrDefault());
    }

    private static AwsCredentialsProvider toCredentialsProvider(BedrockCredentials creds) {
        if (creds.accessKeyId != null) {
            return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(creds.accessKeyId, creds.secretAccessKey));
        }
        return DefaultCredentialsProvider.create();
    }

    /**
     * Parse Bedrock credentials from API key format "accessKeyId:secretAccessKey[:region]".
     *
     * <p>Region: the provider setting {@code region}, else the third part of the key (older providers), else
     * {@link AIDefaults#BEDROCK_REGION}.
     */
    static BedrockCredentials parseBedrockCredentials(String apiKey, String settingRegion, String context) {
        BedrockCredentials creds = new BedrockCredentials();
        creds.region = ProviderSettings.bedrockRegion(apiKey, settingRegion);

        if (apiKey != null && !apiKey.isEmpty()) {
            String[] parts = apiKey.split(":");
            if (parts.length >= 2) {
                creds.accessKeyId = parts[0];
                creds.secretAccessKey = parts[1];
                log.info(context + ": Using explicit credentials");
            } else {
                log.warning(context + ": Invalid API key format. Expected 'accessKeyId:secretAccessKey:region'. Using default credentials.");
            }
        } else {
            log.info(context + ": No API key configured, using default AWS credentials provider");
        }

        return creds;
    }

    /** Simple holder for parsed Bedrock credentials. */
    static class BedrockCredentials {
        String accessKeyId;
        String secretAccessKey;
        String region;
    }
}
