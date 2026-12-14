package com.cloudempiere.ai.settings;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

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
     * @param clientId     the tenant whose documents count
     * @param documentName {@value #PROVIDER_DOCUMENT} or {@value #SETTINGS_DOCUMENT}
     * @param schemaName   AD_JsonSchema.Value
     * @param anchors      anchor table → record ID; IDs below 1 are left out
     * @return the resolved document; {@link Resolved#FAILED} when the schema is not installed or the documents cannot be read
     */
    public static Resolved resolve(int clientId, String documentName, String schemaName,
            LinkedHashMap<String, Integer> anchors) {
        String key = clientId + "|" + documentName + "|" + anchors;
        Resolved cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Resolved resolved;
        try {
            resolved = load(clientId, documentName, schemaName, anchors);
        } catch (RuntimeException e) {
            log.warning(documentName + ": cannot read the settings (" + e.getMessage() + "); not cached, retried next time");
            return Resolved.FAILED;
        }
        cache.put(key, resolved);
        return resolved;
    }

    private static Resolved load(int clientId, String documentName, String schemaName,
            LinkedHashMap<String, Integer> anchors) {
        Optional<ResolvedDocument> r = read(clientId, documentName, schemaName, anchors);
        if (r.isEmpty()) {
            log.warning("JSON schema " + schemaName + " is not installed (migration 202612121600_CLD-3146): "
                + documentName + " uses the built-in defaults, free SQL stays off; not cached, retried next time");
            return Resolved.FAILED;
        }
        return new Resolved(r.get().getValuesJson(), r.get().getSource());
    }

    /**
     * Reads in the thread's tenant, the dataset API's tenant ({@code Env.getCtx()}). System (0) read from a tenant's
     * thread takes the System documents alone ({@link Datasets#systemDefaults}): a System provider serves every tenant
     * with one cached model, so its settings are the System document's, never the reading tenant's (ADR-069). Any
     * other tenant is refused: one tenant never reads another's documents (iDempiereCLDE ADR-043 §2).
     *
     * @throws IllegalStateException when {@code clientId} is neither the thread's tenant nor System
     */
    private static Optional<ResolvedDocument> read(int clientId, String documentName, String schemaName,
            Map<String, Integer> anchors) {
        int threadClientId = Env.getAD_Client_ID(Env.getCtx());
        if (clientId == threadClientId) {
            return Datasets.resolve(documentName, schemaName, anchors, null);
        }
        if (clientId == 0) {
            return Datasets.systemDefaults().resolve(documentName, schemaName, anchors, null);
        }
        throw new IllegalStateException("AI settings of tenant " + clientId + " read in tenant " + threadClientId);
    }

    /** Drops the cached documents now, e.g. in a test before the next read. */
    public static void reset() {
        cache.reset();
    }
}
