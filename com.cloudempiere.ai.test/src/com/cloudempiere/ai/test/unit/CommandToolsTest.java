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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import org.adempiere.util.ServerContextPropertiesWrapper;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeTool;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.ICommand;
import com.cloudempiere.command.ICommandDispatcher;
import com.cloudempiere.command.ICommandRegistry;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;
import com.cloudempiere.command.ai.ChatChannelAccess;
import com.cloudempiere.command.ai.CommandResults;
import com.cloudempiere.command.ai.CommandToolProvider;
import com.cloudempiere.command.ai.DraftSchemas;
import com.cloudempiere.command.ai.McpChannelAccess;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;

/**
 * The bridge from platform commands to AI tools (com.cloudempiere.command.ai, AI ADR-064, CLD-3167), without a
 * database: the registry, the dispatcher, the role check and the AI access check are replaced.
 */
@UnitTest
public class CommandToolsTest {

    private static final RuntimeToolContext CHAT = new RuntimeToolContext(RuntimeToolContext.CHAT, 1000000, 1000001);
    private static final RuntimeToolContext MCP = new RuntimeToolContext(RuntimeToolContext.MCP, 1000000, 0);

    private static final String SCHEMA = """
            {"type":"object","description":"A new column",
             "properties":{
               "table":{"type":"string","description":"Table name"},
               "length":{"type":"integer"},
               "reference":{"enum":["String","Integer","List"]},
               "values":{"type":"array","items":{"type":"string"}},
               "default":{"$ref":"#/defs/value"}},
             "required":["table","reference"]}
            """;

    record FakeCommand(String name, List<String> tables) implements ICommand {
        @Override
        public String description() {
            return "Does " + name;
        }

        @Override
        public String draftSchema() {
            return SCHEMA;
        }

        @Override
        public CommandResult execute(CommandContext run, String draft) {
            throw new AssertionError("the bridge never executes a command itself");
        }
    }

    record Dispatch(String command, Mode mode, String channel, String draft, Properties ctx, int actorId,
            int preparedById) {
        Dispatch(String command, Mode mode, String channel, String draft, Properties ctx, int actorId) {
            this(command, mode, channel, draft, ctx, actorId, 0);
        }
    }

    static class Registry implements ICommandRegistry {
        final List<ICommand> commands;

        Registry(ICommand... commands) {
            this.commands = List.of(commands);
        }

        @Override
        public List<ICommand> list() {
            return commands;
        }

        @Override
        public Optional<ICommand> find(String name) {
            return commands.stream().filter(c -> c.name().equals(name)).findFirst();
        }
    }

    static class Dispatcher implements ICommandDispatcher {
        final List<Dispatch> calls = new ArrayList<>();
        CommandResult result = CommandResult.ok("{\"sql\":\"ALTER TABLE ...\"}");

        @Override
        public CommandResult dispatch(String command, Mode mode, String channel, String draft, Properties ctx,
                int actorId) {
            return dispatch(command, mode, channel, draft, ctx, actorId, 0);
        }

        @Override
        public CommandResult dispatch(String command, Mode mode, String channel, String draft, Properties ctx,
                int actorId, int preparedById) {
            calls.add(new Dispatch(command, mode, channel, draft, ctx, actorId, preparedById));
            return result;
        }
    }

    /** The provider with the role check replaced: commands named in {@code denied} are refused. */
    static CommandToolProvider provider(ICommandRegistry registry, ICommandDispatcher dispatcher, String... denied) {
        return new CommandToolProvider(registry, dispatcher) {
            @Override
            protected boolean mayRun(Properties ctx, ICommand command) {
                return !List.of(denied).contains(command.name());
            }
        };
    }

    @Test
    void everyCommandTheRoleMayRunBecomesATool() {
        Registry registry = new Registry(new FakeCommand("ad.addColumn", List.of("AD_Column")),
                new FakeCommand("order.createSales", List.of("C_Order")), new FakeCommand("bp.find", List.of()));

        List<RuntimeTool> tools = provider(registry, new Dispatcher(), "order.createSales")
                .createRuntimeTools(new Properties(), CHAT);

        assertThat(tools).extracting(RuntimeTool::name).containsExactly("ad_addColumn", "bp_find");
    }

