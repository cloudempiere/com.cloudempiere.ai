package com.cloudempiere.ai.settings;

import java.util.Set;

import org.compiere.util.CLogger;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Settings of one AI provider and its model: the AD_Dataset document {@value AIDatasets#PROVIDER_DOCUMENT} on its
 * AIG_Provider record (CLD-3146, ADR-069).
 *
 * <p>The rules (keys, values, ranges) are the schema {@value #SCHEMA_URI} in {@code AD_JsonSchema}
 * (file {@code schema/provider-settings.v1.schema.json}); they are not repeated here. This reader is lenient: a key it
 * does not know or a value of the wrong type is skipped with a warning and the default applies, so a provider keeps
 * working. A missing value takes its default from {@link AIDefaults}.
 *
 * <p>Nothing here depends on a model (CLD-3145, ADR-070): the settings say what a request carries, and a key that is
 * not set is not sent, so the model's own default applies. The administrator sets what the model accepts, e.g.
 * {@code "thinking":"adaptive"} for current Claude models.
 *
 * @param thinking {@value #THINKING_OFF}, {@value #THINKING_ON} (a token budget) or {@value #THINKING_ADAPTIVE}
 */
public record ProviderSettings(String thinking, String effort, Integer maxTokens, Double temperature, String region,
        Integer timeoutSeconds, String embeddingModel, boolean logRequests) {

    private static final CLogger log = CLogger.getCLogger(ProviderSettings.class);

    /** {@code $id} of the schema; also AD_JsonSchema.JsonSchemaURI */
    public static final String SCHEMA_URI = "https://schemas.cloudempiere.com/ai/provider-settings/1.0.0";

    /** The keys of the schema */
    public static final Set<String> KEYS = Set.of("thinking", "effort", "maxTokens", "temperature", "region",
        "timeoutSeconds", "embeddingModel", "logRequests");

    /** {@code thinking}: no thinking requested (a model that always thinks still does) */
    public static final String THINKING_OFF = "off";
    /** {@code thinking}: thinking within a token budget set by the effort ({@code thinking.type=enabled}) */
    public static final String THINKING_ON = "on";
    /** {@code thinking}: the model decides how much to think, guided by the effort ({@code thinking.type=adaptive}) */
    public static final String THINKING_ADAPTIVE = "adaptive";

    /** No settings: every value is its default */
    public static final ProviderSettings DEFAULTS = new ProviderSettings(THINKING_OFF, null, null, null, null, null, null,
        false);


    /**
     * The settings stored on a provider record. Only a document of the provider's own tenant counts: a System provider
     * takes the System document, never one a tenant put on it.
     *
     * @param provider the provider
     * @return the settings, never null
     */
    public static ProviderSettings of(org.compiere.model.PO provider) {
        java.util.LinkedHashMap<String, Integer> anchors = new java.util.LinkedHashMap<>();
        anchors.put(provider.get_TableName(), provider.get_ID());
        AIDatasets.Resolved r = AIDatasets.resolve(AIDatasets.tenantContext(provider.getAD_Client_ID()), provider.getAD_Client_ID(), AIDatasets.PROVIDER_DOCUMENT,
            AIDatasets.PROVIDER_SCHEMA, anchors);
        return parse(r.anchoredJson(), "AI provider " + provider.get_ID() + " (" + provider.get_Value("Name") + ")");
    }

    /**
     * @param json the resolved document; null or blank = {@link #DEFAULTS}
     * @param who  names the provider in warnings
     * @return the settings, never null
     */
    public static ProviderSettings parse(String json, String who) {
        if (json == null || json.isBlank()) {
            return DEFAULTS;
        }
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (JSONException e) {
            log.warning(who + ": the settings are not a JSON object, using the defaults: " + e.getMessage());
            return DEFAULTS;
        }
        for (String key : o.keySet()) {
            if (!KEYS.contains(key)) {
                log.warning(who + ": setting '" + key + "' is not a provider setting, skipped");
            }
        }
        return new ProviderSettings(
            thinkingMode(string(o, "thinking", who), who),
            string(o, "effort", who),
            integer(o, "maxTokens", who),
            number(o, "temperature", who),
            string(o, "region", who),
            integer(o, "timeoutSeconds", who),
            string(o, "embeddingModel", who),
            Boolean.TRUE.equals(bool(o, "logRequests", who)));
    }

    /**
     * The AWS Bedrock region: the {@code region} setting, else the third part of an API key
     * {@code accessKeyId:secretAccessKey:region} (providers set up before CLD-3146), else {@link AIDefaults#BEDROCK_REGION}.
     *
     * @param apiKey        the provider's API key; may be null
     * @param settingRegion the {@code region} setting; may be null
     */
    public static String bedrockRegion(String apiKey, String settingRegion) {
        if (settingRegion != null && !settingRegion.isBlank()) {
            return settingRegion.trim();
        }
        if (apiKey != null) {
            String[] parts = apiKey.split(":");
            if (parts.length >= 3 && !parts[2].isBlank()) {
                return parts[2].trim();
            }
        }
        return AIDefaults.BEDROCK_REGION;
    }

    /** @return the longest answer in tokens */
    public int answerMaxTokens() {
        return maxTokens != null ? maxTokens : AIDefaults.MAX_TOKENS;
    }

    /** @return the same settings with thinking off, for the paths that do not show it (ADR-033) */
    public ProviderSettings withoutThinking() {
        return new ProviderSettings(THINKING_OFF, effort, maxTokens, temperature, region, timeoutSeconds, embeddingModel,
            logRequests);
    }

    /** @return whether thinking is requested, with a budget or adaptive */
    public boolean thinks() {
        return !THINKING_OFF.equals(thinking);
    }

    /** @return whether the model thinks within a token budget ({@value #THINKING_ON}) */
    public boolean budgetThinking() {
        return THINKING_ON.equals(thinking);
    }

    /** @return whether the model thinks adaptively ({@value #THINKING_ADAPTIVE}) */
    public boolean adaptiveThinking() {
        return THINKING_ADAPTIVE.equals(thinking);
    }

    /**
     * @return the effort sent as {@code output_config.effort}; null when not set, and with budget thinking, where the
     *         effort sets the budget instead (older models reject {@code effort})
     */
    public String outputEffort() {
        return budgetThinking() ? null : effort;
    }

    /**
     * The temperature of a request to the Anthropic Messages API (Anthropic and AWS Bedrock): with budget thinking the
     * API accepts only {@value AIDefaults#THINKING_TEMPERATURE}; else the setting, null when not set (not sent).
     */
    public Double messagesTemperature() {
        return budgetThinking() ? Double.valueOf(AIDefaults.THINKING_TEMPERATURE) : temperature;   // no unboxing of null
    }

    /** @return the longest output in tokens: the answer, plus the thinking when thinking is requested */
    public int outputMaxTokens() {
        return answerMaxTokens() + thinkingTokens();
    }

    /** @return tokens for the thinking on top of the answer: the budget, or as much headroom for adaptive thinking */
    public int thinkingTokens() {
        if (!thinks()) {
            return 0;
        }
        Integer budget = effort != null ? AIDefaults.THINKING_BUDGET_BY_EFFORT.get(effort) : null;
        return budget != null ? budget : AIDefaults.THINKING_BUDGET;
    }

    /** @return seconds to wait for the model */
    public int timeoutOrDefault() {
        return timeoutSeconds != null ? timeoutSeconds : AIDefaults.TIMEOUT_SECONDS;
    }

    /**
     * @return the thinking budget in tokens for models that think within a budget; 0 = thinking off
     */
    public int thinkingBudget() {
        return budgetThinking() ? thinkingTokens() : 0;
    }

    private static String thinkingMode(String value, String who) {
        if (value == null) {
            return THINKING_OFF;
        }
        if (THINKING_OFF.equals(value) || THINKING_ON.equals(value) || THINKING_ADAPTIVE.equals(value)) {
            return value;
        }
        log.warning(who + ": thinking '" + value + "' is not off, on or adaptive, thinking stays off");
        return THINKING_OFF;
    }

    private static String string(JSONObject o, String key, String who) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (v instanceof String s) {
            return s.isBlank() ? null : s.trim();
        }
        skip(who, key, v);
        return null;
    }

    private static Integer integer(JSONObject o, String key, String who) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (v instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            return n.intValue();
        }
        skip(who, key, v);
        return null;
    }

    private static Double number(JSONObject o, String key, String who) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        skip(who, key, v);
        return null;
    }

    private static Boolean bool(JSONObject o, String key, String who) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        skip(who, key, v);
        return null;
    }

    private static void skip(String who, String key, Object value) {
        log.warning(who + ": setting '" + key + "' has a value of the wrong type (" + value + "), skipped");
    }
}
