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

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.database.StructuredRead;
import com.cloudempiere.ai.provider.langchain4j.ERPTools;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.internal.JsonSchemaElementUtils;
import dev.langchain4j.service.tool.DefaultToolExecutor;

/**
 * CLD-3143: readTable as the chat and the MCP server see it: named parameters and filters as objects, turned into
 * {@link StructuredRead.Filter} by LangChain4j's tool executor.
 */
@UnitTest
@DisplayName("readTable tool schema and arguments")
class ReadTableToolSchemaTest {

    /** Records the arguments instead of reading the database */
    static class RecordingTools extends ERPTools {
        String table;
        List<String> columns;
        List<StructuredRead.Filter> filters;
        List<String> orderBy;
        Integer maxRows;

        RecordingTools() {
            super(null, new Properties());
        }

        @Override
        public String readTable(String tableName, List<String> columns, List<StructuredRead.Filter> filters,
                List<String> orderBy, Integer maxRows, String purpose) {
            this.table = tableName;
            this.columns = columns;
            this.filters = filters;
            this.orderBy = orderBy;
            this.maxRows = maxRows;
            return "{}";
        }
    }

    private static Method readTable() throws NoSuchMethodException {
        return ERPTools.class.getMethod("readTable", String.class, List.class, List.class, List.class, Integer.class,
            String.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("parameters have names, only the table is required, a filter is an object")
    void schema() throws Exception {
        ToolSpecification spec = ToolSpecifications.toolSpecificationFrom(readTable());
        Map<String, Object> schema = JsonSchemaElementUtils.toMap(spec.parameters());
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");

        assertThat(spec.name()).isEqualTo("readTable");
        assertThat(properties).containsOnlyKeys("tableName", "columns", "filters", "orderBy", "maxRows", "purpose");
        assertThat((List<String>) schema.get("required")).containsExactly("tableName");
        Map<String, Object> items = (Map<String, Object>) ((Map<String, Object>) properties.get("filters")).get("items");
        assertThat((Map<String, Object>) items.get("properties")).containsKeys("column", "operator", "value", "values");
    }

    @Test
    @DisplayName("JSON arguments become filters")
    void argumentsBecomeFilters() throws Exception {
        RecordingTools tools = new RecordingTools();
        String args = "{\"tableName\":\"C_Order\",\"columns\":[\"DocumentNo\"],"
            + "\"filters\":[{\"column\":\"DocStatus\",\"operator\":\"in\",\"values\":[\"CO\",\"CL\"]},"
            + "{\"column\":\"GrandTotal\",\"operator\":\"gt\",\"value\":\"100\"}],"
            + "\"orderBy\":[\"DateOrdered DESC\"],\"maxRows\":5}";
        new DefaultToolExecutor(tools, readTable())
            .execute(ToolExecutionRequest.builder().id("1").name("readTable").arguments(args).build(), "m");

        assertThat(tools.table).isEqualTo("C_Order");
        assertThat(tools.columns).containsExactly("DocumentNo");
        assertThat(tools.filters).hasSize(2);
        assertThat(tools.filters.get(0).values).containsExactly("CO", "CL");
        assertThat(tools.filters.get(1).operator).isEqualTo("gt");
        assertThat(tools.orderBy).containsExactly("DateOrdered DESC");
        assertThat(tools.maxRows).isEqualTo(5);
    }
}
