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

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-3137 (ADR-033): AIG_Provider.ThinkingBudgetTokens switches thinking per provider; off unless set.
 */
@UnitTest
public class ThinkingBudgetTest {

    @Test
    void emptyOrZeroMeansNoThinking() {
        assertThat(LangChain4jProviderFactory.thinkingBudget(0)).isZero();
        assertThat(LangChain4jProviderFactory.thinkingBudget(-5)).isZero();
    }

    @Test
    void smallBudgetIsRaisedToTheProvidersMinimum() {
        assertThat(LangChain4jProviderFactory.thinkingBudget(200)).isEqualTo(1024);
    }

    @Test
    void budgetIsKeptAsSet() {
        assertThat(LangChain4jProviderFactory.thinkingBudget(4000)).isEqualTo(4000);
    }
}
