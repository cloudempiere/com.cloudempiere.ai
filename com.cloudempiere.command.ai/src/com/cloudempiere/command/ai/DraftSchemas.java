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
package com.cloudempiere.command.ai;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;

/**
 * A command's draft schema (JSON Schema, workspace ADR-136 decision 2) as the parameters of a LangChain4j tool. It
 * reads the parts a tool schema has: {@code type} object, string, integer, number, boolean and array, {@code enum},
 * {@code properties}, {@code required}, {@code items} and {@code description}. Anything else (a reference, a
 * combination) becomes a string whose description says what is expected; the command's own validation still checks
 * the draft, so a looser tool schema never lets a wrong draft through.
 */
public final class DraftSchemas {

    private DraftSchemas() {
    }

    /**
     * @param draftSchema the command's JSON Schema; null, blank or invalid gives an object with no properties
     * @return the tool parameters
     */
    public static JsonObjectSchema toParameters(String draftSchema) {
        JSONObject schema;
        try {
            schema = draftSchema == null || draftSchema.isBlank() ? new JSONObject() : new JSONObject(draftSchema);
        } catch (JSONException e) {
            schema = new JSONObject();
        }
        return object(schema);
    }

    private static JsonObjectSchema object(JSONObject schema) {
        JsonObjectSchema.Builder builder = JsonObjectSchema.builder();
        String description = schema.optString("description", null);
        if (description != null)
            builder.description(description);
        JSONObject properties = schema.optJSONObject("properties");
        if (properties != null) {
            List<String> names = new ArrayList<>(properties.keySet());
            names.sort(null); // org.json has no key order: sort for a stable tool schema
            for (String name : names) {
                JSONObject property = properties.optJSONObject(name);
                builder.addProperty(name, element(property != null ? property : new JSONObject()));
            }
        }
        JSONArray required = schema.optJSONArray("required");
        if (required != null) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < required.length(); i++)
                names.add(required.optString(i));
            builder.required(names);
        }
        return builder.build();
    }

    private static JsonSchemaElement element(JSONObject schema) {
        String description = schema.optString("description", null);
        JSONArray values = schema.optJSONArray("enum");
        if (values != null) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < values.length(); i++)
                names.add(String.valueOf(values.get(i)));
            return JsonEnumSchema.builder().enumValues(names).description(description).build();
        }
        String type = schema.optString("type", "");
        switch (type) {
        case "object":
            return object(schema);
        case "string":
            return JsonStringSchema.builder().description(description).build();
        case "integer":
            return JsonIntegerSchema.builder().description(description).build();
        case "number":
            return JsonNumberSchema.builder().description(description).build();
        case "boolean":
            return JsonBooleanSchema.builder().description(description).build();
        case "array":
            JSONObject items = schema.optJSONObject("items");
            return JsonArraySchema.builder().description(description)
                .items(element(items != null ? items : new JSONObject().put("type", "string"))).build();
        default:
            String expected = "JSON value as this schema describes: " + schema;
            return JsonStringSchema.builder()
                .description(description != null ? description + " (" + expected + ")" : expected).build();
        }
    }
}
