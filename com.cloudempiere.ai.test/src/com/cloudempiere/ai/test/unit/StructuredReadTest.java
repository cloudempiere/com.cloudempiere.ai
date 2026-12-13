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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;

import org.compiere.util.DisplayType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.database.StructuredRead;
import com.cloudempiere.ai.database.StructuredRead.Filter;
import com.cloudempiere.ai.database.dto.ADColumnMeta;
import com.cloudempiere.ai.database.dto.ADTableMeta;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-3143 (ADR-068): the structured data tool builds its WHERE clause from the dictionary, with every value as a
 * bind parameter; columns the role may not read are refused, sensitive ones only selected.
 */
@UnitTest
@DisplayName("Structured data tool: query plan")
class StructuredReadTest {

    private static ADColumnMeta col(String name, int reference) {
        return new ADColumnMeta(name, name, null, reference, null, false, false, 10, null, false);
    }

    private static final ADTableMeta ORDER = new ADTableMeta(259, "C_Order", "Order", null, "1", false, List.of(
        new ADColumnMeta("C_Order_ID", "Order", null, DisplayType.ID, null, true, true, 10, null, false),
        col("DocumentNo", DisplayType.String),
        col("DateOrdered", DisplayType.Date),
        col("C_BPartner_ID", DisplayType.Search),
        col("GrandTotal", DisplayType.Amount),
        col("IsSOTrx", DisplayType.YesNo),
        col("DocStatus", DisplayType.List),
        col("SecretNote", DisplayType.String),
        col("BinaryData", DisplayType.Binary)));

    private static final List<String> NONE = List.of();

    private static StructuredRead plan(List<String> columns, List<Filter> filters, List<String> order) {
        return StructuredRead.plan(ORDER, List.of("GrandTotal"), List.of("SecretNote"), columns, filters, order, null, AIDefaults.READTABLE_DEFAULT_ROWS, AIDefaults.READTABLE_MAX_ROWS);
    }

    @Test
    @DisplayName("values become typed bind parameters; text never becomes SQL")
    void valuesAreBindParameters() {
        StructuredRead read = plan(List.of("DocumentNo", "C_BPartner_ID"), List.of(
            new Filter("DocumentNo", "=", "x' OR '1'='1"),
            new Filter("DateOrdered", ">=", "2026-01-31"),
            new Filter("C_BPartner_ID", "eq", "118"),
            new Filter("IsSOTrx", "=", "true")), null);

        assertThat(read.getWhereClause())
            .isEqualTo("DocumentNo = ? AND DateOrdered >= ? AND C_BPartner_ID = ? AND IsSOTrx = ?")
            .doesNotContain("OR");
        assertThat(read.getParameters()).containsExactly("x' OR '1'='1",
            Timestamp.valueOf("2026-01-31 00:00:00"), 118, "Y");
        assertThat(read.getSelectColumns()).as("the key first").containsExactly("C_Order_ID", "DocumentNo", "C_BPartner_ID");
    }

    @Test
    @DisplayName("in, contains and null checks; contains matches % literally")
    void otherOperators() {
        StructuredRead read = plan(null, List.of(
            new Filter("DocStatus", "in", "CO, CL"),
            new Filter("DocumentNo", "contains", "50%"),
            new Filter("C_BPartner_ID", "isNotNull", null)), List.of("DateOrdered desc", "DocumentNo"));

        assertThat(read.getWhereClause()).isEqualTo("DocStatus IN (?,?) AND UPPER(DocumentNo) LIKE UPPER(?) ESCAPE '\\'"
            + " AND C_BPartner_ID IS NOT NULL");
        assertThat(read.getParameters()).containsExactly("CO", "CL", "%50\\%%");
        assertThat(read.getOrderBy()).isEqualTo("DateOrdered DESC, DocumentNo");
    }

