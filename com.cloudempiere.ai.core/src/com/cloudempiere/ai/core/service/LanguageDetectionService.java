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
package com.cloudempiere.ai.core.service;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.compiere.model.MClient;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Language;

/**
 * Service for managing session language detection and overrides (ADR-037).
 *
 * <p>This service provides language detection from iDempiere context and
 * allows users to override the language for their conversation session
 * via natural language requests like "respond in German".</p>
 *
 * <p>Language priority order:</p>
 * <ol>
 *   <li>Session override (user explicitly requested via "respond in X")</li>
 *   <li>iDempiere user language (AD_Language from login context)</li>
 *   <li>Fallback: en_US</li>
 * </ol>
 *
 * <p>Example usage:</p>
 * <pre>
 * LanguageDetectionService langService = LanguageDetectionService.getInstance();
 *
 * // Check for language change request in user message
 * Optional&lt;String&gt; requestedLang = langService.detectLanguageChangeRequest(userMessage);
 * if (requestedLang.isPresent()) {
 *     langService.setOverrideLanguage(chatId, requestedLang.get());
 * }
 *
 * // Get effective language for system prompt
 * String langInstruction = langService.getLanguageInstruction(ctx, chatId);
 * </pre>
 *
 * @author Cloudempiere AI Team
 * @version ADR-037
 * @since v0.11.0
 * @see <a href="docs/adr/037-language-detection-session-management.md">ADR-037</a>
 */
public class LanguageDetectionService {

    private static final CLogger log = CLogger.getCLogger(LanguageDetectionService.class);

    /** Singleton instance */
    private static volatile LanguageDetectionService instance;

    /** Default fallback language */
    private static final String DEFAULT_LANGUAGE = "en_US";

    /** Session-scoped language overrides: chatId -> languageCode */
    private final Map<Integer, String> sessionOverrides = new ConcurrentHashMap<>();

    /** Patterns for detecting language change requests */
    private static final List<Pattern> LANGUAGE_CHANGE_PATTERNS = Arrays.asList(
        // English patterns
        Pattern.compile("(?i)\\b(?:respond|answer|reply|speak|write)\\s+(?:to me\\s+)?in\\s+(\\w+)"),
        Pattern.compile("(?i)\\b(?:switch|change)\\s+(?:to|the\\s+language\\s+to)\\s+(\\w+)"),
        Pattern.compile("(?i)\\buse\\s+(\\w+)\\s*(?:language)?\\b"),
        Pattern.compile("(?i)\\bin\\s+(\\w+)\\s+(?:please|bitte|por favor|s'il vous pla[iî]t|prosím|kérem)$"),
        Pattern.compile("(?i)\\b(\\w+)\\s+(?:please|bitte|por favor|s'il vous pla[iî]t|prosím|kérem)$"),
        // German patterns
        Pattern.compile("(?i)\\bauf\\s+(deutsch|englisch|spanisch|franz[oö]sisch|italienisch)\\b"),
        Pattern.compile("(?i)\\bantworte?\\s+(?:mir\\s+)?(?:auf|in)\\s+(\\w+)"),
        // Spanish patterns
        Pattern.compile("(?i)\\ben\\s+(espa[nñ]ol|ingl[eé]s|franc[eé]s|alem[aá]n|italiano)\\b"),
        Pattern.compile("(?i)\\bresponde?\\s+en\\s+(\\w+)"),
        // French patterns
        Pattern.compile("(?i)\\ben\\s+(fran[cç]ais|anglais|espagnol|allemand|italien)\\b"),
        Pattern.compile("(?i)\\br[eé]ponds?\\s+en\\s+(\\w+)"),
        // Slovak patterns
        Pattern.compile("(?i)\\b(?:prepni|prepnime|prepnite|prejdi|prejdime)\\s+(?:do|na)\\s+(\\w+)"),
        Pattern.compile("(?i)\\b(?:odpovedaj|odpovedajte)\\s+(?:v|po)\\s+(\\w+)"),
        Pattern.compile("(?i)\\b(?:po|v)\\s+(sloven[sč]ky|[cč]esky|anglicky|nemecky|maďarsky|poľsky)\\b"),
        // Czech patterns
        Pattern.compile("(?i)\\b(?:přepni|přepněte|přejdi|přejděte)\\s+(?:do|na)\\s+(\\w+)"),
        Pattern.compile("(?i)\\b(?:odpovídej|odpovídejte)\\s+(?:v|česky|anglicky|německy|maďarsky|polsky)"),
        Pattern.compile("(?i)\\b(?:v|po)\\s+(česky|anglicky|slovensky|německy|maďarsky|polsky)\\b"),
        // Hungarian patterns
        Pattern.compile("(?i)\\b(?:válaszolj|válaszoljunk|válts|váltsunk)\\s+(?:magyarul|angolul|németül|franciául|spanyolul|szlovákul|csehül)\\b"),
        Pattern.compile("(?i)\\bmagyarul\\s+kérem\\b"),
        // Polish patterns
        Pattern.compile("(?i)\\b(?:przełącz|przejdź|odpowiadaj)\\s+(?:na|po)\\s+(\\w+)"),
        Pattern.compile("(?i)\\b(?:po|w)\\s+(polsku|angielsku|niemiecku|francusku|hiszpańsku)\\b")
    );

