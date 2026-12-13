package com.cloudempiere.ai.settings;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.compiere.model.MTable;
import org.compiere.util.CCache;
import org.compiere.util.CLogger;
import org.compiere.util.DB;

import com.cloudempiere.core.base.settings.DatasetStore;
import com.cloudempiere.core.base.settings.DocumentResolver;
import com.cloudempiere.core.base.settings.JsonSchemaRegistry;

/**
 * Reads the AI settings documents from AD_Dataset (CLD-3146, ADR-069).
 *
 * <p>Two documents, each with its schema in AD_JsonSchema:
 * <ul>
 *   <li>{@value #PROVIDER_DOCUMENT} on an AIG_Provider record, schema {@value #PROVIDER_SCHEMA};</li>
 *   <li>{@value #SETTINGS_DOCUMENT} on AD_Role, AD_Org and AD_Client records, schema {@value #SETTINGS_SCHEMA}.</li>
 * </ul>
 * Precedence and validation are core.base's {@link DocumentResolver}: per key the most specific anchor with a valid
 * value wins, else the schema's default. A wrong value is skipped there, so the next anchor or the default applies.
 *
 * <p>Unlike {@link DatasetStore#read}, a document counts only when it belongs to the given tenant: a System record
 * (AD_Client_ID 0, e.g. a shared AI provider) carries documents of several tenants, and one tenant must not set
 * another's values.
 *
 * <p>Resolved documents are cached for 5 minutes; a save in the Dataset window resets the cache.
 */
public final class AIDatasets {

    private static final CLogger log = CLogger.getCLogger(AIDatasets.class);

    public static final String PROVIDER_DOCUMENT = "ai.provider";
    public static final String PROVIDER_SCHEMA = "ai/provider-settings";
    public static final String SETTINGS_DOCUMENT = "ai.settings";
    public static final String SETTINGS_SCHEMA = "ai/settings";

    private static final String SQL_READ = "SELECT jsondata FROM AD_Dataset WHERE AD_Table_ID=? AND Record_ID=?"
        + " AND Value=? AND DatasetType='D' AND IsActive='Y' AND AD_Client_ID=?";

    /** Key: tenant|document|anchors; value: the resolved values, or "" when the schema is missing */
    private static final CCache<String, Resolved> cache = new CCache<>(DatasetStore.TABLE, "AI settings", 50, 5, false);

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
            return s != null && !DocumentResolver.SOURCE_DEFAULT.equals(s);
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
        DatasetStore.Schema schema = DatasetStore.latest(clientId, schemaName, null);
        if (schema == null) {
            log.warning("JSON schema " + schemaName + " is not installed (migration 202612121600_CLD-3146): "
                + documentName + " uses the built-in defaults, free SQL stays off; not cached, retried next time");
            return Resolved.FAILED;
        }
        Map<String, String> documents = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> anchor : anchors.entrySet()) {
            if (anchor.getValue() == null || anchor.getValue() <= 0) {
                continue;
            }
            int tableId = MTable.getTable_ID(anchor.getKey(), null);
            if (tableId <= 0) {
                continue;
            }
            String json = DB.getSQLValueStringEx(null, SQL_READ, tableId, anchor.getValue(), documentName, clientId);
            if (json != null && !json.isBlank()) {
                documents.put(anchor.getKey(), json);
            }
        }
        DocumentResolver.Resolved r = DocumentResolver.resolve(JsonSchemaRegistry.validation(clientId, schema.uri),
            schema.uri, schema.json, documents);
        return new Resolved(r.getValuesJson(), r.getSource());
    }

    /** Drops the cached documents, e.g. after a write that bypasses the PO. */
    public static void reset() {
        cache.reset();
    }
}
