package com.cloudempiere.ai.settings;

import java.util.LinkedHashMap;

import org.compiere.model.MSysConfig;
import org.compiere.util.Env;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What the AI may do and how much, per role, organization and tenant (CLD-3146, ADR-069).
 *
 * <p>The values are the AD_Dataset document {@value AIDatasets#SETTINGS_DOCUMENT} (schema
 * {@value AIDatasets#SETTINGS_SCHEMA}) on the user's AD_Role, AD_Org and AD_Client records: per key the most specific
 * one that sets a valid value wins. A key no document sets takes its default from {@link AIDefaults}, which equals the
 * schema's default. Migration 202612121600_CLD-3146 moved the former System Configurator entries into documents.
 *
 * <p>Settings of one provider and model are in {@link ProviderSettings}. docs/reference/SETTINGS.md lists every key.
 */
public final class AISettings {

    /**
     * Browser origins allowed to call /ai-mcp, comma separated; empty = none. Stays a System Configurator entry: the
     * origin is checked before the caller's tenant is known.
     */
    public static final String MCP_ALLOWED_ORIGINS = "AI_MCP_ALLOWED_ORIGINS";

    private AISettings() {
    }

    /** Fails closed: when the settings cannot be read, free SQL stays off (a tenant may have switched it off) */
    public static boolean queryDatabaseEnabled(int clientId) {
        AIDatasets.Resolved r = resolve(clientId, true);
        if (r.failed()) {
            return false;
        }
        Object v = valueOf(r, "queryDatabaseEnabled");
        return v instanceof Boolean b ? b : AIDefaults.QUERY_DATABASE_ENABLED;
    }

    public static int queryMaxRows(int clientId) {
        return integer(clientId, "queryMaxRows", AIDefaults.QUERY_MAX_ROWS);
    }

    public static int queryTimeoutSeconds(int clientId) {
        return integer(clientId, "queryTimeoutSeconds", AIDefaults.QUERY_TIMEOUT_SECONDS);
    }

    public static int queryMaxFailures(int clientId) {
        return integer(clientId, "queryMaxFailures", AIDefaults.QUERY_MAX_FAILURES);
    }

    /** Never more than {@link #readTableMaxRows(int)} */
    public static int readTableDefaultRows(int clientId) {
        return Math.min(integer(clientId, "readTableDefaultRows", AIDefaults.READTABLE_DEFAULT_ROWS),
            readTableMaxRows(clientId));
    }

    public static int readTableMaxRows(int clientId) {
        return integer(clientId, "readTableMaxRows", AIDefaults.READTABLE_MAX_ROWS);
    }

    public static double ragMinScore(int clientId) {
        Object v = value(clientId, "ragMinScore");
        return v instanceof Number n ? n.doubleValue() : AIDefaults.RAG_MIN_SCORE;
    }

    public static int ragMaxResults(int clientId) {
        return integer(clientId, "ragMaxResults", AIDefaults.RAG_MAX_RESULTS);
    }

    public static int chatMemoryMessages(int clientId) {
        return integer(clientId, "chatMemoryMessages", AIDefaults.CHAT_MEMORY_MESSAGES);
    }

    public static boolean chatStreaming(int clientId) {
        Object v = value(clientId, "chatStreaming");
        return v instanceof Boolean b ? b : AIDefaults.CHAT_STREAMING;
    }

    /**
     * Tenant only (the schema's {@code x-anchors}): the connections are cached per tenant, and which roles may use a
     * server is its {@code roles} list (ADR-049).
     *
     * @return the JSON array of external MCP servers, "" when none
     */
    public static String mcpServers(int clientId) {
        Object v = value(clientId, "mcpServers", false);
        if (v instanceof JSONArray a) {
            return a.isEmpty() ? "" : a.toString();
        }
        return "";
    }

    public static boolean mcpServerEnabled(int clientId) {
        Object v = value(clientId, "mcpServerEnabled");
        return v instanceof Boolean b ? b : AIDefaults.MCP_SERVER_ENABLED;
    }

    /** System-wide: the origin is checked before the caller's tenant is known */
    public static String mcpAllowedOrigins() {
        return MSysConfig.getValue(MCP_ALLOWED_ORIGINS, "");
    }

    public static int mcpMaxRequestBytes(int clientId) {
        Object v = value(clientId, "mcpMaxRequestBytes");
        return v instanceof Number n ? n.intValue() : AIDefaults.MCP_MAX_REQUEST_BYTES;
    }

    public static int mcpMaxEmbeddedKb(int clientId) {
        Object v = value(clientId, "mcpMaxEmbeddedKb");
        return v instanceof Number n ? n.intValue() : AIDefaults.MCP_MAX_EMBEDDED_KB;
    }

    /**
     * The value a document on the user's role, organization or tenant sets; null when none does. The role and
     * organization count only when the current context is logged in to that tenant.
     */
    private static Object value(int clientId, String key) {
        return value(clientId, key, true);
    }

    /** @param roleAndOrg whether the user's role and organization count, besides the tenant */
    private static Object value(int clientId, String key, boolean roleAndOrg) {
        return valueOf(resolve(clientId, roleAndOrg), key);
    }

    private static Object valueOf(AIDatasets.Resolved r, String key) {
        if (r.valuesJson() == null || !r.isSet(key)) {
            return null;
        }
        return new JSONObject(r.valuesJson()).opt(key);
    }

    private static AIDatasets.Resolved resolve(int clientId, boolean roleAndOrg) {
        LinkedHashMap<String, Integer> anchors = new LinkedHashMap<>();
        if (roleAndOrg && Env.getAD_Client_ID(Env.getCtx()) == clientId) {
            anchors.put("AD_Role", Env.getAD_Role_ID(Env.getCtx()));
            anchors.put("AD_Org", Env.getAD_Org_ID(Env.getCtx()));
        }
        anchors.put("AD_Client", clientId);
        return AIDatasets.resolve(clientId, AIDatasets.SETTINGS_DOCUMENT, AIDatasets.SETTINGS_SCHEMA, anchors);
    }

    private static int integer(int clientId, String key, int fallback) {
        Object v = value(clientId, key);
        return v instanceof Number n ? n.intValue() : fallback;
    }
}
