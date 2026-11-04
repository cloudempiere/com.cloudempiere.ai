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
import java.util.Properties;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.tools.AIToolProviders;
import com.cloudempiere.ai.provider.langchain4j.tools.IAIToolProvider;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-2549: the collector of IAIToolProvider services.
 */
@UnitTest
public class AIToolProvidersTest {

    private static final Properties CTX = new Properties();

    private static IAIToolProvider provider(String name, Supplier<Boolean> available, Supplier<List<Object>> tools) {
        return new IAIToolProvider() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public boolean isAvailable(Properties ctx) {
                return available.get();
            }

            @Override
            public List<Object> createTools(Properties ctx) {
                return tools.get();
            }
        };
    }

    @Test
    void collectsAvailableProvidersSortedByName() {
        Object toolA = new Object();
        Object toolB = new Object();
        List<Object> result = AIToolProviders.collect(CTX, List.of(
                provider("b", () -> true, () -> List.of(toolB)),
                provider("a", () -> true, () -> List.of(toolA))));
        assertThat(result).containsExactly(toolA, toolB);
    }

    @Test
    void skipsUnavailable() {
        Object tool = new Object();
        List<Object> result = AIToolProviders.collect(CTX, List.of(
                provider("off", () -> false, () -> {
                    throw new AssertionError("createTools must not be called");
                }),
                provider("on", () -> true, () -> List.of(tool))));
        assertThat(result).containsExactly(tool);
    }

    @Test
    void skipsProviderThatThrows() {
        Object tool = new Object();
        List<Object> result = AIToolProviders.collect(CTX, List.of(
                provider("a-avail", () -> {
                    throw new IllegalStateException("boom");
                }, () -> List.of(new Object())),
                provider("b-create", () -> true, () -> {
                    throw new IllegalStateException("boom");
                }),
                provider("c-ok", () -> true, () -> List.of(tool))));
        assertThat(result).containsExactly(tool);
    }

    @Test
    void skipsProviderThrowingLinkageError() {
        Object tool = new Object();
        List<Object> result = AIToolProviders.collect(CTX, List.of(
                provider("a-avail", () -> {
                    throw new NoClassDefFoundError("org/example/Gone");
                }, () -> List.of(new Object())),
                provider("b-create", () -> true, () -> {
                    throw new NoClassDefFoundError("org/example/Gone");
                }),
                provider("c-ok", () -> true, () -> List.of(tool))));
        assertThat(result).containsExactly(tool);
    }

    @Test
    void skipsProviderWhoseNameThrowsLinkageError() {
        Object tool = new Object();
        IAIToolProvider broken = new IAIToolProvider() {
            @Override
            public String getName() {
                throw new NoClassDefFoundError("org/example/Gone");
            }

            @Override
            public boolean isAvailable(Properties ctx) {
                return true;
            }

            @Override
            public List<Object> createTools(Properties ctx) {
                throw new NoClassDefFoundError("org/example/Gone");
            }
        };
        List<Object> result = AIToolProviders.collect(CTX, List.of(broken, provider("ok", () -> true, () -> List.of(tool))));
        assertThat(result).containsExactly(tool);
    }

    @Test
    void skipsServiceObjectThatIsNotAProvider() {
        // a stale provider from an old bundle revision implements another IAIToolProvider class
        Object tool = new Object();
        List<Object> services = List.of("not a provider", provider("ok", () -> true, () -> List.of(tool)));
        assertThat(AIToolProviders.collect(CTX, services)).containsExactly(tool);
    }

    @Test
    void returnsEmptyListWhenNone() {
        assertThat(AIToolProviders.collect(CTX, List.of())).isEmpty();
    }
}
