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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.mcp.McpToolCatalog;
import com.cloudempiere.ai.provider.dto.AIStreamCallback;
import com.cloudempiere.ai.mcp.McpToolCatalog.McpToolException;
import com.cloudempiere.ai.provider.langchain4j.AIService;
import com.cloudempiere.ai.provider.langchain4j.tools.AIToolProviders;
import com.cloudempiere.ai.provider.langchain4j.tools.IAIToolProvider;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeTool;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * CLD-3167, AI ADR-064 decision 1: tools built at run time reach the chat and MCP through the tool-provider SPI,
 * next to {@code @Tool} objects, with their hints.
 */
@UnitTest
public class RuntimeToolsTest {

    private static final RuntimeToolContext CHAT = new RuntimeToolContext(RuntimeToolContext.CHAT, 1000000, 1000001);

    public static class ObjectTools {
        @Tool("Taken by a tool object")
        public String taken() {
            return "object";
        }
    }

    private static RuntimeTool tool(String name, RuntimeTool.Hints hints, ToolExecutor executor) {
        ToolSpecification spec = ToolSpecification.builder()
            .name(name)
            .description("Runtime tool " + name)
            .parameters(JsonObjectSchema.builder().addStringProperty("value").required("value").build())
            .build();
        return new RuntimeTool(spec, executor, hints);
    }

    private static RuntimeTool echo(String name, RuntimeTool.Hints hints) {
        return tool(name, hints, (request, memoryId) -> name + ":" + request.arguments());
    }

