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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.database.ColumnAccessGuard;
import com.cloudempiere.ai.test.categories.UnitTest;

@UnitTest
@DisplayName("Column rules of the AI's SQL (CLD-2546)")
class ColumnAccessGuardTest {

    private static final List<String> NONE = List.of();
    private static final List<String> HIDDEN = List.of("SO_CreditLimit");
    private static final List<String> SENSITIVE = List.of("Password");

    @Test
    void aQueryWithoutHiddenOrSensitiveColumnsPasses() {
        assertThat(ColumnAccessGuard.check("SELECT Name, Value FROM C_BPartner WHERE IsActive='Y'", HIDDEN, SENSITIVE))
            .isNull();
    }

    @Test
    void aHiddenColumnIsRefusedWhereverItIsNamed() {
        assertThat(ColumnAccessGuard.check("SELECT Name, SO_CreditLimit FROM C_BPartner", HIDDEN, NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM C_BPartner bp ORDER BY bp.so_creditlimit", HIDDEN, NONE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT SUM(SO_CreditLimit) AS x FROM C_BPartner", HIDDEN, NONE))
            .isNotNull();
    }

    @Test
    void starIsRefusedOnlyWhenTheTableHasHiddenColumns() {
        assertThat(ColumnAccessGuard.check("SELECT * FROM C_BPartner", HIDDEN, NONE)).contains("list the columns");
        assertThat(ColumnAccessGuard.check("SELECT DISTINCT bp.* FROM C_BPartner bp", HIDDEN, NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT * FROM C_BPartner", NONE, NONE)).isNull();
    }

    @Test
    void countStarIsNotAStarSelect() {
        assertThat(ColumnAccessGuard.check("SELECT COUNT(*) FROM C_BPartner", HIDDEN, NONE)).isNull();
    }

    @Test
    void aSensitiveColumnMayOnlyBeAPlainSelectItem() {
        assertThat(ColumnAccessGuard.check("SELECT Name, Password FROM AD_User", NONE, SENSITIVE)).isNull();
        assertThat(ColumnAccessGuard.check("SELECT u.Password, Name FROM AD_User u", NONE, SENSITIVE)).isNull();
        // renamed: the result label would not be redacted
        assertThat(ColumnAccessGuard.check("SELECT Password AS p FROM AD_User", NONE, SENSITIVE)).isNotNull();
        // in an expression or a filter: leaks, or can be probed
        assertThat(ColumnAccessGuard.check("SELECT LENGTH(Password) FROM AD_User", NONE, SENSITIVE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM AD_User WHERE Password LIKE 'a%'", NONE, SENSITIVE))
            .isNotNull();
    }

    @Test
    void namesInsideStringLiteralsDoNotCount() {
        assertThat(ColumnAccessGuard.check("SELECT Name FROM AD_User WHERE Description = 'Password reset'", NONE,
            SENSITIVE)).isNull();
    }

    @Test
    void aTableNameContainingTheColumnNameIsNotTheColumn() {
        assertThat(ColumnAccessGuard.check("SELECT Name FROM AD_PasswordRule", NONE, SENSITIVE)).isNull();
    }

    @Test
    void aWholeRowIsRefusedBecauseItCarriesEveryColumn() {
        String t = "C_BPartner";
        assertThat(ColumnAccessGuard.check("SELECT row_to_json(bp) FROM C_BPartner bp", t, "bp", NONE, NONE))
            .contains("whole row");
        assertThat(ColumnAccessGuard.check("SELECT to_jsonb(C_BPartner) FROM C_BPartner", t, t, NONE, NONE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT bp FROM C_BPartner bp", t, "bp", NONE, NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT (bp).* FROM C_BPartner AS bp", t, "bp", NONE, NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM C_BPartner bp"
            + " WHERE row_to_json(bp)->>'so_creditlimit' > '1000'", t, "bp", NONE, NONE)).isNotNull();
    }

    @Test
    void columnsOfTheTableOrItsAliasAreNotAWholeRow() {
        String t = "C_BPartner";
        assertThat(ColumnAccessGuard.check("SELECT bp.Name, bp.Value FROM C_BPartner bp WHERE bp.C_BPartner_ID=1",
            t, "bp", NONE, NONE)).isNull();
        assertThat(ColumnAccessGuard.check("SELECT C_BPartner.Name FROM C_BPartner WHERE C_BPartner_ID = 5",
            t, t, NONE, NONE)).isNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM \"c_bpartner\" WHERE IsActive='Y'", t, t, NONE, NONE))
            .isNull();
        assertThat(ColumnAccessGuard.check("SELECT COUNT(*) FROM C_BPartner bp", t, "bp", NONE, NONE)).isNull();
    }

    @Test
    void aQualifiedStarOtherThanAsASelectItemIsAWholeRow() {
        String t = "C_BPartner";
        assertThat(ColumnAccessGuard.check("SELECT to_jsonb(bp.*) FROM C_BPartner bp", t, "bp", HIDDEN, NONE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT row_to_json(u.*) FROM AD_User u", "AD_User", "u", NONE, SENSITIVE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT ROW(bp.*)::text FROM C_BPartner bp", t, "bp", NONE, NONE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM C_BPartner bp WHERE (bp.*)::text LIKE '%9%'", t, "bp",
            NONE, NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT bp.*::text FROM C_BPartner bp", t, "bp", NONE, NONE)).isNotNull();
        // a plain select item stays allowed on a table without hidden columns
        assertThat(ColumnAccessGuard.check("SELECT bp.*, 1 FROM C_BPartner bp", t, "bp", NONE, NONE)).isNull();
        assertThat(ColumnAccessGuard.check("SELECT Qty * 2 FROM M_Storage", NONE, NONE)).isNull();
    }

    @Test
    void aSensitiveColumnCannotBeOrderedByPosition() {
        assertThat(ColumnAccessGuard.check("SELECT Name, Password FROM AD_User ORDER BY 2", NONE, SENSITIVE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name, Password FROM AD_User ORDER BY Name, 2 DESC LIMIT 5", NONE,
            SENSITIVE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name, Password FROM AD_User ORDER BY Name LIMIT 5", NONE,
            SENSITIVE)).isNull();
        assertThat(ColumnAccessGuard.check("SELECT Name, Value FROM AD_User ORDER BY 2", NONE, SENSITIVE)).isNull();
    }

    @Test
    void selectAllStarIsAStarSelect() {
        assertThat(ColumnAccessGuard.check("SELECT ALL * FROM C_BPartner", HIDDEN, NONE)).isNotNull();
    }

    @Test
    void anApostropheInAQuotedAliasDoesNotHideTheNextColumn() {
        assertThat(ColumnAccessGuard.check("SELECT Name AS \"a'\", Password AS \"b'\" FROM AD_User", NONE, SENSITIVE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name AS \"a'\", SO_CreditLimit AS \"b'\" FROM C_BPartner", HIDDEN,
            NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name AS \"a'\", row_to_json(u) FROM AD_User u", "AD_User", "u",
            NONE, NONE)).isNotNull();
    }

    @Test
    void quotedIdentifiersAreStillColumnNames() {
        assertThat(ColumnAccessGuard.check("SELECT \"SO_CreditLimit\" FROM C_BPartner", HIDDEN, NONE)).isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM C_BPartner WHERE Name = 'O''Brien, SO_CreditLimit'",
            HIDDEN, NONE)).isNull();
    }

    @Test
    void dollarQuotingAndBackslashesAreRefused() {
        assertThat(ColumnAccessGuard.check("SELECT $$'$$, upper(Password) AS x, $$'$$ FROM AD_User", NONE, SENSITIVE))
            .isNotNull();
        assertThat(ColumnAccessGuard.check("SELECT Name FROM AD_User WHERE Name = E'a\\'b'", NONE, NONE)).isNotNull();
    }

    @Test
    void unicodeEscapedIdentifiersAreRefused() {
        assertThat(ColumnAccessGuard.check("SELECT U&\"\\0050assword\" FROM AD_User", NONE, SENSITIVE)).isNotNull();
    }

    @Test
    void sensitiveNamesFollowThePatternList() {
        assertThat(ColumnAccessGuard.isSensitive("UserPIN")).isTrue();
        assertThat(ColumnAccessGuard.isSensitive("Token")).isTrue();
        assertThat(ColumnAccessGuard.isSensitive("Name")).isFalse();
    }
}
