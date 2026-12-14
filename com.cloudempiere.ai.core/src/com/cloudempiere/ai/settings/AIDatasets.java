package com.cloudempiere.ai.settings;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import org.adempiere.util.ServerContext;
import org.compiere.util.CCache;
import org.compiere.util.CLogger;
import org.compiere.util.Env;

import com.cloudempiere.core.base.dataset.Datasets;
import com.cloudempiere.core.base.dataset.ResolvedDocument;
import com.cloudempiere.core.base.model.I_AD_Dataset;

/**
 * Reads the AI settings documents from AD_Dataset (CLD-3146, ADR-069).
 *
 * <p>Two documents, each with its schema in AD_JsonSchema:
 * <ul>
 *   <li>{@value #PROVIDER_DOCUMENT} on an AIG_Provider record, schema {@value #PROVIDER_SCHEMA};</li>
 *   <li>{@value #SETTINGS_DOCUMENT} on AD_Role, AD_Org and AD_Client records, schema {@value #SETTINGS_SCHEMA}.</li>
 * </ul>
 * They are read through core.base's dataset API, {@link Datasets#resolve} (CLD-3148, iDempiereCLDE ADR-043): per
 * key the most specific anchor with a valid value wins, else the schema's default. A wrong value is skipped there, so
 * the next anchor or the default applies. On each anchor the tenant's own document counts, else the System one.
 *
 * <p>The facade takes the tenant from the thread's context. The one exception is a System provider (AD_Client_ID 0)
 * read from a tenant's thread: it is read as System, so it takes the System document, never one a tenant put on it
 * (see {@link #read}). Another tenant's documents are never read.
 *
 * <p>Resolved documents are cached for 5 minutes. Every write to AD_Dataset goes through the PO (the dataset API, the
 * Dataset window), so a save resets the cache.
 */
public final class AIDatasets {

    private static final CLogger log = CLogger.getCLogger(AIDatasets.class);

    public static final String PROVIDER_DOCUMENT = "ai.provider";
    public static final String PROVIDER_SCHEMA = "ai/provider-settings";
    public static final String SETTINGS_DOCUMENT = "ai.settings";
    public static final String SETTINGS_SCHEMA = "ai/settings";
    /** The kinds of dictionary objects the knowledge search embeds; System only, the schema default is the list (ADR-072) */
    public static final String RAG_SOURCES_DOCUMENT = "ai.rag-sources";
    public static final String RAG_SOURCES_SCHEMA = "ai/rag-sources";

    /** Key: tenant|document|anchors; value: the resolved values, or "" when the schema is missing */
    private static final CCache<String, Resolved> cache = new CCache<>(I_AD_Dataset.Table_Name, "AI settings", 50, 5, false);

    private AIDatasets() {
    }

    /** A resolved document: values as JSON, and per key where it came from (anchor table or "default"). */
    public record Resolved(String valuesJson, Map<String, String> source) {
        static final Resolved NONE = new Resolved(null, Collections.emptyMap());
        /** The documents could not be read; not cached, so the next call tries again */
        public static final Resolved FAILED = new Resolved(null, Collections.emptyMap());

        /** Whether the documents could not be read (as opposed to: there are none) */
        public boolean failed() {
            return this == FAILED;
        }

        /** @return the values an anchor set, without the schema defaults, as a JSON object; null when none */
        public String anchoredJson() {
            if (valuesJson == null) {
                return null;
            }
            org.json.JSONObject all = new org.json.JSONObject(valuesJson);
            org.json.JSONObject set = new org.json.JSONObject();
            for (String key : all.keySet()) {
                if (isSet(key)) {
                    set.put(key, all.get(key));
                }
            }
            return set.isEmpty() ? null : set.toString();
        }

        /** Whether an anchor (not the schema default) set the key */
        public boolean isSet(String key) {
            String s = source.get(key);
            return s != null && !ResolvedDocument.SOURCE_DEFAULT.equals(s);
        }
    }

