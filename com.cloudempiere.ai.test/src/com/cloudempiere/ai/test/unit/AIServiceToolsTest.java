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

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.langchain4j.agent.tool.Tool;

import com.cloudempiere.ai.provider.langchain4j.AIService;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-2549: the tool objects handed to the chat agent.
 */
@UnitTest
public class AIServiceToolsTest {

    /** Provider stub with one tool. */
    public static class ToolA {
        @Tool("a")
        public String toolA() {
            return "";
        }
    }

    /** Provider stub with one other tool. */
    public static class ToolB {
        @Tool("b")
        public String toolB() {
            return "";
        }
    }

    /** An empty enum parameter: LangChain4j cannot describe it (IllegalArgumentException). */
    public enum NoValues {
    }

    /** Provider object whose tool LangChain4j rejects. */
    public static class UndescribableProvider {
        @Tool("bad")
        public String bad(NoValues value) {
            return "";
        }
    }

    @Test
    void orderIsErpRagProviders() {
        Object erp = new Object();
        Object rag = new Object();
        Object p1 = new ToolA();
        Object p2 = new ToolB();

        Object[] tools = AIService.buildToolObjects(erp, rag, List.of(p1, p2));

        assertThat(tools).containsExactly(erp, rag, p1, p2);
    }

    @Test
    void ragOptional() {
        Object erp = new Object();
        Object p1 = new ToolA();

        assertThat(AIService.buildToolObjects(erp, null, List.of(p1))).containsExactly(erp, p1);
        assertThat(AIService.buildToolObjects(erp, null, List.of())).containsExactly(erp);
    }

    @Test
    void providerObjectWithoutToolsIsDropped() {
        Object erp = new Object();
        Object empty = new Object();
        Object p1 = new ToolA();

        assertThat(AIService.buildToolObjects(erp, null, List.of(empty, p1))).containsExactly(erp, p1);
    }

    @Test
    void providerObjectLangChain4jCannotDescribeIsDropped() {
        Object erp = new ErpStub();
        Object bad = new UndescribableProvider();
        Object p1 = new ToolA();

        assertThat(AIService.buildToolObjects(erp, null, List.of(bad, p1))).containsExactly(erp, p1);
    }

    @Test
    void erpAndRagAreNeverDropped() {
        Object erp = new UndescribableProvider();
        Object rag = new Object();

        assertThat(AIService.buildToolObjects(erp, rag, List.of())).containsExactly(erp, rag);
    }

    /** Stub with a tool named like an ERP tool. */
    public static class ErpStub {
        @Tool("erp")
        public String queryData() {
            return "";
        }
    }

    /** Provider tools that reuse the name queryData and add a second tool. */
    public static class ClashingProvider {
        @Tool("clash")
        public String queryData() {
            return "";
        }

        @Tool("other")
        public String uniqueClashing() {
            return "";
        }
    }

    /** Provider tools with names nobody else uses. */
    public static class CleanProvider {
        @Tool("clean")
        public String cleanTool() {
            return "";
        }
    }

    /** Second provider that reuses a name of CleanProvider. */
    public static class ClashingWithCleanProvider {
        @Tool("clash")
        public String cleanTool() {
            return "";
        }
    }

    @Test
    void providerClashingWithErpToolsIsDropped() {
        Object erp = new ErpStub();
        Object clashing = new ClashingProvider();
        Object clean = new CleanProvider();

        Object[] tools = AIService.buildToolObjects(erp, null, List.of(clashing, clean));

        assertThat(tools).containsExactly(erp, clean);
    }

    @Test
    void clashBetweenTwoProvidersKeepsFirst() {
        Object erp = new ErpStub();
        Object first = new CleanProvider();
        Object second = new ClashingWithCleanProvider();

        Object[] tools = AIService.buildToolObjects(erp, null, List.of(first, second));

        assertThat(tools).containsExactly(erp, first);
    }
}
