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
package com.cloudempiere.ai.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.adempiere.base.Service;
import org.compiere.model.MRequest;
import org.compiere.model.MRole;
import org.compiere.model.MRoleOrgAccess;
import org.compiere.model.MTable;
import org.compiere.model.MTableAccess;
import org.compiere.util.CacheMgt;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Msg;
import org.compiere.util.Trx;
import org.idempiere.test.AbstractTestCase;
import org.idempiere.test.DictionaryIDs;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.AIAccessDeniedException;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeTool;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.ai.test.categories.IntegrationTest;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.ICommand;
import com.cloudempiere.command.ICommandDispatcher;
import com.cloudempiere.command.ICommandRegistry;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;
import com.cloudempiere.command.ai.CommandProposalProvider;
import com.cloudempiere.command.ai.CommandToolProvider;

import dev.langchain4j.agent.tool.ToolExecutionRequest;

/**
 * {@code request.create} (com.cloudempiere.command.request) through the command registry, the dispatcher and the AI
 * bridge on the Garden World database (CLD-3167): the role check of the tool listing and the dispatcher (the two
 * checks the windows make, workspace ADR-136 *Amendment 2026-12-15: the access check*), the chat rule's AI access
 * (ADR-058), the lookups as the caller sees them, VALIDATE saving nothing and APPLY saving one request.
 *
 * <p>The dispatcher runs in transactions of its own: VALIDATE is rolled back; the one APPLY through it, the chat's Apply
 * button, is committed and its request deleted after the test. The other APPLY is run on the command with the test
 * transaction, which is rolled back after the test. The test roles are committed,
 * because roles are loaded without a transaction; they are deleted after the test.
 */
@IntegrationTest
@Isolated // commits roles, registers a command and changes the login role's AI access in memory
@DisplayName("request.create through the dispatcher and the AI bridge in the database")
class RequestCommandDbTest extends AbstractTestCase {

    private static final String REQUEST_TYPE = "Service Request";
    private static final int JOE_BLOCK = DictionaryIDs.C_BPartner.JOE_BLOCK.id;
    private static final RuntimeToolContext CHAT = new RuntimeToolContext(RuntimeToolContext.CHAT, 0, 0);

    private ICommandRegistry registry;
    private ICommandDispatcher dispatcher;
    private ICommand command;
    private MRole role;
    private Object originalLevel;
    private final List<Integer> testRoles = new ArrayList<>();
    private ServiceRegistration<ICommand> dictionaryCommand;

    @BeforeEach
    void findServices() {
        registry = Service.locator().locate(ICommandRegistry.class).getService();
        dispatcher = Service.locator().locate(ICommandDispatcher.class).getService();
        assertThat(registry).as("command registry service").isNotNull();
        assertThat(dispatcher).as("command dispatcher service").isNotNull();
        command = registry.find("request.create").orElse(null);
        assertThat(command).as("request.create is registered").isNotNull();
        role = MRole.getDefault(Env.getCtx(), false);
        originalLevel = role.get_Value(MAIProvider.COLUMNNAME_AIAccessLevel);
    }