    /**
     * Language names users type in a change request (English, native and foreign names, lowercase) to the default
     * AD_Language code. AD_Language only holds names like "German (Germany)", so "deutsch", "allemand" or "slovensky"
     * need this list. {@link #buildLanguageMap()} points each name at the installed variant of its language.
     */
    private static final Map<String, String> LANGUAGE_NAMES = new HashMap<>();
    static {
        // English names
        LANGUAGE_NAMES.put("english", "en_US");
        LANGUAGE_NAMES.put("german", "de_DE");
        LANGUAGE_NAMES.put("spanish", "es_ES");
        LANGUAGE_NAMES.put("french", "fr_FR");
        LANGUAGE_NAMES.put("italian", "it_IT");
        LANGUAGE_NAMES.put("portuguese", "pt_BR");
        LANGUAGE_NAMES.put("dutch", "nl_NL");
        LANGUAGE_NAMES.put("polish", "pl_PL");
        LANGUAGE_NAMES.put("russian", "ru_RU");
        LANGUAGE_NAMES.put("chinese", "zh_CN");
        LANGUAGE_NAMES.put("japanese", "ja_JP");
        LANGUAGE_NAMES.put("korean", "ko_KR");
        LANGUAGE_NAMES.put("arabic", "ar_SA");
        LANGUAGE_NAMES.put("hebrew", "he_IL");
        LANGUAGE_NAMES.put("turkish", "tr_TR");
        LANGUAGE_NAMES.put("czech", "cs_CZ");
        LANGUAGE_NAMES.put("slovak", "sk_SK");
        LANGUAGE_NAMES.put("hungarian", "hu_HU");
        LANGUAGE_NAMES.put("romanian", "ro_RO");
        LANGUAGE_NAMES.put("bulgarian", "bg_BG");
        LANGUAGE_NAMES.put("croatian", "hr_HR");
        LANGUAGE_NAMES.put("slovenian", "sl_SI");
        LANGUAGE_NAMES.put("serbian", "sr_RS");
        LANGUAGE_NAMES.put("ukrainian", "uk_UA");
        LANGUAGE_NAMES.put("thai", "th_TH");
        LANGUAGE_NAMES.put("vietnamese", "vi_VN");
        LANGUAGE_NAMES.put("indonesian", "id_ID");
        LANGUAGE_NAMES.put("malay", "ms_MY");
        LANGUAGE_NAMES.put("greek", "el_GR");
        LANGUAGE_NAMES.put("finnish", "fi_FI");
        LANGUAGE_NAMES.put("swedish", "sv_SE");
        LANGUAGE_NAMES.put("norwegian", "no_NO");
        LANGUAGE_NAMES.put("danish", "da_DK");
        // Native names
        LANGUAGE_NAMES.put("deutsch", "de_DE");
        LANGUAGE_NAMES.put("español", "es_ES");
        LANGUAGE_NAMES.put("espanol", "es_ES");
        LANGUAGE_NAMES.put("français", "fr_FR");
        LANGUAGE_NAMES.put("francais", "fr_FR");
        LANGUAGE_NAMES.put("italiano", "it_IT");
        LANGUAGE_NAMES.put("português", "pt_BR");
        LANGUAGE_NAMES.put("portugues", "pt_BR");
        LANGUAGE_NAMES.put("polski", "pl_PL");
        LANGUAGE_NAMES.put("polsku", "pl_PL");
        LANGUAGE_NAMES.put("русский", "ru_RU");
        LANGUAGE_NAMES.put("中文", "zh_CN");
        LANGUAGE_NAMES.put("日本語", "ja_JP");
        LANGUAGE_NAMES.put("한국어", "ko_KR");
        LANGUAGE_NAMES.put("العربية", "ar_SA");
        LANGUAGE_NAMES.put("עברית", "he_IL");
        LANGUAGE_NAMES.put("türkçe", "tr_TR");
        LANGUAGE_NAMES.put("čeština", "cs_CZ");
        LANGUAGE_NAMES.put("česky", "cs_CZ");
        LANGUAGE_NAMES.put("cesky", "cs_CZ");
        LANGUAGE_NAMES.put("slovenčina", "sk_SK");
        LANGUAGE_NAMES.put("slovenský", "sk_SK");
        LANGUAGE_NAMES.put("slovensky", "sk_SK");
        LANGUAGE_NAMES.put("slovenciny", "sk_SK"); // genitive form
        LANGUAGE_NAMES.put("magyar", "hu_HU");
        LANGUAGE_NAMES.put("magyarul", "hu_HU");
        LANGUAGE_NAMES.put("română", "ro_RO");
        LANGUAGE_NAMES.put("български", "bg_BG");
        LANGUAGE_NAMES.put("hrvatski", "hr_HR");
        LANGUAGE_NAMES.put("slovenščina", "sl_SI");
        LANGUAGE_NAMES.put("srpski", "sr_RS");
        LANGUAGE_NAMES.put("українська", "uk_UA");
        LANGUAGE_NAMES.put("ภาษาไทย", "th_TH");
        LANGUAGE_NAMES.put("tiếng việt", "vi_VN");
        // German names
        LANGUAGE_NAMES.put("englisch", "en_US");
        LANGUAGE_NAMES.put("spanisch", "es_ES");
        LANGUAGE_NAMES.put("französisch", "fr_FR");
        LANGUAGE_NAMES.put("franzosisch", "fr_FR");
        LANGUAGE_NAMES.put("italienisch", "it_IT");
        // Slovak names
        LANGUAGE_NAMES.put("anglicky", "en_US");
        LANGUAGE_NAMES.put("nemecky", "de_DE");
        LANGUAGE_NAMES.put("maďarsky", "hu_HU");
        LANGUAGE_NAMES.put("poľsky", "pl_PL");
        // Czech names
        LANGUAGE_NAMES.put("německy", "de_DE");
        LANGUAGE_NAMES.put("polsky", "pl_PL");
        // Hungarian names
        LANGUAGE_NAMES.put("angolul", "en_US");
        LANGUAGE_NAMES.put("németül", "de_DE");
        LANGUAGE_NAMES.put("franciául", "fr_FR");
        LANGUAGE_NAMES.put("spanyolul", "es_ES");
        LANGUAGE_NAMES.put("szlovákul", "sk_SK");
        LANGUAGE_NAMES.put("csehül", "cs_CZ");
        // Polish names
        LANGUAGE_NAMES.put("angielsku", "en_US");
        LANGUAGE_NAMES.put("niemiecku", "de_DE");
        LANGUAGE_NAMES.put("francusku", "fr_FR");
        LANGUAGE_NAMES.put("hiszpańsku", "es_ES");
        // Spanish names
        LANGUAGE_NAMES.put("inglés", "en_US");
        LANGUAGE_NAMES.put("ingles", "en_US");
        LANGUAGE_NAMES.put("alemán", "de_DE");
        LANGUAGE_NAMES.put("aleman", "de_DE");
        LANGUAGE_NAMES.put("francés", "fr_FR");
        LANGUAGE_NAMES.put("frances", "fr_FR");
        // French names
        LANGUAGE_NAMES.put("anglais", "en_US");
        LANGUAGE_NAMES.put("allemand", "de_DE");
        LANGUAGE_NAMES.put("espagnol", "es_ES");
        LANGUAGE_NAMES.put("italien", "it_IT");
    }