    @Test
    void hintsFollowTheTablesACommandWrites() {
        Registry registry = new Registry(new FakeCommand("ad.addColumn", List.of("AD_Column")),
                new FakeCommand("bp.find", List.of()));

        List<RuntimeTool> tools = provider(registry, new Dispatcher()).createRuntimeTools(new Properties(), CHAT);

        assertThat(tools.get(0).hints()).isEqualTo(RuntimeTool.Hints.WRITE);
        assertThat(tools.get(1).hints()).isEqualTo(RuntimeTool.Hints.READ_ONLY);
    }

    @Test
    void theToolOnlyValidatesForTheCallerTheChannelAndTheAiUser() {
        Dispatcher dispatcher = new Dispatcher();
        Properties ctx = new Properties();
        RuntimeTool tool = provider(new Registry(new FakeCommand("ad.addColumn", List.of("AD_Column"))), dispatcher)
            .createRuntimeTools(ctx, CHAT).get(0);

        String answer = tool.executor().execute(ToolExecutionRequest.builder().id("1").name("ad_addColumn")
            .arguments("{\"table\":\"C_Order\"}").build(), "memory");

        assertThat(dispatcher.calls).containsExactly(
                new Dispatch("ad.addColumn", Mode.VALIDATE, "chat", "{\"table\":\"C_Order\"}", ctx, 1000001));
        JSONObject json = new JSONObject(answer);
        assertThat(json.getString("status")).isEqualTo("OK");
        assertThat(json.getJSONObject("plan").getString("sql")).isEqualTo("ALTER TABLE ...");
        assertThat(json.getString("note")).contains("nothing was saved");
    }

    @Test
    void envGetCtxItselfIsAcceptedAsTheCallersContext() {
        // Env.getCtx() is this wrapper; made the thread's context, it read itself until the stack overflowed (CLD-3167)
        Dispatcher dispatcher = new Dispatcher();
        Properties ctx = new ServerContextPropertiesWrapper();
        RuntimeTool tool = provider(new Registry(new FakeCommand("request.create", List.of("R_Request"))), dispatcher)
            .createRuntimeTools(ctx, CHAT).get(0);

        String answer = tool.executor().execute(ToolExecutionRequest.builder().id("1").name("request_create")
            .arguments("{}").build(), "memory");

        assertThat(dispatcher.calls).hasSize(1);
        assertThat(new JSONObject(answer).getString("status")).isEqualTo("OK");
    }

    @Test
    void anEmptyCallSendsAnEmptyDraft() {
        Dispatcher dispatcher = new Dispatcher();
        RuntimeTool tool = provider(new Registry(new FakeCommand("bp.find", List.of())), dispatcher)
            .createRuntimeTools(new Properties(), MCP).get(0);

        tool.executor().execute(ToolExecutionRequest.builder().id("1").name("bp_find").build(), null);

        assertThat(dispatcher.calls.get(0).draft()).isEqualTo("{}");
        assertThat(dispatcher.calls.get(0).channel()).isEqualTo("mcp");
    }

    @Test
    void theToolDescriptionSaysThatItOnlyValidates() {
        RuntimeTool tool = provider(new Registry(new FakeCommand("ad.addColumn", List.of("AD_Column"))),
                new Dispatcher()).createRuntimeTools(new Properties(), CHAT).get(0);

        assertThat(tool.specification().description()).startsWith("Does ad.addColumn").contains("Apply button");
    }

    @Test
    void oneBrokenCommandDoesNotHideTheOthers() {
        ICommand throwing = new ICommand() {
            @Override
            public String name() {
                return "throwing";
            }

            @Override
            public String description() {
                throw new IllegalStateException("no description");
            }

            @Override
            public String draftSchema() {
                return "{}";
            }

            @Override
            public List<String> tables() {
                return List.of();
            }

            @Override
            public CommandResult execute(CommandContext run, String draft) {
                return null;
            }
        };

        List<RuntimeTool> tools = provider(new Registry(throwing, new FakeCommand("bp.find", List.of())),
                new Dispatcher()).createRuntimeTools(new Properties(), CHAT);

        assertThat(tools).extracting(RuntimeTool::name).containsExactly("bp_find");
    }

