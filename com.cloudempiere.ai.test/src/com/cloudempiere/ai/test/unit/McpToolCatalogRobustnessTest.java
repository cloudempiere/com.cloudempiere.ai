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

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.mcp.McpProtocol;
import com.cloudempiere.ai.mcp.McpToolCatalog;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.Tool;

/**
 * CLD-2549: one tool method LangChain4j cannot describe must not break the MCP endpoint.
 */
@UnitTest
public class McpToolCatalogRobustnessTest {

    /** An empty enum parameter: LangChain4j cannot describe it (IllegalArgumentException). */
    public enum NoValues {
    }

    public static class MixedTools {
        @Tool("Cannot be described")
        public String bad(NoValues value) {
            return "bad";
        }

        @Tool("Works")
        public String good() {
            return "good";
        }
    }

    public static class OtherTools {
        @Tool("Works too")
        public String other() {
            return "other";
        }
    }

    @Test
    void undescribableMethodIsSkippedOthersListed() throws Exception {
        McpToolCatalog catalog = McpToolCatalog.of(new MixedTools(), new OtherTools());

        assertThat(catalog.names()).containsExactly("good", "other");
        assertThat(catalog.call("good", null)).isEqualTo("good");
    }

    @Test
    void toolsListAndInitializeStillAnswer() {
        McpToolCatalog catalog = McpToolCatalog.of(new MixedTools());
        McpProtocol protocol = new McpProtocol("14.0.0.test", null);

        JSONObject list = protocol.handle(new JSONObject().put("jsonrpc", "2.0").put("id", 1)
            .put("method", "tools/list"), catalog, null, 2048);
        JSONArray tools = list.getJSONObject("result").getJSONArray("tools");
        assertThat(tools.length()).isEqualTo(1);
        assertThat(tools.getJSONObject(0).getString("name")).isEqualTo("good");

        JSONObject init = protocol.handle(new JSONObject().put("jsonrpc", "2.0").put("id", 2)
            .put("method", "initialize").put("params", new JSONObject().put("protocolVersion", "2025-06-18")),
            catalog, null, 2048);
        assertThat(init.has("result")).isTrue();
    }
}