    /**
     * Language name to code mapping (lowercase name -> AD_Language code).
     * Lazy-initialized from {@link #LANGUAGE_NAMES} and the AD_Language table on first use.
     */
    private volatile Map<String, String> languageMap = null;

    /**
     * Private constructor for singleton.
     */
    private LanguageDetectionService() {
        log.info("LanguageDetectionService initialized");
    }

    /**
     * Get singleton instance.
     *
     * @return LanguageDetectionService instance
     */
    public static LanguageDetectionService getInstance() {
        if (instance == null) {
            synchronized (LanguageDetectionService.class) {
                if (instance == null) {
                    instance = new LanguageDetectionService();
                }
            }
        }
        return instance;
    }

    /**
     * Build language name to code mapping from AD_Language table.
     * This method queries active and system languages from the database and builds
     * a comprehensive map including:
     * <ul>
     *   <li>Display names (e.g., "English" -> "en_US")</li>
     *   <li>ISO language codes (e.g., "en" -> "en_US")</li>
     *   <li>AD_Language codes (e.g., "en_US" -> "en_US")</li>
     *   <li>Native language names via iDempiere's Language utility</li>
     *   <li>The names users type ({@link #LANGUAGE_NAMES}), pointed at the installed variant of their language
     *       (e.g., "spanish" -> "es_CO" when es_CO is the installed Spanish)</li>
     * </ul>
     *
     * <p>Without a database the map holds {@link #LANGUAGE_NAMES} with their default codes.</p>
     *
     * @return Map of lowercase language name to AD_Language code
     */
    private Map<String, String> buildLanguageMap() {
        Map<String, String> map = new HashMap<>(LANGUAGE_NAMES);
        // their AD_Language codes too ("respond in de_DE"); bare ISO codes only for installed languages, below,
        // since "it" or "no" are ordinary words
        for (String code : LANGUAGE_NAMES.values()) {
            map.putIfAbsent(code.toLowerCase(), code);
        }

        if (!DB.isConnected()) {
            log.warning("[LANGUAGE] Database not connected, using built-in language names only");
            return map;
        }

        // first installed AD_Language per ISO code, to point the typed names at it
        Map<String, String> installedByISO = new HashMap<>();

        String sql = "SELECT AD_Language, Name, LanguageISO, CountryCode " +
                     "FROM AD_Language " +
                     "WHERE IsActive='Y' AND IsSystemLanguage='Y' " +
                     "ORDER BY AD_Language";

        PreparedStatement pstmt = null;
        ResultSet rs = null;

        try {
            pstmt = DB.prepareStatement(sql, null);
            rs = pstmt.executeQuery();

            while (rs.next()) {
                String adLanguage = rs.getString("AD_Language");
                String name = rs.getString("Name");
                String languageISO = rs.getString("LanguageISO");
                String countryCode = rs.getString("CountryCode");

                if (adLanguage == null || adLanguage.isBlank()) {
                    continue;
                }

                // Map AD_Language code (e.g., "en_US" -> "en_US")
                map.put(adLanguage.toLowerCase(), adLanguage);

                // Map display name (e.g., "English" -> "en_US")
                if (name != null && !name.isBlank()) {
                    map.put(name.toLowerCase(), adLanguage);
                }

                // Map ISO language code (e.g., "en" -> "en_US")
                if (languageISO != null && !languageISO.isBlank()) {
                    map.put(languageISO.toLowerCase(), adLanguage);
                    installedByISO.putIfAbsent(languageISO.toLowerCase(), adLanguage);
                }

                // Map ISO + country (e.g., "en-US" -> "en_US")
                if (languageISO != null && countryCode != null) {
                    String isoWithCountry = languageISO.toLowerCase() + "-" + countryCode.toLowerCase();
                    map.put(isoWithCountry, adLanguage);
                }

                // Get native language name from Language utility
                Language lang = Language.getLanguage(adLanguage);
                if (lang != null) {
                    String nativeName = lang.getName();
                    if (nativeName != null && !nativeName.isBlank()) {
                        map.put(nativeName.toLowerCase(), adLanguage);
                    }
                }
            }

            for (Map.Entry<String, String> name : LANGUAGE_NAMES.entrySet()) {
                String installed = installedByISO.get(name.getValue().substring(0, 2).toLowerCase());
                if (installed != null) {
                    map.put(name.getKey(), installed);
                }
            }

            log.info("[LANGUAGE] Built language map with " + map.size() + " entries from AD_Language table");

        } catch (Exception e) {
            // the built-in names are already in the map
            log.severe("[LANGUAGE] Error building language map from database: " + e.getMessage());
        } finally {
            DB.close(rs, pstmt);
        }

        return map;
    }

