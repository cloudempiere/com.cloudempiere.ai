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

import java.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.mcp.McpProtocol;
import com.cloudempiere.ai.mcp.McpToolCatalog;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolFile;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolResultFiles;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

/**
 * CLD-2549: tools return files; MCP embeds them as resources up to AI_MCP_MAX_EMBEDDED_KB.
 */
@UnitTest
public class McpFileResultTest {

    public static class FileTools {
        @Tool("Make a file of the given size in bytes")
        public String makeFile(@P("size") int size) {
            byte[] content = new byte[size];
            for (int i = 0; i < size; i++) {
                content[i] = (byte) (i % 251);
            }
            ToolResultFiles.add(new ToolFile("Invoice 1 ü.pdf", "application/pdf", content));
            return "made";
        }

        @Tool("Adds a file then fails")
        public String failAfterFile() {
            ToolResultFiles.add(new ToolFile("leak.txt", "text/plain", new byte[] {1}));
            throw new IllegalStateException("boom");
        }

        @Tool("Plain")
        public String plain() {
            return "plain";
        }
    }

    private final McpProtocol protocol = new McpProtocol("14.0.0.test", null);
    private final McpToolCatalog catalog = McpToolCatalog.of(new FileTools());

    @AfterEach
    public void tearDown() {
        ToolResultFiles.clear();
    }

    private JSONObject call(String tool, JSONObject args, int maxKb) {
        JSONObject message = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
            .put("params", new JSONObject().put("name", tool).put("arguments", args));
        return protocol.handle(message, catalog, null, maxKb).getJSONObject("result");
    }

    @Test
    public void smallFileIsEmbedded() {
        JSONObject result = call("makeFile", new JSONObject().put("arg0", 1000), 2);
        JSONArray content = result.getJSONArray("content");
        assertThat(content.length()).isEqualTo(2);
        assertThat(content.getJSONObject(0).getString("type")).isEqualTo("text");
        JSONObject item = content.getJSONObject(1);
        assertThat(item.getString("type")).isEqualTo("resource");
        JSONObject resource = item.getJSONObject("resource");
        assertThat(resource.getString("mimeType")).isEqualTo("application/pdf");
        assertThat(resource.getString("uri")).startsWith("cloudempiere-file:///").endsWith("/Invoice%201%20%C3%BC.pdf");
        byte[] expected = new byte[1000];
        for (int i = 0; i < 1000; i++) {
            expected[i] = (byte) (i % 251);
        }
        assertThat(Base64.getDecoder().decode(resource.getString("blob"))).isEqualTo(expected);
    }

    @Test
    public void largeFileIsReportedNotEmbedded() {
        JSONObject result = call("makeFile", new JSONObject().put("arg0", 3 * 1024), 2);
        JSONArray content = result.getJSONArray("content");
        assertThat(content.length()).isEqualTo(2);
        JSONObject item = content.getJSONObject(1);
        assertThat(item.getString("type")).isEqualTo("text");
        assertThat(item.getString("text")).isEqualTo(
            "File Invoice 1 ü.pdf (3 KB) is larger than AI_MCP_MAX_EMBEDDED_KB=2 and was not embedded.");
    }

    @Test
    public void filesFromFailedCallDoNotLeak() {
        JSONObject failed = call("failAfterFile", new JSONObject(), 2048);
        assertThat(failed.getBoolean("isError")).isTrue();
        // the failed call's own file is reported with it; it must not reach the next call
        assertThat(failed.getJSONArray("content").length()).isEqualTo(2);

        JSONObject next = call("plain", new JSONObject(), 2048);
        assertThat(next.getJSONArray("content").length()).isEqualTo(1);
        assertThat(ToolResultFiles.drain()).isEmpty();
    }

    @Test
    public void drainReturnsACopyAndCloses() {
        ToolResultFiles.begin();
        ToolResultFiles.add(new ToolFile("a.txt", "text/plain", new byte[] {1}));
        assertThat(ToolResultFiles.drain()).hasSize(1);
        assertThat(ToolResultFiles.drain()).isEmpty();
    }

    @Test
    public void addWithoutBeginKeepsNothing() {
        ToolResultFiles.add(new ToolFile("a.txt", "text/plain", new byte[] {1}));
        assertThat(ToolResultFiles.drain()).isEmpty();
    }

    @Test
    public void addAfterDrainKeepsNothing() {
        ToolResultFiles.begin();
        ToolResultFiles.drain();
        ToolResultFiles.add(new ToolFile("a.txt", "text/plain", new byte[] {1}));
        ToolResultFiles.begin();
        assertThat(ToolResultFiles.drain()).isEmpty();
    }

    @Test
    public void staleFileNeverReachesTheCall() {
        ToolResultFiles.begin();
        ToolResultFiles.add(new ToolFile("stale.txt", "text/plain", new byte[] {1}));
        JSONObject result = call("plain", new JSONObject(), 2048);
        assertThat(result.getJSONArray("content").length()).isEqualTo(1);
        assertThat(ToolResultFiles.drain()).isEmpty();
    }
}