    /**
     * @param ctx          the caller's context: the tenant it reads for; on a thread whose own context is another one
     *                     (LangChain4j callbacks, HTTP client threads) the read runs in this one
     * @param clientId     the tenant whose documents count: the caller's tenant, or System (0)
     * @param documentName {@value #PROVIDER_DOCUMENT} or {@value #SETTINGS_DOCUMENT}
     * @param schemaName   AD_JsonSchema.Value
     * @param anchors      anchor table → record ID; IDs below 1 are left out
     * @return the resolved document; {@link Resolved#FAILED} when the schema is not installed, the documents cannot be
     *         read, or {@code clientId} is another tenant than the caller's
     */
    public static Resolved resolve(Properties ctx, int clientId, String documentName, String schemaName,
            LinkedHashMap<String, Integer> anchors) {
        int callerClientId = Env.getAD_Client_ID(ctx);
        if (clientId != 0 && clientId != callerClientId) {
            // checked before the cache: one tenant never gets another's documents, cached or not (ADR-043 §2)
            log.warning(documentName + ": settings of tenant " + clientId + " asked for in tenant " + callerClientId
                + "; refused");
            return Resolved.FAILED;
        }
        String key = clientId + "|" + documentName + "|" + anchors;
        Resolved cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Resolved resolved;
        try {
            resolved = load(ctx, clientId, documentName, schemaName, anchors);
        } catch (RuntimeException e) {
            log.warning(documentName + ": cannot read the settings (" + e.getMessage() + "); not cached, retried next time");
            return Resolved.FAILED;
        }
        cache.put(key, resolved);
        return resolved;
    }

    private static Resolved load(Properties ctx, int clientId, String documentName, String schemaName,
            LinkedHashMap<String, Integer> anchors) {
        Optional<ResolvedDocument> r = read(ctx, clientId, documentName, schemaName, anchors);
        if (r.isEmpty()) {
            // the settings schemas come with migration 202612121600_CLD-3146, ai/rag-sources with 202612142100_CLD-3132
            log.warning("JSON schema " + schemaName + " is not installed: " + documentName
                + " uses the built-in defaults (for ai.settings free SQL stays off); not cached, retried next time");
            return Resolved.FAILED;
        }
        return new Resolved(r.get().getValuesJson(), r.get().getSource());
    }

    /**
     * Reads through the dataset API, which takes the tenant from the thread ({@code Env.getCtx()}). System (0) takes
     * the System documents alone ({@link Datasets#systemDefaults}): a System provider serves every tenant with one
     * cached model, so its settings are the System document's, never the reading tenant's (ADR-069). The caller's
     * tenant is read in the caller's context: on a thread whose own context is another one, that context is bound
     * for the read and put back after (iDempiereCLDE ADR-043, Context).
     */
    private static Optional<ResolvedDocument> read(Properties ctx, int clientId, String documentName,
            String schemaName, Map<String, Integer> anchors) {
        if (clientId == 0) {
            return Datasets.systemDefaults().resolve(documentName, schemaName, anchors, null);
        }
        if (clientId == Env.getAD_Client_ID(Env.getCtx())) {
            return Datasets.resolve(documentName, schemaName, anchors, null);
        }
        Properties caller = new Properties();
        caller.putAll(ctx); // a copy: binding the caller's own object could bind a wrapper of the thread's context
        Properties current = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(caller);
        try {
            return Datasets.resolve(documentName, schemaName, anchors, null);
        } finally {
            ServerContext.setCurrentInstance(current);
        }
    }

    /**
     * The context to read a tenant's settings in when the caller names the tenant, not a context: a record's tenant
     * (a provider, a chat) or an explicit ID. On a thread of that tenant it is the thread's context; on any other
     * thread (a pool or LangChain4j callback thread, or a cached provider whose context follows the thread) a context
     * of that tenant alone, with no role or organization, so only its tenant-level documents count.
     *
     * @param clientId the tenant the record or caller belongs to
     * @return a context of {@code clientId}
     */
    public static Properties tenantContext(int clientId) {
        Properties ctx = Env.getCtx();
        if (Env.getAD_Client_ID(ctx) == clientId) {
            return ctx;
        }
        Properties tenant = new Properties();
        Env.setContext(tenant, Env.AD_CLIENT_ID, clientId);
        Env.setContext(tenant, Env.LANGUAGE, Env.getAD_Language(ctx));
        return tenant;
    }

    /** Drops the cached documents now, e.g. in a test before the next read. */
    public static void reset() {
        cache.reset();
    }
}