    /**
     * Get the language map, initializing from database if needed.
     * Thread-safe lazy initialization.
     *
     * @return Language name to AD_Language code map
     */
    private Map<String, String> getLanguageMap() {
        if (languageMap == null) {
            synchronized (this) {
                if (languageMap == null) {
                    languageMap = buildLanguageMap();
                }
            }
        }
        return languageMap;
    }

    /**
     * Reload language map from database.
     * Useful after language configuration changes.
     */
    public void reloadLanguageMap() {
        synchronized (this) {
            languageMap = buildLanguageMap();
            log.info("[LANGUAGE] Language map reloaded from database");
        }
    }

    /**
     * Get the effective language for the current session.
     *
     * <p>Priority order:</p>
     * <ol>
     *   <li>Session override (user explicitly requested)</li>
     *   <li>iDempiere user language (AD_Language from context)</li>
     *   <li>Tenant/Client language (AD_Client → AD_Language)</li>
     *   <li>Fallback: en_US</li>
     * </ol>
     *
     * @param ctx iDempiere context
     * @param chatId Chat ID (for session override lookup)
     * @return Effective language code (e.g., "de_DE")
     */
    public String getSessionLanguage(Properties ctx, int chatId) {
        log.warning("[LANGUAGE] getSessionLanguage called for chat " + chatId);

        // 1. Check session override first
        String override = sessionOverrides.get(chatId);
        if (override != null && !override.isBlank()) {
            Language lang = Language.getLanguage(override);
            String langName = lang != null ? lang.getName() : override;
            log.warning("[LANGUAGE] Priority 1: Session override -> " + langName + " (" + override + ")");
            return override;
        } else {
            log.warning("[LANGUAGE] Priority 1: No session override found");
        }

        // 2. Use iDempiere context language (user login language)
        if (ctx != null) {
            String adLanguage = Env.getAD_Language(ctx);
            if (adLanguage != null && !adLanguage.isBlank()) {
                Language lang = Language.getLanguage(adLanguage);
                String langName = lang != null ? lang.getName() : adLanguage;
                log.warning("[LANGUAGE] Priority 2: User login language -> " + langName + " (" + adLanguage + ")");
                return adLanguage;
            } else {
                log.warning("[LANGUAGE] Priority 2: User login language is null/blank");
            }

            // 3. Use tenant/client language
            int clientId = Env.getAD_Client_ID(ctx);
            if (clientId > 0) {
                try {
                    MClient client = MClient.get(ctx, clientId);
                    if (client != null) {
                        String clientLang = client.getAD_Language();
                        if (clientLang != null && !clientLang.isBlank()) {
                            Language lang = Language.getLanguage(clientLang);
                            String langName = lang != null ? lang.getName() : clientLang;
                            log.warning("[LANGUAGE] Priority 3: Tenant/Client language -> " + langName + " (" + clientLang + ")");
                            return clientLang;
                        } else {
                            log.warning("[LANGUAGE] Priority 3: Client language is null/blank for client " + clientId);
                        }
                    } else {
                        log.warning("[LANGUAGE] Priority 3: Client not found for ID " + clientId);
                    }
                } catch (Exception e) {
                    log.warning("[LANGUAGE] Priority 3: Error loading client " + clientId + ": " + e.getMessage());
                }
            } else {
                log.warning("[LANGUAGE] Priority 3: Client ID is 0 or negative");
            }
        } else {
            log.warning("[LANGUAGE] Priority 2-3: Context is null");
        }

        // 4. Final fallback to English
        log.warning("[LANGUAGE] Priority 4: Final fallback -> English (" + DEFAULT_LANGUAGE + ")");
        return DEFAULT_LANGUAGE;
    }

