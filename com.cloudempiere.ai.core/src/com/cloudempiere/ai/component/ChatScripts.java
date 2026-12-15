package com.cloudempiere.ai.component;

/**
 * Text in the chat's inline scripts. A chat text (the person's or another person's in a shared chat, or the model's)
 * goes into an {@code onclick} attribute or a {@code <script>} block, so a quote, {@code <} or {@code &} in it must not
 * end the attribute, the string or the block.
 */
public final class ChatScripts {

    private ChatScripts() {
    }

    /**
     * A JavaScript string literal of the text in single quotes, safe inside an HTML attribute and a script block: every
     * character that could end either ({@code " ' < > &}, backslash, line breaks) is written as an escape.
     */
    public static String jsString(String text) {
        if (text == null)
            return "''";
        StringBuilder sb = new StringBuilder(text.length() + 16).append('\'');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '"', '\'', '<', '>', '&', ' ', ' ' -> sb.append(String.format("\\u%04x", (int) c));
                default -> {
                    if (c < 0x20)
                        sb.append(String.format("\\u%04x", (int) c));
                    else
                        sb.append(c);
                }
            }
        }
        return sb.append('\'').toString();
    }
}
