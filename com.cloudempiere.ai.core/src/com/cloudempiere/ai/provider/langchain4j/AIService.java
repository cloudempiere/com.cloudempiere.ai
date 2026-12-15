package com.cloudempiere.ai.provider.langchain4j;

import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.settings.AISettings;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

import org.compiere.model.MChat;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Language;
import org.compiere.util.Msg;
import org.json.JSONObject;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

import com.cloudempiere.ai.guardrails.GuardedStreamCallback;
import com.cloudempiere.ai.guardrails.SecurityViolationLog;
import com.cloudempiere.ai.guardrails.InputGuard;
import com.cloudempiere.ai.guardrails.OutputGuard;
import com.cloudempiere.ai.guardrails.dto.GuardResult;
import com.cloudempiere.ai.model.MAIPromptConfig;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.core.service.LanguageDetectionService;
import com.cloudempiere.ai.observability.CostGuard;
import com.cloudempiere.ai.observability.UsageCountingChatModel;
import com.cloudempiere.ai.observability.UsageRecorder;
import com.cloudempiere.ai.provider.dto.AIStreamCallback;
import com.cloudempiere.ai.provider.langchain4j.mcp.MCPToolProviderFactory;
import com.cloudempiere.ai.provider.langchain4j.tools.AIToolProviders;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeTool;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolLabels;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.provider.langchain4j.tools.RagTools;
import com.cloudempiere.ai.rag.IRagService;
import com.cloudempiere.ai.util.SecuritySanitizer;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolProvider;

/**
 * Main entry point for ERP AI capabilities using LangChain4j.
 *
 * <p><strong>STATUS: ACTIVE - This is the production chat service.</strong>
 *
 * <p><strong>Production Flow:</strong>
 * <pre>
 * AIChatWidget → AIService → ERPStreamingAgent/SimpleStreamingAgent
 * </pre>
 *
 * <p>This class (AIService) handles all chat functionality; RAG reaches the agents as tools ({@code RagTools}).
 *
 * <hr>
 *
 * <p>This service provides a unified streaming-first API:
 * <ul>
 *   <li>{@link #chatStreamingWithContext} - Core streaming method (primary)</li>
 *   <li>{@link #chatBlocking} - Blocking wrapper using CompletableFuture</li>
 *   <li>{@link #chat} - Legacy simple chat method</li>
 *   <li>{@link #chatWithContext} - Legacy context-aware chat method</li>
 * </ul>
 *
 * <p>Streaming-First Architecture:
 * All chat functionality is built on streaming as the foundation. Non-streaming
 * calls use {@link CompletableFuture#join()} to block on the streaming response.
 * This eliminates duplicate code paths and ensures consistent behavior.
 *
 * <p>Language Detection (ADR-037):
 * Uses {@link LanguageDetectionService} to respect user's iDempiere login language
 * and handle session-level language change requests (e.g., "respond in German").
 *
 * <p>Usage:
 * <pre>
 * AIService aiService = AIService.getInstance();
 *
 * // Streaming (recommended for UI)
 * aiService.chatStreamingWithContext(provider, chat, message, context, threadId,
 *     AIStreamCallback.builder()
 *         .onChunk(chunk -> ui.append(chunk))
 *         .onComplete(() -> ui.done())
 *         .build());
 *
 * // Blocking (for programmatic use)
 * ChatResult result = aiService.chatBlocking(provider, chat, message, context, threadId);
 * </pre>
 *
 * @author Cloudempiere
 * @version 0.19.0
 * @since ADR-002 LangChain4j Strategic Adoption
 */

@Component(
    service = IAIService.class,
    immediate = true,
    property = {"service.ranking:Integer=100"}
)
public class AIService implements IAIService {

    private static final CLogger log = CLogger.getCLogger(AIService.class);

    /** Spotlighting delimiters for the operator addendum (ADR-059). */
    public static final String OPERATOR_SECTION_OPEN  = "\n\n[OPERATOR_INSTRUCTIONS]\n";
    public static final String OPERATOR_SECTION_CLOSE = "\n[/OPERATOR_INSTRUCTIONS]";

    /** OSGi service instance for static method bridge */
    private static volatile AIService serviceInstance;

    /** Legacy singleton instance (deprecated) */
    @Deprecated
    private static AIService legacyInstance;

    /** Maximum cache size to prevent OOM in long-running servers */
    private static final int MAX_CACHE_SIZE = 100;

    // NOTE: no agent-level cache here (unlike modelCache/streamingModelCache below, which
    // cache stateless HTTP-client wrappers per provider). Every ERPAgent built in this class
    // has a .chatMemoryProvider(memoryId -> memoryForProvider) lambda that closes over ONE
    // specific ThreadAwareChatMemory instance tied to a single conversation thread - reusing
    // that agent for a different session/thread would silently serve the wrong conversation's
    // memory. Caching agents safely would need chatMemoryProvider to become a real per-memoryId
    // lookup (e.g. into memoryCache below) instead of a closure over one request's memory -
    // that's a real redesign of the 3 agent-building call sites, not a drop-in cache wire-up.

    /** Memory cache by session ID (bounded LRU cache) */
    private final Map<String, MessageWindowChatMemory> memoryCache = java.util.Collections.synchronizedMap(
        new java.util.LinkedHashMap<String, MessageWindowChatMemory>(MAX_CACHE_SIZE, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override
            protected boolean removeEldestEntry(java.util.Map.Entry<String, MessageWindowChatMemory> eldest) {
                boolean shouldRemove = size() > MAX_CACHE_SIZE;
                if (shouldRemove) {
                    log.log(Level.FINE, "Evicting eldest memory from cache: session ID " + eldest.getKey());
                }
                return shouldRemove;
            }
        }
    );

    /** AIG_Provider.Updated each cached streaming model was built from: a changed provider gets a new model */
    private final Map<Integer, Object> streamingModelBuiltFrom = new java.util.concurrent.ConcurrentHashMap<>();

    /** Streaming model cache by provider ID (bounded LRU cache) */
    private final Map<Integer, StreamingChatModel> streamingModelCache = java.util.Collections.synchronizedMap(
        new java.util.LinkedHashMap<Integer, StreamingChatModel>(MAX_CACHE_SIZE, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override
            protected boolean removeEldestEntry(java.util.Map.Entry<Integer, StreamingChatModel> eldest) {
                boolean shouldRemove = size() > MAX_CACHE_SIZE;
                if (shouldRemove) {
                    log.log(Level.FINE, "Evicting eldest streaming model from cache: provider ID " + eldest.getKey());
                }
                return shouldRemove;
            }
        }
    );

    /** Language detection service (ADR-037) */
    private final LanguageDetectionService languageService = LanguageDetectionService.getInstance();

    /**
     * RAG service for knowledge retrieval (P1 Context Layer).
     * Injected via OSGi @Reference with optional cardinality and dynamic policy.
     * This means the service can be null if not available, and will be updated dynamically.
     */
    @Reference(
        cardinality = ReferenceCardinality.OPTIONAL,
        policy = ReferencePolicy.DYNAMIC
    )
    private volatile IRagService ragService;


    /**
     * Starts the builder of a non-streaming agent with its system prompt set, as the streaming agents have it
     * (ADR-008). Every synchronous agent (chat, execute, cached) must start here: {@link ERPAgent} has no
     * {@code @SystemMessage}, so an agent built without a system message provider runs with no system prompt at all
     * (CLD-3139). Public so the separate test bundle can call it.
     *
     * @param agentType    the agent interface
     * @param model        the chat model
     * @param systemPrompt the full system prompt (language instruction, base prompt, operator addendum)
     * @return the builder; callers add tools and memory
     */
    public static <T> AiServices<T> agentBuilder(Class<T> agentType, ChatModel model, String systemPrompt) {
        return AiServices.builder(agentType)
            .chatModel(model)
            .systemMessageProvider(memoryId -> systemPrompt);
    }

    /**
     * Assembles the tool objects of a chat agent: ERP tools first, then the RAG tools when present,
     * then the tools of the registered {@code IAIToolProvider}s. Public so the separate test bundle can call it.
     * <p>
     * LangChain4j refuses duplicate tool names ({@code IllegalConfigurationException}), which would break every
     * agent. So a provider object is dropped as a whole, with a WARNING naming the tool and its class, when any of
     * its tool names is already used by an earlier object. A provider object is also dropped when LangChain4j
     * cannot describe its tools (an exception or {@link LinkageError}), or when it has no {@code @Tool} methods
     * (AiServices would refuse it; usually LangChain4j embedded in the provider bundle). ERP and RAG tools are
     * never dropped.
     *
     * @param erpTools the ERP tools object
     * @param ragToolsOrNull the RAG tools object, or null when RAG is not available
     * @param providerTools tool objects collected from the tool providers
     * @return the tool objects in registration order
     */
    public static Object[] buildToolObjects(Object erpTools, Object ragToolsOrNull, List<Object> providerTools) {
        List<Object> all = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        all.add(erpTools);
        usedNames.addAll(toolNamesOrEmpty(erpTools));
        if (ragToolsOrNull != null) {
            all.add(ragToolsOrNull);
            usedNames.addAll(toolNamesOrEmpty(ragToolsOrNull));
        }
        if (providerTools != null) {
            for (Object tool : providerTools) {
                if (tool == null)
                    continue;
                List<String> names;
                try {
                    names = toolNames(tool);
                } catch (Exception | LinkageError e) {
                    log.log(Level.WARNING, "Tool provider object " + tool.getClass().getName()
                            + " dropped: LangChain4j cannot describe its tools: " + e, e);
                    continue;
                }
                if (names.isEmpty()) {
                    log.log(Level.WARNING, "Tool provider object " + tool.getClass().getName()
                            + " dropped: it has no @Tool methods (is LangChain4j embedded in the provider bundle?)");
                    continue;
                }
                String clash = null;
                for (String name : names) {
                    if (usedNames.contains(name)) {
                        clash = name;
                        break;
                    }
                }
                if (clash != null) {
                    log.log(Level.WARNING, "Tool provider object " + tool.getClass().getName()
                            + " dropped: tool name '" + clash + "' is already used by an earlier tool object");
                    continue;
                }
                all.add(tool);
                usedNames.addAll(names);
            }
        }
        return all.toArray();
    }

    /**
     * The runtime tools to add next to the tool objects (AI ADR-064 decision 1). A tool whose name is already used,
     * by a tool object or an earlier runtime tool, is dropped with a WARNING, as {@link #buildToolObjects} drops a
     * provider object: LangChain4j refuses an agent with two tools of one name.
     *
     * @param toolObjects  the tool objects from {@link #buildToolObjects}
     * @param runtimeTools the runtime tools from the providers
     * @return the specifications and executors in provider order
     */
    public static Map<ToolSpecification, ToolExecutor> runtimeTools(Object[] toolObjects, List<RuntimeTool> runtimeTools) {
        return runtimeTools(toolObjects, runtimeTools, null);
    }

    /**
     * As {@link #runtimeTools(Object[], List)}, and each call is reported to {@code callback} as the {@code @Tool}
     * methods of {@link ERPTools} report theirs: the chat shows it and offers what it prepared to apply (AI ADR-064
     * decision 2, CLD-3167).
     *
     * @param callback the streaming callback; null for none
     */
    public static Map<ToolSpecification, ToolExecutor> runtimeTools(Object[] toolObjects, List<RuntimeTool> runtimeTools,
            AIStreamCallback callback) {
        Set<String> usedNames = new HashSet<>();
        for (Object toolObject : toolObjects)
            usedNames.addAll(toolNamesOrEmpty(toolObject));
        Map<ToolSpecification, ToolExecutor> tools = new LinkedHashMap<>();
        if (runtimeTools != null) {
            for (RuntimeTool tool : runtimeTools) {
                if (tool == null)
                    continue;
                if (!usedNames.add(tool.name())) {
                    log.log(Level.WARNING, "Runtime tool '" + tool.name() + "' dropped: the name is already used");
                    continue;
                }
                ToolLabels.register(tool.name(), tool.specification().description());
                tools.put(tool.specification(), callback == null ? tool.executor() : reported(tool, callback));
            }
        }
        return tools;
    }