    @Test
    @DisplayName("no columns = every column the role may read, without binary ones")
    void allReadableColumns() {
        StructuredRead read = plan(null, null, null);
        assertThat(read.getSelectColumns()).contains("DocumentNo", "SecretNote")
            .doesNotContain("GrandTotal", "BinaryData");
        assertThat(read.getRedacted()).containsExactly("SecretNote");
        assertThat(read.getMaxRows()).isEqualTo(AIDefaults.READTABLE_DEFAULT_ROWS);
        assertThat(read.getWhereClause()).isEmpty();
    }

    @Test
    @DisplayName("a column the role may not read is refused in select, filter and order")
    void hiddenColumnIsRefused() {
        assertThatThrownBy(() -> plan(List.of("GrandTotal"), null, null)).isInstanceOf(SecurityException.class)
            .hasMessageContaining("GrandTotal");
        assertThatThrownBy(() -> plan(null, List.of(new Filter("grandtotal", ">", "100")), null))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> plan(null, null, List.of("GrandTotal DESC"))).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("a sensitive column can be selected, not filtered or ordered by")
    void sensitiveColumnOnlySelected() {
        assertThat(plan(List.of("SecretNote"), null, null).getRedacted()).containsExactly("SecretNote");
        assertThatThrownBy(() -> plan(null, List.of(new Filter("SecretNote", "like", "a%")), null))
            .as("a refusal, logged as a security violation").isInstanceOf(SecurityException.class)
            .hasMessageContaining("sensitive");
        assertThatThrownBy(() -> plan(null, null, List.of("SecretNote"))).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("model mistakes are explained so the model can correct them")
    void mistakesAreExplained() {
        assertThatThrownBy(() -> plan(List.of("DocumentNumber"), null, null))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("DocumentNo");
        assertThatThrownBy(() -> plan(null, List.of(new Filter("DocumentNo", "~", "x")), null))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown operator");
        assertThatThrownBy(() -> plan(null, List.of(new Filter("DateOrdered", "=", "yesterday")), null))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a valid value");
        assertThatThrownBy(() -> plan(null, List.of(new Filter("GrandTotal".replace("Grand", "Doc") , "=", "1")), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> plan(null, List.of(new Filter("C_BPartner_ID", "like", "1%")), null))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("text columns");
        assertThatThrownBy(() -> plan(null, null, List.of("DocumentNo; DROP TABLE C_Order")))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Order item");
        assertThatThrownBy(() -> plan(List.of("BinaryData"), null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a Table reference keyed on text (AD_Language) takes text, a *_ID one a number")
    void tableReferenceKeyedOnText() {
        ADTableMeta user = new ADTableMeta(114, "AD_User", "User", null, "7", false, List.of(
            col("AD_Language", DisplayType.Table), col("Supervisor_ID", DisplayType.Search)));
        StructuredRead read = StructuredRead.plan(user, NONE, NONE, null, List.of(
            new Filter("AD_Language", "=", "en_US"), new Filter("Supervisor_ID", "=", "100")), null, null,
            AIDefaults.READTABLE_DEFAULT_ROWS, AIDefaults.READTABLE_MAX_ROWS);
        assertThat(read.getParameters()).containsExactly("en_US", 100);
    }

    @Test
    @DisplayName("rows are capped")
    void rowsAreCapped() {
        assertThat(StructuredRead.plan(ORDER, NONE, NONE, null, null, null, 10_000, AIDefaults.READTABLE_DEFAULT_ROWS, AIDefaults.READTABLE_MAX_ROWS).getMaxRows())
            .isEqualTo(AIDefaults.READTABLE_MAX_ROWS);
        assertThat(StructuredRead.plan(ORDER, NONE, NONE, null, List.of(new Filter("GrandTotal", "<", "9.5")), null, 5, AIDefaults.READTABLE_DEFAULT_ROWS, AIDefaults.READTABLE_MAX_ROWS)
            .getParameters()).containsExactly(new BigDecimal("9.5"));
    }
}
