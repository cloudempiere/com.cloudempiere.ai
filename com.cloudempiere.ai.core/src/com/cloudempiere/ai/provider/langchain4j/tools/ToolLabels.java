package com.cloudempiere.ai.provider.langchain4j.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What the chat's tool timeline says about a tool call (CLD-3167): a label for the tool and what the call works on,
 * e.g. "Create a request: C&W Construction" or "Searching records: Business Partner, C&W Construction".
 *
 * <p>Built-in tools have AD_Message labels in the chat; a runtime tool (a command, an MCP tool) has none, so the label
 * is the first phrase of its description, registered when the tool is offered. The detail comes from the call's
 * arguments: the table and the values the model looks for. It is shown to the person who asked, never logged.
 */
public final class ToolLabels {

    /** Argument keys whose values say what a call is about, in order. */
    private static final List<String> VALUE_KEYS = List.of("customer", "name", "documentNo", "order", "value",
            "searchText", "query", "contact", "product");
    private static final int MAX_DETAIL = 80;
    private static final Map<String, String> LABELS = new ConcurrentHashMap<>();

    private ToolLabels() {
    }

    /** Remembers the label of a runtime tool: the first phrase of its description. */
    public static void register(String toolName, String description) {
        String label = firstPhrase(description);
        if (toolName != null && label != null)
            LABELS.put(toolName, label);
    }

    /** The registered label, else the tool name in words ("request_create" becomes "Request create"). */
    public static String label(String toolName) {
        if (toolName == null || toolName.isBlank())
            return "";
        String label = LABELS.get(toolName);
        if (label != null)
            return label;
        String words = toolName.replaceAll("([a-z])([A-Z])", "$1 $2").replace('_', ' ').replace('.', ' ').trim()
                .toLowerCase();
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    /**
     * What the call works on: the table (named by {@code tableName}, e.g. its translated name) and the values looked
     * for, e.g. "Business Partner, C&W Construction"; empty when the arguments say nothing readable.
     */
    public static String detail(String arguments, UnaryOperator<String> tableName) {
        JSONObject args = parse(arguments);
        if (args == null)
            return "";
        List<String> parts = new ArrayList<>();
        String table = args.optString("tableName", "");
        if (!table.isBlank())
            parts.add(tableName == null ? table : tableName.apply(table));
        for (String key : VALUE_KEYS)
            addValue(parts, args.opt(key));
        JSONArray filters = args.optJSONArray("filters");
        if (filters != null)
            for (int i = 0; i < filters.length(); i++) {
                JSONObject filter = filters.optJSONObject(i);
                if (filter != null)
                    addValue(parts, filter.opt("value"));
            }
        String detail = String.join(", ", parts);
        return detail.length() <= MAX_DETAIL ? detail : detail.substring(0, MAX_DETAIL - 1) + "…";
    }

    /** "Label: detail", or the label alone. */
    public static String describe(String label, String detail) {
        String base = label == null ? "" : label.replaceAll("[.…\\s]+$", "");
        return detail == null || detail.isBlank() ? base : base + ": " + detail;
    }

    private static void addValue(List<String> parts, Object value) {
        if (value == null || value == JSONObject.NULL)
            return;
        if (value instanceof JSONObject object)
            value = object.optString("name", object.optString("value", ""));
        String text = String.valueOf(value).replaceAll("^%+|%+$", "").trim();
        if (!text.isEmpty() && !parts.contains(text))
            parts.add(text);
    }

    private static String firstPhrase(String description) {
        if (description == null || description.isBlank())
            return null;
        String text = description.strip();
        int end = text.length();
        for (String stop : new String[] { ". ", " (", "\n", ": ", "; " }) {
            int i = text.indexOf(stop);
            if (i > 0 && i < end)
                end = i;
        }
        text = text.substring(0, end).replaceAll("[.\\s]+$", "");
        return text.isEmpty() ? null : text;
    }

    private static JSONObject parse(String arguments) {
        if (arguments == null || arguments.isBlank())
            return null;
        try {
            return new JSONObject(arguments);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
