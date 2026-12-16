package com.cloudempiere.ai.settings;

import java.util.LinkedHashMap;
import java.util.Properties;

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

    /** The {@code $id} of the schema {@value AIDatasets#SETTINGS_SCHEMA} version this reader follows */
    public static final String SCHEMA_URI = "https://schemas.cloudempiere.com/ai/settings/1.0.0";

    /**
     * Browser origins allowed to call /ai-mcp, comma separated; empty = none. Stays a System Configurator entry: the
     * origin is checked before the caller's tenant is known.
     */
    public static final String MCP_ALLOWED_ORIGINS = "AI_MCP_ALLOWED_ORIGINS";

    private AISettings() {
    }

    // Each setting has two forms. With the caller's context (preferred): its tenant, role and organization count,
    // also on a thread whose own context is another one (LangChain4j callbacks, HTTP client threads). With a tenant:
    // its document, plus role and organization of the thread's context when that is logged in to the same tenant.

    /** Fails closed: when the settings cannot be read, free SQL stays off (a tenant may have switched it off) */
    public static boolean queryDatabaseEnabled(Properties ctx) {
        return queryDatabaseEnabled(ctx, Env.getAD_Client_ID(ctx));
    }

    public static boolean queryDatabaseEnabled(int clientId) {
        return queryDatabaseEnabled(AIDatasets.tenantContext(clientId), clientId);
    }

    private static boolean queryDatabaseEnabled(Properties ctx, int clientId) {
        AIDatasets.Resolved r = resolve(ctx, clientId, true);
        if (r.failed()) {
            return false;
        }
        Object v = valueOf(r, "queryDatabaseEnabled");
        return v instanceof Boolean b ? b : AIDefaults.QUERY_DATABASE_ENABLED;
    }

    public static int queryMaxRows(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "queryMaxRows", AIDefaults.QUERY_MAX_ROWS);
    }

    public static int queryMaxRows(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "queryMaxRows", AIDefaults.QUERY_MAX_ROWS);
    }

    public static int queryTimeoutSeconds(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "queryTimeoutSeconds", AIDefaults.QUERY_TIMEOUT_SECONDS);
    }

    public static int queryTimeoutSeconds(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "queryTimeoutSeconds", AIDefaults.QUERY_TIMEOUT_SECONDS);
    }

    public static int queryMaxFailures(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "queryMaxFailures", AIDefaults.QUERY_MAX_FAILURES);
    }

    public static int queryMaxFailures(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "queryMaxFailures", AIDefaults.QUERY_MAX_FAILURES);
    }

    /** Never more than {@link #readTableMaxRows(Properties)} */
    public static int readTableDefaultRows(Properties ctx) {
        return readTableDefaultRows(ctx, Env.getAD_Client_ID(ctx));
    }

    public static int readTableDefaultRows(int clientId) {
        return readTableDefaultRows(AIDatasets.tenantContext(clientId), clientId);
    }

    private static int readTableDefaultRows(Properties ctx, int clientId) {
        return Math.min(integer(ctx, clientId, "readTableDefaultRows", AIDefaults.READTABLE_DEFAULT_ROWS),
            integer(ctx, clientId, "readTableMaxRows", AIDefaults.READTABLE_MAX_ROWS));
    }

    public static int readTableMaxRows(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "readTableMaxRows", AIDefaults.READTABLE_MAX_ROWS);
    }

    public static int readTableMaxRows(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "readTableMaxRows", AIDefaults.READTABLE_MAX_ROWS);
    }

    public static double ragMinScore(Properties ctx) {
        return ragMinScore(ctx, Env.getAD_Client_ID(ctx));
    }

    public static double ragMinScore(int clientId) {
        return ragMinScore(AIDatasets.tenantContext(clientId), clientId);
    }

    private static double ragMinScore(Properties ctx, int clientId) {
        Object v = value(ctx, clientId, "ragMinScore", true);
        return v instanceof Number n ? n.doubleValue() : AIDefaults.RAG_MIN_SCORE;
    }

    public static int ragMaxResults(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "ragMaxResults", AIDefaults.RAG_MAX_RESULTS);
    }

    public static int ragMaxResults(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "ragMaxResults", AIDefaults.RAG_MAX_RESULTS);
    }

    public static int chatMemoryMessages(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "chatMemoryMessages", AIDefaults.CHAT_MEMORY_MESSAGES);
    }

    public static int chatMemoryMessages(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "chatMemoryMessages", AIDefaults.CHAT_MEMORY_MESSAGES);
    }

    public static boolean chatStreaming(Properties ctx) {
        return bool(ctx, Env.getAD_Client_ID(ctx), "chatStreaming", AIDefaults.CHAT_STREAMING);
    }

    public static boolean chatStreaming(int clientId) {
        return bool(AIDatasets.tenantContext(clientId), clientId, "chatStreaming", AIDefaults.CHAT_STREAMING);
    }

    /**
     * Tenant only (the schema's {@code x-anchors}): the connections are cached per tenant, and which roles may use a
     * server is its {@code roles} list (ADR-049).
     *
     * @return the JSON array of external MCP servers, "" when none
     */
    public static String mcpServers(int clientId) {
        Object v = value(AIDatasets.tenantContext(clientId), clientId, "mcpServers", false);
        if (v instanceof JSONArray a) {
            return a.isEmpty() ? "" : a.toString();
        }
        return "";
    }

    public static boolean mcpServerEnabled(Properties ctx) {
        return bool(ctx, Env.getAD_Client_ID(ctx), "mcpServerEnabled", AIDefaults.MCP_SERVER_ENABLED);
    }

    /**
     * Whether the AI ranks the candidates of a received invoice's lines (CLD-3193). Tenant-wide, read with the invoice's tenant: the
     * ranking runs for whoever opens the invoice. Off until switched on; the key joins the schema ai/settings with its migration.
     */
    public static boolean invoiceMatchRanking(int clientId) {
        return bool(AIDatasets.tenantContext(clientId), clientId, "invoiceMatchRanking", AIDefaults.INVOICE_MATCH_RANKING);
    }

    public static boolean mcpServerEnabled(int clientId) {
        return bool(AIDatasets.tenantContext(clientId), clientId, "mcpServerEnabled", AIDefaults.MCP_SERVER_ENABLED);
    }

    /** System-wide: the origin is checked before the caller's tenant is known */
    public static String mcpAllowedOrigins() {
        return MSysConfig.getValue(MCP_ALLOWED_ORIGINS, "");
    }

    public static int mcpMaxRequestBytes(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "mcpMaxRequestBytes", AIDefaults.MCP_MAX_REQUEST_BYTES);
    }

    public static int mcpMaxRequestBytes(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "mcpMaxRequestBytes", AIDefaults.MCP_MAX_REQUEST_BYTES);
    }

    public static int mcpMaxEmbeddedKb(Properties ctx) {
        return integer(ctx, Env.getAD_Client_ID(ctx), "mcpMaxEmbeddedKb", AIDefaults.MCP_MAX_EMBEDDED_KB);
    }

    public static int mcpMaxEmbeddedKb(int clientId) {
        return integer(AIDatasets.tenantContext(clientId), clientId, "mcpMaxEmbeddedKb", AIDefaults.MCP_MAX_EMBEDDED_KB);
    }

    /**
     * The value a document on the role, organization or tenant of {@code ctx} sets; null when none does. The role and
     * organization count only when {@code ctx} is logged in to {@code clientId}.
     *
     * @param roleAndOrg whether the role and organization count, besides the tenant
     */
    private static Object value(Properties ctx, int clientId, String key, boolean roleAndOrg) {
        return valueOf(resolve(ctx, clientId, roleAndOrg), key);
    }

    private static Object valueOf(AIDatasets.Resolved r, String key) {
        if (r.valuesJson() == null || !r.isSet(key)) {
            return null;
        }
        return new JSONObject(r.valuesJson()).opt(key);
    }

    private static AIDatasets.Resolved resolve(Properties ctx, int clientId, boolean roleAndOrg) {
        LinkedHashMap<String, Integer> anchors = new LinkedHashMap<>();
        if (roleAndOrg && ctx != null && Env.getAD_Client_ID(ctx) == clientId) {
            anchors.put("AD_Role", Env.getAD_Role_ID(ctx));
            anchors.put("AD_Org", Env.getAD_Org_ID(ctx));
        }
        anchors.put("AD_Client", clientId);
        return AIDatasets.resolve(ctx, clientId, AIDatasets.SETTINGS_DOCUMENT, AIDatasets.SETTINGS_SCHEMA, anchors);
    }

    private static int integer(Properties ctx, int clientId, String key, int fallback) {
        Object v = value(ctx, clientId, key, true);
        return v instanceof Number n ? n.intValue() : fallback;
    }

    private static boolean bool(Properties ctx, int clientId, String key, boolean fallback) {
        Object v = value(ctx, clientId, key, true);
        return v instanceof Boolean b ? b : fallback;
    }
}
