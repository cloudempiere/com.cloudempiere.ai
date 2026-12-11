/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2025 Cloudempiere                                            *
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
package com.cloudempiere.ai.util;

/**
 * Decides what goes into {@code CM_ChatEntry.ContentHTML} when an AI answer is saved (ADR-056, CLD-3139).
 *
 * <p>The markdown in {@code CharacterData} is the source; the HTML is only a rendering cache. When the HTML does
 * not fit the column, saving it would cut it (broken markup), so it is left out and the chat renders the answer
 * from the markdown when it reloads.
 */
public final class ChatEntryHtml {

    private ChatEntryHtml() {
    }

    /**
     * @param html        rendered HTML of the answer, may be null
     * @param fieldLength length of the ContentHTML column; 0 or less means unknown, the HTML is then kept
     * @return the HTML to store, or null when it does not fit
     */
    public static String forStorage(String html, int fieldLength) {
        if (html == null || html.isEmpty()) {
            return null;
        }
        if (fieldLength > 0 && html.length() > fieldLength) {
            return null;
        }
        return html;
    }
}