    /** The executor of {@code tool}, reporting start, result and error to {@code callback}. */
    static ToolExecutor reported(RuntimeTool tool, AIStreamCallback callback) {
        ToolExecutor executor = tool.executor();
        String name = tool.name();
        return (request, memoryId) -> {
            report(() -> callback.onToolStart(name, request.arguments()));
            try {
                String result = executor.execute(request, memoryId);
                report(() -> callback.onToolComplete(name, result));
                return result;
            } catch (RuntimeException e) {
                report(() -> callback.onToolError(name, e.getMessage()));
                throw e;
            }
        };
    }

    /** A callback that fails never changes the tool's result. */
    private static void report(Runnable event) {
        try {
            event.run();
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Tool event callback failed: " + e, e);
        }
    }

    /** The {@link RuntimeToolContext} of the chat for this provider. */
    private static RuntimeToolContext chatTools(MAIProvider provider) {
        return new RuntimeToolContext(RuntimeToolContext.CHAT, provider.getAIG_Provider_ID(),
                Math.max(provider.getAD_User_ID(), 0));
    }

    /** Names of the {@code @Tool} methods of a tool object. */
    private static List<String> toolNames(Object toolObject) {
        List<String> names = new ArrayList<>();
        for (ToolSpecification spec : ToolSpecifications.toolSpecificationsFrom(toolObject))
            names.add(spec.name());
        return names;
    }

    /** {@link #toolNames} for ERP and RAG tools, which are kept even when their names cannot be read. */
    private static List<String> toolNamesOrEmpty(Object toolObject) {
        try {
            return toolNames(toolObject);
        } catch (Exception | LinkageError e) {
            log.log(Level.WARNING, "Tool names of " + toolObject.getClass().getName() + " unavailable: " + e, e);
            return new ArrayList<>();
        }
    }

    /**
     * Check if provider supports tool calling (non-streaming).
     *
     * <p>Delegates to {@link LangChain4jProviderFactory}'s provider registry - the single
     * source of truth for per-provider capabilities, instead of this class maintaining its
     * own separate copy that has to be kept in sync by hand.
     */
    private static boolean supportsTools(MAIProvider provider) {
        if (provider == null || provider.getAIGProviderType() == null) {
            return false;
        }
        return LangChain4jProviderFactory.supportsTools(provider.getAIGProviderType());
    }

    /**
     * Check if provider supports tool calling in streaming mode.
     */
    private static boolean supportsStreamingTools(MAIProvider provider) {
        if (provider == null || provider.getAIGProviderType() == null) {
            return false;
        }
        return LangChain4jProviderFactory.supportsStreamingTools(provider.getAIGProviderType());
    }

    /**
     * Check if provider supports streaming at all.
     */
    private static boolean supportsStreaming(MAIProvider provider) {
        if (provider == null || provider.getAIGProviderType() == null) {
            return false;
        }
        return LangChain4jProviderFactory.supportsStreaming(provider.getAIGProviderType());
    }

    // ========================================================================
    // Guardrails (ADR-014) and Cost Control (ADR-013)
    // ========================================================================

    /** Input guard for PII/injection detection */
    private final InputGuard inputGuard = new InputGuard();

    /** Output guard for leak/harmful content detection */
    private final OutputGuard outputGuard = new OutputGuard();

    /** Cost guard for budget enforcement */
    private final CostGuard costGuard = new CostGuard();

    /** Flag to enable/disable guardrails (default: enabled) */
    private boolean guardrailsEnabled = true;

    /** Estimated cost per request in USD (conservative estimate) */
    private static final BigDecimal ESTIMATED_COST_PER_REQUEST = new BigDecimal("0.05");

    /**
     * Default constructor for OSGi instantiation.
     */
    public AIService() {
        log.log(Level.FINE, "AIService instantiated (OSGi)");
    }

    // ========================================================================
    // OSGi Lifecycle
    // ========================================================================

    /**
     * OSGi component activation.
     * @param context Bundle context
     */
    @Activate
    protected void activate(BundleContext context) {
        serviceInstance = this;
        log.info("AIService activated (OSGi service) with guardrails " +
                (guardrailsEnabled ? "enabled" : "disabled"));
    }

    /**
     * OSGi component deactivation.
     * Clears all caches to prevent memory leaks.
     */
    @Deactivate
    protected void deactivate() {
        clearAllCaches();
        serviceInstance = null;
        log.info("AIService deactivated");
    }

    /**
     * Get singleton instance.
     *
     * @deprecated Use OSGi {@code @Reference} injection instead:
     * <pre>
     * &#64;Reference
     * private IAIService aiService;
     * </pre>
     * @return AIService instance
     */
    @Deprecated
    public static synchronized AIService getInstance() {
        // Prefer OSGi service instance
        if (serviceInstance != null) {
            return serviceInstance;
        }

        // Fallback: OSGi service lookup
        try {
            Bundle bundle = FrameworkUtil.getBundle(AIService.class);
            if (bundle != null) {
                BundleContext ctx = bundle.getBundleContext();
                if (ctx != null) {
                    ServiceReference<IAIService> ref = ctx.getServiceReference(IAIService.class);
                    if (ref != null) {
                        AIService service = (AIService) ctx.getService(ref);
                        if (service != null) {
                            return service;
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to get OSGi service instance", e);
        }

        // Last resort: legacy singleton (for non-OSGi contexts)
        if (legacyInstance == null) {
            legacyInstance = new AIService();
            log.warning("AIService.getInstance() using legacy singleton - use @Reference injection instead");
        }
        return legacyInstance;
    }

    /**
     * Chat with the AI agent.
     *
     * <p>This method applies the full guardrails pipeline:
     * <ol>
     *   <li>CostGuard: Check budget before making request</li>
     *   <li>InputGuard: Sanitize input (PII, injection)</li>
     *   <li>AI Call: Execute the agent</li>
     *   <li>OutputGuard: Filter response (leaks, harmful content)</li>
     * </ol>
     *
     * @param provider AI Provider configuration
     * @param ctx iDempiere context
     * @param sessionId Session ID for conversation memory
     * @param message User message
     * @return AI response (sanitized)
     * @throws RuntimeException if guardrails block the request or AI call fails
     */
    @Override
    public String chat(MAIProvider provider, Properties ctx, String sessionId, String message) {
        requireAccess(provider, ctx, "chat");
        log.info("AIService.chat: session=" + sessionId +
                ", message=" + message.substring(0, Math.min(50, message.length())));

        long startMillis = System.currentTimeMillis();
        UsageCountingChatModel countedModel = null;
        try {
            String processedMessage = message;
            int clientId = Env.getAD_Client_ID(ctx);
            int userId = Env.getAD_User_ID(ctx);

            // ================================================================
            // PRE-REQUEST GUARDRAILS
            // ================================================================

            if (guardrailsEnabled) {
                // 1. Cost Guard: Check budget before making request
                try {
                    costGuard.checkBudget(clientId, userId, ESTIMATED_COST_PER_REQUEST);
                    costGuard.checkRateLimit(userId);
                } catch (CostGuard.BudgetExceededException e) {
                    log.warning("Budget exceeded for client " + clientId + ": " + e.getMessage());
                    return "I cannot process this request: " + e.getMessage();
                } catch (CostGuard.RateLimitExceededException e) {
                    log.warning("Rate limit exceeded for user " + userId + ": " + e.getMessage());
                    return "Please wait a moment before sending another message. " + e.getMessage();
                } catch (Exception e) {
                    // SAFETY: Catch-all for unexpected guardrail exceptions
                    log.log(Level.SEVERE, "Unexpected error in cost guardrails: " + e.getMessage(), e);
                    return "I apologize, but I'm experiencing technical difficulties. Please try again later.";
                }

                // 2. Input Guard: Sanitize input
                try {
                    GuardResult inputResult = inputGuard.validate(message);
                    if (inputResult.isBlocked()) {
                        SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.INPUT, inputResult); // ADR-048, CLD-2546
                        log.warning("Input blocked: " + inputResult.getBlockReason());
                        return "I cannot process this request: " + inputResult.getBlockReason();
                    }
                    if (inputResult.wasModified()) {
                        processedMessage = inputResult.getProcessedContent();
                        log.info("Input masked: " + inputResult.getViolationType());
                    }
                } catch (Exception e) {
                    // SAFETY: Catch-all for unexpected input guard exceptions
                    log.log(Level.SEVERE, "Unexpected error in input guardrails: " + e.getMessage(), e);
                    return "I apologize, but I'm unable to process your message at this time. Please try rephrasing.";
                }
            }

            // ================================================================
            // AI CALL
            // ================================================================

            countedModel = new UsageCountingChatModel(LangChain4jProviderFactory.getOrCreate(provider));
            ERPAgent agent = getOrCreateAgent(provider, ctx, sessionId, countedModel);
            String response = agent.chat(sessionId, processedMessage);

            // ================================================================
            // POST-RESPONSE GUARDRAILS
            // ================================================================

            if (guardrailsEnabled) {
                // 3. Output Guard: Filter response
                GuardResult outputResult = outputGuard.validate(response);
                if (outputResult.isBlocked()) {
                    SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.OUTPUT, outputResult); // ADR-048, CLD-2546
                    log.warning("Output blocked: " + outputResult.getBlockReason());
                    return "I apologize, but I cannot provide that response. " +
                           "Please try rephrasing your question.";
                }
                if (outputResult.wasModified()) {
                    response = outputResult.getProcessedContent();
                    log.info("Output masked: " + outputResult.getViolationType());
                }
            }

            return response;

        } catch (Exception e) {
            log.severe("Chat failed: " + e.getMessage());
            throw new RuntimeException("AI chat failed: " + e.getMessage(), e);
        } finally {
            recordUsage(ctx, provider, countedModel, startMillis, sessionId, "chat", "SYNC", "CHAT");
        }
    }

    /**
     * Chat with context from the chat widget.
     *
     * <p>This method is the main integration point for AIChatWidget:
     * <ul>
     *   <li>Uses ThreadAwareChatMemory for thread-isolated conversations</li>
     *   <li>Injects window/tab context into the conversation</li>
     *   <li>Applies full guardrails pipeline</li>
     *   <li>Persists messages to CM_ChatEntry</li>
     * </ul>
     *
     * @param provider AI Provider configuration
     * @param chat Parent MChat for message persistence
     * @param message User message
     * @param contextData Optional context from window/tab (JSON)
     * @param threadRootId Thread root ID (0 for new thread)
     * @return AI response (sanitized) and updated thread root ID
     * @throws RuntimeException if guardrails block or AI call fails
     */
    @Override
    public ChatResult chatWithContext(MAIProvider provider, MChat chat,
                                       String message, JSONObject contextData,
                                       int threadRootId) {
        // Validate required parameters
        if (provider == null) {
            return ChatResult.error("AI Provider is not configured", threadRootId);
        }
        if (chat == null) {
            return ChatResult.error("Chat context is required", threadRootId);
        }
        if (message == null || message.trim().isEmpty()) {
            return ChatResult.error("Message cannot be empty", threadRootId);
        }

        Properties ctx = chat.getCtx();
        if (!hasAccess(provider, ctx, "chatWithContext")) {
            return ChatResult.error(AIAccessDeniedException.MESSAGE, threadRootId, new AIAccessDeniedException());
        }
        log.info("AIService.chatWithContext: chat=" + chat.getCM_Chat_ID() +
                ", thread=" + threadRootId +
                ", message=" + message.substring(0, Math.min(50, message.length())));

        long startMillis = System.currentTimeMillis();
        UsageCountingChatModel model = null;
        String usageSessionId = null;
        try {
            String processedMessage = message;
            int clientId = Env.getAD_Client_ID(ctx);
            int userId = Env.getAD_User_ID(ctx);

            // ================================================================
            // PRE-REQUEST GUARDRAILS
            // ================================================================

            if (guardrailsEnabled) {
                // 1. Cost Guard: Check budget
                try {
                    costGuard.checkBudget(clientId, userId, ESTIMATED_COST_PER_REQUEST);
                    costGuard.checkRateLimit(userId);
                } catch (CostGuard.BudgetExceededException e) {
                    log.warning("Budget exceeded for client " + clientId + ": " + e.getMessage());
                    return ChatResult.error("I cannot process this request: " + e.getMessage(), threadRootId, e);
                } catch (CostGuard.RateLimitExceededException e) {
                    log.warning("Rate limit exceeded for user " + userId + ": " + e.getMessage());
                    return ChatResult.error("Please wait a moment before sending another message.", threadRootId, e);
                }

                // 2. Input Guard: Sanitize input
                GuardResult inputResult = inputGuard.validate(message);
                if (inputResult.isBlocked()) {
                    SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.INPUT, inputResult); // ADR-048, CLD-2546
                    log.warning("Input blocked: " + inputResult.getBlockReason());
                    return ChatResult.blocked("I cannot process this request: " + inputResult.getBlockReason(),
                                              threadRootId, inputResult.getViolationType());
                }
                if (inputResult.wasModified()) {
                    processedMessage = inputResult.getProcessedContent();
                    log.info("Input masked: " + inputResult.getViolationType());
                }
            }

            // ================================================================
            // BUILD MEMORY WITH THREAD AWARENESS
            // ================================================================

            // Get AI user ID from provider
            Integer aiUserId = provider.getAD_User_ID() > 0 ? provider.getAD_User_ID() : null;

            // Create thread-aware memory (persistence handled by widget)
            ThreadAwareChatMemory memory = ThreadAwareChatMemory.builder()
                .chat(chat)
                .threadRootId(threadRootId)
                .maxMessages(AISettings.chatMemoryMessages(chat.getAD_Client_ID()))
                .persistMessages(false)  // Widget handles persistence
                .aiUserId(aiUserId)
                .build();

            // ================================================================
            // PREVENT CONSECUTIVE USER MESSAGES
            // Remove ALL trailing UserMessages from memory to prevent the
            // MessageSanitizer from removing the current message.
            // ================================================================
            List<ChatMessage> currentMessages = new ArrayList<>(memory.messages());
            if (!currentMessages.isEmpty()) {
                int trimIndex = currentMessages.size();
                while (trimIndex > 0 && currentMessages.get(trimIndex - 1) instanceof UserMessage) {
                    trimIndex--;
                }
                if (trimIndex < currentMessages.size()) {
                    memory.clear();
                    for (int i = 0; i < trimIndex; i++) {
                        memory.add(currentMessages.get(i));
                    }
                }
            }

            // ================================================================
            // INJECT CONTEXT (if provided)
            // ================================================================

            if (contextData != null && contextData.length() > 0) {
                log.log(Level.FINE, "[CONTEXT] Context data received with keys: " + contextData.keySet());
                log.log(Level.FINE, "[CONTEXT] Context success flag: " + contextData.optBoolean("success", false));

                String contextPrompt = buildContextPrompt(contextData);
                if (contextPrompt != null && !contextPrompt.isEmpty()) {
                    // Add context as a system-like user message prefix
                    processedMessage = contextPrompt + "\n\nUser question: " + processedMessage;
                    log.log(Level.FINE, "[CONTEXT] Context injected into message, total length: " + processedMessage.length());
                } else {
                    log.warning("[CONTEXT] Context prompt was empty or null despite having context data");
                }
            } else {
                log.log(Level.FINE, "[CONTEXT] No context data provided to chatWithContext");
            }

            // ================================================================
            // AI CALL
            // ================================================================

            model = new UsageCountingChatModel(LangChain4jProviderFactory.getOrCreate(provider));

            // Build session ID for the agent
            String sessionId = chat.getCM_Chat_ID() + "-" + memory.getCurrentThreadRootId();
            usageSessionId = sessionId;
            String response;

            // Check if provider supports tools (non-streaming mode)
            // per-provider flag in LangChain4jProviderFactory
            if (supportsTools(provider)) {
                // Use full agent with tools
                ERPTools erpTools = new ERPTools(provider, ctx);

                // Build tools list - include RAG tools if available (P1 Context Layer)
                Object[] toolsList;
                IRagService rag = getRagService();
                if (rag != null && rag.isAvailable()) {
                    RagTools ragTools = new RagTools(rag, ctx);
                    toolsList = buildToolObjects(erpTools, ragTools, AIToolProviders.collect(ctx));
                    log.log(Level.FINE, "Agent created with ERPTools + RagTools");
                } else {
                    toolsList = buildToolObjects(erpTools, null, AIToolProviders.collect(ctx));
                    log.log(Level.FINE, "Agent created with ERPTools only (RAG not available)");
                }

                // Use chatMemoryProvider for @MemoryId support in ERPAgent
                // The provider returns our thread-aware memory for any session ID
                final ThreadAwareChatMemory memoryForProvider = memory;
                String systemPrompt = buildSystemPromptWithLanguage(ctx, chat.getCM_Chat_ID(), true, provider.getAIG_Provider_ID());
                AiServices<ERPAgent> erpAgentBuilder = agentBuilder(ERPAgent.class, model, systemPrompt)
                    .tools(toolsList)
                    .tools(runtimeTools(toolsList, AIToolProviders.collectRuntime(ctx, chatTools(provider))))
                    .toolExecutionErrorHandler(ERPTools.TOOL_ERROR_HANDLER)
                    .chatMemoryProvider(memoryId -> memoryForProvider);
                ToolProvider mcpToolProvider = MCPToolProviderFactory.forCaller(ctx, provider);
                if (mcpToolProvider != null) {
                    erpAgentBuilder = erpAgentBuilder.toolProvider(mcpToolProvider);
                }
                ERPAgent agent = erpAgentBuilder.build();

                response = agent.chat(sessionId, processedMessage);
            } else {
                // Simple chat without tools (fallback for unknown providers)
                log.info("Provider " + provider.getAIGProviderType() +
                        " doesn't support tools, using simple chat mode");

                // Use SimpleAgent which has a system prompt without tool instructions
                final ThreadAwareChatMemory memoryForProvider = memory;
                String systemPrompt = buildSystemPromptWithLanguage(ctx, chat.getCM_Chat_ID(), false, provider.getAIG_Provider_ID());
                SimpleAgent agent = agentBuilder(SimpleAgent.class, model, systemPrompt)
                    .chatMemoryProvider(memoryId -> memoryForProvider)
                    .build();

                response = agent.chat(sessionId, processedMessage);
            }

            // ================================================================
            // POST-RESPONSE GUARDRAILS
            // ================================================================

            String warningMessage = null;
            if (guardrailsEnabled) {
                GuardResult outputResult = outputGuard.validate(response);
                if (outputResult.isBlocked()) {
                    SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.OUTPUT, outputResult); // ADR-048, CLD-2546
                    log.warning("Output blocked: " + outputResult.getBlockReason());
                    return ChatResult.blocked(
                        "I apologize, but I cannot provide that response. Please try rephrasing your question.",
                        memory.getCurrentThreadRootId(), outputResult.getViolationType());
                }
                if (outputResult.wasModified()) {
                    response = outputResult.getProcessedContent();
                    warningMessage = "Some content was filtered for safety.";
                    log.info("Output masked: " + outputResult.getViolationType());
                }
            }

            return ChatResult.success(response, memory.getCurrentThreadRootId(), warningMessage);

        } catch (Exception e) {
            String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            // Log full stack trace to identify NPE location
            log.log(Level.SEVERE, "ChatWithContext failed: " + errorMsg, e);
            return ChatResult.error("AI chat failed: " + errorMsg, threadRootId, e);
        } finally {
            recordUsage(ctx, provider, model, startMillis, usageSessionId, "chat-tools", "SYNC", "CHAT");
        }
    }