    /**
     * Detect if user message contains a language change request.
     *
     * <p>Supported patterns include:</p>
     * <ul>
     *   <li>"respond in German"</li>
     *   <li>"switch to Spanish"</li>
     *   <li>"auf Deutsch"</li>
     *   <li>"en español"</li>
     *   <li>"en français"</li>
     * </ul>
     *
     * <p>Uses both pattern matching and iDempiere's Language.getLanguage()
     * for maximum flexibility.</p>
     *
     * @param userMessage The user's message
     * @return Optional containing the detected language code, or empty if no change requested
     */
    public Optional<String> detectLanguageChangeRequest(String userMessage) {
        if (userMessage == null || userMessage.isBlank()) {
            return Optional.empty();
        }

        for (Pattern pattern : LANGUAGE_CHANGE_PATTERNS) {
            Matcher matcher = pattern.matcher(userMessage);
            if (matcher.find()) {
                String languageName = matcher.group(1).toLowerCase();

                // Try language map first (includes database-loaded languages)
                String langCode = getLanguageMap().get(languageName);
                if (langCode != null) {
                    log.warning("[LANGUAGE] Detected language change request: '" + languageName + "' -> " + langCode);
                    return Optional.of(langCode);
                }

                // Try iDempiere's Language.getLanguage() as fallback
                // This handles AD_Language codes, ISO codes, and display names
                Language lang = Language.getLanguage(languageName);
                if (lang != null && !lang.getAD_Language().equals("en_US") || languageName.equals("english") || languageName.equals("en")) {
                    log.warning("[LANGUAGE] Detected language change via Language.getLanguage(): '" + languageName + "' -> " + lang.getAD_Language());
                    return Optional.of(lang.getAD_Language());
                }

                // the unrecognised word is the user's text: log its length only
                log.warning("[LANGUAGE] Unrecognized language name in a change request (" + languageName.length() + " characters)");
            }
        }

        return Optional.empty();
    }

    /**
     * Detect the language of the input text based on character patterns and common words.
     * This is used to automatically set the session language based on the first user message.
     *
     * <p>Detection priority:</p>
     * <ol>
     *   <li>Script-based detection (Cyrillic, CJK, Arabic, Hebrew, Thai, etc.)</li>
     *   <li>Diacritic patterns for European languages</li>
     *   <li>Common word patterns</li>
     * </ol>
     *
     * @param text The input text to analyze
     * @return Optional containing the detected language code, or empty if cannot determine
     */
    public Optional<String> detectInputLanguage(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }

        // the user's text stays out of the log: only its length
        log.warning("[LANGUAGE] Detecting input language from a text of " + text.length() + " characters");
        String normalized = text.toLowerCase().trim();

        // 1. Script-based detection (non-Latin scripts are distinctive)
        if (containsCyrillic(normalized)) {
            // Could be Russian, Ukrainian, Bulgarian, Serbian...
            // Default to Russian as most common
            return Optional.of("ru_RU");
        }
        // before CJK: Japanese mixes kanji with kana, Chinese has no kana
        if (containsJapaneseKana(normalized)) {
            return Optional.of("ja_JP");
        }
        if (containsCJK(normalized)) {
            // Simplified Chinese most common in business context
            return Optional.of("zh_CN");
        }
        if (containsArabic(normalized)) {
            return Optional.of("ar_SA");
        }
        if (containsHebrew(normalized)) {
            return Optional.of("he_IL");
        }
        if (containsThai(normalized)) {
            return Optional.of("th_TH");
        }
        if (containsKorean(normalized)) {
            return Optional.of("ko_KR");
        }
        if (containsGreek(normalized)) {
            return Optional.of("el_GR");
        }

        // 2. Latin-script languages
        // Priority: Check English FIRST before other Latin languages to avoid false positives

        // English - check common words EARLY to prevent false positives with other languages
        if (normalized.matches(".*\\b(the|this|that|these|those|find|top|customer|customers|order|orders|product|products|" +
                "is|are|was|were|have|has|had|do|does|did|will|would|could|should|can|may|must|" +
                "what|where|when|why|how|hello|hi|please|thank|thanks|my|your)\\b.*")) {
            log.warning("[LANGUAGE] Detected English from text patterns");
            return Optional.of("en_US");
        }

        // 3. Other Latin-script languages - check diacritics and distinctive words

        // Slovak and Czech share words (prosím, dobrý, kde, je, má, máme): distinctive letters and words decide
        // first, a message with only shared words stays Slovak.
        // Slovak-specific letters (ľ, ĺ, ŕ, ô, ...)
        if (normalized.matches(".*[ľĺŕťďňô].*")) {
            return Optional.of("sk_SK");
        }
        // Czech-specific letters (ř, ů, ě)
        if (normalized.matches(".*[řůě].*")) {
            return Optional.of("cs_CZ");
        }
        if (normalized.matches(".*\\b(nie|áno|ďakujem|deň|ako|čo|kedy|prečo|som|sú|chcem|potrebujem)\\b.*")) {
            return Optional.of("sk_SK");
        }
        if (normalized.matches(".*\\b(ano|ne|děkuji|jak|co|kdy|proč|jsem|jsou|chci|potřebuji)\\b.*")) {
            return Optional.of("cs_CZ");
        }
        if (normalized.matches(".*\\b(prosím|dobrý|kde|je|má|máme)\\b.*")) {
            return Optional.of("sk_SK");
        }