    private static IAIToolProvider provider(String name, List<RuntimeTool> runtime) {
        return new IAIToolProvider() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public boolean isAvailable(Properties ctx) {
                return true;
            }

            @Override
            public List<Object> createTools(Properties ctx) {
                return List.of();
            }

            @Override
            public List<RuntimeTool> createRuntimeTools(Properties ctx, RuntimeToolContext call) {
                return runtime;
            }
        };
    }

    private static JSONObject mcpTool(McpToolCatalog catalog, String name) {
        JSONArray tools = catalog.toMcpTools();
        for (int i = 0; i < tools.length(); i++) {
            if (name.equals(tools.getJSONObject(i).getString("name")))
                return tools.getJSONObject(i);
        }
        throw new AssertionError("No MCP tool " + name);
    }

    @Test
    void aProviderWithoutRuntimeToolsContributesNone() {
        IAIToolProvider legacy = new IAIToolProvider() {
            @Override
            public String getName() {
                return "legacy";
            }

            @Override
            public boolean isAvailable(Properties ctx) {
                return true;
            }

            @Override
            public List<Object> createTools(Properties ctx) {
                return List.of(new ObjectTools());
            }
        };

        assertThat(AIToolProviders.collectRuntime(new Properties(), CHAT, List.of(legacy))).isEmpty();
    }

    @Test
    void collectsRuntimeToolsInProviderOrderAndSkipsNulls() {
        List<RuntimeTool> b = new java.util.ArrayList<>();
        b.add(echo("b_tool", RuntimeTool.Hints.READ_ONLY));
        b.add(null);
        List<RuntimeTool> collected = AIToolProviders.collectRuntime(new Properties(), CHAT,
                List.of(provider("b", b), provider("a", List.of(echo("a_tool", RuntimeTool.Hints.WRITE)))));

        assertThat(collected).extracting(RuntimeTool::name).containsExactly("a_tool", "b_tool");
    }

    @Test
    void aProviderThatThrowsIsSkipped() {
        IAIToolProvider broken = provider("broken", null);
        IAIToolProvider throwing = new IAIToolProvider() {
            @Override
            public String getName() {
                return "throwing";
            }

            @Override
            public boolean isAvailable(Properties ctx) {
                return true;
            }

            @Override
            public List<Object> createTools(Properties ctx) {
                return List.of();
            }

            @Override
            public List<RuntimeTool> createRuntimeTools(Properties ctx, RuntimeToolContext call) {
                throw new IllegalStateException("registry down");
            }
        };

        assertThat(AIToolProviders.collectRuntime(new Properties(), CHAT,
                List.of(broken, throwing, provider("ok", List.of(echo("ok_tool", null))))))
            .extracting(RuntimeTool::name).containsExactly("ok_tool");
    }

    @Test
    void theChatDropsARuntimeToolWhoseNameIsTaken() {
        Map<ToolSpecification, ToolExecutor> tools = AIService.runtimeTools(new Object[] { new ObjectTools() },
                List.of(echo("taken", null), echo("fresh", null), echo("fresh", null)));

        assertThat(tools.keySet()).extracting(ToolSpecification::name).containsExactly("fresh");
    }

    @Test
    void theStreamingChatSeesEachRuntimeToolCall() {
        List<String> events = new java.util.ArrayList<>();
        AIStreamCallback callback = AIStreamCallback.builder()
            .onToolStart((name, args) -> events.add("start " + name + " " + args))
            .onToolComplete((name, result) -> events.add("complete " + name + " " + result))
            .onToolError((name, error) -> events.add("error " + name + " " + error))
            .build();
        Map<ToolSpecification, ToolExecutor> tools = AIService.runtimeTools(new Object[0],
                List.of(echo("plan_change", null)), callback);

        String result = tools.values().iterator().next()
            .execute(ToolExecutionRequest.builder().name("plan_change").arguments("{\"value\":\"x\"}").build(), null);

        assertThat(result).isEqualTo("plan_change:{\"value\":\"x\"}");
        assertThat(events).containsExactly("start plan_change {\"value\":\"x\"}",
                "complete plan_change plan_change:{\"value\":\"x\"}");
    }

    @Test
    void aFailingRuntimeToolIsReportedAndStillFails() {
        List<String> events = new java.util.ArrayList<>();
        AIStreamCallback callback = AIStreamCallback.builder()
            .onToolError((name, error) -> events.add("error " + name + " " + error))
            .build();
        RuntimeTool failing = tool("fails", null, (request, memoryId) -> {
            throw new IllegalStateException("boom");
        });
        ToolExecutor executor = AIService.runtimeTools(new Object[0], List.of(failing), callback).values().iterator()
            .next();

        assertThatThrownBy(() -> executor.execute(ToolExecutionRequest.builder().name("fails").arguments("{}").build(),
                null)).isInstanceOf(IllegalStateException.class);
        assertThat(events).containsExactly("error fails boom");
    }

    @Test
    void aFailingCallbackDoesNotChangeTheToolsResult() {
        AIStreamCallback callback = AIStreamCallback.builder()
            .onToolComplete((name, result) -> {
                throw new IllegalStateException("the UI is gone");
            })
            .build();
        ToolExecutor executor = AIService.runtimeTools(new Object[0], List.of(echo("plan_change", null)), callback)
            .values().iterator().next();

        assertThat(executor.execute(ToolExecutionRequest.builder().name("plan_change").arguments("{}").build(), null))
            .isEqualTo("plan_change:{}");
    }

    @Test
    void mcpListsRuntimeToolsWithTheirHints() {
        McpToolCatalog catalog = McpToolCatalog.of(
                List.of(echo("plan_change", RuntimeTool.Hints.READ_ONLY), echo("taken", null)), new ObjectTools());

        assertThat(catalog.names()).containsExactly("taken", "plan_change");
        JSONObject plan = mcpTool(catalog, "plan_change");
        assertThat(plan.getJSONObject("annotations").getBoolean("readOnlyHint")).isTrue();
        assertThat(plan.getJSONObject("inputSchema").getJSONObject("properties").has("value")).isTrue();
        assertThat(mcpTool(catalog, "taken").getString("description")).isEqualTo("Taken by a tool object");
    }

    @Test
    void aRuntimeToolWithoutHintsShowsMcpsWriteDefaults() {
        JSONObject annotations = mcpTool(McpToolCatalog.of(List.of(echo("write", null))), "write")
            .getJSONObject("annotations");

        assertThat(annotations.getBoolean("readOnlyHint")).isFalse();
        assertThat(annotations.getBoolean("destructiveHint")).isTrue();
    }

    @Test
    void mcpCallsARuntimeTool() throws Exception {
        McpToolCatalog catalog = McpToolCatalog.of(List.of(echo("plan_change", RuntimeTool.Hints.READ_ONLY)));

        assertThat(catalog.call("plan_change", new JSONObject().put("value", "x")))
            .isEqualTo("plan_change:{\"value\":\"x\"}");
    }

    @Test
    void aFailingRuntimeToolIsAnMcpError() {
        McpToolCatalog catalog = McpToolCatalog.of(List.of(tool("fails", null, (request, memoryId) -> {
            throw new IllegalStateException("command refused");
        })));

        assertThatThrownBy(() -> catalog.call("fails", new JSONObject()))
            .isInstanceOf(McpToolException.class).hasMessage("command refused");
    }

    @Test
    void aRuntimeToolNeedsSpecificationAndExecutor() {
        assertThatThrownBy(() -> new RuntimeTool(null, (request, memoryId) -> "", null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theProviderGetsTheChannelAndTheAiUser() {
        List<RuntimeToolContext> seen = new java.util.ArrayList<>();
        IAIToolProvider recording = new IAIToolProvider() {
            @Override
            public String getName() {
                return "recording";
            }

            @Override
            public boolean isAvailable(Properties ctx) {
                return true;
            }

            @Override
            public List<Object> createTools(Properties ctx) {
                return List.of();
            }

            @Override
            public List<RuntimeTool> createRuntimeTools(Properties ctx, RuntimeToolContext call) {
                seen.add(call);
                return List.of();
            }
        };

        AIToolProviders.collectRuntime(new Properties(), CHAT, List.of(recording));

        assertThat(seen).containsExactly(CHAT);
    }
}
