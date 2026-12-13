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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.ERPTools;
import com.cloudempiere.ai.provider.langchain4j.tools.RagTools;
import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.ai.test.support.RagServiceMock;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.service.tool.DefaultToolExecutor;

/**
 * CLD-3132: every tool parameter has an explicit name. Without one, LangChain4j names it {@code arg0} unless the
 * class was compiled with {@code -parameters} (the build does not), and the model sees meaningless names. The
 * reflection checks cover the core tool classes; the source scan covers every bundle.
 */
@UnitTest
public class ToolParameterNamesTest {

    private static final List<Class<?>> TOOL_CLASSES = List.of(ERPTools.class, RagTools.class);

    @Test
    void everyToolParameterNamesItself() {
        List<String> unnamed = new ArrayList<>();
        for (Class<?> c : TOOL_CLASSES) {
            for (Method m : c.getMethods()) {
                if (!m.isAnnotationPresent(Tool.class)) {
                    continue;
                }
                for (Parameter p : m.getParameters()) {
                    P ann = p.getAnnotation(P.class);
                    if (ann == null || ann.name().isBlank()) {
                        unnamed.add(c.getSimpleName() + "." + m.getName() + "(" + p.getName() + ")");
                    }
                }
            }
        }
        assertThat(unnamed).as("tool parameters without @P(name = ...)").isEmpty();
    }

    /** {@code @P("...")} or {@code @P(value = ...)}: a parameter annotation without {@code name} */
    private static final Pattern UNNAMED = Pattern.compile("@P\\(\\s*(\"|value\\s*=)");

    @Test
    void noBundleDeclaresAnUnnamedToolParameter() throws IOException {
        // every bundle's sources, so a new tool class or a domain bundle (sales, purchasing, kb, support, inventory)
        // cannot slip past; the test bundle's own fakes test LangChain4j's default names on purpose
        Path root = Paths.get("").toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("com.cloudempiere.ai.core"))) {
            root = root.getParent();
        }
        assumeTrue(root != null, "repository root not found from " + Paths.get("").toAbsolutePath());
        List<String> unnamed = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root, 12)) {
            for (Path f : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))
                    .filter(f -> f.toString().contains("/src/"))
                    .filter(f -> !f.toString().contains("/target/"))
                    .filter(f -> !f.toString().contains("com.cloudempiere.ai.test/"))::iterator) {
                // the whole file, so an annotation whose text starts on the next line is found too
                String source = Files.readString(f);
                Matcher m = UNNAMED.matcher(source);
                while (m.find()) {
                    int line = 1 + (int) source.substring(0, m.start()).chars().filter(c -> c == '\n').count();
                    unnamed.add(root.relativize(f) + ":" + line);
                }
            }
        }
        assertThat(unnamed).as("@P without name = ...").isEmpty();
    }

    @Test
    void theModelSeesTheNames() {
        List<String> keys = new ArrayList<>();
        for (Class<?> c : TOOL_CLASSES) {
            for (ToolSpecification spec : ToolSpecifications.toolSpecificationsFrom(c)) {
                if (spec.parameters() != null) {
                    keys.addAll(spec.parameters().properties().keySet());
                }
            }
        }
        assertThat(keys).isNotEmpty().noneMatch(k -> k.matches("arg\\d+"));
        assertThat(keys).contains("identifier", "query", "tableName");
    }

    @Test
    void aToolRunsWithNamedArguments() throws Exception {
        // what the model and MCP clients now send: the names, not arg0, arg1
        RagServiceMock rag = new RagServiceMock();
        Properties ctx = new Properties();
        ctx.setProperty("#AD_Client_ID", "1000000");
        RagTools tools = new RagTools(rag, ctx);
        Method method = RagTools.class.getMethod("findADEntity", String.class, String.class);
        new DefaultToolExecutor(tools, method).execute(ToolExecutionRequest.builder().name("findADEntity")
            .arguments("{\"entityName\":\"Sales Order\",\"entityType\":\"window\"}").build(), null);
        assertThat(rag.getLastADEntityName()).isEqualTo("Sales Order");
        assertThat(rag.getLastADEntityType()).isEqualTo("window");
    }
}