    @Test
    void errorsReachTheModelWithFieldAndCandidates() {
        CommandResult result = CommandResult.errors(List.of(new UserError(List.of("lines", "0", "product"),
                UserError.AMBIGUOUS, "Two products match", List.of(Map.of("id", 1, "name", "Oak")))));

        JSONObject json = new JSONObject(CommandResults.toToolResult(result));

        assertThat(json.getString("status")).isEqualTo("ERROR");
        JSONObject error = json.getJSONArray("userErrors").getJSONObject(0);
        assertThat(error.getString("field")).isEqualTo("lines.0.product");
        assertThat(error.getString("code")).isEqualTo(UserError.AMBIGUOUS);
        assertThat(error.getJSONArray("candidates").getJSONObject(0).getString("name")).isEqualTo("Oak");
        assertThat(json.has("plan")).isFalse();
    }

    @Test
    void aPlanThatIsNotJsonIsReturnedAsText() {
        JSONObject json = new JSONObject(CommandResults.toToolResult(CommandResult.ok("ALTER TABLE x")));

        assertThat(json.getString("plan")).isEqualTo("ALTER TABLE x");
    }

    @Test
    void theDraftSchemaBecomesTheToolParameters() {
        JsonObjectSchema parameters = DraftSchemas.toParameters(SCHEMA);

        assertThat(parameters.description()).isEqualTo("A new column");
        assertThat(parameters.required()).containsExactly("table", "reference");
        assertThat(parameters.properties().keySet()).containsExactly("default", "length", "reference", "table",
                "values");
        assertThat(parameters.properties().get("table")).isInstanceOf(JsonStringSchema.class);
        assertThat(parameters.properties().get("length")).isInstanceOf(JsonIntegerSchema.class);
        assertThat(((JsonEnumSchema) parameters.properties().get("reference")).enumValues())
            .containsExactly("String", "Integer", "List");
        assertThat(((JsonArraySchema) parameters.properties().get("values")).items())
            .isInstanceOf(JsonStringSchema.class);
        // a construct tool schemas lack becomes a string that names it; the command still validates the draft
        assertThat(((JsonStringSchema) parameters.properties().get("default")).description()).contains("$ref");
    }

    @Test
    void aMissingOrBrokenSchemaGivesAnObjectWithoutProperties() {
        assertThat(DraftSchemas.toParameters(null).properties()).isEmpty();
        assertThat(DraftSchemas.toParameters("not json").properties()).isEmpty();
    }

    static CommandContext run(Mode mode, String channel) {
        return new CommandContext(new Properties(), null, mode, channel, 100, 0);
    }

    @Test
    void theChatRuleNeedsAiAccess() {
        ChatChannelAccess allowed = new ChatChannelAccess() {
            @Override
            protected boolean hasAIAccess(Properties ctx) {
                return true;
            }
        };
        ChatChannelAccess blocked = new ChatChannelAccess() {
            @Override
            protected boolean hasAIAccess(Properties ctx) {
                return false;
            }
        };
        ICommand command = new FakeCommand("ad.addColumn", List.of("AD_Column"));

        assertThat(allowed.channel()).isEqualTo(CommandContext.CHANNEL_CHAT);
        // a person's Apply from the chat passes the rule; the dispatcher refuses the AI's own Apply before it
        assertThat(allowed.check(run(Mode.APPLY, "chat"), command)).isNull();
        assertThat(blocked.check(run(Mode.VALIDATE, "chat"), command).code()).isEqualTo(UserError.ACCESS_DENIED);
    }

    @Test
    void theMcpRuleNeverApplies() {
        McpChannelAccess allowed = new McpChannelAccess() {
            @Override
            protected boolean hasAIAccess(Properties ctx) {
                return true;
            }
        };
        ICommand command = new FakeCommand("ad.addColumn", List.of("AD_Column"));

        assertThat(allowed.channel()).isEqualTo(CommandContext.CHANNEL_MCP);
        assertThat(allowed.check(run(Mode.VALIDATE, "mcp"), command)).isNull();
        assertThat(allowed.check(run(Mode.APPLY, "mcp"), command).code()).isEqualTo(UserError.ACCESS_DENIED);
    }
}
