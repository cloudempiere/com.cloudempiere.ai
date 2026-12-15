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

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.UserError;

/**
 * A command's result as the text a tool returns to the model: the status, the plan or the errors with their field
 * paths and candidates, and that nothing was saved, so the model neither claims a change nor retries an Apply.
 */
public final class CommandResults {

    /** Told to the model with every result: the tool validates only. */
    static final String NOTHING_SAVED = "Dry run (VALIDATE): nothing was saved. Show the plan to the user; "
            + "the user applies it with the Apply button. You cannot apply it yourself.";

    private CommandResults() {
    }

    public static String toToolResult(CommandResult result) {
        JSONObject json = new JSONObject();
        json.put("status", result.status().name());
        if (result.value() != null)
            json.put("plan", parsedOrText(result.value()));
        if (!result.userErrors().isEmpty()) {
            JSONArray errors = new JSONArray();
            for (UserError error : result.userErrors()) {
                JSONObject e = new JSONObject().put("code", error.code()).put("message", error.message());
                if (!error.field().isEmpty())
                    e.put("field", String.join(".", error.field()));
                if (!error.candidates().isEmpty())
                    e.put("candidates", new JSONArray(error.candidates()));
                errors.put(e);
            }
            json.put("userErrors", errors);
        }
        json.put("note", NOTHING_SAVED);
        return json.toString();
    }

    private static Object parsedOrText(String value) {
        try {
            String trimmed = value.trim();
            if (trimmed.startsWith("{"))
                return new JSONObject(trimmed);
            if (trimmed.startsWith("["))
                return new JSONArray(trimmed);
        } catch (JSONException e) {
            // not JSON: return it as text
        }
        return value;
    }
}