    // ========================================================================
    // Streaming Chat (ADR-033)
    // ========================================================================

    /**
     * Chat with streaming response and full callback support.
     *
     * <p>This method implements ADR-033: Streaming Responses and Thinking Timeline UX.
     *
     * <p>Features:
     * <ul>
     *   <li>Real-time token streaming via {@link AIStreamCallback#onChunk(String)}</li>
     *   <li>Tool execution events via {@link AIStreamCallback#onToolStart} and {@link AIStreamCallback#onToolComplete}</li>
     *   <li>Guardrails applied to input (output filtering done on accumulated response)</li>
     * </ul>
     *
     * @param provider AI Provider configuration
     * @param chat Parent MChat for message persistence
     * @param message User message
     * @param contextData Optional context from window/tab (JSON)
     * @param threadRootId Thread root ID (0 for new thread)
     * @param callback Streaming callback for real-time response handling
     */
    @Override
    public void chatStreamingWithContext(MAIProvider provider, MChat chat,
                                          String message, JSONObject contextData,
                                          int threadRootId, AIStreamCallback callback) {
        log.log(Level.FINE, "[STREAM] >>> chatStreamingWithContext METHOD ENTRY <<<");

        // Validate required parameters
        if (provider == null) {
            log.severe("[STREAM] Provider is NULL!");
            callback.onError(new IllegalArgumentException("AI Provider is not configured"));
            return;
        }
        log.log(Level.FINE, "[STREAM] Provider: " + provider.getName() + " (ID=" + provider.getAIG_Provider_ID() + ")");

        if (chat == null) {
            log.severe("[STREAM] Chat is NULL!");
            callback.onError(new IllegalArgumentException("Chat context is required"));
            return;
        }
        log.log(Level.FINE, "[STREAM] Chat ID: " + chat.getCM_Chat_ID());

        if (message == null || message.trim().isEmpty()) {
            log.severe("[STREAM] Message is empty!");
            callback.onError(new IllegalArgumentException("Message cannot be empty"));
            return;
        }
        log.log(Level.FINE, "[STREAM] Message length: " + message.length());

        if (callback == null) {
            log.severe("[STREAM] Callback is NULL!");
            throw new IllegalArgumentException("Callback is required for streaming");
        }
        log.log(Level.FINE, "[STREAM] Callback: OK");

        // Before the batch fallback too: it calls the model the same way
        if (!hasAccess(provider, chat.getCtx(), "chatStreamingWithContext")) {
            callback.onError(new AIAccessDeniedException());
            return;
        }

        // Check if provider supports streaming (off for Ollama/Llama, see LangChain4jProviderFactory)
        if (!supportsStreaming(provider)) {
            log.log(Level.FINE, "[STREAM] Provider " + provider.getAIGProviderType() +
                    " is registered without streaming, falling back to batch mode");
            // Fall back to non-streaming batch mode
            chatBatchWithStreamingCallback(provider, chat, message, contextData, threadRootId, callback);
            return;
        }

        Properties ctx = chat.getCtx();
        log.log(Level.FINE, "[STREAM] ========================================");
        log.log(Level.FINE, "[STREAM] AIService.chatStreamingWithContext STARTED");
        log.log(Level.FINE, "[STREAM] chat=" + chat.getCM_Chat_ID() +
                ", thread=" + threadRootId +
                ", provider=" + (provider != null ? provider.getName() : "null"));
        log.log(Level.FINE, "[STREAM] message: " + message.substring(0, Math.min(50, message.length())));
        log.log(Level.FINE, "[STREAM] ========================================");

        try {
            int clientId = Env.getAD_Client_ID(ctx);
            int userId = Env.getAD_User_ID(ctx);

            // ================================================================
            // PRE-REQUEST GUARDRAILS
            // ================================================================

            String processedMessage = applyStreamingPreRequestGuardrails(ctx, provider.getAIG_Provider_ID(), message,
                clientId, userId, callback);
            if (processedMessage == null) {
                return; // blocked; callback.onError already invoked
            }

            // ================================================================
            // LANGUAGE DETECTION (ADR-037)
            // Detect input language on first message or when no session override exists.
            // Sets session language based on user's input to maintain consistency.
            // ================================================================

            detectAndApplyLanguage(ctx, chat, clientId, userId, processedMessage, callback);

            // ================================================================
            // BUILD MEMORY WITH THREAD AWARENESS
            // (also trims trailing UserMessages left by failed retries)
            // ================================================================

            ThreadAwareChatMemory memory = buildStreamingMemory(chat, threadRootId, provider);

            // ================================================================
            // INJECT CONTEXT (if provided)
            // ================================================================

            processedMessage = injectStreamingContext(contextData, processedMessage);

            // ================================================================
            // STREAMING AI CALL (ADR-033)
            // ================================================================

            // For AI Hub provider, create a per-request model with iDempiere context headers
            // so the hub can enforce tenant isolation (AD_Client_ID filter in QueryToolLogic).
            // Other providers are cached as usual — they don't need context headers.
            StreamingChatModel streamingModel =
                LangChain4jProviderFactory.PROVIDER_AI_HUB.equals(provider.getAIGProviderType())
                    ? LangChain4jProviderFactory.createStreamingWithContext(provider, null, null, ctx)
                    : getOrCreateStreamingModel(provider);

            log.log(Level.FINE, "[STREAM] Message preview: " + processedMessage.substring(0, Math.min(50, processedMessage.length())));

            // Track accumulated response for output guardrails and metrics
            final AtomicReference<StringBuilder> responseAccumulator = new AtomicReference<>(new StringBuilder());

            // ================================================================
            // METRICS CONTEXT (ADR-013)
            // Capture context for recording in onComplete handler
            // ================================================================
            final long streamingStartTime = System.currentTimeMillis();
            final int metricsUserId = Env.getAD_User_ID(ctx);
            final int metricsRoleId = Env.getAD_Role_ID(ctx);
            final int metricsProviderId = provider.getAIG_Provider_ID();
            final String metricsModelName = getModelNameForProvider(provider);
            final String metricsSessionId = chat.getCM_Chat_ID() + "-" + threadRootId;
            final Properties metricsCtx = ctx;
            final String metricsInputMessage = processedMessage; // Capture for token estimation

            // Start streaming
            callback.onProgress("analyzing", getLocalizedProgressMessage(ctx, "AIG_Processing"));

            // Build session ID for the agent
            String sessionId = chat.getCM_Chat_ID() + "-" + memory.getCurrentThreadRootId();

            // Output guard per line, not LangChain4j's @OutputGuardrails: that holds back every token until the answer
            // is complete and then shows the unmasked tokens (CLD-2436)
            final AIStreamCallback streamCallback = new GuardedStreamCallback(callback, new OutputGuard(),
                blocked -> SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.OUTPUT, blocked));

            // Check if provider supports streaming tools
            dev.langchain4j.service.TokenStream tokenStream = createStreamingTokenStream(
                streamingModel, provider, ctx, chat, memory, processedMessage, sessionId, clientId, streamCallback);

            // Thinking (ADR-033, CLD-3137): only when the provider has a thinking budget. It ends when the answer
            // starts; a tool round can think again, so the flag resets on every thinking chunk
            final java.util.concurrent.atomic.AtomicBoolean thinkingOpen = new java.util.concurrent.atomic.AtomicBoolean();

            // Wire up TokenStream callbacks
            tokenStream
                .onPartialThinking(thinking -> {
                    String text = thinking != null ? thinking.text() : null;
                    if (text == null || text.isEmpty()) {
                        return;
                    }
                    thinkingOpen.set(true);
                    try {
                        streamCallback.onThinking(text);
                    } catch (Exception e) {
                        log.severe("[STREAM] Error in onThinking callback: " + e.getMessage());
                    }
                })
                .onPartialResponse(token -> {
                    log.log(Level.FINE, "[STREAM] onPartialResponse: " + (token != null ? token.length() : 0) + " chars");
                    if (thinkingOpen.compareAndSet(true, false)) {
                        try {
                            streamCallback.onThinkingComplete();
                        } catch (Exception e) {
                            log.severe("[STREAM] Error in onThinkingComplete callback: " + e.getMessage());
                        }
                    }
                    responseAccumulator.get().append(token);
                    try {
                        streamCallback.onChunk(token);
                    } catch (Exception e) {
                        log.severe("[STREAM] Error in onChunk callback: " + e.getMessage());
                    }
                })
                .onCompleteResponse(response -> handleStreamCompletion(response, responseAccumulator, memory,
                    new StreamMetricsContext(streamingStartTime, metricsUserId, metricsRoleId, metricsProviderId,
                        metricsModelName, metricsSessionId, metricsCtx, metricsInputMessage),
                    streamCallback))
                .onError(error -> {
                    log.severe("[STREAM] onError: " + error.getClass().getName() + ": " + error.getMessage());
                    try {
                        streamCallback.onError(new Exception(error.getMessage(), error));
                    } catch (Exception e) {
                        log.severe("[STREAM] Error in onError callback: " + e.getMessage());
                    }
                })
                .start();

            log.log(Level.FINE, "[STREAM] TokenStream started with tools support");

        } catch (Exception e) {
            String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            log.log(Level.SEVERE, "ChatStreamingWithContext failed: " + errorMsg, e);
            callback.onError(e);
        }
    }

    /**
     * Runs cost/rate-limit and input guardrails for a streaming request. On block,
     * reports it via {@code callback.onError} itself.
     *
     * @return the (possibly PII-masked) message to send to the model, or {@code null} if
     *         blocked - callers must stop processing when {@code null} comes back
     */
    private String applyStreamingPreRequestGuardrails(Properties ctx, int providerId, String message, int clientId,
            int userId, AIStreamCallback callback) {
        if (!guardrailsEnabled) {
            return message;
        }

        try {
            costGuard.checkBudget(clientId, userId, ESTIMATED_COST_PER_REQUEST);
            costGuard.checkRateLimit(userId);
        } catch (CostGuard.BudgetExceededException e) {
            log.warning("Budget exceeded for client " + clientId + ": " + e.getMessage());
            callback.onError(new RuntimeException("Budget exceeded: " + e.getMessage(), e));
            return null;
        } catch (CostGuard.RateLimitExceededException e) {
            log.warning("Rate limit exceeded for user " + userId + ": " + e.getMessage());
            callback.onError(new RuntimeException("Rate limit exceeded: " + e.getMessage(), e));
            return null;
        }

        GuardResult inputResult = inputGuard.validate(message);
        if (inputResult.isBlocked()) {
            SecurityViolationLog.guardrail(ctx, providerId, SecurityViolationLog.INPUT, inputResult); // ADR-048, CLD-2546
            log.warning("Input blocked: " + inputResult.getBlockReason());
            callback.onError(new RuntimeException("Input blocked: " + inputResult.getBlockReason()));
            return null;
        }
        if (inputResult.wasModified()) {
            log.info("Input masked: " + inputResult.getViolationType());
            return inputResult.getProcessedContent();
        }
        return message;
    }

    /**
     * Detects the input language (ADR-037) on first message or when no session override
     * exists, and honors explicit in-conversation language change requests. Updates
     * {@link #languageService}'s session state and notifies the UI via {@code callback.onProgress}
     * as a side effect; does not change {@code processedMessage} itself.
     */
    private void detectAndApplyLanguage(Properties ctx, MChat chat, int clientId, int userId,
                                         String processedMessage, AIStreamCallback callback) {
        int chatId = chat.getCM_Chat_ID();
        int roleId = Env.getAD_Role_ID(ctx);
        int orgId = Env.getAD_Org_ID(ctx);

        // Get user and role names for logging
        String userName = Env.getContext(ctx, "#AD_User_Name");
        String roleName = Env.getContext(ctx, "#AD_Role_Name");
        String clientName = Env.getContext(ctx, "#AD_Client_Name");
        String orgName = Env.getContext(ctx, "#AD_Org_Name");

        log.warning("[LANGUAGE] ========================================");
        log.warning("[LANGUAGE] LANGUAGE DETECTION for chat " + chatId);
        log.warning("[LANGUAGE] Tenant: " + clientName + " (ID=" + clientId + ")");
        log.warning("[LANGUAGE] User: " + userName + " (ID=" + userId + ")");
        log.warning("[LANGUAGE] Role: " + roleName + " (ID=" + roleId + ")");
        log.warning("[LANGUAGE] Org: " + orgName + " (ID=" + orgId + ")");
        log.warning("[LANGUAGE] ========================================");

        // Get login/system language from iDempiere context
        String loginLanguage = Env.getAD_Language(ctx);
        org.compiere.util.Language loginLangObj = org.compiere.util.Language.getLanguage(loginLanguage);
        String loginLangName = loginLangObj != null ? loginLangObj.getName() : loginLanguage;
        log.warning("[LANGUAGE] Login/System language: " + loginLangName + " (" + loginLanguage + ")");

        // Get current session language state (before any changes)
        String currentLang = languageService.getSessionLanguage(ctx, chatId);
        org.compiere.util.Language currentLangObj = org.compiere.util.Language.getLanguage(currentLang);
        String currentLangName = currentLangObj != null ? currentLangObj.getName() : currentLang;
        boolean hasOverride = languageService.hasOverrideLanguage(chatId);
        log.warning("[LANGUAGE] Current session language: " + currentLangName + " (" + currentLang + ")");
        log.warning("[LANGUAGE] Has override: " + hasOverride);

        // Check if current differs from login
        if (!currentLang.equals(loginLanguage)) {
            log.warning("[LANGUAGE] WARN: LANGUAGE MISMATCH: Session (" + currentLang + ") != Login (" + loginLanguage + ")");
            if (hasOverride) {
                log.warning("[LANGUAGE] WARN: Reason: Session override is active");
            } else {
                log.warning("[LANGUAGE] WARN: Reason: Unknown - this should not happen!");
            }
        }

        if (!hasOverride) {
            // No session language set yet - detect from input
            log.warning("[LANGUAGE] No override set - attempting auto-detection from the message");

            java.util.Optional<String> detectedLang = languageService.detectInputLanguage(processedMessage);
            if (detectedLang.isPresent()) {
                String detected = detectedLang.get();
                org.compiere.util.Language detectedLangObj = org.compiere.util.Language.getLanguage(detected);
                String detectedLangName = detectedLangObj != null ? detectedLangObj.getName() : detected;

                log.warning("[LANGUAGE] Auto-detected: " + detectedLangName + " (" + detected + ")");

                // Check if detected differs from login
                if (!detected.equals(loginLanguage)) {
                    log.warning("[LANGUAGE] WARN: CHANGE: Auto-detected (" + detected + ") != Login (" + loginLanguage + ")");
                    log.warning("[LANGUAGE] WARN: This will override the user's login language!");
                } else {
                    log.warning("[LANGUAGE] Auto-detected matches login language");
                }

                // setOverrideLanguage will log the language switch if there was a previous one
                languageService.setOverrideLanguage(chatId, detected);
                callback.onProgress("language", getLocalizedProgressMessage(ctx, "AIG_LanguageDetected") + " " + detectedLangName);
            } else {
                // one warning for the designed fallback; the message text is never logged
                log.warning("[LANGUAGE] No language detected in the message (" + processedMessage.length()
                    + " characters); using the login language " + loginLangName);
            }
        } else {
            log.warning("[LANGUAGE] Override already exists - checking for explicit language change requests");
        }

        // Always check for explicit language change requests
        java.util.Optional<String> requestedLang = languageService.detectLanguageChangeRequest(processedMessage);
        if (requestedLang.isPresent()) {
            String requested = requestedLang.get();
            Language requestedLangObj = Language.getLanguage(requested);
            String requestedLangName = requestedLangObj != null ? requestedLangObj.getName() : requested;

            log.warning("[LANGUAGE] User explicitly requested: " + requestedLangName + " (" + requested + ")");

            // Check if requested differs from current session language
            String previousSessionLang = languageService.getSessionLanguage(ctx, chatId);
            if (!requested.equals(previousSessionLang)) {
                log.warning("[LANGUAGE] WARN: USER INITIATED SWITCH: " + previousSessionLang + " -> " + requested);
            } else {
                log.warning("[LANGUAGE] User requested matches current session language (no change)");
            }

            // Check if requested differs from login
            if (!requested.equals(loginLanguage)) {
                log.warning("[LANGUAGE] WARN: Requested language (" + requested + ") != Login (" + loginLanguage + ")");
            } else {
                log.warning("[LANGUAGE] User requested matches login language");
            }

            // setOverrideLanguage will log the language switch detection
            languageService.setOverrideLanguage(chatId, requested);
            callback.onProgress("language", getLocalizedProgressMessage(ctx, "AIG_SwitchingTo") + " " + requestedLangName);
        }

        // Final language state - show complete trace
        String finalLang = languageService.getSessionLanguage(ctx, chatId);
        Language finalLangObj = Language.getLanguage(finalLang);
        String finalLangName = finalLangObj != null ? finalLangObj.getName() : finalLang;

        log.warning("[LANGUAGE] ========================================");
        log.warning("[LANGUAGE] LANGUAGE TRACE SUMMARY:");
        log.warning("[LANGUAGE]   Login/System: " + loginLangName + " (" + loginLanguage + ")");
        log.warning("[LANGUAGE]   Final/Active: " + finalLangName + " (" + finalLang + ")");

        if (!finalLang.equals(loginLanguage)) {
            log.warning("[LANGUAGE]   WARN: CHANGED FROM LOGIN LANGUAGE!");
            if (requestedLang.isPresent()) {
                log.warning("[LANGUAGE]   Reason: User explicitly requested");
            } else if (languageService.hasOverrideLanguage(chatId)) {
                log.warning("[LANGUAGE]   Reason: Auto-detected from input");
            } else {
                log.warning("[LANGUAGE]   Reason: UNKNOWN - INVESTIGATE!");
            }
        } else {
            log.warning("[LANGUAGE]   Using login language");
        }

        // Validate final language
        if (finalLangObj == null) {
            log.warning("[LANGUAGE]   ERROR: Unknown language code: " + finalLang);
            log.warning("[LANGUAGE]   ERROR: This may cause response issues!");
        }

        log.warning("[LANGUAGE] ========================================");
    }

    /**
     * Builds thread-aware chat memory for a streaming request and trims any trailing
     * {@link UserMessage}s left behind by earlier failed retries, so the
     * {@code MessageSanitizer} doesn't strip the current message as a duplicate.
     */
    private ThreadAwareChatMemory buildStreamingMemory(MChat chat, int threadRootId, MAIProvider provider) {
        Integer aiUserId = provider.getAD_User_ID() > 0 ? provider.getAD_User_ID() : null;

        ThreadAwareChatMemory memory = ThreadAwareChatMemory.builder()
            .chat(chat)
            .threadRootId(threadRootId)
            .maxMessages(AISettings.chatMemoryMessages(chat.getAD_Client_ID()))
            .persistMessages(false)  // Widget handles persistence
            .aiUserId(aiUserId)
            .build();

        List<ChatMessage> currentMessages = new ArrayList<>(memory.messages());
        log.log(Level.FINE, "[STREAM] Memory loaded " + currentMessages.size() + " messages from DB");

        if (!currentMessages.isEmpty()) {
            int trimIndex = currentMessages.size();
            while (trimIndex > 0 && currentMessages.get(trimIndex - 1) instanceof UserMessage) {
                trimIndex--;
            }

            if (trimIndex < currentMessages.size()) {
                int removedCount = currentMessages.size() - trimIndex;
                log.log(Level.FINE, "[STREAM] Removing " + removedCount + " trailing UserMessage(s) from memory to prevent consecutive message sanitization");

                memory.clear();
                for (int i = 0; i < trimIndex; i++) {
                    memory.add(currentMessages.get(i));
                }
                log.log(Level.FINE, "[STREAM] Memory now has " + memory.getMessageCount() + " messages after cleanup");
            }
        }

        log.log(Level.FINE, "[STREAM] Memory state before agent.chat(): " + memory.getMessageCount() + " messages");
        if (memory.getMessageCount() > 0) {
            ChatMessage last = memory.messages().get(memory.getMessageCount() - 1);
            log.log(Level.FINE, "[STREAM] Last message type: " + last.type());
        }

        return memory;
    }

    /**
     * Prefixes {@code processedMessage} with window/tab context, if any was provided.
     */
    private String injectStreamingContext(JSONObject contextData, String processedMessage) {
        if (contextData != null && contextData.length() > 0) {
            log.log(Level.FINE, "[CONTEXT-STREAM] Context data received with keys: " + contextData.keySet());
            log.log(Level.FINE, "[CONTEXT-STREAM] Context success flag: " + contextData.optBoolean("success", false));

            String contextPrompt = buildContextPrompt(contextData);
            if (contextPrompt != null && !contextPrompt.isEmpty()) {
                String withContext = contextPrompt + "\n\nUser question: " + processedMessage;
                log.log(Level.FINE, "[CONTEXT-STREAM] Context injected into message, total length: " + withContext.length());
                return withContext;
            } else {
                log.warning("[CONTEXT-STREAM] Context prompt was empty or null despite having context data");
            }
        } else {
            log.log(Level.FINE, "[CONTEXT-STREAM] No context data provided to chatStreamingWithContext");
        }
        return processedMessage;
    }

    /**
     * Builds the tools-enabled or simple streaming agent (depending on provider capability)
     * and starts a {@link dev.langchain4j.service.TokenStream} from it.
     */
    private dev.langchain4j.service.TokenStream createStreamingTokenStream(
            StreamingChatModel streamingModel, MAIProvider provider, Properties ctx, MChat chat,
            ThreadAwareChatMemory memory, String processedMessage, String sessionId, int clientId,
            AIStreamCallback callback) {
        final ThreadAwareChatMemory memoryForProvider = memory;

        if (supportsStreamingTools(provider)) {
            // ================================================================
            // BUILD STREAMING AGENT WITH TOOLS (for Anthropic, OpenAI, Bedrock)
            // ================================================================
            log.log(Level.FINE, "[STREAM] Building ERPStreamingAgent with tools...");

            // Create tools with optional callback support (unified ERPTools)
            ERPTools erpTools = new ERPTools(provider, ctx, callback);
            log.log(Level.FINE, "[STREAM] ERPTools class: " + erpTools.getClass().getName());
            log.log(Level.FINE, "[STREAM] StreamingModel class: " + streamingModel.getClass().getName());

            // Build tools list - include RAG tools if available (P1 Context Layer)
            Object[] toolsList;
            IRagService rag = getRagService();
            if (rag != null && rag.isAvailable()) {
                RagTools ragTools = new RagTools(rag, ctx);
                toolsList = buildToolObjects(erpTools, ragTools, AIToolProviders.collect(ctx));
                log.log(Level.FINE, "[STREAM] Agent created with ERPTools + RagTools");
            } else {
                toolsList = buildToolObjects(erpTools, null, AIToolProviders.collect(ctx));
                log.log(Level.FINE, "[STREAM] Agent created with ERPTools only (RAG not available)");
            }

            // Build system prompt with language instruction (ADR-037)
            final String systemPrompt = buildSystemPromptWithLanguage(ctx, chat.getCM_Chat_ID(), true, provider.getAIG_Provider_ID());
            log.log(Level.FINE, "[STREAM] System prompt built, length=" + systemPrompt.length());

            AiServices<ERPStreamingAgent> erpStreamingAgentBuilder = AiServices.builder(ERPStreamingAgent.class)
                .streamingChatModel(streamingModel)
                .tools(toolsList)
                .tools(runtimeTools(toolsList, AIToolProviders.collectRuntime(ctx, chatTools(provider)), callback))
                .toolExecutionErrorHandler(ERPTools.TOOL_ERROR_HANDLER)
                .chatMemoryProvider(memoryId -> memoryForProvider)
                .systemMessageProvider(memoryId -> systemPrompt);
            ToolProvider mcpToolProviderStreaming = MCPToolProviderFactory.forCaller(ctx, provider);
            if (mcpToolProviderStreaming != null) {
                erpStreamingAgentBuilder = erpStreamingAgentBuilder.toolProvider(mcpToolProviderStreaming);
            }
            ERPStreamingAgent agent = erpStreamingAgentBuilder.build();

            log.log(Level.FINE, "[STREAM] Agent built successfully: " + agent.getClass().getName());
            log.log(Level.FINE, "[STREAM] Starting TokenStream with sessionId: " + sessionId);
            log.log(Level.FINE, "[STREAM] Memory has " + memoryForProvider.getMessageCount() + " messages before agent.chat()");

            return agent.chat(sessionId, processedMessage);
        } else {
            // ================================================================
            // SIMPLE STREAMING WITHOUT TOOLS (for Ollama/Llama)
            // ================================================================
            log.log(Level.FINE, "[STREAM] Provider " + provider.getAIGProviderType() +
                    " doesn't support tools, using simple streaming chat mode");
            log.log(Level.FINE, "[STREAM] StreamingModel class: " + streamingModel.getClass().getName());

            // Build system prompt with language instruction (ADR-037) - no tools
            final String systemPrompt = buildSystemPromptWithLanguage(ctx, chat.getCM_Chat_ID(), false, provider.getAIG_Provider_ID());
            log.log(Level.FINE, "[STREAM] System prompt built (no tools), length=" + systemPrompt.length());

            // Build SimpleStreamingAgent (no tools, simplified system prompt)
            SimpleStreamingAgent agent = AiServices.builder(SimpleStreamingAgent.class)
                .streamingChatModel(streamingModel)
                .chatMemoryProvider(memoryId -> memoryForProvider)
                .systemMessageProvider(memoryId -> systemPrompt)
                .build();

            log.log(Level.FINE, "[STREAM] SimpleStreamingAgent built successfully: " + agent.getClass().getName());
            log.log(Level.FINE, "[STREAM] Starting TokenStream with sessionId: " + sessionId);
            log.log(Level.FINE, "[STREAM] Memory has " + memoryForProvider.getMessageCount() + " messages before agent.chat()");

            return agent.chat(sessionId, processedMessage);
        }
    }

    /**
     * Immutable snapshot of context needed to record usage metrics once a streamed
     * response completes, captured before the async token stream starts.
     */
    private static final class StreamMetricsContext {
        final long startTime;
        final int userId;
        final int roleId;
        final int providerId;
        final String modelName;
        final String sessionId;
        final Properties ctx;
        final String inputMessage;

        StreamMetricsContext(long startTime, int userId, int roleId, int providerId, String modelName,
                              String sessionId, Properties ctx, String inputMessage) {
            this.startTime = startTime;
            this.userId = userId;
            this.roleId = roleId;
            this.providerId = providerId;
            this.modelName = modelName;
            this.sessionId = sessionId;
            this.ctx = ctx;
            this.inputMessage = inputMessage;
        }
    }

    /**
     * Handles the end of a streamed response: records usage metrics, applies output
     * guardrails to the fully-assembled text, persists the safe/masked version (only) to
     * memory, and signals completion or a guardrail block to {@code callback}.
     *
     * <p>Tokens were already streamed live to the UI via {@code onPartialResponse} by the
     * time this runs, so a BLOCK/MASK verdict here cannot un-send what the user already
     * saw - it only decides what (if anything) gets persisted for conversation continuity.
     */
    private void handleStreamCompletion(dev.langchain4j.model.chat.response.ChatResponse response,
                                         AtomicReference<StringBuilder> responseAccumulator,
                                         ThreadAwareChatMemory memory, StreamMetricsContext metrics,
                                         AIStreamCallback callback) {
        try {
            log.log(Level.FINE, "[STREAM] onComplete: streaming finished");
            long streamingEndTime = System.currentTimeMillis();

            // Get AI response text (from response or accumulator)
            // SAFETY: Comprehensive null checks to prevent NPE
            String aiResponseText = null;
            if (responseAccumulator != null && responseAccumulator.get() != null) {
                aiResponseText = responseAccumulator.get().toString();
            }
            if (response != null && response.aiMessage() != null
                && response.aiMessage().text() != null && !response.aiMessage().text().isEmpty()) {
                aiResponseText = response.aiMessage().text();
            }
            // Fallback to empty string if still null
            if (aiResponseText == null) {
                aiResponseText = "";
                log.log(Level.FINE, "[STREAM] No response text available from streaming");
            }

            // ================================================================
            // RECORD METRICS (ADR-013)
            // ================================================================
            try {
                TokenUsage tokenUsage = (response != null) ? response.tokenUsage() : null;
                int inputTokens = 0;
                int outputTokens = 0;

                if (tokenUsage != null) {
                    Integer inputCount = tokenUsage.inputTokenCount();
                    Integer outputCount = tokenUsage.outputTokenCount();
                    inputTokens = (inputCount != null) ? inputCount : 0;
                    outputTokens = (outputCount != null) ? outputCount : 0;
                } else {
                    // Estimate tokens if not provided (rough: 4 chars = 1 token)
                    inputTokens = (metrics.inputMessage != null) ? metrics.inputMessage.length() / 4 : 0;
                    outputTokens = (aiResponseText != null) ? aiResponseText.length() / 4 : 0;
                    log.log(Level.FINE, "[METRICS] Token usage not provided, estimated: in=" +
                        inputTokens + ", out=" + outputTokens);
                }

                UsageRecorder.Usage usage = new UsageRecorder.Usage();
                usage.userId = metrics.userId;
                usage.roleId = metrics.roleId;
                usage.providerId = metrics.providerId;
                usage.agentName = "chat-streaming-tools";
                usage.agentType = "STREAMING";
                usage.requestType = "CHAT_STREAMING";
                usage.modelName = (response != null && response.modelName() != null)
                    ? response.modelName() : metrics.modelName;
                usage.sessionId = metrics.sessionId;
                usage.inputTokens = inputTokens;
                usage.outputTokens = outputTokens;
                usage.latencyMs = streamingEndTime - metrics.startTime;
                UsageRecorder.record(metrics.ctx, usage);

            } catch (Exception e) {
                log.log(Level.WARNING, "[METRICS] Failed to record metrics: " + e.getMessage(), e);
            }

            // Apply output guardrails on complete response, then decide what
            // (if anything) to persist to memory for conversation continuity.
            final String finalAiResponseText = aiResponseText;
            String blockedViolationType = null;
            String textToPersist = finalAiResponseText;
            if (guardrailsEnabled && finalAiResponseText != null && !finalAiResponseText.isEmpty()) {
                GuardResult outputResult = outputGuard.validate(finalAiResponseText);
                if (outputResult.isBlocked()) {
                    // recorded once: the line-by-line guard of the stream already recorded its own block
                    if (!(callback instanceof GuardedStreamCallback guarded && guarded.isBlocked())) {
                        SecurityViolationLog.guardrail(metrics.ctx, metrics.providerId, SecurityViolationLog.OUTPUT,
                            outputResult); // ADR-048, CLD-2546
                    }
                    blockedViolationType = outputResult.getViolationType();
                    textToPersist = null;
                    log.warning("Output blocked (already streamed to user): " + outputResult.getBlockReason());
                } else if (outputResult.wasModified()) {
                    textToPersist = outputResult.getProcessedContent();
                    log.warning("Output masked before persisting to memory: " + outputResult.getViolationType());
                }
            }
            if (textToPersist != null && !textToPersist.isEmpty()) {
                memory.add(AiMessage.from(textToPersist));
            }

            // Call completion callback
            try {
                if (blockedViolationType != null) {
                    callback.onError(new OutputGuardrailBlockedException(
                        "Response violated output guardrails and was not saved to conversation history",
                        blockedViolationType));
                } else {
                    callback.onComplete();
                }
            } catch (Exception e) {
                log.log(Level.SEVERE, "[STREAM] Error in completion callback: " + e.getMessage(), e);
            }
        } catch (Exception e) {
            // SAFETY: Catch-all handler to prevent chat from hanging
            log.log(Level.SEVERE, "[STREAM] Fatal error in completion handler: " + e.getMessage(), e);
            try {
                callback.onError(e);
            } catch (Exception callbackError) {
                log.log(Level.SEVERE, "[STREAM] Error calling onError callback: " + callbackError.getMessage(), callbackError);
            }
        }
    }

    /**
     * Fallback batch chat method that emulates streaming callbacks.
     *
     * <p>Used when the provider is registered without streaming (Ollama: LangChain4j 0.35.0 threw an
     * NPE while streaming; not re-tested on 1.20.0). This method uses the batch API but
     * calls the streaming callbacks to maintain UI compatibility.
     *
     * @param provider AI Provider configuration
     * @param chat Parent MChat for message persistence
     * @param message User message
     * @param contextData Optional context from window/tab (JSON)
     * @param threadRootId Thread root ID (0 for new thread)
     * @param callback Streaming callback for progress updates
     */
    private void chatBatchWithStreamingCallback(MAIProvider provider, MChat chat,
                                                 String message, JSONObject contextData,
                                                 int threadRootId, AIStreamCallback callback) {
        log.warning("[BATCH-STREAM] Using batch mode with streaming callback (provider: " +
                provider.getAIGProviderType() + ")");

        try {
            // Get context for localized progress message
            Properties ctx = chat.getCtx();

            // Signal progress
            callback.onProgress("analyzing", getLocalizedProgressMessage(ctx, "AIG_Processing"));

            // Call the batch API
            ChatResult result = chatWithContext(provider, chat, message, contextData, threadRootId);

            if (result.isBlocked()) {
                // Blocked by guardrails
                callback.onError(new RuntimeException("Blocked: " + result.getViolationType()));
                return;
            }

            if (!result.isSuccess()) {
                // keep the refusal behind it, so the stream shows its own friendly message (CLD-3137)
                callback.onError(new RuntimeException(result.getResponse(), result.getCause()));
                return;
            }

            // Send the complete response as a single chunk
            String response = result.getResponse();
            if (response != null && !response.isEmpty()) {
                callback.onChunk(response);
            }

            // Signal completion
            callback.onComplete();

        } catch (Exception e) {
            log.severe("[BATCH-STREAM] Error: " + e.getMessage());
            callback.onError(e);
        }
    }

    // ========================================================================
    // Blocking Chat (Streaming-First Wrapper)
    // ========================================================================

    /**
     * Blocking chat method that wraps streaming using CompletableFuture.
     *
     * <p>This method provides a synchronous API built on top of the streaming
     * implementation. It blocks until the streaming response is complete.
     *
     * <p>Use this method for:
     * <ul>
     *   <li>Programmatic/batch processing</li>
     *   <li>API integrations that need the full response</li>
     *   <li>Tests that don't need streaming</li>
     * </ul>
     *
     * <p>For interactive UI, prefer {@link #chatStreamingWithContext} instead.
     *
     * @param provider AI Provider configuration
     * @param chat Parent MChat for message persistence
     * @param message User message
     * @param contextData Optional context from window/tab (JSON)
     * @param threadRootId Thread root ID (0 for new thread)
     * @return ChatResult with response and thread info
     */
    @Override
    public ChatResult chatBlocking(MAIProvider provider, MChat chat,
                                    String message, JSONObject contextData,
                                    int threadRootId) {
        log.info("AIService.chatBlocking: chat=" + (chat != null ? chat.getCM_Chat_ID() : "null") +
                ", thread=" + threadRootId);

        // Use CompletableFuture to block on streaming response
        CompletableFuture<ChatResult> future = new CompletableFuture<>();
        StringBuilder responseAccumulator = new StringBuilder();
        AIStreamCallback blockingCallback = AIStreamCallback.builder()
            .onChunk(responseAccumulator::append)
            .onComplete(() -> {
                String response = responseAccumulator.toString();
                // Apply output guardrails on complete response
                String warningMessage = null;
                if (guardrailsEnabled && response != null && !response.isEmpty()) {
                    GuardResult outputResult = outputGuard.validate(response);
                    if (outputResult.isBlocked()) {
                        SecurityViolationLog.guardrail(chat.getCtx(), provider.getAIG_Provider_ID(), SecurityViolationLog.OUTPUT, outputResult); // ADR-048, CLD-2546
                        future.complete(ChatResult.blocked(
                            "I apologize, but I cannot provide that response.",
                            threadRootId, outputResult.getViolationType()));
                        return;
                    }
                    if (outputResult.wasModified()) {
                        response = outputResult.getProcessedContent();
                        warningMessage = "Some content was filtered for safety.";
                    }
                }
                future.complete(ChatResult.success(response, threadRootId, warningMessage));
            })
            .onError(error -> {
                if (error instanceof OutputGuardrailBlockedException blocked) {
                    future.complete(ChatResult.blocked(
                        "I apologize, but I cannot provide that response.",
                        threadRootId, blocked.getViolationType()));
                } else {
                    future.completeExceptionally(error);
                }
            })
            .build();

        // Delegate to streaming method
        chatStreamingWithContext(provider, chat, message, contextData, threadRootId, blockingCallback);

        // Block until complete
        try {
            return future.join();
        } catch (Exception e) {
            String errorMsg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            log.severe("chatBlocking failed: " + errorMsg);
            return ChatResult.error("AI chat failed: " + errorMsg, threadRootId, e.getCause() != null ? e.getCause() : e);
        }
    }

    /**
     * Get or create a cached StreamingChatModel instance.
     *
     * @param provider MAIProvider configuration
     * @return StreamingChatModel instance
     */
    private StreamingChatModel getOrCreateStreamingModel(MAIProvider provider) {
        int providerId = provider.getAIG_Provider_ID();
        // A changed provider (model, key) or settings document (thinking, effort, ...) takes effect without a restart
        // (CLD-3137, CLD-3146)
        Object stamp = LangChain4jProviderFactory.buildStamp(provider);
        synchronized (streamingModelCache) {
            if (!java.util.Objects.equals(streamingModelBuiltFrom.get(providerId), stamp)) {
                streamingModelCache.remove(providerId);
            }
            StreamingChatModel model = streamingModelCache.computeIfAbsent(providerId,
                id -> LangChain4jProviderFactory.createStreaming(provider, null, null));
            streamingModelBuiltFrom.put(providerId, stamp);
            return model;
        }
    }

    /**
     * Build context prompt from window/tab data.
     *
     * <p>Handles the nested JSON structure produced by WindowContextProvider:
     * <ul>
     *   <li>user_context - user information (user_id, user_name, role_name, etc.)</li>
     *   <li>window_metadata - window info (name, description, help)</li>
     *   <li>tab_context - current tab info (tab_name, table_name, record_id)</li>
     *   <li>record_data - business field values from current record</li>
     *   <li>technical_data - technical/audit field values</li>
     * </ul>
     *
     * @param contextData JSON context data from WindowContextProvider
     * @return Context prompt string or null if context is empty/invalid
     */
    private String buildContextPrompt(JSONObject contextData) {
        if (contextData == null || contextData.length() == 0) {
            log.log(Level.FINE, "[CONTEXT] No context data provided");
            return null;
        }

        // Check for successful context extraction
        if (!contextData.optBoolean("success", false)) {
            log.log(Level.FINE, "[CONTEXT] Context extraction was not successful");
            return null;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Context from current iDempiere window:\n\n");

        // Window metadata (nested structure from WindowContextProvider)
        if (contextData.has("window_metadata")) {
            JSONObject windowMeta = contextData.getJSONObject("window_metadata");
            sb.append("## Window Information\n");
            sb.append("- Window: ").append(windowMeta.optString("name", "Unknown")).append("\n");

            String desc = windowMeta.optString("description", "");
            if (!desc.isEmpty()) {
                sb.append("- Description: ").append(desc).append("\n");
            }

            String help = windowMeta.optString("help", "");
            if (!help.isEmpty() && help.length() <= 200) {
                sb.append("- Help: ").append(help).append("\n");
            }
            sb.append("\n");
        }

        // Tab context (nested structure from WindowContextProvider)
        if (contextData.has("tab_context")) {
            JSONObject tabCtx = contextData.getJSONObject("tab_context");
            sb.append("## Current Tab\n");
            sb.append("- Tab: ").append(tabCtx.optString("tab_name", "Unknown")).append("\n");
            sb.append("- Table: ").append(tabCtx.optString("table_name", "Unknown")).append("\n");

            int recordId = tabCtx.optInt("record_id", 0);
            if (recordId > 0) {
                sb.append("- Record ID: ").append(recordId).append("\n");
            }

            int selectedRecordId = tabCtx.optInt("selected_record_id", 0);
            if (selectedRecordId > 0 && selectedRecordId != recordId) {
                sb.append("- Selected Record ID: ").append(selectedRecordId).append("\n");
            }
            sb.append("\n");
        }

        // Record data (business fields from WindowContextProvider)
        if (contextData.has("record_data")) {
            JSONObject recordData = contextData.getJSONObject("record_data");
            if (recordData.length() > 0) {
                sb.append("## Current Record Data\n");
                for (String key : recordData.keySet()) {
                    Object value = recordData.get(key);
                    if (value != null && !value.toString().isEmpty()) {
                        sb.append("- ").append(key).append(": ")
                          .append(SecuritySanitizer.wrapWithSentinel(value.toString())).append("\n");
                    }
                }
                sb.append("\n");
            }
        }

        // User context (for authorization awareness)
        if (contextData.has("user_context")) {
            JSONObject userCtx = contextData.getJSONObject("user_context");
            sb.append("## User Context\n");
            sb.append("- User: ").append(SecuritySanitizer.wrapWithSentinel(userCtx.optString("user_name", "Unknown"))).append("\n");
            sb.append("- Role: ").append(SecuritySanitizer.wrapWithSentinel(userCtx.optString("role_name", "Unknown"))).append("\n");
            sb.append("- Client: ").append(SecuritySanitizer.wrapWithSentinel(userCtx.optString("client_name", "Unknown"))).append("\n");
            sb.append("- Organization: ").append(SecuritySanitizer.wrapWithSentinel(userCtx.optString("org_name", "Unknown"))).append("\n");
        }

        String result = sb.toString();
        log.log(Level.FINE, "[CONTEXT] Built context prompt (" + result.length() + " chars)");
        return result;
    }

    /**
     * Build system prompt with language instruction prepended.
     *
     * <p>This method combines the language instruction (from LanguageDetectionService)
     * with the appropriate base system prompt (ERPStreamingAgent or SimpleStreamingAgent).
     *
     * <p>The language instruction is placed FIRST in the system prompt to ensure
     * the AI prioritizes language compliance. This implements ADR-037.
     *
     * @param ctx        iDempiere context (contains AD_Language from user login)
     * @param chatId     Chat ID for session override lookup
     * @param withTools  true for ERPStreamingAgent (tool support), false for SimpleStreamingAgent
     * @param providerID AIG_Provider_ID of the active provider (used for prompt profile routing, ADR-063)
     * @return Complete system prompt with language instruction
     */
    private String buildSystemPromptWithLanguage(Properties ctx, int chatId, boolean withTools, int providerID) {
        // Get language instruction based on session language (override > context > fallback)
        String languageInstruction = languageService.getLanguageInstruction(ctx, chatId);

        // Detect and log database type
        String dbType = "Unknown";
        if (DB.isPostgreSQL()) {
            dbType = "PostgreSQL";
        } else if (DB.isOracle()) {
            dbType = "Oracle";
        }
        log.warning("[DATABASE] Detected database type: " + dbType);

        // Get base system prompt with database-specific SQL syntax guidance
        String basePrompt = withTools
            ? DatabaseSyntaxHelper.appendDatabaseGuidance(ERPAgent.SYSTEM_PROMPT)
            : SimpleStreamingAgent.SIMPLE_SYSTEM_PROMPT;

        // Append operator addendum if configured (ADR-059, ADR-063)
        basePrompt = appendOperatorAddendum(ctx, basePrompt, providerID);

        // If no language instruction, just return the base prompt
        if (languageInstruction == null || languageInstruction.isEmpty()) {
            log.warning("[LANGUAGE] No language instruction - using base prompt only");
            log.warning("[DATABASE] System prompt includes " + dbType + "-specific SQL syntax guidance");
            return basePrompt;
        }

        // Log the language instruction being used
        String sessionLang = languageService.getSessionLanguage(ctx, chatId);
        Language langObj = Language.getLanguage(sessionLang);
        String langName = langObj != null ? langObj.getName() : sessionLang;
        log.warning("[LANGUAGE] System prompt language: " + langName + " (" + sessionLang + ")");
        log.warning("[LANGUAGE] Language instruction length: " + languageInstruction.length() + " chars");
        log.warning("[DATABASE] System prompt includes " + dbType + "-specific SQL syntax guidance");

        // Combine: language instruction FIRST, then base prompt (with any operator addendum)
        // This ensures language compliance is prioritized
        return languageInstruction + "\n\n" + basePrompt;
    }

    /**
     * Appends the operator-configured addendum to the base prompt (ADR-059).
     *
     * <p>Resolves the active prompt profile via {@link PromptProfileResolver} (ADR-063):
     * role/user-specific profile first, then client default ({@code IsDefault='Y'}),
     * then no addendum. Wraps the resolved text in spotlighting delimiters so the model
     * treats it as operator-level configuration (ADR-059).
     *
     * <p>Returns the base prompt unchanged if no active addendum is configured.
     *
     * @param ctx        iDempiere context
     * @param basePrompt base system prompt to append to
     * @param providerID AIG_Provider_ID of the active provider
     */
    public static String appendOperatorAddendum(Properties ctx, String basePrompt, int providerID) {
        int roleID = ctx != null ? Env.getAD_Role_ID(ctx) : 0;
        int userID = ctx != null ? Env.getAD_User_ID(ctx) : 0;
        int configID = PromptProfileResolver.resolve(ctx, providerID, roleID, userID);
        String addendum = MAIPromptConfig.getPromptText(ctx, configID, null);
        return appendAddendum(basePrompt, addendum);
    }

    /**
     * Wraps the addendum in spotlighting delimiters and appends it to the base prompt (ADR-059).
     *
     * @param basePrompt base system prompt to append to
     * @param addendum   resolved operator addendum, may be null
     * @return the base prompt unchanged if the addendum is null or blank
     */
    public static String appendAddendum(String basePrompt, String addendum) {
        if (addendum == null || addendum.trim().isEmpty()) {
            return basePrompt;
        }
        return basePrompt + OPERATOR_SECTION_OPEN + addendum.trim() + OPERATOR_SECTION_CLOSE;
    }

    /**
     * Execute a one-shot task without conversation memory.
     *
     * <p>This method applies the same guardrails pipeline as {@link #chat}.
     *
     * @param provider AI Provider configuration
     * @param ctx iDempiere context
     * @param goal Task/goal to execute
     * @return AI response (sanitized)
     * @throws RuntimeException if guardrails block the request or AI call fails
     */
    @Override
    public String execute(MAIProvider provider, Properties ctx, String goal) {
        requireAccess(provider, ctx, "execute");
        log.info("AIService.execute: " + goal.substring(0, Math.min(50, goal.length())));

        long startMillis = System.currentTimeMillis();
        UsageCountingChatModel model = null;
        try {
            String processedGoal = goal;
            int clientId = Env.getAD_Client_ID(ctx);
            int userId = Env.getAD_User_ID(ctx);

            // ================================================================
            // PRE-REQUEST GUARDRAILS
            // ================================================================

            if (guardrailsEnabled) {
                // 1. Cost Guard: Check budget
                try {
                    costGuard.checkBudget(clientId, userId, ESTIMATED_COST_PER_REQUEST);
                    costGuard.checkRateLimit(userId);
                } catch (CostGuard.BudgetExceededException e) {
                    log.warning("Budget exceeded for client " + clientId + ": " + e.getMessage());
                    return "I cannot process this request: " + e.getMessage();
                } catch (CostGuard.RateLimitExceededException e) {
                    log.warning("Rate limit exceeded for user " + userId + ": " + e.getMessage());
                    return "Please wait a moment. " + e.getMessage();
                }

                // 2. Input Guard: Sanitize input
                GuardResult inputResult = inputGuard.validate(goal);
                if (inputResult.isBlocked()) {
                    SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.INPUT, inputResult); // ADR-048, CLD-2546
                    log.warning("Input blocked: " + inputResult.getBlockReason());
                    return "I cannot process this request: " + inputResult.getBlockReason();
                }
                if (inputResult.wasModified()) {
                    processedGoal = inputResult.getProcessedContent();
                    log.info("Input masked: " + inputResult.getViolationType());
                }
            }

            // ================================================================
            // AI CALL
            // ================================================================

            model = new UsageCountingChatModel(LangChain4jProviderFactory.create(provider));
            String response;

            // Check if provider supports tools (non-streaming mode)
            if (supportsTools(provider)) {
                ERPTools erpTools = new ERPTools(provider, ctx);

                // Build tools list - include RAG tools if available (P1 Context Layer)
                Object[] toolsList;
                IRagService rag = getRagService();
                if (rag != null && rag.isAvailable()) {
                    RagTools ragTools = new RagTools(rag, ctx);
                    toolsList = buildToolObjects(erpTools, ragTools, AIToolProviders.collect(ctx));
                    log.log(Level.FINE, "Execute: Agent created with ERPTools + RagTools");
                } else {
                    toolsList = buildToolObjects(erpTools, null, AIToolProviders.collect(ctx));
                    log.log(Level.FINE, "Execute: Agent created with ERPTools only (RAG not available)");
                }

                // execute runs without conversation context, but ERPAgent declares @MemoryId, so LangChain4j
                // refuses an agent without memory: give each call a fresh one (CLD-3139)
                AiServices<ERPAgent> executeAgentBuilder = agentBuilder(ERPAgent.class, model,
                        buildSystemPromptWithLanguage(ctx, 0, true, provider.getAIG_Provider_ID()))
                    .chatMemory(MessageWindowChatMemory.withMaxMessages(AISettings.chatMemoryMessages(ctx)))
                    .tools(toolsList)
                    .tools(runtimeTools(toolsList, AIToolProviders.collectRuntime(ctx, chatTools(provider))))
                    .toolExecutionErrorHandler(ERPTools.TOOL_ERROR_HANDLER);
                ToolProvider mcpToolProviderExecute = MCPToolProviderFactory.forCaller(ctx, provider);
                if (mcpToolProviderExecute != null) {
                    executeAgentBuilder = executeAgentBuilder.toolProvider(mcpToolProviderExecute);
                }
                ERPAgent agent = executeAgentBuilder.build();

                response = agent.execute(processedGoal);
            } else {
                // Simple execution without tools (fallback for unknown providers)
                log.info("Provider " + provider.getAIGProviderType() +
                        " doesn't support tools, using SimpleAgent");

                SimpleAgent agent = agentBuilder(SimpleAgent.class, model,
                        buildSystemPromptWithLanguage(ctx, 0, false, provider.getAIG_Provider_ID()))
                    .chatMemory(MessageWindowChatMemory.withMaxMessages(AISettings.chatMemoryMessages(ctx)))
                    .build();

                response = agent.execute(processedGoal);
            }

            // ================================================================
            // POST-RESPONSE GUARDRAILS
            // ================================================================

            if (guardrailsEnabled) {
                GuardResult outputResult = outputGuard.validate(response);
                if (outputResult.isBlocked()) {
                    SecurityViolationLog.guardrail(ctx, provider.getAIG_Provider_ID(), SecurityViolationLog.OUTPUT, outputResult); // ADR-048, CLD-2546
                    log.warning("Output blocked: " + outputResult.getBlockReason());
                    return "I apologize, but I cannot provide that response.";
                }
                if (outputResult.wasModified()) {
                    response = outputResult.getProcessedContent();
                    log.info("Output masked: " + outputResult.getViolationType());
                }
            }

            return response;

        } catch (Exception e) {
            log.severe("Execute failed: " + e.getMessage());
            throw new RuntimeException("AI execution failed: " + e.getMessage(), e);
        } finally {
            recordUsage(ctx, provider, model, startMillis, null, "execute", "SYNC", "EXECUTE");
        }
    }

    /**
     * Get or create an agent for the given provider and session.
     */
    private ERPAgent getOrCreateAgent(MAIProvider provider, Properties ctx, String sessionId, ChatModel model) {
        // Get or create memory for this session
        MessageWindowChatMemory memory = memoryCache.computeIfAbsent(sessionId,
            id -> MessageWindowChatMemory.withMaxMessages(AISettings.chatMemoryMessages(ctx)));

        // Create agent (agents are stateless, memory is per-session); the model counts this request's tokens

        // Check if provider supports tools (non-streaming mode)
        if (supportsTools(provider)) {
            ERPTools erpTools = new ERPTools(provider, ctx);

            // Build tools list - include RAG tools if available (P1 Context Layer)
            Object[] toolsList;
            IRagService rag = getRagService();
            if (rag != null && rag.isAvailable()) {
                RagTools ragTools = new RagTools(rag, ctx);
                toolsList = buildToolObjects(erpTools, ragTools, AIToolProviders.collect(ctx));
                log.log(Level.FINE, "getOrCreateAgent: Agent created with ERPTools + RagTools");
            } else {
                toolsList = buildToolObjects(erpTools, null, AIToolProviders.collect(ctx));
                log.log(Level.FINE, "getOrCreateAgent: Agent created with ERPTools only (RAG not available)");
            }

            return agentBuilder(ERPAgent.class, model,
                    buildSystemPromptWithLanguage(ctx, 0, true, provider.getAIG_Provider_ID()))
                .tools(toolsList)
                .tools(runtimeTools(toolsList, AIToolProviders.collectRuntime(ctx, chatTools(provider))))
                .toolExecutionErrorHandler(ERPTools.TOOL_ERROR_HANDLER)
                .chatMemory(memory)
                .build();
        } else {
            // Use SimpleAgent (fallback for unknown providers)
            log.info("Provider " + provider.getAIGProviderType() +
                    " doesn't support tools, creating SimpleAgent");
            // Return a wrapper that adapts SimpleAgent to ERPAgent interface
            SimpleAgent simpleAgent = agentBuilder(SimpleAgent.class, model,
                    buildSystemPromptWithLanguage(ctx, 0, false, provider.getAIG_Provider_ID()))
                .chatMemory(memory)
                .build();
            // Wrap SimpleAgent in ERPAgent adapter
            return new ERPAgent() {
                @Override
                public String chat(String sessionId, String userMessage) {
                    return simpleAgent.chat(sessionId, userMessage);
                }
                @Override
                public String execute(String goal) {
                    return simpleAgent.execute(goal);
                }
            };
        }
    }

    /**
     * Clear conversation memory for a session.
     */
    @Override
    public void clearMemory(String sessionId) {
        memoryCache.remove(sessionId);
        log.info("Memory cleared for session: " + sessionId);
    }

    // ========================================================================
    // ACCESS CONTROL (ADR-058, CLD-2541)
    // ========================================================================

    /**
     * Whether the role and user of {@code ctx} may use {@code provider}. Checked at every entry point, before
     * guardrails and model calls, so a blocked caller spends no tokens whatever layer called the service.
     */
    private boolean hasAccess(MAIProvider provider, Properties ctx, String entryPoint) {
        if (provider == null) {
            return true; // reported by the entry point's own "provider is not configured" handling
        }
        boolean allowed = MAIProvider.isAccessible(ctx, provider, null);
        if (!allowed) {
            log.warning("AI access denied (" + entryPoint + "): provider=" + provider.getAIG_Provider_ID()
                    + " role=" + Env.getAD_Role_ID(ctx) + " user=" + Env.getAD_User_ID(ctx)
                    + " client=" + Env.getAD_Client_ID(ctx));
        }
        return allowed;
    }

    /** {@link #hasAccess} for entry points that report errors by exception. */
    private void requireAccess(MAIProvider provider, Properties ctx, String entryPoint) {
        if (provider == null) {
            throw new IllegalArgumentException("AI Provider is not configured");
        }
        if (!hasAccess(provider, ctx, entryPoint)) {
            throw new AIAccessDeniedException();
        }
    }

    /**
     * Clear all caches (e.g., on configuration change).
     */
    @Override
    public void clearAllCaches() {
        memoryCache.clear();
        streamingModelCache.clear();
        streamingModelBuiltFrom.clear();
        LangChain4jProviderFactory.clearCache();
        // Close the external MCP clients (stdio subprocesses, HTTP sessions); they reconnect on next use
        MCPToolProviderFactory.shutdown();
        log.info("All caches cleared");
    }

    /**
     * Get conversation memory size for a session.
     */
    @Override
    public int getMemorySize(String sessionId) {
        MessageWindowChatMemory memory = memoryCache.get(sessionId);
        return memory != null ? memory.messages().size() : 0;
    }

    // ========================================================================
    // Guardrails Control (ADR-014)
    // ========================================================================

    /**
     * Enable or disable guardrails.
     *
     * <p>When disabled:
     * <ul>
     *   <li>No budget/rate limit checks</li>
     *   <li>No input sanitization (PII, injection)</li>
     *   <li>No output filtering (leaks, harmful content)</li>
     * </ul>
     *
     * <p>Use with caution - disabling guardrails removes safety protections.
     *
     * @param enabled true to enable guardrails, false to disable
     */
    @Override
    public void setGuardrailsEnabled(boolean enabled) {
        this.guardrailsEnabled = enabled;
        log.info("Guardrails " + (enabled ? "enabled" : "disabled"));
    }

    /**
     * Check if guardrails are enabled.
     *
     * @return true if guardrails are enabled
     */
    @Override
    public boolean isGuardrailsEnabled() {
        return guardrailsEnabled;
    }

    // ========================================================================
    // RAG Service Access (P1 Context Layer)
    // ========================================================================

    /**
     * Get the RAG service for knowledge retrieval.
     *
     * <p>The RAG service is injected via OSGi @Reference annotation with
     * optional cardinality and dynamic policy. Returns null if not available.
     *
     * @return IRagService instance or null
     */
    private IRagService getRagService() {
        // Simply return the @Reference injected field (may be null if service not available)
        return ragService;
    }

    /**
     * Check if RAG service is available.
     *
     * @return true if RAG service is available and configured
     */
    @Override
    public boolean isRagAvailable() {
        IRagService rag = getRagService();
        return rag != null && rag.isAvailable();
    }

    /**
     * Get budget status for a client.
     *
     * @param clientId AD_Client_ID
     * @return Budget status information
     */
    @Override
    public CostGuard.BudgetStatus getBudgetStatus(int clientId) {
        return costGuard.getBudgetStatus(clientId);
    }

    /**
     * Clear budget cache for a client (e.g., after configuration change).
     *
     * @param clientId AD_Client_ID
     */
    @Override
    public void clearBudgetCache(int clientId) {
        CostGuard.clearBudgetCache(clientId);
    }

    // ========================================================================
    // Metrics Helpers (ADR-013)
    // ========================================================================

    /**
     * The model a provider's requests go to, for usage records: its Model Name; there is no built-in model
     * (ADR-070), so a provider without one cannot send requests.
     *
     * @param provider AI Provider
     * @return model name, "unknown" without a provider or a Model Name
     */
    private static String getModelNameForProvider(MAIProvider provider) {
        if (provider == null) {
            return "unknown";
        }
        String modelName = provider.getModelName();
        if (modelName != null && !modelName.isBlank()) {
            return modelName.trim();
        }
        return "unknown";   // no model: the provider cannot build one either (ADR-070)
    }

    // ========================================================================
    // Localization Helpers (ADR-037)
    // ========================================================================

    /**
     * Get localized progress message using AD_Message system.
     *
     * <p>Uses iDempiere's standard message system (AD_Message + AD_Message_Trl) for localization.
     * Falls back to English if no translation exists for the user's language.
     *
     * <p><strong>Fallback behavior:</strong>
     * <ol>
     *   <li>Try to get message from AD_Message_Trl for user's language</li>
     *   <li>If not found, fall back to English from AD_Message.MsgText</li>
     *   <li>AI responses will still be in correct language via language instruction (ADR-037)</li>
     * </ol>
     *
     * <p><strong>Message Keys:</strong>
     * <ul>
     *   <li>AIG_Processing - "Processing your request..."</li>
     *   <li>AIG_LanguageDetected - "Language detected:"</li>
     *   <li>AIG_SwitchingTo - "Switching to:"</li>
     * </ul>
     *
     * @param ctx iDempiere context (contains AD_Language for user's session)
     * @param messageKey AD_Message.Value (e.g., "AIG_Processing")
     * @return Localized message
     */
    private static String getLocalizedProgressMessage(Properties ctx, String messageKey) {
        // Use iDempiere's Msg.getMsg() which automatically handles:
        // - Looking up AD_Message by Value
        // - Getting translation from AD_Message_Trl for user's language
        // - Falling back to English MsgText if no translation exists
        String message = Msg.getMsg(ctx, messageKey);

        // If message not found (returns key), return empty string to avoid showing key to user
        if (message == null || message.equals(messageKey)) {
            log.warning("Message not found: " + messageKey + " - check migration scripts");
            return "";
        }

        return message;
    }

    // ========================================================================
    // Metrics Helpers (ADR-013)
    // ========================================================================

    /**
     * Records one synchronous request: the tokens {@code model} counted over all its calls (ADR-013, CLD-3135).
     * Called from {@code finally}, so a request that fails after some model calls (a tool error, a timeout) still
     * records the tokens paid for; nothing is recorded when no model call answered (blocked input, first call failed).
     */
    private void recordUsage(Properties ctx, MAIProvider provider, UsageCountingChatModel model, long startMillis,
            String sessionId, String agentName, String agentType, String requestType) {
        if (model == null || model.getCalls() == 0) {
            return;
        }
        UsageRecorder.Usage usage = new UsageRecorder.Usage();
        usage.userId = Env.getAD_User_ID(ctx);
        usage.roleId = Env.getAD_Role_ID(ctx);
        usage.providerId = provider.getAIG_Provider_ID();
        usage.agentName = agentName;
        usage.agentType = agentType;
        usage.requestType = requestType;
        usage.modelName = model.getModelName() != null ? model.getModelName() : getModelNameForProvider(provider);
        usage.sessionId = sessionId;
        usage.inputTokens = model.getInputTokens();
        usage.outputTokens = model.getOutputTokens();
        usage.latencyMs = System.currentTimeMillis() - startMillis;
        UsageRecorder.record(ctx, usage);
    }

    // ========================================================================
    // ChatResult - Result object for chatWithContext
    // ========================================================================

    /**
     * Signals that a fully-streamed response was rejected by output guardrails after
     * generation completed. Carries the violation type so callers can distinguish a
     * guardrail block from a genuine failure (see {@link #chatBlocking}).
     */
    public static class OutputGuardrailBlockedException extends Exception {

        private final String violationType;

        public OutputGuardrailBlockedException(String message, String violationType) {
            super(message);
            this.violationType = violationType;
        }

        public String getViolationType() {
            return violationType;
        }
    }

    /**
     * Result object for chat operations.
     *
     * <p>Contains:
     * <ul>
     *   <li>Response text (or error message)</li>
     *   <li>Updated thread root ID</li>
     *   <li>Success/error/blocked status</li>
     *   <li>Optional warning message (e.g., content filtered)</li>
     *   <li>Violation type (if blocked)</li>
     * </ul>
     */
    public static class ChatResult {

        /** Result status */
        public enum Status { SUCCESS, ERROR, BLOCKED }

        private final Status status;
        private final String response;
        private final int threadRootId;
        private final String warningMessage;
        private final String violationType;
        private final Throwable cause;

        private ChatResult(Status status, String response, int threadRootId,
                          String warningMessage, String violationType, Throwable cause) {
            this.status = status;
            this.response = response;
            this.threadRootId = threadRootId;
            this.warningMessage = warningMessage;
            this.violationType = violationType;
            this.cause = cause;
        }

        /**
         * Create a successful result.
         */
        public static ChatResult success(String response, int threadRootId, String warningMessage) {
            return new ChatResult(Status.SUCCESS, response, threadRootId, warningMessage, null, null);
        }

        /**
         * Create an error result.
         */
        public static ChatResult error(String errorMessage, int threadRootId) {
            return error(errorMessage, threadRootId, null);
        }

        /**
         * An error with the exception behind it, so the caller can show the matching friendly message
         * ({@code AIErrorHandler} sorts by exception type first).
         *
         * @param errorMessage text for logs and callers that show it as is
         * @param threadRootId the thread root
         * @param cause the refusal or failure; may be null
         * @return the error result
         */
        public static ChatResult error(String errorMessage, int threadRootId, Throwable cause) {
            return new ChatResult(Status.ERROR, errorMessage, threadRootId, null, null, cause);
        }

        /**
         * Create a blocked result (guardrails).
         */
        public static ChatResult blocked(String message, int threadRootId, String violationType) {
            return new ChatResult(Status.BLOCKED, message, threadRootId, null, violationType, null);
        }

        // Getters

        public Status getStatus() { return status; }
        public String getResponse() { return response; }
        public int getThreadRootId() { return threadRootId; }
        public String getWarningMessage() { return warningMessage; }
        public String getViolationType() { return violationType; }
        /** @return the exception behind an error result, or null */
        public Throwable getCause() { return cause; }

        public boolean isSuccess() { return status == Status.SUCCESS; }
        public boolean isError() { return status == Status.ERROR; }
        public boolean isBlocked() { return status == Status.BLOCKED; }
        public boolean hasWarning() { return warningMessage != null; }
    }
}
