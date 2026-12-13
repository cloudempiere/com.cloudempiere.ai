package com.cloudempiere.ai.settings;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a Claude model accepts in a request, read from its model ID (CLD-3145, ADR-070).
 *
 * <ul>
 * <li>Adaptive thinking ({@code thinking.type=adaptive} with {@code output_config.effort}) from Claude 4.6 on;
 * older models think within a token budget.</li>
 * <li>{@code temperature} up to Claude 4.6; from 4.7 on the API rejects it (Opus) or any value but the default
 * (Sonnet, Haiku), so it is left out.</li>
 * </ul>
 *
 * <p>Works on Anthropic API IDs ({@code claude-opus-5-5}), dated IDs ({@code claude-sonnet-4-20250514}), the old order
 * ({@code claude-3-5-sonnet-20241022}) and Bedrock IDs with a region or inference profile
 * ({@code eu.anthropic.claude-sonnet-4-5-20250929-v1:0}). A model that is not Claude keeps the old request:
 * temperature, and a thinking budget only where the provider builds one.
 */
public record ModelRules(boolean claude, int major, int minor) {

    /** claude-opus-5-5, claude-sonnet-4-20250514, claude-haiku-4-5 */
    private static final Pattern FAMILY_FIRST = Pattern.compile(
        "claude-(?:opus|sonnet|haiku|fable|mythos)-(\\d{1,2})(?:-(\\d{1,2}))?(?![0-9])");
    /** claude-3-5-sonnet-20241022, claude-3-opus */
    private static final Pattern VERSION_FIRST = Pattern.compile("claude-(\\d{1,2})(?:-(\\d{1,2}))?-(?:opus|sonnet|haiku)");

    /** A model that is not Claude, or whose version cannot be read */
    public static final ModelRules OTHER = new ModelRules(false, 0, 0);

    /** @param modelId the model name of the provider; may be null */
    public static ModelRules of(String modelId) {
        if (modelId == null) {
            return OTHER;
        }
        String id = modelId.toLowerCase(Locale.ROOT);
        for (Pattern p : new Pattern[] { FAMILY_FIRST, VERSION_FIRST }) {
            Matcher m = p.matcher(id);
            if (m.find()) {
                int major = Integer.parseInt(m.group(1));
                int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
                return new ModelRules(true, major, minor);
            }
        }
        return OTHER;
    }

    private boolean atLeast(int maj, int min) {
        return claude && (major > maj || (major == maj && minor >= min));
    }

    /** Thinking is adaptive with an effort level instead of a token budget (Claude 4.6 and later) */
    public boolean adaptiveThinking() {
        return atLeast(4, 6);
    }

    /** The request may carry a temperature (everything but Claude 4.7 and later) */
    public boolean acceptsTemperature() {
        return !atLeast(4, 7);
    }
}