        // Polish-specific patterns (ł, ń, ś, ź, ż, ó, ą, ę)
        if (normalized.matches(".*[łńśźżąę].*") ||
            normalized.matches(".*\\b(tak|nie|proszę|dziękuję|dzień|dobry|jak|co|gdzie|kiedy|dlaczego|jestem|jest|są|chcę|potrzebuję)\\b.*")) {
            return Optional.of("pl_PL");
        }

        // Hungarian-specific patterns (ő, ű)
        if (normalized.matches(".*[őű].*") ||
            normalized.matches(".*\\b(igen|nem|kérem|köszönöm|szép|napot|hogy|mi|hol|mikor|miért|vagyok|van|szeretnék|kell)\\b.*")) {
            return Optional.of("hu_HU");
        }

        // Romanian-specific patterns (ș, ț, ă, â, î)
        if (normalized.matches(".*[șțăâî].*") ||
            normalized.matches(".*\\b(da|nu|vă rog|mulțumesc|bună|ziua|cum|ce|unde|când|de ce|sunt|este|vreau|trebuie)\\b.*")) {
            return Optional.of("ro_RO");
        }

        // German-specific patterns (ß, ä, ö, ü with German words)
        if (normalized.matches(".*ß.*") ||
            normalized.matches(".*\\b(ich|du|sie|wir|ihr|ist|sind|haben|werden|können|möchten|bitte|danke|guten|tag|hallo|wie|was|wo|wann|warum)\\b.*")) {
            return Optional.of("de_DE");
        }

        // French-specific patterns (ç, œ, and common words)
        if (normalized.matches(".*[çœ].*") ||
            normalized.matches(".*\\b(je|tu|il|elle|nous|vous|ils|elles|suis|est|sont|avons|avez|ont|merci|bonjour|comment|quoi|où|quand|pourquoi)\\b.*")) {
            return Optional.of("fr_FR");
        }

        // Spanish-specific patterns (ñ, ¿, ¡)
        if (normalized.matches(".*[ñ¿¡].*") ||
            normalized.matches(".*\\b(yo|tú|él|ella|nosotros|ustedes|ellos|soy|es|son|tengo|tiene|tienen|gracias|hola|cómo|qué|dónde|cuándo|por qué)\\b.*")) {
            return Optional.of("es_ES");
        }

        // Italian-specific patterns
        if (normalized.matches(".*\\b(io|tu|lui|lei|noi|voi|loro|sono|è|siamo|sono|ho|ha|hanno|grazie|ciao|buongiorno|come|cosa|dove|quando|perché)\\b.*")) {
            return Optional.of("it_IT");
        }

        // Portuguese-specific patterns (ã, õ)
        if (normalized.matches(".*[ãõ].*") ||
            normalized.matches(".*\\b(eu|tu|ele|ela|nós|vocês|eles|sou|é|somos|são|tenho|tem|têm|obrigado|olá|como|que|onde|quando|por que)\\b.*")) {
            return Optional.of("pt_BR");
        }

        // Dutch-specific patterns
        if (normalized.matches(".*\\b(ik|jij|hij|zij|wij|jullie|zij|ben|is|zijn|heb|heeft|hebben|dank|hallo|goedendag|hoe|wat|waar|wanneer|waarom)\\b.*")) {
            return Optional.of("nl_NL");
        }

        // Swedish-specific patterns (å, ä, ö with Swedish words)
        if (normalized.matches(".*[åäö].*") && normalized.matches(".*\\b(jag|du|han|hon|vi|ni|de|är|har|tack|hej|hur|vad|var|när|varför)\\b.*")) {
            return Optional.of("sv_SE");
        }

        // Norwegian-specific patterns
        if (normalized.matches(".*\\b(jeg|du|han|hun|vi|dere|de|er|har|takk|hei|hvordan|hva|hvor|når|hvorfor)\\b.*")) {
            return Optional.of("no_NO");
        }

        // Danish-specific patterns
        if (normalized.matches(".*\\b(jeg|du|han|hun|vi|i|de|er|har|tak|hej|hvordan|hvad|hvor|hvornår|hvorfor)\\b.*")) {
            return Optional.of("da_DK");
        }

        // Finnish-specific patterns (double vowels, ä, ö, distinctive endings)
        // NOTE: Removed short words that conflict with English (me, te, he, on)
        if (normalized.matches(".*[äö]{2,}.*") || // Double ä or ö
            normalized.matches(".*\\b(minä|sinä|hän|olen|olemme|kiitos|miten|mitä|missä|milloin|miksi|" +
                "ylivoimaisesti|miljoonan|euron|myynnillä|tilauksella|lähes|asiakas|suurin)\\b.*")) {
            log.warning("[LANGUAGE] Detected Finnish from word patterns");
            return Optional.of("fi_FI");
        }