    @AfterEach
    void cleanUp() {
        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, originalLevel);
        if (dictionaryCommand != null) {
            dictionaryCommand.unregister();
        }
        for (int id : testRoles) {
            DB.executeUpdateEx("DELETE FROM AD_Table_Access WHERE AD_Role_ID=?", new Object[] { id }, null);
            DB.executeUpdateEx("DELETE FROM AD_Role_OrgAccess WHERE AD_Role_ID=?", new Object[] { id }, null);
            DB.executeUpdateEx("DELETE FROM AD_Role WHERE AD_Role_ID=?", new Object[] { id }, null);
        }
        if (!testRoles.isEmpty()) {
            CacheMgt.get().reset(MRole.Table_Name);
        }
    }

    private static String draft(String customer) {
        JSONObject draft = new JSONObject().put("summary", "CLD-3167 test: delivered goods damaged")
            .put("requestType", REQUEST_TYPE);
        if (customer != null)
            draft.put("customer", customer);
        return draft.toString();
    }

    private static int requests() {
        return DB.getSQLValueEx(null, "SELECT COUNT(*) FROM R_Request WHERE Summary LIKE 'CLD-3167 test:%'");
    }

    @Test
    void aRoleThatMayWriteRequestsSeesTheTool() {
        List<RuntimeTool> tools = new CommandToolProvider(registry, dispatcher).createRuntimeTools(Env.getCtx(), CHAT);

        assertThat(tools).extracting(RuntimeTool::name).contains("request_create");
        assertThat(tools.stream().filter(t -> t.name().equals("request_create")).findFirst().orElseThrow().hints())
            .isEqualTo(RuntimeTool.Hints.WRITE);
    }

    @Test
    void aRoleWithoutAccessToRequestsNeitherSeesTheToolNorRunsTheCommand() throws Exception {
        Properties ctx = as(testRole(Env.getCtx(), MRole.USERLEVEL_ClientPlusOrganization, true, true, 0));

        List<RuntimeTool> tools = new CommandToolProvider(registry, dispatcher).createRuntimeTools(ctx, CHAT);
        CommandResult result = validate(ctx);

        assertThat(tools).extracting(RuntimeTool::name).doesNotContain("request_create");
        assertThat(result.status()).isEqualTo(CommandResult.Status.DENIED);
        assertThat(result.userErrors()).extracting(UserError::code).containsExactly(UserError.ACCESS_DENIED);
    }

    @Test
    void aSystemUserLevelDoesNotSkipTheTableAccess() throws Exception {
        // MRole.canUpdate lets a user level with System through without looking at the table access; the window
        // would not. A tenant role cannot have System in its user level, so this is a System role excluded from R_Request
        Properties system = caller();
        system.setProperty(Env.AD_CLIENT_ID, "0");
        system.setProperty(Env.AD_ORG_ID, "0");
        Properties ctx = as(testRole(system, MRole.USERLEVEL_System, true, true, 0));
        ctx.setProperty(Env.AD_CLIENT_ID, "0");
        ctx.setProperty(Env.AD_ORG_ID, "0");

        CommandResult result = validate(ctx);

        assertThat(result.status()).as(String.valueOf(result)).isEqualTo(CommandResult.Status.DENIED);
        assertThat(result.userErrors()).extracting(UserError::code).containsExactly(UserError.ACCESS_DENIED);
    }

    @Test
    void anOrganizationRoleMayNotWriteAtOrgStar() throws Exception {
        int loginOrg = Env.getAD_Org_ID(Env.getCtx());
        assumeTrue(loginOrg > 0, "needs a login org other than *");
        int orgRole = testRole(Env.getCtx(), MRole.USERLEVEL_Organization, false, false, loginOrg);

        Properties inItsOrg = as(orgRole);
        Properties atStar = as(orgRole);
        atStar.setProperty(Env.AD_ORG_ID, "0");

        assertThat(validate(inItsOrg).status()).as("in the org it may write").isEqualTo(CommandResult.Status.OK);
        CommandResult result = validate(atStar);
        assertThat(result.status()).as(String.valueOf(result)).isEqualTo(CommandResult.Status.DENIED);
        assertThat(result.userErrors()).extracting(UserError::code).containsExactly(UserError.ACCESS_DENIED);
    }

    @Test
    void aTenantRoleMayNotRunACommandWritingTheDictionary() {
        // no dictionary command is built (ADR-136 *Amendment 2026-12-15: the first command*): a stand-in writes
        // AD_Element, which is System-only (AD_Column is System+Client in some databases, ADR-136 access check point 4)
        dictionaryCommand = FrameworkUtil.getBundle(getClass()).getBundleContext().registerService(ICommand.class,
                new DictionaryStandIn(), null);
        assertThat(registry.find(DictionaryStandIn.NAME)).as("the stand-in is registered").isPresent();

        CommandResult result = dispatcher.dispatch(DictionaryStandIn.NAME, Mode.VALIDATE, CommandContext.CHANNEL_REST,
                "{}", caller(), 0);

        assertThat(result.status()).as(String.valueOf(result)).isEqualTo(CommandResult.Status.DENIED);
        assertThat(result.userErrors()).extracting(UserError::code).containsExactly(UserError.ACCESS_DENIED);
    }

    /** A command that writes AD_Element (access level System only) and does nothing */
    private static final class DictionaryStandIn implements ICommand {
        static final String NAME = "test.cld3167.dictionary";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public String description() {
            return "Test stand-in for a dictionary command";
        }

        @Override
        public String draftSchema() {
            return "{\"type\":\"object\"}";
        }

        @Override
        public List<String> tables() {
            return List.of("AD_Element");
        }

        @Override
        public CommandResult execute(CommandContext run, String draftJson) {
            return CommandResult.ok("{}");
        }
    }

    private CommandResult validate(Properties ctx) {
        return dispatcher.dispatch("request.create", Mode.VALIDATE, CommandContext.CHANNEL_REST, draft("JoeBlock"),
                ctx, 0);
    }

    /** The caller's context with another role */
    private static Properties as(int roleId) {
        Properties ctx = caller();
        ctx.setProperty(Env.AD_ROLE_ID, String.valueOf(roleId));
        ctx.remove("org.compiere.model.DefaultRole"); // MRole's cached login role, else the copy keeps the old one
        return ctx;
    }

    /**
     * A committed role of the tenant in {@code ctx}.
     *
     * @param excludeRequests whether its table access excludes R_Request
     * @param readWriteOrg    an org it may write, when it may not access all orgs; 0 for none
     */
    private int testRole(Properties ctx, String userLevel, boolean allOrgs, boolean excludeRequests, int readWriteOrg)
            throws java.sql.SQLException {
        Trx trx = Trx.get(Trx.createTrxName("CLD3167Role"), true);
        try {
            MRole testRole = new MRole(ctx, 0, trx.getTrxName());
            testRole.setName("CLD-3167 test: " + userLevel.trim() + " " + System.nanoTime());
            testRole.setUserLevel(userLevel);
            testRole.setIsManual(true);
            testRole.setIsAccessAllOrgs(allOrgs);
            testRole.set_ValueNoCheck("RoleLicence", "OTH"); // CloudEmpiere column, mandatory
            testRole.saveEx();
            testRoles.add(testRole.getAD_Role_ID());
            if (excludeRequests) {
                MTableAccess exclude = new MTableAccess(ctx, 0, trx.getTrxName());
                exclude.setAD_Role_ID(testRole.getAD_Role_ID());
                exclude.setAD_Table_ID(MTable.getTable_ID("R_Request"));
                exclude.setAccessTypeRule(MTableAccess.ACCESSTYPERULE_Accessing);
                exclude.setIsExclude(true);
                exclude.setIsReadOnly(false);
                exclude.saveEx();
            }
            if (readWriteOrg > 0) {
                MRoleOrgAccess orgAccess = new MRoleOrgAccess(testRole, readWriteOrg);
                orgAccess.setIsReadOnly(false);
                orgAccess.saveEx();
            }
            trx.commit(true);
        } finally {
            trx.close();
        }
        CacheMgt.get().reset(MRole.Table_Name);
        return testRoles.get(testRoles.size() - 1);
    }

    @Test
    void theChatRuleNeedsAiAccess() {
        // with AI access the role has a provider, so the refusal below comes from the access level alone
        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, MAIProvider.AIACCESSLEVEL_All);
        assumeTrue(MAIProvider.getForUser(Env.getCtx(), null) != null, "needs an active AI provider for Garden World");
        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, MAIProvider.AIACCESSLEVEL_None);
        CommandResult blocked = dispatcher.dispatch("request.create", Mode.VALIDATE, CommandContext.CHANNEL_CHAT,
                draft("JoeBlock"), caller(), 0);

        assertThat(blocked.status()).isEqualTo(CommandResult.Status.DENIED);
        assertThat(blocked.userErrors()).extracting(UserError::code).containsExactly(UserError.ACCESS_DENIED);
        assertThat(blocked.userErrors()).extracting(UserError::message).containsExactly(AIAccessDeniedException.MESSAGE);

        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, MAIProvider.AIACCESSLEVEL_All);
        CommandResult allowed = dispatcher.dispatch("request.create", Mode.VALIDATE, CommandContext.CHANNEL_CHAT,
                draft("JoeBlock"), caller(), 0);

        assertThat(allowed.status()).as(String.valueOf(allowed)).isEqualTo(CommandResult.Status.OK);
    }

    @Test
    void validateResolvesTheNamesAndSavesNothing() {
        int before = requests();

        CommandResult result = dispatcher.dispatch("request.create", Mode.VALIDATE, CommandContext.CHANNEL_REST,
                new JSONObject(draft("JoeBlock")).put("order", "60000").toString(), caller(), 0);

        assertThat(result.status()).as(String.valueOf(result)).isEqualTo(CommandResult.Status.OK);
        JSONObject plan = new JSONObject(result.value());
        assertThat(plan.getJSONObject("customer").getInt("id")).isEqualTo(JOE_BLOCK);
        assertThat(plan.getJSONObject("order").getString("value")).isEqualTo("60000");
        assertThat(plan.getJSONObject("requestType").getString("name")).isEqualTo(REQUEST_TYPE);
        assertThat(requests()).isEqualTo(before);
    }

    @Test
    void aNameOfSeveralPartnersIsAmbiguous() {
        CommandResult result = command.execute(run(Mode.VALIDATE), draft("Farm"));

        UserError error = result.userErrors().get(0);
        assertThat(error.code()).isEqualTo(UserError.AMBIGUOUS);
        assertThat(error.candidates()).extracting(c -> c.get("name")).contains("Seed Farm Inc.", "Tree Farm Inc.");
    }

    @Test
    void aPartnerOfAnotherTenantIsNotFound() {
        String other = DB.getSQLValueStringEx(null, "SELECT MIN(b.Value) FROM C_BPartner b WHERE b.AD_Client_ID NOT IN"
                + " (0,?) AND b.IsActive='Y' AND LENGTH(b.Value)>4 AND NOT EXISTS (SELECT 1 FROM C_BPartner o"
                + " WHERE o.AD_Client_ID=? AND (UPPER(o.Value)=UPPER(b.Value) OR UPPER(o.Name) LIKE"
                + " '%'||UPPER(b.Value)||'%'))", Env.getAD_Client_ID(Env.getCtx()), Env.getAD_Client_ID(Env.getCtx()));
        assumeTrue(other != null, "needs a business partner of a second tenant");

        CommandResult result = command.execute(run(Mode.VALIDATE), draft(other));

        assertThat(result.userErrors()).extracting(UserError::code).containsExactly(UserError.NOT_FOUND);
    }

    @Test
    void applySavesOneRequestForTheApplyingPerson() {
        CommandResult result = command.execute(run(Mode.APPLY), draft("JoeBlock"));

        assertThat(result.isOk()).as(String.valueOf(result)).isTrue();
        int id = new JSONObject(result.value()).getInt("id");
        MRequest request = new MRequest(Env.getCtx(), id, getTrxName());
        assertThat(request.getC_BPartner_ID()).isEqualTo(JOE_BLOCK);
        assertThat(request.getSalesRep_ID()).isEqualTo(Env.getAD_User_ID(Env.getCtx()));
        assertThat(request.getR_RequestType().getName()).isEqualTo(REQUEST_TYPE);
        assertThat(request.getDocumentNo()).isEqualTo(new JSONObject(result.value()).getString("documentNo"));
    }

    @Test
    void theChatsApplyButtonSavesTheRequestForThePerson() {
        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, MAIProvider.AIACCESSLEVEL_All);
        assumeTrue(MAIProvider.getForUser(Env.getCtx(), null) != null, "needs an active AI provider for Garden World");
        Properties ctx = caller();
        String draft = draft("JoeBlock");
        // the AI's tool validates; the chat turns its result into the Apply button
        RuntimeTool tool = new CommandToolProvider(registry, dispatcher).createRuntimeTools(ctx, CHAT).stream()
            .filter(t -> t.name().equals("request_create")).findFirst().orElseThrow();
        String toolResult = tool.executor()
            .execute(ToolExecutionRequest.builder().name("request_create").arguments(draft).build(), null);
        int before = requests();

        Optional<ToolProposal> proposal = new CommandProposalProvider(registry, dispatcher).propose(ctx,
                CHAT, "request_create", draft, toolResult);

        assertThat(proposal).as(toolResult).isPresent();
        assertThat(requests()).as("the button alone saves nothing").isEqualTo(before);

        // the person's click: APPLY through the dispatcher, in a transaction of its own, committed
        ToolProposal.Outcome outcome = proposal.get().apply(ctx);
        try {
            assertThat(outcome.ok()).as(outcome.message()).isTrue();
            assertThat(outcome.tableName()).isEqualTo(MRequest.Table_Name);
            MRequest request = new MRequest(Env.getCtx(), outcome.recordId(), null);
            assertThat(request.getC_BPartner_ID()).isEqualTo(JOE_BLOCK);
            assertThat(request.getSalesRep_ID()).isEqualTo(Env.getAD_User_ID(Env.getCtx()));
            assertThat(request.getCreatedBy()).as("the person, not an AI user, saved it")
                .isEqualTo(Env.getAD_User_ID(Env.getCtx()));
            assertThat(outcome.documentNo()).isEqualTo(request.getDocumentNo());
            // the card's text comes from migration 202612151400_CLD-3167; a database without it shows the key
            if (DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AD_Message WHERE Value='AI_ProposalSaved'") > 0)
                assertThat(Msg.getMsg(Env.getCtx(), "AI_ProposalSaved", new Object[] { outcome.documentNo() }))
                    .isEqualTo("Saved: " + request.getDocumentNo());
            assertThat(requests()).isEqualTo(before + 1);
        } finally {
            deleteRequest(outcome.recordId());
        }
    }

    /** Deletes a request the dispatcher committed, with the rows saving it wrote. */
    private static void deleteRequest(int id) {
        if (id <= 0)
            return;
        for (String table : List.of("R_RequestAction", "R_RequestUpdate", "R_RequestUpdates", "R_Request"))
            DB.executeUpdateEx("DELETE FROM " + table + " WHERE R_Request_ID=?", new Object[] { id }, null);
    }

    /**
     * The caller's context as the chat gives it: a copy of the session context (AIChatWidget, CLD-2432). The tool
     * listing above takes {@code Env.getCtx()} itself, which the bridge must also accept.
     */
    private static Properties caller() {
        Properties ctx = new Properties();
        ctx.putAll(Env.getCtx());
        return ctx;
    }

    private CommandContext run(Mode mode) {
        return new CommandContext(Env.getCtx(), getTrxName(), mode, CommandContext.CHANNEL_REST,
                Env.getAD_User_ID(Env.getCtx()), 0);
    }
}
