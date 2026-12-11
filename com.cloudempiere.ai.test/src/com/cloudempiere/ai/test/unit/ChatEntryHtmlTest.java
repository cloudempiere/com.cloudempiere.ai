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
package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.ai.util.ChatEntryHtml;

/**
 * What an AI answer stores in ContentHTML (ADR-056, CLD-3139). Before CLD-3139 the HTML was checked against the
 * CharacterData limit and an answer above it was not saved at all.
 */
@UnitTest
@DisplayName("ChatEntryHtml")
class ChatEntryHtmlTest {

    @Test
    void keepsHtmlThatFits() {
        assertThat(ChatEntryHtml.forStorage("<p>ok</p>", 400000)).isEqualTo("<p>ok</p>");
    }

    @Test
    void keepsHtmlLongerThanTheOldCharacterDataLimit() {
        String html = "<p>" + "x".repeat(5000) + "</p>";
        assertThat(ChatEntryHtml.forStorage(html, 400000)).isEqualTo(html);
    }

    @Test
    void leavesOutHtmlThatDoesNotFitInsteadOfCuttingIt() {
        assertThat(ChatEntryHtml.forStorage("<p>" + "x".repeat(20) + "</p>", 10)).isNull();
    }

    @Test
    void keepsHtmlWhenTheColumnLengthIsUnknown() {
        assertThat(ChatEntryHtml.forStorage("<p>ok</p>", 0)).isEqualTo("<p>ok</p>");
    }

    @Test
    void storesNothingForEmptyHtml() {
        assertThat(ChatEntryHtml.forStorage(null, 100)).isNull();
        assertThat(ChatEntryHtml.forStorage("", 100)).isNull();
    }
}
