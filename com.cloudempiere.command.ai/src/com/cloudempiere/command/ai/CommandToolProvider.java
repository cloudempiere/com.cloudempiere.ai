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
import java.util.Properties;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.cloudempiere.ai.provider.langchain4j.tools.IAIToolProvider;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeTool;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.ICommand;
import com.cloudempiere.command.ICommandDispatcher;
import com.cloudempiere.command.ICommandRegistry;
import com.cloudempiere.command.Mode;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * Platform commands as AI tools (AI ADR-064 decisions 1 and 2, CLD-3167). Every command the caller's role may run
 * becomes a tool of the chat and the MCP endpoint that runs the command in {@link Mode#VALIDATE} only, through the
 * dispatcher, for the caller's context, the tool's channel and the provider's AI user. The model gets the plan or the
 * errors back; a person applies it.
 */
@Component(service = IAIToolProvider.class, immediate = true)
public class CommandToolProvider implements IAIToolProvider {

    private static final CLogger log = CLogger.getCLogger(CommandToolProvider.class);

    private ICommandRegistry registry;
    private ICommandDispatcher dispatcher;

    /** For OSGi */
    public CommandToolProvider() {
    }

    /** For tests */
    public CommandToolProvider(ICommandRegistry registry, ICommandDispatcher dispatcher) {
        this.registry = registry;
        this.dispatcher = dispatcher;
    }

    @Reference
    public void setRegistry(ICommandRegistry registry) {
        this.registry = registry;
    }

    @Reference
    public void setDispatcher(ICommandDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Override
    public String getName() {
        return "platform-commands";
    }

    @Override
    public boolean isAvailable(Properties ctx) {
        return registry != null && dispatcher != null && !registry.list().isEmpty();
    }

    @Override
    public List<Object> createTools(Properties ctx) {
        return List.of();
    }

    @Override
    public List<RuntimeTool> createRuntimeTools(Properties ctx, RuntimeToolContext call) {
        List<RuntimeTool> tools = new ArrayList<>();
        for (ICommand command : registry.list()) {
            try {
                if (mayRun(ctx, command))
                    tools.add(tool(command, ctx, call));
            } catch (RuntimeException e) {
                // one command that cannot be described must not take the other tools down
                log.log(Level.WARNING, "Command " + command.name() + " not offered as a tool: " + e, e);
            }
        }
        return tools;
    }

    /** Whether to list the command for the caller; a seam for tests, which have no database. */
    protected boolean mayRun(Properties ctx, ICommand command) {
        return RoleAccess.mayRun(ctx, command);
    }

    private RuntimeTool tool(ICommand command, Properties ctx, RuntimeToolContext call) {
        ToolSpecification spec = ToolSpecification.builder()
            .name(toolName(command.name()))
            .description(command.description() + "\n\n" + CommandResults.NOTHING_SAVED)
            .parameters(DraftSchemas.toParameters(command.draftSchema()))
            .build();
        String commandName = command.name();
        ToolExecutor executor = (request, memoryId) -> {
            String draft = request.arguments() == null || request.arguments().isBlank() ? "{}" : request.arguments();
            // always VALIDATE: a person applies (ADR-064 decision 2); the dispatcher refuses APPLY by an AI actor too
            // on a LangChain4j thread: core code the command calls reads Env.getCtx(), so it is the caller's here
            CommandResult result = CallerContext.call(ctx, () -> dispatcher.dispatch(commandName, Mode.VALIDATE,
                    call.channel(), draft, ctx, call.aiUserId()));
            return CommandResults.toToolResult(result);
        };
        // hints from what the command writes (ADR-064 decision 1); the tool itself only validates
        RuntimeTool.Hints hints = command.tables().isEmpty() ? RuntimeTool.Hints.READ_ONLY : RuntimeTool.Hints.WRITE;
        return new RuntimeTool(spec, executor, hints);
    }

    /** A tool name for a command name: models accept letters, digits, {@code _} and {@code -} only. */
    static String toolName(String commandName) {
        return commandName.replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
