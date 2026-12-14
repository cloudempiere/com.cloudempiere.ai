/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2026 Cloudempiere                                            *
 * This program is free software; you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program; if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 *****************************************************************************/
package com.cloudempiere.ai.rag.ingest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

import org.compiere.util.CLogger;
import org.json.JSONArray;
import org.json.JSONObject;

import com.cloudempiere.ai.rag.RagAccess;
import com.cloudempiere.ai.settings.AIDatasets;

/**
 * The kinds of Application Dictionary objects the knowledge search embeds (ADR-072): the default of the JSON schema
 * {@value AIDatasets#RAG_SOURCES_SCHEMA}, read as System. An entry names a kind, its dictionary table and optional
 * column = value conditions; the table decides the access rule ({@link RagAccess.Rule}). Entries are checked one by
 * one: a wrong one is skipped with a warning, the others still count.
 */
public final class DictionarySources {

    private static final CLogger log = CLogger.getCLogger(DictionarySources.class);

    private static final Pattern KIND = Pattern.compile("^[a-z][a-z0-9]*$");

    /** One kind of dictionary object. */
    public record Source(String kind, RagAccess.Rule rule, Map<String, String> where) {
        public Source {
            where = Collections.unmodifiableMap(new LinkedHashMap<>(where));
        }

        /** @return the dictionary table */
        public String table() {
            return rule.tableName();
        }
    }

    /** The list when the schema is not installed; equals the enabled entries of the schema default (DictionarySourcesTest). */
    public static final List<Source> BUILT_IN = List.of(
        new Source("window", RagAccess.Rule.WINDOW, Map.of()),
        new Source("process", RagAccess.Rule.PROCESS, Map.of("IsReport", "N")),
        new Source("report", RagAccess.Rule.PROCESS, Map.of("IsReport", "Y")),
        new Source("form", RagAccess.Rule.FORM, Map.of()),
        new Source("infowindow", RagAccess.Rule.INFO_WINDOW, Map.of()),
        new Source("workflow", RagAccess.Rule.WORKFLOW, Map.of()),
        new Source("table", RagAccess.Rule.TABLE, Map.of("IsView", "N")),
        // field and column are in the schema default too, switched off until the cost of a run is known
        new Source("listvalue", RagAccess.Rule.LIST_VALUE, Map.of()),
        new Source("reference", RagAccess.Rule.REFERENCE, Map.of()),
        new Source("validationrule", RagAccess.Rule.VALIDATION_RULE, Map.of()));

    private DictionarySources() {
    }

    /**
     * @param ctx the caller's context
     * @return the enabled sources; the built-in list when the schema cannot be read
     */
    public static List<Source> read(Properties ctx) {
        AIDatasets.Resolved resolved = AIDatasets.resolve(ctx, 0, AIDatasets.RAG_SOURCES_DOCUMENT,
            AIDatasets.RAG_SOURCES_SCHEMA, new LinkedHashMap<>());
        if (resolved.valuesJson() == null) {
            log.warning(AIDatasets.RAG_SOURCES_SCHEMA + " cannot be read: the built-in dictionary sources apply");
            return BUILT_IN;
        }
        return parse(resolved.valuesJson());
    }

    /**
     * @param valuesJson the resolved document, {@code {"sources":[...]}}
     * @return the enabled, valid entries in order; a kind listed twice counts once (the first)
     */
    public static List<Source> parse(String valuesJson) {
        List<Source> sources = new ArrayList<>();
        JSONArray array = new JSONObject(valuesJson).optJSONArray("sources");
        if (array == null) {
            return sources;
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject entry = array.optJSONObject(i);
            if (entry == null) {
                log.warning("Dictionary source " + i + " is not an object: skipped");
                continue;
            }
            if (!entry.optBoolean("enabled", true)) {
                continue;
            }
            String kind = entry.optString("kind", "");
            RagAccess.Rule rule = RagAccess.Rule.forTable(entry.optString("table", null));
            if (!KIND.matcher(kind).matches() || rule == null) {
                log.warning("Dictionary source " + entry + ": the kind must be lower-case letters and digits, and"
                    + " the table one with an access rule; skipped");
                continue;
            }
            if (sources.stream().anyMatch(s -> s.kind().equals(kind))) {
                log.warning("Dictionary source " + kind + " is listed twice: the second is skipped");
                continue;
            }
            Map<String, String> where = new LinkedHashMap<>();
            JSONObject w = entry.optJSONObject("where");
            boolean valid = true;
            if (w != null) {
                for (String column : w.keySet()) {
                    Object value = w.get(column);
                    if (!(value instanceof String)) {
                        valid = false;
                        break;
                    }
                    where.put(column, (String) value);
                }
            }
            if (!valid) {
                log.warning("Dictionary source " + kind + ": a where value is not text; skipped");
                continue;
            }
            sources.add(new Source(kind, rule, where));
        }
        return sources;
    }
}
