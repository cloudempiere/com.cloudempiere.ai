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
package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Properties;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.mcp.McpToolCatalog;
import com.cloudempiere.ai.provider.langchain4j.ERPTools;
import com.cloudempiere.ai.provider.langchain4j.tools.RagTools;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolHints;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.Tool;

/**
 * CLD-2549: MCP tools/list carries tool annotations from {@link ToolHints}.
 */
@UnitTest
public class McpToolCatalogHintsTest {

    public static class WriteTools {
        @Tool("Save a note")
        @ToolHints(readOnly = false, idempotent = true)
        public String saveNote() {
            return "saved";
        }

        @Tool("Delete a note")
        @ToolHints(readOnly = false, destructive = true)
        public String deleteNote() {
            return "deleted";
        }

        @Tool("Read a note")
        @ToolHints
        public String readNote() {
            return "note";
        }

        @Tool("No hints")
        public String unannotated() {
            return "?";
        }

        @Tool("Fetch a web page")
        @ToolHints(openWorld = true)
        public String fetchPage() {
            return "page";
        }
    }

    public static class ErpLike {
        @Tool("Same name as the provider tool")
        public String clash() {
            return "erp";
        }
    }

    public static class ProviderLike {
        @Tool("Same name as the ERP tool")
        public String clash() {
            return "provider";
        }
    }

    private static JSONObject tool(McpToolCatalog catalog, String name) {
        JSONArray tools = catalog.toMcpTools();
        for (int i = 0; i < tools.length(); i++) {
            if (name.equals(tools.getJSONObject(i).getString("name"))) {
                return tools.getJSONObject(i);
            }
        }
        throw new AssertionError("no tool " + name);
    }

    @Test
    void writeToolHasHints() {
        McpToolCatalog catalog = McpToolCatalog.of(new WriteTools());
        JSONObject a = tool(catalog, "saveNote").getJSONObject("annotations");
        assertThat(a.getBoolean("readOnlyHint")).isFalse();
        assertThat(a.getBoolean("idempotentHint")).isTrue();
        // destructive defaults to true for a write tool
        assertThat(a.getBoolean("destructiveHint")).isTrue();
        assertThat(a.getBoolean("openWorldHint")).isFalse();
        JSONObject d = tool(catalog, "deleteNote").getJSONObject("annotations");
        assertThat(d.getBoolean("destructiveHint")).isTrue();
        assertThat(d.getBoolean("readOnlyHint")).isFalse();
    }

    @Test
    void annotationDefaultIsReadOnly() {
        JSONObject a = tool(McpToolCatalog.of(new WriteTools()), "readNote").getJSONObject("annotations");
        assertThat(a.getBoolean("readOnlyHint")).isTrue();
        assertThat(a.getBoolean("openWorldHint")).isFalse();
        // destructive and idempotent are meaningful only for write tools
        assertThat(a.has("destructiveHint")).isFalse();
        assertThat(a.has("idempotentHint")).isFalse();
    }

    @Test
    void noToolHintsMeansNoAnnotations() {
        // MCP's own defaults apply: the tool may write and may destroy
        assertThat(tool(McpToolCatalog.of(new WriteTools()), "unannotated").has("annotations")).isFalse();
    }

    @Test
    void openWorldIsPassedThrough() {
        JSONObject a = tool(McpToolCatalog.of(new WriteTools()), "fetchPage").getJSONObject("annotations");
        assertThat(a.getBoolean("openWorldHint")).isTrue();
    }

    @Test
    void erpToolsListAsReadOnly() {
        JSONArray tools = McpToolCatalog.of(new ERPTools(null, new Properties())).toMcpTools();
        assertThat(tools.length()).isGreaterThan(0);
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.getJSONObject(i);
            assertThat(t.has("annotations")).as(t.getString("name")).isTrue();
            assertThat(t.getJSONObject("annotations").getBoolean("readOnlyHint")).as(t.getString("name")).isTrue();
        }
    }

    @Test
    void everyErpAndRagToolIsMarkedReadOnly() {
        for (Class<?> type : new Class<?>[] {ERPTools.class, RagTools.class}) {
            for (Method method : type.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(Tool.class)) {
                    continue;
                }
                ToolHints hints = method.getAnnotation(ToolHints.class);
                assertThat(hints).as(type.getSimpleName() + "." + method.getName()).isNotNull();
                assertThat(hints.readOnly()).as(type.getSimpleName() + "." + method.getName()).isTrue();
            }
        }
    }

    @Test
    void erpToolsWinsNameClash() throws Exception {
        McpToolCatalog catalog = McpToolCatalog.of(new ErpLike(), new ProviderLike());
        assertThat(catalog.names()).containsExactly("clash");
        assertThat(catalog.call("clash", null)).isEqualTo("erp");
    }
}