        // Turkish-specific patterns (ı, ğ, ş)
        if (normalized.matches(".*[ığş].*") ||
            normalized.matches(".*\\b(ben|sen|o|biz|siz|onlar|var|yok|teşekkür|merhaba|nasıl|ne|nerede|ne zaman|neden)\\b.*")) {
            return Optional.of("tr_TR");
        }

        // Croatian/Serbian Latin-specific patterns (č, ć, đ, š, ž)
        if (normalized.matches(".*[čćđšž].*") && !normalized.matches(".*[ľĺŕťň].*")) {
            // Croatian more common in business
            return Optional.of("hr_HR");
        }

        // Slovenian-specific patterns
        if (normalized.matches(".*\\b(jaz|ti|ona|mi|vi|oni|sem|smo|so|hvala|zdravo|kako|kaj|kje|kdaj|zakaj)\\b.*")) {
            return Optional.of("sl_SI");
        }

        // Cannot determine (e.g. a short greeting): the caller falls back to the login or tenant language, as designed,
        // and says so (AIService). Not an error; the user's text stays out of the server log.
        log.warning("[LANGUAGE] No language detected in a text of " + normalized.length() + " characters");
        return Optional.empty();
    }

    // Helper methods for script detection

    private boolean containsCyrillic(String text) {
        boolean result = text.matches(".*[\\u0400-\\u04FF].*");
        if (result) log.warning("[LANGUAGE] Detected Cyrillic script -> ru_RU");
        return result;
    }

    private boolean containsCJK(String text) {
        boolean result = text.matches(".*[\\u4E00-\\u9FFF\\u3400-\\u4DBF].*");
        if (result) log.warning("[LANGUAGE] Detected CJK script -> zh_CN");
        return result;
    }

    private boolean containsArabic(String text) {
        return text.matches(".*[\\u0600-\\u06FF].*");
    }

    private boolean containsHebrew(String text) {
        return text.matches(".*[\\u0590-\\u05FF].*");
    }

    private boolean containsThai(String text) {
        return text.matches(".*[\\u0E00-\\u0E7F].*");
    }

    private boolean containsJapaneseKana(String text) {
        return text.matches(".*[\\u3040-\\u309F\\u30A0-\\u30FF].*");
    }

    private boolean containsKorean(String text) {
        return text.matches(".*[\\uAC00-\\uD7AF\\u1100-\\u11FF].*");
    }

    private boolean containsGreek(String text) {
        return text.matches(".*[\\u0370-\\u03FF].*");
    }

    /**
     * Set override language for a chat session.
     *
     * @param chatId Chat ID
     * @param languageCode Language code (e.g., "de_DE")
     */
    public void setOverrideLanguage(int chatId, String languageCode) {
        if (languageCode != null && !languageCode.isBlank()) {
            // Check if there was a previous override
            String previousOverride = sessionOverrides.get(chatId);

            sessionOverrides.put(chatId, languageCode);
            Language lang = Language.getLanguage(languageCode);
            String langName = lang != null ? lang.getName() : languageCode;

            if (previousOverride != null && !previousOverride.equals(languageCode)) {
                // Language switch detected!
                Language prevLang = Language.getLanguage(previousOverride);
                String prevLangName = prevLang != null ? prevLang.getName() : previousOverride;

                log.warning("[LANGUAGE] ========================================");
                log.warning("[LANGUAGE] WARN: LANGUAGE SWITCH DETECTED");
                log.warning("[LANGUAGE] Chat ID: " + chatId);
                log.warning("[LANGUAGE] Previous: " + prevLangName + " (" + previousOverride + ")");
                log.warning("[LANGUAGE] Current:  " + langName + " (" + languageCode + ")");
                log.warning("[LANGUAGE] ========================================");
            } else if (previousOverride == null) {
                // First time setting override
                log.warning("[LANGUAGE] Override set for chat " + chatId + ": " + languageCode + " (" + langName + ")");
            } else {
                // Same language, no change
                log.warning("[LANGUAGE] Override confirmed for chat " + chatId + ": " + languageCode + " (" + langName + ")");
            }
        }
    }

    /**
     * Clear override language for a chat session.
     *
     * @param chatId Chat ID
     */
    public void clearOverrideLanguage(int chatId) {
        String removed = sessionOverrides.remove(chatId);
        if (removed != null) {
            log.fine("Language override cleared for chat " + chatId);
        }
    }

    /**
     * Check if a chat has an override language set.
     *
     * @param chatId Chat ID
     * @return true if override is set
     */
    public boolean hasOverrideLanguage(int chatId) {
        return sessionOverrides.containsKey(chatId);
    }

    /**
     * Get the override language for a chat, if set.
     *
     * @param chatId Chat ID
     * @return Optional containing the override language code, or empty
     */
    public Optional<String> getOverrideLanguage(int chatId) {
        return Optional.ofNullable(sessionOverrides.get(chatId));
    }

    /**
     * Build language instruction for system prompt.
     *
     * @param languageCode The language code
     * @return Language instruction text for system prompt
     */
    public String buildLanguageInstruction(String languageCode) {
        if (languageCode == null || languageCode.isBlank()) {
            return "";
        }

        Language language = Language.getLanguage(languageCode);
        if (language == null) {
            log.fine("Unknown language code: " + languageCode);
            return "";
        }

        return "## CRITICAL LANGUAGE REQUIREMENT - HIGHEST PRIORITY\n\n" +
               "**MANDATORY:** You MUST respond EXCLUSIVELY and COMPLETELY in **" + language.getName() + "** (" + language.getLanguageCode() + ").\n\n" +
               "This is NON-NEGOTIABLE and applies to:\n" +
               "- ALL explanations and descriptions\n" +
               "- ALL questions you ask the user\n" +
               "- ALL suggestions and recommendations\n" +
               "- ALL data summaries and analysis\n" +
               "- ALL error messages and warnings\n" +
               "- ALL introductory and concluding statements\n\n" +
               "ONLY EXCEPTION: Technical identifiers (table names like 'C_Order', column names like 'DocumentNo', " +
               "SQL keywords, ERP process names, window names) remain in English for technical accuracy.\n\n" +
               "DO NOT mix languages - user speaks " + language.getName() + ", you respond in " + language.getName() + ".\n" +
               "DO NOT default to English - this is explicitly forbidden.\n" +
               "DO NOT explain in English - everything in " + language.getName() + ".\n\n" +
               "If user requests language change, acknowledge and switch immediately.";
    }

    /**
     * Get language instruction for a session.
     * Convenience method combining getSessionLanguage and buildLanguageInstruction.
     *
     * @param ctx iDempiere context
     * @param chatId Chat ID
     * @return Language instruction text
     */
    public String getLanguageInstruction(Properties ctx, int chatId) {
        String langCode = getSessionLanguage(ctx, chatId);
        return buildLanguageInstruction(langCode);
    }

    /**
     * Get the Language object for a session.
     *
     * @param ctx iDempiere context
     * @param chatId Chat ID
     * @return Language object or null
     */
    public Language getLanguage(Properties ctx, int chatId) {
        String langCode = getSessionLanguage(ctx, chatId);
        return Language.getLanguage(langCode);
    }

    /**
     * Get acknowledgment message for language change.
     *
     * @param languageCode The new language code
     * @return Acknowledgment message in the new language
     */
    public String getLanguageChangeAcknowledgment(String languageCode) {
        Language language = Language.getLanguage(languageCode);
        if (language == null) {
            return "Language changed.";
        }

        // Provide acknowledgment in the target language
        String langName = language.getName();
        switch (languageCode) {
            case "de_DE":
            case "de_CH":
            case "de_AT":
                return "Verstanden! Ich werde jetzt auf Deutsch antworten.";
            case "es_ES":
            case "es_MX":
            case "es_AR":
                return "¡Entendido! Ahora responderé en español.";
            case "fr_FR":
            case "fr_CA":
            case "fr_BE":
                return "Compris ! Je répondrai maintenant en français.";
            case "it_IT":
                return "Capito! Ora risponderò in italiano.";
            case "pt_BR":
            case "pt_PT":
                return "Entendido! Agora vou responder em português.";
            case "nl_NL":
            case "nl_BE":
                return "Begrepen! Ik zal nu in het Nederlands antwoorden.";
            case "pl_PL":
                return "Rozumiem! Teraz będę odpowiadać po polsku.";
            case "ru_RU":
                return "Понял! Теперь я буду отвечать на русском языке.";
            case "sk_SK":
                return "Rozumiem! Teraz budem odpovedať po slovensky.";
            case "cs_CZ":
                return "Rozumím! Nyní budu odpovídat česky.";
            case "hu_HU":
                return "Értem! Most magyarul fogok válaszolni.";
            default:
                return "Understood! I will now respond in " + langName + ".";
        }
    }

    /**
     * Clear all session overrides (for cleanup or testing).
     */
    public void clearAllOverrides() {
        int count = sessionOverrides.size();
        sessionOverrides.clear();
        log.info("Cleared " + count + " language overrides");
    }

    /**
     * Get the number of active session overrides.
     *
     * @return Number of active overrides
     */
    public int getActiveOverrideCount() {
        return sessionOverrides.size();
    }

    /**
     * Log all active session overrides for debugging.
     * Useful for troubleshooting language issues.
     */
    public void logActiveOverrides() {
        if (sessionOverrides.isEmpty()) {
            log.warning("[LANGUAGE] No active session overrides");
            return;
        }

        log.warning("[LANGUAGE] ========================================");
        log.warning("[LANGUAGE] ACTIVE SESSION OVERRIDES: " + sessionOverrides.size());
        log.warning("[LANGUAGE] ========================================");

        for (Map.Entry<Integer, String> entry : sessionOverrides.entrySet()) {
            int chatId = entry.getKey();
            String langCode = entry.getValue();
            Language lang = Language.getLanguage(langCode);
            String langName = lang != null ? lang.getName() : langCode;

            log.warning("[LANGUAGE]   Chat " + chatId + ": " + langName + " (" + langCode + ")");
        }

        log.warning("[LANGUAGE] ========================================");
    }
}
