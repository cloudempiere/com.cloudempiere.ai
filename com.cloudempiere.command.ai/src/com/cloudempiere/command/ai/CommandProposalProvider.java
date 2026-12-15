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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.cloudempiere.ai.provider.langchain4j.tools.IToolProposalProvider;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.ICommand;
import com.cloudempiere.command.ICommandDispatcher;
import com.cloudempiere.command.ICommandRegistry;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;

/**
 * The Apply button of a command tool (AI ADR-064 decision 2, CLD-3167). A command tool validates only; when the
 * validation succeeded, this turns the call into a proposal whose {@link ToolProposal#apply} dispatches the same draft
 * in {@link Mode#APPLY} on the chat channel for the person who clicks, with no AI actor (ADR-136 *Amendment
 * 2026-12-14*: the dispatcher refuses APPLY by an AI actor) and the chat's AI user as the one that prepared it (ADR-136
 * *Amendment 2026-12-15: prepared by*). The dispatcher checks the person's role again then, so a
 * button shown earlier gives no right the person does not have.
 */
@Component(service = IToolProposalProvider.class, immediate = true)
public class CommandProposalProvider implements IToolProposalProvider {

    /** A person applies: no AI actor */
    static final int NO_ACTOR = 0;

    private ICommandRegistry registry;
    private ICommandDispatcher dispatcher;

    /** For OSGi */
    public CommandProposalProvider() {
    }

    /** For tests */
    public CommandProposalProvider(ICommandRegistry registry, ICommandDispatcher dispatcher) {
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
    public Optional<ToolProposal> propose(Properties ctx, RuntimeToolContext call, String toolName, String arguments,
            String result) {
        if (registry == null || dispatcher == null || toolName == null || result == null)
            return Optional.empty();
        Optional<ICommand> command = registry.list().stream()
            .filter(c -> CommandToolProvider.toolName(c.name()).equals(toolName))
            .findFirst();
        // a read-only command has nothing to apply
        if (command.isEmpty() || command.get().tables().isEmpty())
            return Optional.empty();
        JSONObject plan = validPlan(result);
        if (plan == null)
            return Optional.empty();
        String draft = arguments == null || arguments.isBlank() ? "{}" : arguments;
        int preparedBy = call == null ? 0 : call.aiUserId();
        return Optional.of(new CommandProposal(command.get(), draft, plan, preparedBy));
    }

    /** The plan of a successful validation; null for errors, a refusal or a result that is not a command's. */
    static JSONObject validPlan(String toolResult) {
        try {
            JSONObject json = new JSONObject(toolResult);
            if (!CommandResult.Status.OK.name().equals(json.optString("status")))
                return null;
            return json.optJSONObject("plan");
        } catch (JSONException e) {
            return null;
        }
    }

    /** A validated command draft, applied on the person's click. */
    final class CommandProposal implements ToolProposal {

        private final ICommand command;
        private final String draft;
        private final JSONObject plan;
        private final int preparedBy;

        CommandProposal(ICommand command, String draft, JSONObject plan, int preparedBy) {
            this.command = command;
            this.draft = draft;
            this.plan = plan;
            this.preparedBy = preparedBy;
        }

        String draft() {
            return draft;
        }

        @Override
        public String title() {
            return command.description().lines().findFirst().orElse(command.name());
        }

        @Override
        public List<String> lines() {
            return planLines(plan);
        }

        @Override
        public String action() {
            // what a command does is not declared; a write of one record is SAVE to ExecutionGuard
            return "SAVE";
        }

        @Override
        public List<String> tables() {
            return command.tables();
        }

        @Override
        public BigDecimal amount() {
            return planAmount(plan);
        }

        @Override
        public Outcome apply(Properties ctx) {
            CommandResult result = CallerContext.call(ctx, () -> dispatcher.dispatch(command.name(), Mode.APPLY,
                    CommandContext.CHANNEL_CHAT, draft, ctx, NO_ACTOR, preparedBy));
            return outcome(command, result);
        }
    }

    /** What applying did; the chat words it in the person's language, a refusal keeps the dispatcher's text. */
    static ToolProposal.Outcome outcome(ICommand command, CommandResult result) {
        if (!result.isOk()) {
            List<String> messages = new ArrayList<>();
            for (UserError error : result.userErrors())
                messages.add(error.message());
            return new ToolProposal.Outcome(false, messages.isEmpty() ? null : String.join(" ", messages), null, 0,
                    null);
        }
        JSONObject done = parse(result.value());
        int id = done == null ? 0 : done.optInt("id", 0);
        String documentNo = done == null ? null : done.optString("documentNo", null);
        String table = command.tables().size() == 1 ? command.tables().get(0) : null;
        return new ToolProposal.Outcome(true, null, table, id, documentNo);
    }

    /**
     * The {@code amount} of a plan for {@code ExecutionGuard}, by its size: a credit note of 12 000 needs the same care
     * as an invoice. Null when the plan has none.
     */
    static BigDecimal planAmount(JSONObject plan) {
        BigDecimal amount = plan.optBigDecimal("amount", null);
        return amount == null ? null : amount.abs();
    }

    /**
     * The plan as "Label: value" lines; a matched record shows its name, else its search key. Lists and internal ids
     * ({@code lines}, {@code messageId}) are for the model, which words them in its answer, and are left out.
     */
    static List<String> planLines(JSONObject plan) {
        List<String> lines = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        plan.keys().forEachRemaining(keys::add);
        // JSON keys have no order: the summary first, then by name, so a plan always reads the same
        keys.sort((a, b) -> a.equals("summary") ? -1 : b.equals("summary") ? 1 : a.compareTo(b));
        for (String key : keys) {
            Object value = plan.opt(key);
            if (value instanceof JSONArray || key.endsWith("Id"))
                continue;
            String text;
            if (value instanceof JSONObject match)
                text = match.optString("name", match.optString("value", String.valueOf(match.opt("id"))));
            else
                text = value == null || JSONObject.NULL.equals(value) ? "" : String.valueOf(value);
            if (!text.isBlank())
                lines.add(label(key) + ": " + text);
        }
        return lines;
    }

    /** {@code requestType} becomes {@code Request type}. */
    static String label(String key) {
        String words = key.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase();
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private static JSONObject parse(String value) {
        if (value == null)
            return null;
        try {
            return new JSONObject(value);
        } catch (JSONException e) {
            return null;
        }
    }
}
