/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                      *
 * Copyright (C) Cloudempiere, Inc. All Rights Reserved.                     *
 * This program is free software; you can redistribute it and/or modify it   *
 * under the terms version 2 of the GNU General Public License as published  *
 * by the Free Software Foundation. This program is distributed in the hope  *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied*
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.          *
 * See the GNU General Public License for more details.                      *
 * You should have received a copy of the GNU General Public License along   *
 * with this program; if not, write to the Free Software Foundation, Inc.,   *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                    *
 *****************************************************************************/
package com.cloudempiere.ai.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Properties;

import org.compiere.model.MRole;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.idempiere.test.AbstractTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.model.MAIProviderAccess;
import com.cloudempiere.ai.provider.langchain4j.AIAccessDeniedException;
import com.cloudempiere.ai.provider.langchain4j.AIService;
import com.cloudempiere.ai.test.categories.IntegrationTest;

/**
 * ADR-058 access on the backend (CLD-2541): {@link MAIProvider#isAccessible}, which {@code AIService} calls at every
 * entry point, against the database: an allowed role, a blocked role and a role that needs a grant; and
 * {@code AIService} itself refusing a blocked role.
 *
 * <p>The access level is read from the session's role ({@code MRole.getDefault}), so the test sets it on that object
 * in memory and restores it after each test: nothing is written to the seed role.
 */
@IntegrationTest
@DisplayName("AI provider access by role (ADR-058) in the database")
class ProviderAccessDbTest extends AbstractTestCase {

    private int roleId;
    private MRole role;
    private Object originalLevel;

    @BeforeEach
    void rememberRoleLevel() {
        role = MRole.getDefault(Env.getCtx(), false);
        roleId = role.getAD_Role_ID();
        originalLevel = role.get_Value(MAIProvider.COLUMNNAME_AIAccessLevel);
    }

    @AfterEach
    void restoreRoleLevel() {
        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, originalLevel);
    }

    private void setRoleLevel(String level) {
        role.set_ValueNoCheck(MAIProvider.COLUMNNAME_AIAccessLevel, level);
        assertThat(MRole.getDefault(Env.getCtx(), false).get_Value(MAIProvider.COLUMNNAME_AIAccessLevel))
            .as("the session's role carries the level").isEqualTo(level);
    }

    private MAIProvider provider(int clientId) {
        Properties ctx = Env.getCtx();
        MAIProvider provider = new MAIProvider(ctx, 0, getTrxName());
        provider.setName("CLD-2541 access test");
        provider.setAIGProviderType(MAIProvider.AIGPROVIDERTYPE_Ollama);
        provider.setModelName("llama3.2");
        provider.saveEx();
        if (clientId != provider.getAD_Client_ID()) {
            DB.executeUpdateEx("UPDATE AIG_Provider SET AD_Client_ID=? WHERE AIG_Provider_ID=?",
                new Object[] { clientId, provider.getAIG_Provider_ID() }, getTrxName());
            provider.load(getTrxName());
        }
        return provider;
    }

    private void grant(MAIProvider provider) {
        MAIProviderAccess access = new MAIProviderAccess(Env.getCtx(), 0, getTrxName());
        access.setAIG_Provider_ID(provider.getAIG_Provider_ID());
        access.setAD_Role_ID(roleId);
        access.saveEx();
    }

    @Test
    void aRoleWithAllMayUseAnActiveProviderOfItsTenant() {
        setRoleLevel(MAIProvider.AIACCESSLEVEL_All);
        assertThat(MAIProvider.isAccessible(Env.getCtx(), provider(Env.getAD_Client_ID(Env.getCtx())), getTrxName()))
            .isTrue();
    }

    @Test
    void onlyARoleWithAllHasAllAccess() {
        // the chat tells a missing provider (All) from a missing right (None, Restricted) by this (CLD-3132)
        setRoleLevel(MAIProvider.AIACCESSLEVEL_All);
        assertThat(MAIProvider.hasAllAccess(Env.getCtx())).isTrue();
        setRoleLevel(MAIProvider.AIACCESSLEVEL_UserRoleAccess);
        assertThat(MAIProvider.hasAllAccess(Env.getCtx())).isFalse();
        setRoleLevel(MAIProvider.AIACCESSLEVEL_None);
        assertThat(MAIProvider.hasAllAccess(Env.getCtx())).isFalse();
    }

    @Test
    void aRoleWithNoneIsBlocked() {
        setRoleLevel(MAIProvider.AIACCESSLEVEL_None);
        assertThat(MAIProvider.isAccessible(Env.getCtx(), provider(Env.getAD_Client_ID(Env.getCtx())), getTrxName()))
            .isFalse();
    }

    @Test
    void aRestrictedRoleNeedsAGrant() {
        setRoleLevel(MAIProvider.AIACCESSLEVEL_UserRoleAccess);
        MAIProvider provider = provider(Env.getAD_Client_ID(Env.getCtx()));
        assertThat(MAIProvider.isAccessible(Env.getCtx(), provider, getTrxName())).as("without a grant").isFalse();
        grant(provider);
        assertThat(MAIProvider.isAccessible(Env.getCtx(), provider, getTrxName())).as("with a grant").isTrue();
    }

    @Test
    void anotherTenantsProviderIsBlockedEvenForAll() {
        setRoleLevel(MAIProvider.AIACCESSLEVEL_All);
        int otherClient = DB.getSQLValueEx(null,
            "SELECT MIN(AD_Client_ID) FROM AD_Client WHERE AD_Client_ID NOT IN (0,?)", Env.getAD_Client_ID(Env.getCtx()));
        assumeTrue(otherClient > 0, "needs a second tenant besides System and the login tenant");
        assertThat(MAIProvider.isAccessible(Env.getCtx(), provider(otherClient), getTrxName())).isFalse();
    }

    @Test
    void anInactiveProviderIsBlocked() {
        setRoleLevel(MAIProvider.AIACCESSLEVEL_All);
        MAIProvider provider = provider(Env.getAD_Client_ID(Env.getCtx()));
        provider.setIsActive(false);
        provider.saveEx();
        assertThat(MAIProvider.isAccessible(Env.getCtx(), provider, getTrxName())).isFalse();
    }

    @Test
    void aiServiceRefusesABlockedRole() {
        setRoleLevel(MAIProvider.AIACCESSLEVEL_None);
        MAIProvider provider = provider(Env.getAD_Client_ID(Env.getCtx()));
        // the access check is the first statement: no model or API call is made
        assertThatThrownBy(() -> AIService.getInstance().execute(provider, Env.getCtx(), "x"))
            .isInstanceOf(AIAccessDeniedException.class);
    }
}
