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
package com.cloudempiere.ai.component;

import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposals;
import com.cloudempiere.ai.provider.langchain4j.AIAccessDeniedException;
import com.cloudempiere.ai.settings.AISettings;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.stream.Collectors;

import org.adempiere.webui.apps.AEnv;
import org.adempiere.webui.component.Combobox;
import org.adempiere.webui.theme.ThemeManager;
import org.adempiere.webui.util.ZKUpdateUtil;
import org.compiere.model.MChat;
import org.compiere.model.MChatEntry;
import org.compiere.model.MQuery;
import org.compiere.model.MTable;
import org.compiere.model.MUser;
import org.compiere.Adempiere;
import org.compiere.util.CLogger;
import org.compiere.util.DisplayType;
import org.compiere.util.Env;
import org.compiere.util.Msg;
import org.compiere.util.Util;
import org.json.JSONArray;
import org.json.JSONObject;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.zkoss.zk.ui.Component;
import org.zkoss.zk.ui.Desktop;
import org.zkoss.zk.ui.Executions;
import org.zkoss.zk.ui.event.Event;
import org.zkoss.zk.ui.event.EventListener;
import org.zkoss.zk.ui.event.Events;
import org.zkoss.zk.ui.util.Clients;
import org.zkoss.zul.Button;
import org.zkoss.zul.Comboitem;
import org.zkoss.zul.Div;
import org.zkoss.zul.Hlayout;
import org.zkoss.zul.Html;
import org.zkoss.zul.Textbox;
import org.zkoss.zul.Timer;
import org.zkoss.zul.Vlayout;

import com.cloudempiere.ai.context.AIContextProviderRegistry;
import com.cloudempiere.ai.context.ContextParameters;
import com.cloudempiere.ai.context.IAIContextProvider;
import com.cloudempiere.ai.error.AIErrorHandler;
import com.cloudempiere.ai.error.AIErrorHandler.AIErrorResult;
import com.cloudempiere.ai.health.AIPluginHealthService;
import com.cloudempiere.ai.health.AIUIService;
import com.cloudempiere.ai.health.Result;
import com.cloudempiere.ai.model.MAIChat;
import com.cloudempiere.ai.model.MAIChatEntry;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.dto.AIStreamCallback;
import com.cloudempiere.ai.provider.langchain4j.AIService;
import com.cloudempiere.ai.provider.langchain4j.AIService.ChatResult;
import com.cloudempiere.ai.provider.langchain4j.IAIService;
import com.cloudempiere.ai.util.AuthorisedUserContext;

/**
 * AI Chat Widget Component
 * Provides a simple chat interface for AI interactions
 * Persists conversation using CM_Chat and CM_ChatEntry tables
 *
 * @author Cloudempiere
 */
public class AIChatWidget extends Div implements EventListener<Event> {

	// TEMPORARILY DISABLED - ChatAccess stub until ChatAccessService is implemented (ADR-036)
	// This allows code to compile without the real access control service
	private enum ChatAccess {
		NONE, READ, WRITE, OWNER
	}

	// TEMPORARILY DISABLED - Stub service until ChatAccessService is implemented (ADR-036)
	private static class ChatAccessServiceStub {
		public ChatAccess getAccess(Properties ctx, MChat chat) {
			return ChatAccess.OWNER; // Stub: always return owner access
		}
		public java.util.List<MChat> getSharedChats(Properties ctx, String trxName) {
			return java.util.Collections.emptyList(); // Stub: no shared chats
		}
	}

	private static ChatAccessServiceStub getChatAccessServiceStub() {
		return new ChatAccessServiceStub();
	}

	private static final long serialVersionUID = 1L;
	private static final CLogger log = CLogger.getCLogger(AIChatWidget.class);

	/** Custom event name for zoom requests */
	public static final String ON_ZOOM = "onZoom";

	/** Messages container (scrollable) */
	private Vlayout messagesContainer;

	/** Input textbox */
	private Textbox inputBox;

	/** Send button */
	private Button sendButton;

	/** Stop button (cancels in-progress AI request) */
	private Button stopButton;

	/** Current async request (for cancellation) */
	private volatile CompletableFuture<?> currentRequest;

	/** Flag indicating if the current request was cancelled (atomic for thread-safety) */
	private final java.util.concurrent.atomic.AtomicBoolean requestCancelled = new java.util.concurrent.atomic.AtomicBoolean(false);

	/** Flag indicating if streaming is in progress */
	private volatile boolean streamingInProgress = false;

	/** Lock for thread management operations to prevent race conditions */
	private final Object threadLock = new Object();

	/** Current streaming message component (for cancellation) */
	private volatile AIChatStreamingMessage currentStreamingMessage;

	/** Clear chat button */
	private Button clearButton;

	/** New thread button */
	private Button newThreadButton;

	/** Thread selector dropdown (for switching between conversation threads) */
	private Combobox threadSelector;

	/** Loading indicator */
	private Html loadingIndicator;

	/** Current thread root ID (first message ID in current thread) */
	private int currentThreadRootId = 0;

	/** Current chat instance */
	private MChat chat;

	/** Date formatter for timestamps */
	private SimpleDateFormat dateFormat;

	/** AI service (LangChain4j) */
	private AIService langchainService;

	/** The answer shows while it is written: chatStreaming of the AI settings (CLD-3146; was the JVM property ai.chat.streaming) */
	private final boolean useStreaming = AISettings.chatStreaming(Env.getCtx());

	/** Maximum messages to display (for performance) */
	private static final int MAX_MESSAGES_DISPLAY = 100;

	/** Context support enabled */
	private boolean contextEnabled = false;

	/** Current window context */
	private JSONObject currentContext;

	/** Current window number */
	private int currentWindowNo = -1;

	/** Current tab number */
	private int currentTabNo = -1;

	/** Reference to window container for tab event listening (self-managing context) */
	private Component windowContainer = null;

	/** Event listener for tab selection events (self-managing context) */
	private EventListener<Event> tabSelectionListener = null;

	/** Timer for polling tab changes (fallback when events don't fire) */
	private Timer contextPollTimer = null;

	/** Last known tab identification (for detecting changes in polling) */
	private String lastKnownTabId = null;

	/** Context indicator (if context enabled) */
	private Html contextIndicator;

	/** Session context (captured at initialization to preserve user's session info) */
	private Properties sessionCtx;

	/** CLD-2432: shown when the request has no authorised user to guard the AI's data access with (ADR-007) */
	private static final String ACCESS_DENIED_NO_USER =
		"AI access denied: no logged-in user in this session. Please log in again.";

	/** Current user's access level to the chat (ADR-036) */
	private ChatAccess currentAccess = ChatAccess.OWNER;

	/** Access indicator (shows read-only badge when applicable) */
	private Html accessIndicator;

	/**
	 * Default Constructor
	 */
	public AIChatWidget() {
		this(false);
	}

	/**
	 * Constructor with context support option
	 * @param enableContext if true, widget will use window/tab context
	 */
	public AIChatWidget(boolean enableContext) {
		super();
		this.contextEnabled = enableContext;
		init();
	}

	/**
	 * Look up the AIService via OSGi service registry.
	 *
	 * @return AIService instance, or null if no service is registered
	 */
	private static AIService lookupAIService() {
		Bundle bundle = FrameworkUtil.getBundle(AIService.class);
		if (bundle == null) {
			return null;
		}
		BundleContext ctx = bundle.getBundleContext();
		if (ctx == null) {
			return null;
		}
		ServiceReference<IAIService> ref = ctx.getServiceReference(IAIService.class);
		if (ref == null) {
			return null;
		}
		IAIService service = ctx.getService(ref);
		return (service instanceof AIService) ? (AIService) service : null;
	}

	/**
	 * Initialize the widget
	 */
	private void init() {
		setSclass("ai-chat-widget"); // CSS defined in fragment/custom.css.dsp
		ZKUpdateUtil.setVflex(this, "1");
		ZKUpdateUtil.setHflex(this, "1");
		// Styles now applied via CSS class instead of inline styles
		// See: com.cloudempiere.ai.theme/theme/default/css/fragment/custom.css.dsp

		// Capture session context at initialization (important for language, client, etc.)
		// Use Env.getCtx() which should have the session context when called from UI thread
		sessionCtx = Env.getCtx();

		// Check plugin health first (ADR-050, ADR-051: Defensive programming)
		Result<Boolean> availability = AIUIService.checkAvailability();
		if (!availability.isSuccess()) {
			showUnavailableState(availability.getMessage());
			return;
		}

		// Register zoom event listener for clickable record links
		addEventListener(ON_ZOOM, this);

		dateFormat = DisplayType.getDateFormat(DisplayType.DateTime);

		// Load Markdown rendering libraries (marked.js + Prism.js for syntax highlighting)
		loadMarkdownLibraries();

		// Note: CSS is automatically loaded via fragment/custom.css.dsp extension point
		// See: com.cloudempiere.ai.theme/theme/default/css/fragment/custom.css.dsp

		// Initialize AI service (LangChain4j) - use defensive wrapper
		Result<AIService> serviceResult = AIUIService.safeExecute(
				AIChatWidget::lookupAIService, "chat-init");
		if (!serviceResult.isSuccess()) {
			showUnavailableState(serviceResult.getMessage());
			return;
		}
		langchainService = serviceResult.getValueOrDefault(null);
		if (langchainService == null) {
			showUnavailableState(AIUIService.getDisplayStatus());
			return;
		}
		log.log(Level.FINE, "AIChatWidget initialized with LangChain4j service");

		// Context indicator (if enabled)
		if (contextEnabled) {
			contextIndicator = new Html();
			contextIndicator.setId("aiContextIndicator_" + getUuid());
			contextIndicator.setContent(
				"<div class='ai-context-indicator'>" +
				"<i class='z-icon-InfoCircle'></i> Context: <span id='contextInfo_" + getUuid() + "'>No window open</span>" +
				"</div>"
			);
			appendChild(contextIndicator);
		}

		// Access indicator (ADR-036: shows read-only badge when user has limited access)
		accessIndicator = new Html();
		accessIndicator.setId("aiAccessIndicator_" + getUuid());
		// Initially hidden - will be shown by updateAccessIndicator() if needed
		accessIndicator.setContent(buildAccessIndicatorHtml(ChatAccess.OWNER));
		appendChild(accessIndicator);

		// Thread control bar (thread selector + new thread button)
		Hlayout threadControlBar = new Hlayout();
		threadControlBar.setSclass("ai-thread-control-bar");

		// Thread selector dropdown
		threadSelector = new Combobox();
		threadSelector.setPlaceholder("Select conversation...");
		threadSelector.setSclass("ai-thread-selector");
		ZKUpdateUtil.setHflex(threadSelector, "1");
		threadSelector.setPopupWidth("100%"); // the list stays inside the panel; long titles end in "..."
		threadSelector.addEventListener(Events.ON_SELECT, this);

		// New Thread button
		newThreadButton = new Button();
		newThreadButton.addEventListener(Events.ON_CLICK, this);
		newThreadButton.setSclass("ai-newthread-btn");
		newThreadButton.setLabel(Msg.getMsg(Env.getCtx(), "New")); // FIXME: create message
		if (ThemeManager.isUseFontIconForImage())
			newThreadButton.setIconSclass("z-icon-New");
		else
			newThreadButton.setImage(ThemeManager.getThemeResource("images/New-White.png"));
		newThreadButton.setTooltiptext("Start a new conversation thread");

		threadControlBar.appendChild(threadSelector);
		threadControlBar.appendChild(newThreadButton);
		appendChild(threadControlBar);

		// Messages area (scrollable) - flex-grow to fill available space
		messagesContainer = new Vlayout();
		messagesContainer.setSclass("ai-messages");
		ZKUpdateUtil.setVflex(messagesContainer, "1");
				appendChild(messagesContainer);

		// Loading indicator (hidden by default)
		loadingIndicator = new Html();
		loadingIndicator.setContent("<div class='ai-loading-container'>" +
			"<div class='ai-loading-content'>" +
			"<div class='ai-loading-avatar'></div>" +
			"<span class='ai-loading-text'>" +
			"<i>" + Msg.getMsg(Env.getCtx(), "AIThinking") + "</i></span></div></div>");
		messagesContainer.appendChild(loadingIndicator);

		// Input area - stays at bottom (flex-shrink: 0)
		Hlayout inputArea = new Hlayout();
		inputArea.setSclass("ai-input-area");

		inputBox = new Textbox();
		inputBox.setSclass("ai-input-box");
		inputBox.setPlaceholder(Msg.getMsg(Env.getCtx(), "AIChatPlaceholder"));
		ZKUpdateUtil.setHflex(inputBox, "1");
		inputBox.setRows(1);
		inputBox.setMultiline(false);
		inputBox.addEventListener(Events.ON_OK, this); // Enter key to send

		// Button container - holds send/stop buttons in same position
		Div buttonContainer = new Div();
		buttonContainer.setSclass("ai-button-container");

		sendButton = new Button();
		sendButton.addEventListener(Events.ON_CLICK, this);
		sendButton.setSclass("ai-send-btn");
		if (ThemeManager.isUseFontIconForImage())
			sendButton.setIconSclass("z-icon-Send-White");
		else
			sendButton.setImage(ThemeManager.getThemeResource("images/Send-White.png"));
		
		// Stop button (hidden by default, shown during AI processing)
		stopButton = new Button();
		stopButton.addEventListener(Events.ON_CLICK, this);
		stopButton.setSclass("ai-stop-btn");
		if (ThemeManager.isUseFontIconForImage())
			stopButton.setIconSclass("z-icon-Square-White");
		else
			stopButton.setImage(ThemeManager.getThemeResource("images/Cancel24.png"));
		stopButton.setSclass("ai-stop-btn ai-hidden");
		stopButton.setTooltiptext(Msg.getMsg(Env.getCtx(), "Stop"));

		buttonContainer.appendChild(sendButton);
		buttonContainer.appendChild(stopButton);

		clearButton = new Button(Msg.getMsg(Env.getCtx(), "ClearChat"));
		clearButton.addEventListener(Events.ON_CLICK, this);
		clearButton.setSclass("ai-clear-btn");
		clearButton.setTooltiptext(Msg.getMsg(Env.getCtx(), "ClearChat"));

		AIChatUpload.create(this, sessionCtx).ifPresent(upload -> {
			inputArea.setSclass("ai-input-area clde-ai-with-upload");
			inputArea.appendChild(upload);
		});
		inputArea.appendChild(inputBox);
		inputArea.appendChild(buttonContainer);
//		inputArea.appendChild(clearButton); // the clear chat button is disabled for now
		appendChild(inputArea);

		// LAZY CHAT CREATION: Don't create chat on init, wait for first message
		// This prevents NPE and cross-tenant errors on widget initialization
		loadExistingChat();
	}

	/**
	 * Load existing chat if available (lazy creation pattern - ADR-036)
	 * <p>
	 * IMPORTANT: Chat is NOT created here. Creation happens on first message submission.
	 * This prevents:
	 * 1. Cross-tenant errors when widget initializes in different tenant
	 * 2. Unnecessary chat creation for users who don't interact with AI
	 * 3. NPE when chat fails to load due to access/tenant issues
	 * <p>
	 * If no chat exists, widget shows empty state with placeholder.
	 */
	private void loadExistingChat() {
		try {
			// Try to load existing chat WITHOUT creating it (lazy creation)
			chat = MAIChat.getOrCreateGlobalChat(sessionCtx, null, true);

			if (chat == null) {
				// No chat exists yet - this is OK!
				// Widget will create one on first message submission
				log.log(Level.FINE, "No existing chat found for user " + Env.getAD_User_ID(sessionCtx) +
					" in client " + Env.getAD_Client_ID(sessionCtx) + " - will create on first message");

				// Set default access (will be re-evaluated when chat is created)
				currentAccess = ChatAccess.OWNER;

				// Update UI to show empty state
				updateAccessIndicator();
				inputBox.setPlaceholder(Msg.getMsg(sessionCtx, "AIChatPlaceholder"));
				return;
			}

			// Check user's access level (ADR-036)
			currentAccess = getChatAccessServiceStub().getAccess(sessionCtx, chat);
			log.log(Level.FINE, "Chat access level: " + currentAccess + " for chat " + chat.get_ID());

			// If no access, show error and disable input
			if (currentAccess == ChatAccess.NONE) {
				log.warning("User has no access to chat " + chat.get_ID());
				inputBox.setDisabled(true);
				sendButton.setDisabled(true);
				Clients.showNotification(
					Msg.getMsg(sessionCtx, "AccessCannotRead"),
					"error", this, "middle_center", 5000);
				return;
			}

			// Update UI based on access level
			updateAccessIndicator();

			// Load thread list and select most recent thread
			loadThreadList();

			// Render messages for current thread
			renderMessages();
		} catch (Exception e) {
			log.log(Level.SEVERE, "Failed to load chat", e);
			// Don't fail initialization - user can still start new chat
			inputBox.setPlaceholder(Msg.getMsg(sessionCtx, "AIChatPlaceholder"));
		}
	}

	/**
	 * Render all messages from chat (filtered by current thread)
	 */
	private void renderMessages() {
		// Clear existing messages (but keep loading indicator)
		// Collect children first to avoid ConcurrentModificationException
		List<Component> toRemove = messagesContainer.getChildren().stream()
			.filter(c -> c != loadingIndicator)
			.collect(Collectors.toList());
		toRemove.forEach(c -> c.detach());

		if (chat == null) {
			return;
		}

		MChatEntry[] entries = chat.getEntries(true);

		// Filter messages by current thread
		List<MChatEntry> threadEntries = getThreadEntries(entries, currentThreadRootId);

		// Limit number of messages displayed for performance
		int startIndex = Math.max(0, threadEntries.size() - MAX_MESSAGES_DISPLAY);

		for (int i = startIndex; i < threadEntries.size(); i++) {
			MChatEntry entry = threadEntries.get(i);
			if (entry.isActive()) {
				renderMessage(entry);
			}
		}

		// Scroll to bottom after rendering - use longer delay for initial load
		Clients.evalJavaScript(
			"setTimeout(function(){" +
			"var el=document.querySelector('.ai-messages');" +
			"if(el)el.scrollTop=el.scrollHeight;" +
			"}, 600);"
		);
	}

	/**
	 * Get all entries for a specific thread (root message and all its children)
	 * @param allEntries all chat entries
	 * @param threadRootId root message ID (0 for new thread - shows nothing)
	 * @return list of entries in this thread
	 */
	private List<MChatEntry> getThreadEntries(MChatEntry[] allEntries, int threadRootId) {
		List<MChatEntry> threadEntries = new ArrayList<>();

		if (threadRootId == 0) {
			// New thread - show nothing
			return threadEntries;
		}

		// Add root message
		MChatEntry rootEntry = null;
		for (MChatEntry entry : allEntries) {
			if (entry.getCM_ChatEntry_ID() == threadRootId) {
				rootEntry = entry;
				threadEntries.add(entry);
				break;
			}
		}

		if (rootEntry == null) {
			return threadEntries;
		}

		// Add all child messages (messages with this root as parent)
		// We only support one level: root + children (no grandchildren)
		for (MChatEntry entry : allEntries) {
			if (entry.getCM_ChatEntry_ID() != threadRootId &&
				entry.getCM_ChatEntryParent_ID() == threadRootId) {
				threadEntries.add(entry);
			}
		}

		return threadEntries;
	}

	/**
	 * Render a single message
	 * @param entry chat entry
	 */
	private void renderMessage(MChatEntry entry) {
		boolean isAI = isAIMessage(entry);

		// Add divider before message (except for first message)
		if (messagesContainer.getChildren().size() > 1) { // More than just loading indicator
			Html divider = new Html();
			divider.setContent("<div class='ai-message-divider'></div>");
			messagesContainer.insertBefore(divider, loadingIndicator);
		}

		Div msgDiv = new Div();
		msgDiv.setSclass(isAI ? "ai-message" : "user-message");

		// Updated styling based on Figma design screenshot (scaled to 12px base font)
		if (isAI) {
			msgDiv.setSclass((msgDiv.getSclass() != null ? msgDiv.getSclass() : "") + " ai-message-content");
		} else {
			msgDiv.setSclass((msgDiv.getSclass() != null ? msgDiv.getSclass() : "") + " user-message-content");
		}

		Html content = new Html();
		content.setContent(formatMessage(entry, isAI));
		msgDiv.appendChild(content);

		// Insert before loading indicator
		messagesContainer.insertBefore(msgDiv, loadingIndicator);
	}

	/**
	 * Format message HTML
	 * @param entry chat entry
	 * @param isAI true if AI message
	 * @return formatted HTML
	 */
	private String formatMessage(MChatEntry entry, boolean isAI) {
		StringBuilder sb = new StringBuilder();

		// Message header based on Figma design (scaled to 12px base)
		if (isAI) {
			// AI message header with logo and assistant name
			sb.append("<div class='ai-message-header'>");
			sb.append("<img src='");
			// Use Executions.encodeURL to convert ZK ~./ resource path to browser-accessible URL
			String logoUrl = ThemeManager.THEME_PATH_PREFIX+ThemeManager.getTheme()+"/images/clde-logo-icon-vector.svg";
			sb.append(Executions.encodeURL(logoUrl));
			sb.append("' class='ai-message-header-logo'/>");
			sb.append("<span class='ai-message-header-name'>");
			sb.append(Util.maskHTML(getUserName(entry), true));
			sb.append("</span></div>");
		}

		// Message body with updated typography (scaled to 12px base)
		sb.append("<div class='");
		sb.append(isAI ? "ai-message-body" : "user-message-body");
		sb.append("'>");

		// Declare messageText for use in copy button (user messages only)
		String messageText = null;

		if (isAI) {
			// AI messages: Try ContentHTML first, fallback to CharacterData
			MAIChatEntry aiEntry = (entry instanceof MAIChatEntry) ?
				(MAIChatEntry) entry :
				new MAIChatEntry(entry.getCtx(), entry.getCM_ChatEntry_ID(), entry.get_TrxName());

			String contentHtml = aiEntry.getContentHTML();

			if (contentHtml != null && !contentHtml.trim().isEmpty()) {
				// NEW format: Use pre-rendered HTML from ContentHTML field
				log.log(Level.FINE, "[RELOAD-DISPLAY] Using ContentHTML | length: " + contentHtml.length());
				sb.append(contentHtml);
			} else {
				// LEGACY format: Render markdown from CharacterData
				String messageMarkdown = entry.getCharacterData();
				if (messageMarkdown != null && !messageMarkdown.trim().isEmpty()) {
					log.log(Level.FINE, "[RELOAD-RENDER] Rendering legacy markdown from CharacterData | length: " +
							messageMarkdown.length());

					// Get user's locale for number formatting in tables
					java.util.Locale userLocale = org.compiere.util.Env.getLanguage(sessionCtx).getLocale();

					// Delegate to unified renderer (single source of truth)
					// This handles: whitespace normalization, function call removal, table rendering,
					// zoom link processing, and markdown parsing
					String renderedHtml = com.cloudempiere.ai.util.AIMessageRenderer.render(
						messageMarkdown, sessionCtx, getUuid(), userLocale);

					sb.append(renderedHtml);
				}
			}
		} else {
			// User messages: Escape HTML for security, but preserve line breaks
			messageText = entry.getCharacterData();
			if (messageText != null) {
				String escaped = Util.maskHTML(messageText, true);
				// Convert newlines to <br> tags
				escaped = escaped.replace("\n", "<br/>");
				sb.append(escaped);
			}
		}

		sb.append("</div>");

		// Add copy button for user messages (based on screenshot, scaled to 12px base)
		if (!isAI) {
			// the text as a string literal that cannot end the onclick attribute (ChatScripts)
			String jsText = ChatScripts.jsString(messageText != null ? messageText : "");

			sb.append("<div class='ai-copy-button-container'>");
			sb.append("<div class='ai-copy-button' onclick=\"(function(btn){");
			sb.append("var orig=btn.innerHTML;");
			sb.append("navigator.clipboard.writeText(").append(jsText).append(").then(function(){");
			sb.append("btn.innerHTML='<span class=\\'ai-copy-success\\'>Copied!</span>';");
			sb.append("setTimeout(function(){btn.innerHTML=orig;},2000);");
			sb.append("}).catch(function(err){console.error('Copy failed:',err);});");
			sb.append("})(this);\">");
			if (ThemeManager.isUseFontIconForImage()) {
				sb.append("<i class='z-icon-Copy ai-copy-icon'></i>");
			} else {
				sb.append("<img src='");
				sb.append(ThemeManager.getThemeResource("images/Copy.png"));
				sb.append("' class='ai-copy-icon'/>");
			}
			sb.append("<span class='ai-copy-text'>Copy</span>");
			sb.append("</div></div>");
		}

		return sb.toString();
	}

	/**
	 * Check if message is from AI
	 * @param entry chat entry
	 * @return true if AI message
	 */
	private boolean isAIMessage(MChatEntry entry) {
		// If it's an MAIChatEntry, use the isAIResponse method
		if (entry instanceof MAIChatEntry) {
			return ((MAIChatEntry) entry).isAIResponse();
		}

		// Fallback: check if AD_User_ID of chat entry is different from current user
		int currentUser = Env.getAD_User_ID(sessionCtx);
		return entry.getAD_User_ID() != currentUser;
	}

	/**
	 * Get user name for display
	 * @param entry chat entry
	 * @return user name
	 */
	private String getUserName(MChatEntry entry) {
		MUser user = MUser.get(sessionCtx, entry.getAD_User_ID());

		if (isAIMessage(entry)) {
			// Return the actual AI user's name from the provider
			return user != null ? user.getName() : "AI Assistant"; // FIXME: create message
		}

		return user != null ? user.getName() : "User"; // FIXME: create message
	}

	/**
	 * Scroll messages container to bottom
	 */
	private void scrollToBottom() {
		Clients.evalJavaScript(
			"setTimeout(function(){" +
			"var el=document.querySelector('.ai-messages');" +
			"if(el)el.scrollTop=el.scrollHeight;" +
			"}, 200);"
		);
	}

	/**
	 * Show loading indicator
	 */
	private void showLoading() {
		loadingIndicator.setContent("<div class='ai-loading-container'>" +
			"<div class='ai-loading-content'>" +
			"<div class='ai-loading-avatar'></div>" +
			"<span class='ai-loading-text'>" +
			"<i>" + Msg.getMsg(Env.getCtx(), "AIThinking") + "</i></span></div></div>");
		scrollToBottom();
	}

	/**
	 * Hide loading indicator
	 */
	private void hideLoading() {
		loadingIndicator.setContent("<div class='ai-loading-container ai-hidden'></div>");
	}

	/**
	 * Event handler
	 */
	@Override
	public void onEvent(Event event) throws Exception {
		if (event.getTarget() == sendButton ||
			(event.getTarget() == inputBox && event.getName().equals(Events.ON_OK))) {
			sendMessage();
		} else if (event.getTarget() == stopButton) {
			// Stop button click - cancel if streaming is in progress
			if (streamingInProgress) {
				cancelCurrentRequest();
			}
		} else if (event.getTarget() == clearButton) {
			clearChat();
		} else if (event.getTarget() == newThreadButton) {
			createNewThread();
		} else if (event.getTarget() == threadSelector && event.getName().equals(Events.ON_SELECT)) {
			switchThread();
		} else if (event.getName().equals(ON_ZOOM)) {
			handleZoomEvent(event);
		} else if (event.getName().equals("onShowError")) {
			// Display error message in chat (e.g., field length exceeded)
			String errorHtml = (String) event.getData();
			if (errorHtml != null) {
				displayErrorMessage(errorHtml);
			}
		}
		// TODO: Add ESC key shortcut to cancel streaming (requires ZK keyboard handling research)
	}

	/**
	 * Handle zoom event from clickable record links.
	 *
	 * <p>Supports three formats (in order of preference):
	 * <ol>
	 *   <li><b>Pre-built MQuery</b> (most efficient): Direct MQuery object passed as event data.
	 *       Same pattern as ChartRendererServiceImpl. No parsing required, immediate zoom.</li>
	 *   <li><b>iDempiere standard format</b>: JSONObject with "data" array [columnName, recordId].
	 *       Matches report.js / ZoomCommand pattern. Requires MQuery construction.</li>
	 *   <li><b>Legacy format</b>: JSONObject with tableId and recordId properties.
	 *       Backward compatibility only.</li>
	 * </ol>
	 *
	 * <p>The MQuery format enables pre-building queries (like charts do) for better performance
	 * and more control over zoom behavior (e.g., pre-set zoom window ID, additional restrictions).
	 *
	 * <p>Uses same logic as {@code ZoomCommand} and {@code ChartRendererServiceImpl.ZoomListener}.
	 *
	 * @param event zoom event containing MQuery, JSON data, or legacy format
	 */
	private void handleZoomEvent(Event event) {
		try {
			Object eventData = event.getData();
			log.warning("[Zoom Handler] Event received, data type: " +
				(eventData != null ? eventData.getClass().getName() : "null"));

			// Option 1: Direct MQuery object (same as ChartRendererServiceImpl pattern)
			// Pre-built query passed directly from event - most efficient approach
			//
			// Usage example:
			//   MQuery query = new MQuery("C_Order");
			//   query.addRestriction("C_Order_ID", MQuery.EQUAL, 5678);
			//   query.setRecordCount(1);
			//   query.setZoomTableName("C_Order");
			//   query.setZoomColumnName("C_Order_ID");
			//   query.setZoomValue(5678);
			//   Events.sendEvent(new Event(ON_ZOOM, this, query));
			//
			// This is the same pattern used by ChartRendererServiceImpl.ZoomListener
			// and enables pre-building queries for better performance.
			if (eventData instanceof MQuery) {
				MQuery query = (MQuery) eventData;
				log.warning("[Zoom Handler] Received pre-built MQuery: " + query.toString());

				// Validate query has required data
				if (query.getTableName() != null && !query.getTableName().isEmpty()) {
					log.warning("[Zoom Handler] Calling AEnv.zoom() with MQuery for table: " +
						query.getTableName());
					AEnv.zoom(query);
					log.warning("[Zoom Handler] AEnv.zoom() completed");
					return;
				} else {
					log.warning("Invalid MQuery - no table name specified");
					return;
				}
			}

			// Option 2: Standard iDempiere format: {data: [columnName, recordId]}
			// This matches report.js / ZoomCommand pattern
			if (eventData instanceof JSONObject) {
				JSONObject jsonData = (JSONObject) eventData;
				log.warning("[Zoom Handler] JSON data: " + jsonData.toString());

				// Check for standard iDempiere format first
				if (jsonData.has("data")) {
					Object dataObj = jsonData.get("data");
					JSONArray data = null;

					if (dataObj instanceof JSONArray) {
						data = (JSONArray) dataObj;
					} else if (dataObj instanceof String) {
						// Parse if it came as string
						data = new JSONArray((String) dataObj);
					}

					if (data != null && data.length() >= 2) {
						String columnName = data.getString(0);  // e.g., "C_Order_ID"
						String valueStr = data.getString(1);    // e.g., "1234"
						log.warning("[Zoom Handler] columnName=" + columnName + ", valueStr=" + valueStr);

						// Derive table name from column name (same as MQuery.getZoomTableName)
						String tableName = MQuery.getZoomTableName(columnName);
						log.warning("[Zoom Handler] Resolved tableName=" + tableName);

						// Parse record ID
						int recordId = 0;
						try {
							recordId = Integer.parseInt(valueStr);
						} catch (NumberFormatException e) {
							log.warning("Cannot parse recordId: " + valueStr);
							return;
						}

						if (recordId > 0) {
							log.warning("[Zoom Handler] Calling AEnv.zoom() for " + tableName + "#" + recordId);

							// Create MQuery and zoom (same pattern as ZoomCommand)
							MQuery query = new MQuery(tableName);
							query.addRestriction(columnName, MQuery.EQUAL, recordId);
							query.setRecordCount(1);
							query.setZoomTableName(tableName);
							query.setZoomColumnName(columnName);
							query.setZoomValue(recordId);

							AEnv.zoom(query);
							log.warning("[Zoom Handler] AEnv.zoom() completed");
							return;
						}
					}
				}

				// Legacy format: {tableId: X, recordId: Y}
				if (jsonData.has("tableId") && jsonData.has("recordId")) {
					int tableId = jsonData.optInt("tableId", 0);
					int recordId = jsonData.optInt("recordId", 0);

					if (tableId > 0 && recordId > 0) {
						log.log(Level.FINE, "Zoom request (legacy format): tableId=" + tableId + ", recordId=" + recordId);
						AEnv.zoom(tableId, recordId);
						return;
					}
				}

				log.warning("Invalid zoom event data format: " + jsonData.toString());
			} else {
				log.warning("Zoom event data is not a JSON object: " +
					(eventData != null ? eventData.getClass().getName() : "null"));
			}
		} catch (Exception e) {
			log.log(Level.SEVERE, "Failed to handle zoom event", e);
			Clients.showNotification(Msg.getMsg(Env.getCtx(), "Error") + ": " + e.getMessage(),
				"error", this, null, -1);
		}
	}

	/**
	 * Zoom to a record using a pre-built MQuery.
	 * This is the most efficient zoom method as it requires no parsing or query construction.
	 *
	 * <p><b>Usage Example:</b>
	 * <pre>
	 * // Create query for specific order
	 * MQuery query = new MQuery("C_Order");
	 * query.addRestriction("C_Order_ID", MQuery.EQUAL, 5678);
	 * query.setRecordCount(1);
	 * query.setZoomTableName("C_Order");
	 * query.setZoomColumnName("C_Order_ID");
	 * query.setZoomValue(5678);
	 *
	 * // Zoom to the record
	 * chatWidget.zoomToRecord(query);
	 * </pre>
	 *
	 * <p>This is the same pattern used by ChartRendererServiceImpl for chart drill-down.
	 *
	 * @param query pre-built MQuery with all restrictions and zoom metadata
	 * @see org.idempiere.zk.billboard.chart.ChartRendererServiceImpl.ZoomListener
	 */
	public void zoomToRecord(MQuery query) {
		if (query == null) {
			log.warning("Cannot zoom: MQuery is null");
			return;
		}

		if (query.getTableName() == null || query.getTableName().isEmpty()) {
			log.warning("Cannot zoom: MQuery has no table name");
			return;
		}

		// Fire zoom event with MQuery
		Events.sendEvent(new Event(ON_ZOOM, this, query));
	}

	/**
	 * Zoom to a record by table and record ID.
	 * Convenience method that builds an MQuery and calls zoomToRecord().
	 *
	 * <p><b>Usage Example:</b>
	 * <pre>
	 * chatWidget.zoomToRecord("C_Order", 5678);
	 * </pre>
	 *
	 * @param tableName table name (e.g., "C_Order")
	 * @param recordId record ID
	 */
	public void zoomToRecord(String tableName, int recordId) {
		if (tableName == null || tableName.isEmpty()) {
			log.warning("Cannot zoom: table name is empty");
			return;
		}

		if (recordId <= 0) {
			log.warning("Cannot zoom: invalid record ID: " + recordId);
			return;
		}

		// Build column name from table name (standard iDempiere convention)
		String columnName = tableName + "_ID";

		// Create MQuery using standard pattern
		MQuery query = new MQuery(tableName);
		query.addRestriction(columnName, MQuery.EQUAL, recordId);
		query.setRecordCount(1);
		query.setZoomTableName(tableName);
		query.setZoomColumnName(columnName);
		query.setZoomValue(recordId);

		zoomToRecord(query);
	}

	/**
	 * Send user message and get AI response.
	 * Dispatches to either legacy or LangChain4j service based on feature flag.
	 * <p>
	 * LAZY CHAT CREATION (ADR-036): If no chat exists, creates one on first message.
	 * This prevents NPE and ensures tenant isolation.
	 */
	public void sendMessage() {
		String message = inputBox.getText();
		if (Util.isEmpty(message, true)) {
			return;
		}

		if (!isReadyToWrite()) {
			return;
		}

		// Disable input while processing
		inputBox.setDisabled(true);
		sendButton.setDisabled(true);

		// Refresh context before sending (in case window/tab changed)
		if (contextEnabled) {
			refreshContext();
		}

		addUserEntry(message, () -> {
			inputBox.setText("");
			showLoading();
		});

		// Send message using LangChain4j service
		sendMessageLangChain4j(message);
	}

	/**
	 * Makes sure there is a chat the person may write to; creates it with the first message.
	 * @return false when there is none; the person was told why
	 */
	private boolean isReadyToWrite() {
		// LAZY CHAT CREATION: Create chat on first message if it doesn't exist
		if (chat == null) {
			// Ensure context is populated before resolving (same issue as in createNewThread)
			if (contextEnabled && currentContext == null && currentWindowNo >= 0) {
				refreshContext();
			}
			try {
				log.log(Level.FINE, "Creating chat on first message for user " + Env.getAD_User_ID(sessionCtx) +
					" in client " + Env.getAD_Client_ID(sessionCtx));

				// Create chat: use context chat if on a record, otherwise global (ADR-036 Phase 2b)
				MAIChat contextChat = resolveContextChatFromContext();
				chat = contextChat != null ? contextChat : MAIChat.getOrCreateGlobalChat(sessionCtx, null, false);

				if (chat == null) {
					// This should not happen, but handle defensively
					log.severe("Failed to create chat - no context or global chat could be created");
					Clients.showNotification(
						"Failed to create chat. Please contact administrator.",
						"error", inputBox, "top_center", 5000);
					return false;
				}

				// Set access level for newly created chat
				currentAccess = ChatAccess.OWNER; // Creator is always owner
				updateAccessIndicator();

				log.log(Level.FINE, "Chat created successfully: ID=" + chat.get_ID() +
					", Client=" + chat.getAD_Client_ID());
			} catch (Exception e) {
				log.log(Level.SEVERE, "Failed to create chat on first message", e);
				Clients.showNotification(
					"Failed to create chat: " + e.getMessage(),
					"error", inputBox, "top_center", 5000);
				return false;
			}
		}

		// Check write permission (ADR-036)
		if (currentAccess.ordinal() < ChatAccess.WRITE.ordinal()) {
			Clients.showNotification(
				Msg.getMsg(sessionCtx, "AccessCannotWrite"),
				"warning", inputBox, "top_center", 3000);
			return false;
		}
		return true;
	}

	/**
	 * Saves and shows what the person said or gave, in the current thread; the first entry of a new thread becomes its root.
	 * @param shown runs right after the entry is on the screen
	 * @return the root of the thread the entry is in
	 */
	private int addUserEntry(String message, Runnable shown) {
		// SAFETY: Atomic operation to prevent race conditions with rapid messages
		final int threadIdForRequest;
		synchronized (threadLock) {
			// Save user message with proper thread parent
			MAIChatEntry userEntry = new MAIChatEntry(chat, message);

			// Set thread parent if we're in an existing thread
			// We only support one level: root message + children (no grandchildren)
			if (currentThreadRootId > 0) {
				userEntry.setCM_ChatEntryParent_ID(currentThreadRootId);
			} else if (chat instanceof MAIChat && ((MAIChat) chat).hasContext()) {
				// New thread in a context chat: store record identifier in Subject (ADR-036 Phase 2b)
				String identifier = resolveRecordIdentifier();
				if (identifier != null) {
					userEntry.setSubject(identifier);
				}
			}

			userEntry.saveEx();

			// If this is a new thread, it becomes the root
			if (currentThreadRootId == 0) {
				currentThreadRootId = userEntry.getCM_ChatEntry_ID();
			}

			// Capture thread ID before async operation starts
			threadIdForRequest = currentThreadRootId;

			// Show user message immediately
			renderMessage(userEntry);
			shown.run();
			scrollToBottom();
		}

		// Reload thread list OUTSIDE synchronized block to avoid blocking
		if (threadIdForRequest != 0 && currentThreadRootId == threadIdForRequest) {
			loadThreadList();
		}
		return threadIdForRequest;
	}

	/**
	 * Saves and shows an answer that came without the model, such as what became of a file (CLD-3178). The model reads it as part of
	 * the conversation later.
	 * @param thread where it belongs, from {@link #addFileEntry}; saved only, when the person looks at another chat or thread by now
	 * @param offer  what the person may apply, null when nothing
	 */
	void addAnswer(String markdown, ThreadRef thread, ToolProposals.Offer offer) {
		MAIProvider provider = MAIProvider.getForUser(sessionCtx, null);
		if (provider == null) {
			return; // the access to the AI was taken away meanwhile
		}
		String html = com.cloudempiere.ai.util.AIMessageRenderer.render(markdown, sessionCtx, getUuid(), Env.getLanguage(sessionCtx).getLocale());
		// the chat of the file, not the one on the screen: the person may have opened another one while the file was read
		MAIChatEntry answer = MAIChatEntry.createAIResponse(new MAIChat(sessionCtx, thread.chatId(), null), provider, markdown, html);
		answer.setCM_ChatEntryParent_ID(thread.rootId());
		answer.saveEx();
		if (chat == null || !thread.equals(new ThreadRef(chat.getCM_Chat_ID(), currentThreadRootId))) {
			return;
		}
		renderMessage(answer);
		if (offer != null) {
			messagesContainer.insertBefore(new AIProposalCard(sessionCtx, offer), loadingIndicator);
		}
		scrollToBottom();
	}

	/**
	 * The person gave a file to the chat.
	 * @return the thread it is in, null when the chat takes nothing now; the person was told why
	 */
	ThreadRef addFileEntry(String fileName) {
		return isReadyToWrite() ? new ThreadRef(chat.getCM_Chat_ID(), addUserEntry(fileName, () -> { })) : null;
	}

	/** One thread of one chat: thread roots of different chats must not be mixed up. */
	record ThreadRef(int chatId, int rootId) {
	}

	/**
	 * Send message using LangChain4j service (new path).
	 * Includes guardrails, metrics, and improved conversation memory.
	 * Supports both streaming (ADR-033) and non-streaming modes.
	 */
	private void sendMessageLangChain4j(String message) {
		final JSONObject contextSnapshot = currentContext;
		final int threadRootIdSnapshot = currentThreadRootId;

		Desktop desktop = Executions.getCurrent().getDesktop();

		// Use streaming mode if enabled (ADR-033)
		if (useStreaming) {
			sendMessageLangChain4jStreaming(message, contextSnapshot, threadRootIdSnapshot, desktop);
		} else {
			sendMessageLangChain4jBatch(message, contextSnapshot, threadRootIdSnapshot, desktop);
		}
	}

	/**
	 * Error for a chat without a provider: the role lacks AI access (None, or Restricted without a grant), or the role
	 * may use all providers but the tenant has none configured (CLD-3132).
	 */
	private static Exception noProviderError(Properties ctx) {
		return MAIProvider.hasAllAccess(ctx)
			? new IllegalStateException("AI provider not configured for this tenant: no active default provider")
			: new AIAccessDeniedException();
	}

	/**
	 * Send message using LangChain4j streaming mode (ADR-033).
	 * Provides real-time token streaming with tool timeline visibility.
	 */
	private void sendMessageLangChain4jStreaming(String message, JSONObject contextSnapshot,
			int threadRootIdSnapshot, Desktop desktop) {

		log.warning("[UI-STREAM] ========================================");
		log.warning("[UI-STREAM] sendMessageLangChain4jStreaming STARTED");
		log.warning("[UI-STREAM] message: " + message.substring(0, Math.min(50, message.length())));
		log.warning("[UI-STREAM] threadRootId: " + threadRootIdSnapshot);
		log.warning("[UI-STREAM] desktop: " + (desktop != null ? desktop.getId() : "null"));
		log.warning("[UI-STREAM] ========================================");

		// Reset cancellation state, mark streaming as in progress, and show stop button
		requestCancelled.set(false);
		streamingInProgress = true;
		showStopButton();

		// CLD-2432: the AI runs on other threads, where sessionCtx (a thread-bound wrapper) is not this user's
		// context; ADR-007 guards its database scope with this user's tenant and role, so it gets a copy
		final Properties requestCtx = AuthorisedUserContext.capture();
		if (!AuthorisedUserContext.hasLogin(requestCtx)) {
			// no authorised user to guard the AI's scope with: deny instead of running as System
			log.warning("AI Chat: no authorised user in the session context, request denied");
			streamingInProgress = false;
			showSendButton();
			handleErrorResponse(desktop, new SecurityException(ACCESS_DENIED_NO_USER), threadRootIdSnapshot, null, message);
			return;
		}

		// Resolve provider before entering try — null means access is denied, not an error
		final MAIProvider provider = MAIProvider.getForUser(requestCtx, null);
		if (provider == null) {
			log.warning("AI Chat: no accessible provider for current role/user");
			streamingInProgress = false;
			showSendButton();
			handleErrorResponse(desktop,
				noProviderError(requestCtx),
				threadRootIdSnapshot, null, message);
			return;
		}

		// Get MAIChat
		final MAIChat aiChat;
		try {
			aiChat = new MAIChat(requestCtx, chat.getCM_Chat_ID(), null);
		} catch (Exception e) {
			log.log(Level.SEVERE, "Failed to initialize streaming", e);
			streamingInProgress = false;
			showSendButton();
			handleErrorResponse(desktop, e, threadRootIdSnapshot, null, message);
			return;
		}

		// Create streaming message component and store reference for cancellation
		// Pass context, widget ID for zoom link processing (ADR-039), and chat ID for language detection (ADR-037)
		final AIChatStreamingMessage streamingMsg = new AIChatStreamingMessage(sessionCtx, getUuid(),
				chat != null ? chat.getCM_Chat_ID() : 0);
		currentStreamingMessage = streamingMsg;
		// the AI user of the provider prepared what the person applies from this answer (AI ADR-064 decision 2)
		streamingMsg.setToolContext(new RuntimeToolContext(RuntimeToolContext.CHAT, provider.getAIG_Provider_ID(),
				Math.max(provider.getAD_User_ID(), 0)));

		// Transition to WAITING_FOR_LLM state (CLD-1704 - State Management)
		// Request sent to AI, waiting for first token
		streamingMsg.transitionTo(AIChatStreamingMessage.StreamingState.WAITING_FOR_LLM);

		// Get agent name from provider's AD_User (capture for use in lambda)
		String aiUserName = "AI Assistant";
		try {
			if (provider.getAD_User_ID() > 0) {
				MUser aiUser = MUser.get(sessionCtx, provider.getAD_User_ID());
				if (aiUser != null && aiUser.getName() != null) {
					aiUserName = aiUser.getName();
				}
			}
		} catch (Exception ex) {
			log.log(Level.FINE, "Could not get AI user name: " + ex.getMessage());
		}
		final String agentName = aiUserName;

		// Insert streaming message into UI (before loading indicator)
		Executions.schedule(desktop, e -> {
			// Add divider before message
			if (messagesContainer.getChildren().size() > 1) {
				Html divider = new Html();
				divider.setContent("<div class='ai-message-divider'></div>");
				messagesContainer.insertBefore(divider, loadingIndicator);
			}

			// Add AI message header
			Div msgDiv = new Div();
			msgDiv.setSclass("ai-message");
			msgDiv.setSclass((msgDiv.getSclass() != null ? msgDiv.getSclass() : "") + " ai-streaming-message");

			// Header with logo and agent name
			Html header = new Html();
			String logoUrl = ThemeManager.THEME_PATH_PREFIX + ThemeManager.getTheme() + "/images/clde-logo-icon-vector.svg";
			header.setContent(
				"<div class='ai-message-header'>" +
				"<img src='" + Executions.encodeURL(logoUrl) + "' class='ai-message-header-logo'/>" +
				"<span class='ai-message-header-name'>" + agentName + "</span>" +
				"</div>"
			);
			msgDiv.appendChild(header);
			msgDiv.appendChild(streamingMsg);
			messagesContainer.insertBefore(msgDiv, loadingIndicator);

			hideLoading();
			scrollToBottom();
		}, new Event("onStreamStart"));

		// Build streaming callback with logging
		log.warning("[UI-STREAM] Building streaming callback...");
		AIStreamCallback callback = AIStreamCallback.builder()
			.onChunk(chunk -> {
				// Skip if request was cancelled
				if (requestCancelled.get()) {
					return;
				}
				log.warning("[UI-STREAM] onChunk received, length=" + (chunk != null ? chunk.length() : 0));
				try {
					Executions.schedule(desktop, e -> {
						streamingMsg.appendChunk(chunk);
						scrollToBottom();
					}, new Event("onChunk"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onChunk: " + ex.getMessage());
					ex.printStackTrace();
				}
			})
			.onToolStart((toolName, args) -> {
				if (requestCancelled.get()) return;
				log.warning("[UI-STREAM] onToolStart: " + toolName);
				try {
					Executions.schedule(desktop, e -> {
						streamingMsg.showToolStart(toolName, args);
					}, new Event("onToolStart"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onToolStart: " + ex.getMessage());
				}
			})
			.onToolComplete((toolName, result) -> {
				if (requestCancelled.get()) return;
				log.warning("[UI-STREAM] onToolComplete: " + toolName);
				try {
					Executions.schedule(desktop, e -> {
						streamingMsg.showToolComplete(toolName, result);
					}, new Event("onToolComplete"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onToolComplete: " + ex.getMessage());
				}
			})
			.onToolError((toolName, error) -> {
				if (requestCancelled.get()) return;
				log.warning("[UI-STREAM] onToolError: " + toolName + " - " + error);
				try {
					Executions.schedule(desktop, e -> {
						streamingMsg.showToolError(toolName, error);
					}, new Event("onToolError"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onToolError: " + ex.getMessage());
				}
			})
			.onThinking(thinkingChunk -> {
				if (requestCancelled.get()) return;
				log.warning("[UI-STREAM] onThinking received");
				try {
					Executions.schedule(desktop, e -> {
						streamingMsg.appendThinking(thinkingChunk);
					}, new Event("onThinking"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onThinking: " + ex.getMessage());
				}
			})
			.onThinkingComplete(() -> {
				if (requestCancelled.get()) return;
				log.warning("[UI-STREAM] onThinkingComplete");
				try {
					Executions.schedule(desktop, e -> {
						streamingMsg.completeThinking();
					}, new Event("onThinkingComplete"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onThinkingComplete: " + ex.getMessage());
				}
			})
			.onComplete(() -> {
				log.warning("[UI-STREAM] onComplete - finalizing message");
				try {
					Executions.schedule(desktop, e -> {
						log.warning("[UI-STREAM] Executing onComplete in UI thread");

						// Skip if request was cancelled
						if (requestCancelled.get()) {
							log.warning("[UI-STREAM] Request was cancelled, skipping onComplete");
							return;
						}

						// Finalize streaming message; a too long HTML no longer fails here, it is left out when saving (CLD-3139)
						streamingMsg.complete();

						// Save AI response to database
						// Store markdown in CharacterData (for AI API)
						// Store HTML in ContentHTML (for UI rendering)
						String markdown = streamingMsg.getContent();
						String html = streamingMsg.getRenderedHtml();
						log.warning("[UI-STREAM] Saving MD (len=" + markdown.length() +
								") and HTML (len=" + html.length() + ")");
						MAIChatEntry aiEntry = MAIChatEntry.createAIResponse(aiChat, provider, markdown, html);
						if (threadRootIdSnapshot > 0) {
							aiEntry.setCM_ChatEntryParent_ID(threadRootIdSnapshot);
						}
						aiEntry.saveEx();
						aiChat.saveEx();

						// Re-enable input and show send button
						streamingInProgress = false;
						showSendButton();
						currentStreamingMessage = null;
						inputBox.setDisabled(false);
						sendButton.setDisabled(false);
						inputBox.focus();
						scrollToBottom();
						log.warning("[UI-STREAM] onComplete finished successfully");
					}, new Event("onComplete"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onComplete: " + ex.getMessage());
					ex.printStackTrace();
				}
			})
			.onError(error -> {
				log.severe("[UI-STREAM] onError: " + error.getMessage());
				error.printStackTrace();
				try {
					// Use AIErrorHandler for user-friendly error handling and AD_Issue creation
					final AIErrorResult errorResult = AIErrorHandler.handleError(
						sessionCtx,
						error,
						provider != null ? provider.getName() : "Unknown",
						message,
						aiChat != null ? aiChat.getCM_Chat_ID() : 0
					);

					Executions.schedule(desktop, e -> {
						// Skip if request was cancelled (cancellation triggers error callback)
						if (requestCancelled.get()) {
							log.warning("[UI-STREAM] Request was cancelled, skipping onError");
							return;
						}

						// Show user-friendly error in streaming message with debug tooltip
						// Format: friendly message + warning emoji with tooltip
						// Only add separator if there's existing content (partial AI response)
						String separator = streamingMsg.getContent().trim().isEmpty() ? "" : "\n\n";
						String errorDisplay = separator + errorResult.getUserMessage() +
							" <span class=\"ai-error-ref\" title=\"" + errorResult.getDebugTooltip() +
							"\" style=\"cursor:help; opacity:0.6; font-size:0.8em;\">\u26A0\uFE0F</span>";
						streamingMsg.appendChunk(errorDisplay);
						streamingMsg.complete();

						// Persist partial response with error to database
						persistErrorResponse(
								streamingMsg.getContent(),
								streamingMsg.getRenderedHtml(),
								errorResult.getUserMessage(),
								threadRootIdSnapshot);

						// Re-enable input and show send button
						streamingInProgress = false;
						showSendButton();
						currentStreamingMessage = null;
						inputBox.setDisabled(false);
						sendButton.setDisabled(false);

						log.info("[UI-STREAM] Error handled: ref=" + errorResult.getErrorReference() +
								", category=" + errorResult.getCategory() +
								", issueId=" + errorResult.getAD_Issue_ID());
					}, new Event("onError"));
				} catch (Exception ex) {
					log.severe("[UI-STREAM] Failed to schedule onError: " + ex.getMessage());
				}
			})
			.onProgress((stage, detail) -> {
				log.warning("[UI-STREAM] onProgress: " + stage + " - " + detail);
			})
			.build();
		log.warning("[UI-STREAM] Streaming callback built successfully");

		// Start streaming in background and store reference for cancellation
		log.warning("[UI-STREAM] Starting async streaming...");
		log.warning("[UI-STREAM] langchainService: " + (langchainService != null ? "OK" : "NULL!"));
		log.warning("[UI-STREAM] provider: " + (provider != null ? provider.getName() : "NULL!"));
		log.warning("[UI-STREAM] aiChat: " + (aiChat != null ? aiChat.getCM_Chat_ID() : "NULL!"));

		currentRequest = CompletableFuture.runAsync(AuthorisedUserContext.runAs(requestCtx, () -> {
			log.warning("[UI-STREAM] Async task started, calling chatStreamingWithContext...");
			try {
				if (langchainService == null) {
					throw new IllegalStateException("langchainService is null!");
				}
				log.warning("[UI-STREAM] About to call langchainService.chatStreamingWithContext()");
				langchainService.chatStreamingWithContext(
					provider,
					aiChat,
					message,
					contextSnapshot,
					threadRootIdSnapshot,
					callback
				);
				log.warning("[UI-STREAM] chatStreamingWithContext returned successfully");
			} catch (Exception ex) {
				log.severe("[UI-STREAM] Exception in chatStreamingWithContext: " + ex.getMessage());
				ex.printStackTrace();
				// Trigger error callback
				callback.onError(ex);
			} catch (Throwable t) {
				log.severe("[UI-STREAM] THROWABLE in chatStreamingWithContext: " + t.getClass().getName() + ": " + t.getMessage());
				t.printStackTrace();
				callback.onError(new Exception("Unexpected error: " + t.getMessage(), t));
			}
		}), Adempiere.getThreadPoolExecutor());
	}

	/**
	 * Send message using LangChain4j batch mode (non-streaming).
	 * Original implementation for backward compatibility.
	 */
	private void sendMessageLangChain4jBatch(String message, JSONObject contextSnapshot,
			int threadRootIdSnapshot, Desktop desktop) {

		// CLD-2432: taken here, on the UI thread; see sendMessageLangChain4jStreaming
		final Properties requestCtx = AuthorisedUserContext.capture();
		if (!AuthorisedUserContext.hasLogin(requestCtx)) {
			log.warning("AI Chat: no authorised user in the session context, request denied");
			handleErrorResponse(desktop, new SecurityException(ACCESS_DENIED_NO_USER), threadRootIdSnapshot, null, message);
			return;
		}

		CompletableFuture.runAsync(AuthorisedUserContext.runAs(requestCtx, () -> {
			// Resolve provider before entering try — null means access is denied, not an error
			MAIProvider provider = MAIProvider.getForUser(requestCtx, null);
			if (provider == null) {
				log.warning("AI Chat: no accessible provider for current role/user");
				handleErrorResponse(desktop,
					noProviderError(requestCtx),
					threadRootIdSnapshot, null, message);
				return;
			}
			try {
				// Get MAIChat instance
				MAIChat aiChat = new MAIChat(requestCtx, chat.getCM_Chat_ID(), null);

				// Call LangChain4j service with context
				// Session ID combines chat ID and thread for memory isolation
				ChatResult result = langchainService.chatWithContext(
					provider,
					aiChat,
					message,
					contextSnapshot,
					threadRootIdSnapshot
				);

				// Handle result based on status
				if (result.isBlocked()) {
					// Guardrails blocked the request - show warning
					handleBlockedResponse(desktop, result, threadRootIdSnapshot, provider);
					return;
				}

				if (result.isError()) {
					throw new Exception(result.getResponse(), result.getCause());
				}

				// Success - create AI response entry
				String response = result.getResponse();

				// ADR-054: Render markdown response to HTML before saving
				java.util.Locale userLocale = org.compiere.util.Env.getLanguage(sessionCtx).getLocale();
				String responseHtml = com.cloudempiere.ai.util.AIMessageRenderer.render(
					response, sessionCtx, getUuid(), userLocale);

				// Update thread root ID if it changed (new thread was created)
				if (result.getThreadRootId() != threadRootIdSnapshot && result.getThreadRootId() > 0) {
					currentThreadRootId = result.getThreadRootId();
				}

				// Create AI chat entry with proper thread parent (HTML format)
				MAIChatEntry aiEntry = MAIChatEntry.createAIResponse(aiChat, provider, response, responseHtml);

				if (threadRootIdSnapshot > 0) {
					aiEntry.setCM_ChatEntryParent_ID(threadRootIdSnapshot);
				}

				aiEntry.saveEx();
				aiChat.saveEx();

				// Update UI
				Executions.schedule(desktop, e -> {
					hideLoading();

					// Show warning if content was filtered
					if (result.hasWarning()) {
						showGuardWarning(result.getWarningMessage());
					}

					renderMessage(aiEntry);
					inputBox.setDisabled(false);
					sendButton.setDisabled(false);
					inputBox.focus();
					scrollToBottom();
				}, new Event("onAIResponse"));

			} catch (Exception e) {
				log.log(Level.SEVERE, "LangChain4j AI response failed", e);
				handleErrorResponse(desktop, e, threadRootIdSnapshot, provider, message);
			}
		}), Adempiere.getThreadPoolExecutor());
	}

	/**
	 * Handle blocked response from guardrails.
	 */
	private void handleBlockedResponse(Desktop desktop, ChatResult result, int threadRootIdSnapshot, MAIProvider provider) {
		Executions.schedule(desktop, ev -> {
			hideLoading();

			String warningHtml = "<div class='ai-warning-message'>" +
				"<strong>Request blocked:</strong> " + Util.maskHTML(result.getResponse(), true);

			if (result.getViolationType() != null) {
				warningHtml += "<br/><small>Reason: " + Util.maskHTML(result.getViolationType(), true) + "</small>";
			}
			warningHtml += "</div>";

			MChatEntry warningEntry = MAIChatEntry.createAIResponse(chat, provider, "", warningHtml);
			if (threadRootIdSnapshot > 0) {
				warningEntry.setCM_ChatEntryParent_ID(threadRootIdSnapshot);
			}
			warningEntry.saveEx();
			renderMessage(warningEntry);
			inputBox.setDisabled(false);
			sendButton.setDisabled(false);
		}, new Event("onAIBlocked"));
	}

	/**
	 * Handle error response with user-friendly message and AD_Issue logging.
	 *
	 * @param desktop ZK desktop for UI scheduling
	 * @param e the exception that occurred
	 * @param threadRootIdSnapshot the thread root ID
	 * @param provider the AI provider (can be null)
	 * @param userMessage the original user message (can be null)
	 */
	private void handleErrorResponse(Desktop desktop, Exception e, int threadRootIdSnapshot,
			MAIProvider provider, String userMessage) {

		// Handle error outside of UI thread to create AD_Issue
		AIErrorResult errorResult = AIErrorHandler.handleError(
			sessionCtx,
			e,
			provider != null ? provider.getName() : "Unknown",
			userMessage,
			chat != null ? chat.getCM_Chat_ID() : 0
		);

		Executions.schedule(desktop, ev -> {
			hideLoading();

			// Build user-friendly error display with debug tooltip
			String errorMsg = "<div class='ai-error-message'>" +
				Util.maskHTML(errorResult.getUserMessage(), true) +
				" <span class=\"ai-error-ref\" title=\"" + errorResult.getDebugTooltip() +
				"\" style=\"cursor:help; opacity:0.6;\">\u26A0\uFE0F</span></div>";

			MChatEntry errorEntry = MAIChatEntry.createAIResponse(chat, provider, "", errorMsg);

			// Set thread parent for error entry
			if (threadRootIdSnapshot > 0) {
				errorEntry.setCM_ChatEntryParent_ID(threadRootIdSnapshot);
			}

			errorEntry.saveEx();
			renderMessage(errorEntry);
			inputBox.setDisabled(false);
			sendButton.setDisabled(false);

			log.info("Error handled: ref=" + errorResult.getErrorReference() +
					", category=" + errorResult.getCategory() +
					", issueId=" + errorResult.getAD_Issue_ID());
		}, new Event("onAIError"));
	}

	/**
	 * Show unavailable state when AI service is not ready.
	 * (ADR-050, ADR-051: Defensive programming - graceful degradation)
	 *
	 * @param message User-friendly explanation of why AI is unavailable
	 */
	private void showUnavailableState(String message) {
		// Clear any existing children
		getChildren().clear();

		// Create a centered container for the unavailable message
		Vlayout container = new Vlayout();
		container.setSclass("ai-unavailable-container");

		// Icon
		Html iconHtml = new Html("<div class='ai-unavailable-icon'>" +
				"\uD83D\uDEAB</div>"); // no-entry emoji (U+1F6AB)
		container.appendChild(iconHtml);

		// Title
		String title = Msg.getMsg(Env.getCtx(), "AIServiceUnavailable");
		if (title == null || title.equals("AIServiceUnavailable")) {
			title = "AI Assistant Unavailable";
		}
		Html titleHtml = new Html("<div class='ai-unavailable-title'>" + Util.maskHTML(title, true) + "</div>");
		container.appendChild(titleHtml);

		// Message
		String displayMessage = message != null ? message : "AI features are currently unavailable. Please try again later.";
		Html messageHtml = new Html("<div class='ai-unavailable-message'>" + Util.maskHTML(displayMessage, true) + "</div>");
		container.appendChild(messageHtml);

		// Retry button (allows user to check availability again)
		Button retryButton = new Button(Msg.getMsg(Env.getCtx(), "Retry"));
		retryButton.setSclass("ai-retry-btn");
		retryButton.addEventListener(Events.ON_CLICK, evt -> {
			// Re-check availability and re-initialize if now available
			AIPluginHealthService health = AIPluginHealthService.getInstance();
			if (health != null) {
				health.refresh();
			}
			Result<Boolean> availability = AIUIService.checkAvailability();
			if (availability.isSuccess()) {
				getChildren().clear();
				init();
			} else {
				// Update the message with current status
				Clients.showNotification(availability.getMessage(), "warning", null, null, 3000);
			}
		});
		container.appendChild(retryButton);

		appendChild(container);

		log.warning("AIChatWidget showing unavailable state: " + displayMessage);
	}

	/**
	 * Show guardrail warning in UI.
	 */
	private void showGuardWarning(String warningMessage) {
		if (warningMessage == null || warningMessage.isEmpty()) {
			return;
		}

		String warningHtml = "<div class='ai-warning-inline'>" +
			Util.maskHTML(warningMessage, true) + "</div>";

		Html warningDiv = new Html(warningHtml);
		messagesContainer.appendChild(warningDiv);
	}

	/**
	 * Clear chat history
	 */
	private void clearChat() {
		if (chat == null) {
			return;
		}

		// Deactivate all entries
		MChatEntry[] entries = chat.getEntries(true);
		for (MChatEntry entry : entries) {
			entry.setIsActive(false);
			entry.saveEx();
		}

		// Refresh display
		renderMessages();
	}

	/**
	 * Display error message in chat without saving to database.
	 *
	 * <p>Used for non-persistent errors like field length validation failures.
	 *
	 * @param errorHtml pre-formatted HTML error message
	 */
	private void displayErrorMessage(String errorHtml) {
		// Create a temporary message component to display the error
		Html errorComponent = new Html();
		errorComponent.setContent(errorHtml);
		errorComponent.setStyle("display: block; margin: 12px 0;");

		// Add to messages container
		messagesContainer.appendChild(errorComponent);

		// Scroll to show the error
		scrollToBottom();

		log.warning("[ERROR-DISPLAY] Displayed non-persistent error message in chat");
	}

	/**
	 * Create a new conversation thread
	 */
	private void createNewThread() {
		// Ensure context is populated before resolving context chat (ADR-036 Phase 2b).
		// currentContext may be null if no tab-selection event has fired since widget attach
		// (e.g. user opened the AI panel while a record was already open).
		if (contextEnabled && currentContext == null && currentWindowNo >= 0) {
			refreshContext();
		}

		// If on a specific record, ensure chat is the context chat for that record (ADR-036 Phase 2b)
		MAIChat contextChat = resolveContextChatFromContext();
		if (contextChat != null && (chat == null || contextChat.get_ID() != chat.get_ID())) {
			chat = contextChat;
			currentAccess = ChatAccess.OWNER;
			updateAccessIndicator();
		} else if (chat == null) {
			chat = MAIChat.getOrCreateGlobalChat(sessionCtx, null, false);
			currentAccess = ChatAccess.OWNER;
			updateAccessIndicator();
		}

		// Reset current thread (next message will start a new root thread)
		currentThreadRootId = 0;

		// Clear the display - collect children first to avoid ConcurrentModificationException
		List<Component> toRemove = messagesContainer.getChildren().stream()
			.filter(c -> c != loadingIndicator)
			.collect(Collectors.toList());
		toRemove.forEach(c -> c.detach());

		// Reload thread list to refresh UI
		loadThreadList();

		// Focus input for new message
		inputBox.focus();

		log.log(Level.FINE, "New thread created (currentThreadRootId reset to 0)");
	}

	/**
	 * Switch to selected thread from dropdown.
	 * Item values are int[]{chatId, entryId} for own threads,
	 * or negative Integer for shared chats (ADR-036).
	 */
	private void switchThread() {
		if (threadSelector.getSelectedItem() == null) {
			return;
		}

		Object value = threadSelector.getSelectedItem().getValue();
		if (value instanceof int[]) {
			int[] ref = (int[]) value;
			int chatId = ref[0];
			int entryId = ref[1];

			// Switch chat if different from current
			if (chat == null || chat.get_ID() != chatId) {
				chat = new MAIChat(sessionCtx, chatId, null);
				currentAccess = ChatAccess.OWNER;
				updateAccessIndicator();
			}

			currentThreadRootId = entryId;
			log.log(Level.FINE, "Switched to chat " + chatId + " thread " + entryId);
			renderMessages();

		} else if (value instanceof Integer) {
			int selectedValue = (Integer) value;
			if (selectedValue < 0) {
				// Negative value = shared chat ID (ADR-036)
				switchToSharedChat(-selectedValue);
			}
		}
	}

	/**
	 * Switch to a shared chat (ADR-036)
	 * @param chatId the shared chat ID to switch to
	 */
	private void switchToSharedChat(int chatId) {
		try {
			// Load the shared chat
			MChat sharedChat = new MChat(sessionCtx, chatId, null);
			if (sharedChat.get_ID() == 0) {
				log.warning("Shared chat not found: " + chatId);
				return;
			}

			// Check access
			ChatAccess sharedAccess = getChatAccessServiceStub().getAccess(sessionCtx, sharedChat);
			if (sharedAccess == ChatAccess.NONE) {
				Clients.showNotification(
					Msg.getMsg(sessionCtx, "AccessCannotRead"),
					"error", this, "middle_center", 3000);
				return;
			}

			// Switch to the shared chat
			chat = sharedChat;
			currentAccess = sharedAccess;
			currentThreadRootId = 0; // Reset thread selection

			// Update UI
			updateAccessIndicator();
			loadThreadList();
			renderMessages();

			log.log(Level.FINE, "Switched to shared chat: " + chatId + " with access: " + sharedAccess);
		} catch (Exception e) {
			log.log(Level.WARNING, "Failed to switch to shared chat", e);
			Clients.showNotification(
				Msg.getMsg(sessionCtx, "Error") + ": " + e.getMessage(),
				"error", this, "middle_center", 3000);
		}
	}

	/** Maximum number of threads shown across all chats in the dropdown (ADR-036). */
	private static final int THREAD_DROPDOWN_LIMIT = 20;

	/**
	 * Load the most recent {@value #THREAD_DROPDOWN_LIMIT} threads across all user's chats
	 * (global + private context chats) into the dropdown, grouped by CM_Chat.
	 * Older threads beyond the limit are not accessible via this UI — see ADR-036.
	 * Also appends shared chats (ADR-036).
	 */
	private void loadThreadList() {
		threadSelector.getItems().clear();

		int userId = Env.getAD_User_ID(sessionCtx);
		int clientId = Env.getAD_Client_ID(sessionCtx);

		// Collect all user's chats in preferred display order
		List<MAIChat> allChats = new ArrayList<>();
		MAIChat globalChat = MAIChat.getOrCreateGlobalChat(sessionCtx, null, true);
		if (globalChat != null) {
			allChats.add(globalChat);
		}
		// context chats only: not the global chat, on either anchor (CLD-2429)
		String whereClause = "AD_Table_ID NOT IN (?, ?) AND CreatedBy = ? AND ConfidentialType = 'P' AND AD_Client_ID = ? AND IsActive = 'Y'";
		List<MChat> rawContextChats = new org.compiere.model.Query(sessionCtx, MChat.Table_Name, whereClause, null)
			.setParameters(MAIChat.AI_GLOBAL_TABLE_ID, MAIChat.LEGACY_GLOBAL_TABLE_ID, userId, clientId)
			.setOrderBy("Updated DESC")
			.list();
		for (MChat mc : rawContextChats) {
			allChats.add(new MAIChat(sessionCtx, mc.get_ID(), null));
		}

		// Gather all root entries (one per thread) from all chats, paired with their chat
		List<Object[]> allRootEntries = new ArrayList<>(); // {MAIChat, MChatEntry}
		for (MAIChat c : allChats) {
			for (MChatEntry e : c.getEntries(true)) {
				if (e.isActive() && e.getCM_ChatEntryParent_ID() == 0) {
					allRootEntries.add(new Object[]{c, e});
				}
			}
		}

		// Sort by created date descending and cap at THREAD_DROPDOWN_LIMIT
		allRootEntries.sort((a, b) -> {
			java.util.Date da = ((MChatEntry) a[1]).getCreated();
			java.util.Date db = ((MChatEntry) b[1]).getCreated();
			if (da == null) return 1;
			if (db == null) return -1;
			return db.compareTo(da);
		});
		List<Object[]> topEntries = allRootEntries.subList(0, Math.min(THREAD_DROPDOWN_LIMIT, allRootEntries.size()));

		// Group by chat preserving order of first appearance in topEntries
		java.util.LinkedHashMap<Integer, List<MChatEntry>> grouped = new java.util.LinkedHashMap<>();
		java.util.Map<Integer, MAIChat> chatById = new java.util.LinkedHashMap<>();
		for (Object[] pair : topEntries) {
			MAIChat c = (MAIChat) pair[0];
			MChatEntry e = (MChatEntry) pair[1];
			grouped.computeIfAbsent(c.get_ID(), k -> new ArrayList<>()).add(e);
			chatById.putIfAbsent(c.get_ID(), c);
		}

		// Render one section per chat
		for (java.util.Map.Entry<Integer, List<MChatEntry>> entry : grouped.entrySet()) {
			MAIChat c = chatById.get(entry.getKey());
			String sectionLabel = c.isGlobalChat() ? "AI Chat" : c.getDescription();
			if (sectionLabel == null || sectionLabel.trim().isEmpty()) {
				sectionLabel = "Chat " + c.get_ID();
			}
			addChatSection(c, sectionLabel, entry.getValue());
		}

		// Shared with me (ADR-036)
		loadSharedChatsSection();
	}

	/**
	 * Add a section for one chat to the thread selector.
	 * Entries are already sorted most-recent-first by the caller.
	 */
	private void addChatSection(MAIChat sectionChat, String sectionLabel, List<MChatEntry> rootEntries) {
		// Section header (disabled)
		Comboitem header = new Comboitem("\u2500\u2500\u2500 " + sectionLabel + " \u2500\u2500\u2500");
		header.setDisabled(true);
		header.setSclass("ai-thread-separator");
		threadSelector.appendChild(header);

		for (int i = 0; i < rootEntries.size(); i++) {
			MChatEntry rootEntry = rootEntries.get(i);
			String label = buildThreadLabel(sectionChat, rootEntry, i + 1);
			Comboitem item = new Comboitem(label);
			item.setValue(new int[]{sectionChat.get_ID(), rootEntry.getCM_ChatEntry_ID()});
			threadSelector.appendChild(item);

			if (chat != null && sectionChat.get_ID() == chat.get_ID()
					&& currentThreadRootId == rootEntry.getCM_ChatEntry_ID()) {
				threadSelector.setSelectedItem(item);
			}
		}
	}

	/**
	 * Build a display label for a thread root entry.
	 * Context chats use the Subject field; global chats use the first 50 chars of the message.
	 */
	private String buildThreadLabel(MAIChat c, MChatEntry rootEntry, int fallbackIndex) {
		String label;
		if (c.hasContext()) {
			label = rootEntry.getSubject();
			if (label == null || label.trim().isEmpty()) {
				label = "Thread " + fallbackIndex;
			}
		} else {
			label = rootEntry.getCharacterData();
			if (label == null || label.trim().isEmpty()) {
				label = "Thread " + fallbackIndex;
			} else {
				label = label.trim();
				if (label.length() > 50) {
					label = label.substring(0, 47) + "...";
				}
			}
		}
		if (rootEntry.getCreated() != null) {
			label = label + " (" + dateFormat.format(rootEntry.getCreated()) + ")";
		}
		return label;
	}

	/**
	 * Load shared chats section into thread selector (ADR-036)
	 */
	private void loadSharedChatsSection() {
		try {
			List<MChat> sharedChats = getChatAccessServiceStub().getSharedChats(sessionCtx, null);

			if (sharedChats.isEmpty()) {
				return;
			}

			// Add separator
			Comboitem separator = new Comboitem("\u2500\u2500\u2500 " + Msg.getMsg(sessionCtx, "SharedWithMe") + " \u2500\u2500\u2500");
			separator.setDisabled(true);
			separator.setSclass("ai-thread-separator");
			threadSelector.appendChild(separator);

			// Add shared chats
			for (MChat sharedChat : sharedChats) {
				ChatAccess sharedAccess = getChatAccessServiceStub().getAccess(sessionCtx, sharedChat);

				// Build label with access indicator
				String accessIcon = (sharedAccess == ChatAccess.READ) ? "[r] " : "[e] ";
				String label = sharedChat.getDescription();
				if (label == null || label.trim().isEmpty()) {
					label = "Chat " + sharedChat.get_ID();
				} else if (label.length() > 40) {
					label = label.substring(0, 37) + "...";
				}

				// Add owner info
				MUser owner = MUser.get(sessionCtx, sharedChat.getCreatedBy());
				String ownerName = owner != null ? owner.getName() : "Unknown";
				label = accessIcon + label + " (from " + ownerName + ")";

				Comboitem item = new Comboitem(label);
				item.setValue(-sharedChat.get_ID()); // Negative = shared chat ID
				threadSelector.appendChild(item);
			}
		} catch (Exception e) {
			log.log(Level.WARNING, "Failed to load shared chats", e);
		}
	}

	/**
	 * Public method to send message programmatically
	 * @param message message text
	 */
	public void sendMessageProgrammatically(String message) {
		if (!Util.isEmpty(message, true)) {
			inputBox.setText(message);
			sendMessage();
		}
	}

	/**
	 * Get current chat
	 * @return chat instance
	 */
	public MChat getChat() {
		return chat;
	}

	/**
	 * Set window context for context-aware assistance
	 * @param windowNo window number
	 * @param tabNo tab number
	 */
	public void setWindowContext(int windowNo, int tabNo) {
		this.currentWindowNo = windowNo;
		this.currentTabNo = tabNo;
		this.lastKnownTabId = windowNo + ":" + tabNo; // Update for polling mechanism
		refreshContext();
	}

	/**
	 * Refresh window context from current window/tab
	 */
	public void refreshWindowContext() {
		refreshContext();
	}

	/**
	 * Refresh context from current window/tab settings
	 */
	private void refreshContext() {

		if (!contextEnabled || currentWindowNo < 0) {
			currentContext = null;
			updateContextIndicator(false);
			return;
		}

		try {
			AIContextProviderRegistry registry = AIContextProviderRegistry.getInstance();
			IAIContextProvider provider = registry.getProvider("WINDOW");

			if (provider != null) {
				ContextParameters params = ContextParameters.forWindow(currentWindowNo, currentTabNo)
					.put("includeChildTabs", true);

				currentContext = provider.extractContext(sessionCtx, currentWindowNo, params);

				// Redact sensitive fields
				if (currentContext != null && currentContext.optBoolean("success", false)) {
					redactSensitiveData(currentContext, provider.getSensitiveFields());
				} else {
					currentContext = null;
				}
			} else {
				currentContext = null;
			}
		} catch (Exception e) {
			currentContext = null;
		}

		updateContextIndicator(currentContext != null);
	}

	/**
	 * Resolve a private context chat for the record currently open in the window context.
	 * Returns null if no valid record is in context (dashboard, list view, etc.).
	 * <p>
	 * ADR-036 Phase 2b
	 */
	private MAIChat resolveContextChatFromContext() {
		if (currentContext == null || !currentContext.has("tab_context")) return null;

		JSONObject tabCtx = currentContext.getJSONObject("tab_context");
		String tableName = tabCtx.optString("table_name", null);
		int recordId = tabCtx.optInt("selected_record_id", 0);

		if (tableName == null || tableName.isEmpty() || recordId <= 0) return null;

		int tableId = MTable.getTable_ID(tableName);
		if (tableId <= 0) return null;

		String identifier = resolveRecordIdentifier();
		String description = identifier != null ? identifier : (tableName + "#" + recordId);
		return MAIChat.getOrCreatePrivateContextChat(sessionCtx, tableId, recordId, description, null);
	}

	/**
	 * Resolve a display identifier for the record currently open in the window context.
	 * Priority: DocumentNo -> Name -> Value -> tableName#recordId.
	 * Returns null if no record context is available.
	 * <p>
	 * ADR-036 Phase 2b
	 */
	private String resolveRecordIdentifier() {
		if (currentContext == null) return null;

		if (currentContext.has("record_data")) {
			JSONObject data = currentContext.getJSONObject("record_data");
			String identifier = data.optString("DocumentNo", null);
			if (identifier == null) identifier = data.optString("Name", null);
			if (identifier == null) identifier = data.optString("Value", null);
			if (identifier != null && !identifier.isEmpty()) return identifier;
		}

		// Fallback: tableName#recordId
		if (currentContext.has("tab_context")) {
			JSONObject tabCtx = currentContext.getJSONObject("tab_context");
			String tableName = tabCtx.optString("table_name", null);
			int recordId = tabCtx.optInt("selected_record_id", 0);
			if (tableName != null && recordId > 0) {
				return tableName + "#" + recordId;
			}
		}
		return null;
	}

	// =========================================================================================
	// SELF-MANAGING CONTEXT TRACKING (ZK Desktop Events)
	// =========================================================================================
	// ADR-052: Plugin is 100% standalone - no core code dependencies
	// Widget discovers Desktop/WindowContainer and subscribes to tab events automatically

	/**
	 * ZK Lifecycle hook - called when component is attached to a page.
	 * <p>Sets up automatic context tracking by discovering the window container
	 * and subscribing to tab selection events.
	 *
	 * <p><strong>Timing:</strong> Component discovery is deferred using Executions.schedule()
	 * to ensure the component tree is fully initialized before searching for WindowContainer.
	 */
	@Override
	public void onPageAttached(org.zkoss.zk.ui.Page newpage, org.zkoss.zk.ui.Page oldpage) {
		super.onPageAttached(newpage, oldpage);

		// Only set up context tracking if enabled
		if (!contextEnabled) {
			return;
		}


		// Defer component discovery to allow component tree to fully stabilize
		// This prevents timing issues where WindowContainer may not be attached yet
		Executions.schedule(getDesktop(), new EventListener<Event>() {
			@Override
			public void onEvent(Event event) throws Exception {
				setupContextTracking();
			}
		}, new Event("onSetupContextTracking"));
	}

	/**
	 * Set up context tracking after component tree has stabilized.
	 * Called via Executions.schedule() from onPageAttached().
	 */
	private void setupContextTracking() {
		try {

			// Discover window container in component tree
			windowContainer = discoverWindowContainer();

			if (windowContainer != null) {

				// Create tab selection listener
				tabSelectionListener = new EventListener<Event>() {
					@Override
					public void onEvent(Event event) throws Exception {
						handleTabSelectionEvent(event);
					}
				};

				// Subscribe to tab selection events
				// ON_SELECT: Fires when user switches between existing tabs
				windowContainer.addEventListener(Events.ON_SELECT, tabSelectionListener);

				// ON_FOCUS: Fires when a tab receives focus (catches new tab opens)
				windowContainer.addEventListener(Events.ON_FOCUS, tabSelectionListener);

				// Set up polling timer as fallback (catches tab opens that don't fire events)
				// Poll every 2 seconds to check if active tab has changed
				contextPollTimer = new Timer();
				contextPollTimer.setDelay(2000); // 2 seconds
				contextPollTimer.setRepeats(true);
				contextPollTimer.addEventListener(Events.ON_TIMER, new EventListener<Event>() {
					@Override
					public void onEvent(Event event) throws Exception {
						checkForTabChange();
					}
				});
				contextPollTimer.setPage(this.getPage());
				contextPollTimer.start();

				// Initialize context with currently active tab (if any)
				detectAndSetActiveTab();
			} else {
			}
		} catch (Exception e) {
		}
	}

	/**
	 * Check if active tab has changed (polling fallback).
	 * <p>This method is called periodically by the timer to detect tab changes
	 * that might not trigger events (e.g., tabs opened from menu/zoom/drill).
	 */
	private void checkForTabChange() {
		try {
			if (windowContainer == null) {
				return;
			}

			// Get current tab identification
			String currentTabId = getCurrentTabIdentification();

			// Check if tab changed
			if (currentTabId != null && !currentTabId.equals(lastKnownTabId)) {
				lastKnownTabId = currentTabId;
				detectAndSetActiveTab();
			}
		} catch (Exception e) {
			// Suppress errors in polling to avoid log spam
			if (log.isLoggable(Level.FINE)) {
			}
		}
	}

	/**
	 * Get the currently selected Tabpanel from the window container.
	 * <p>Window container is expected to be a Tabbox or contain a Tabbox.
	 *
	 * @param container window container component
	 * @return selected Tabpanel, or null if not found
	 */
	private Component getSelectedTabpanel(Component container) {
		try {
			// If container is a Tabbox directly
			if (container instanceof org.zkoss.zul.Tabbox) {
				org.zkoss.zul.Tabbox tabbox = (org.zkoss.zul.Tabbox) container;
				org.zkoss.zul.Tab selectedTab = (org.zkoss.zul.Tab) tabbox.getSelectedTab();
				if (selectedTab != null) {
					return selectedTab.getLinkedPanel();
				}
			}

			// Otherwise search for Tabs component and get its Tabbox
			Component tabsComponent = findTabsComponent(container);
			if (tabsComponent instanceof org.zkoss.zul.Tabs) {
				org.zkoss.zul.Tabs tabs = (org.zkoss.zul.Tabs) tabsComponent;
				org.zkoss.zul.Tabbox tabbox = tabs.getTabbox();
				if (tabbox != null) {
					org.zkoss.zul.Tab selectedTab = (org.zkoss.zul.Tab) tabbox.getSelectedTab();
					if (selectedTab != null) {
						return selectedTab.getLinkedPanel();
					}
				}
			}
		} catch (Exception e) {
			// Suppress errors in polling to avoid log spam
		}
		return null;
	}

	/**
	 * Get a unique identification string for the current active tab.
	 * <p>Used by polling mechanism to detect tab changes.
	 *
	 * @return tab identification string (windowNo:tabNo), or null if not available
	 */
	private String getCurrentTabIdentification() {
		try {
			// Find selected Tabpanel
			Component selectedPanel = getSelectedTabpanel(windowContainer);
			if (selectedPanel == null) {
				return null;
			}

			// Find ADTabpanel inside
			Component adTabpanel = findADTabpanel(selectedPanel);
			if (adTabpanel == null) {
				return null;
			}

			// Extract GridTab
			java.lang.reflect.Method getGridTab = adTabpanel.getClass().getMethod("getGridTab");
			Object gridTab = getGridTab.invoke(adTabpanel);
			if (gridTab == null) {
				return null;
			}

			// Get windowNo and tabNo
			java.lang.reflect.Method getWindowNo = gridTab.getClass().getMethod("getWindowNo");
			int windowNo = (Integer) getWindowNo.invoke(gridTab);
			java.lang.reflect.Method getTabNo = gridTab.getClass().getMethod("getTabNo");
			int tabNo = (Integer) getTabNo.invoke(gridTab);

			return windowNo + ":" + tabNo;
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * ZK Lifecycle hook - called when component is detached from a page.
	 * <p>Cleans up event listeners to prevent memory leaks.
	 */
	@Override
	public void onPageDetached(org.zkoss.zk.ui.Page page) {
		super.onPageDetached(page);

		// Clean up event listeners
		if (windowContainer != null && tabSelectionListener != null) {
			try {
				windowContainer.removeEventListener(Events.ON_SELECT, tabSelectionListener);
				windowContainer.removeEventListener(Events.ON_FOCUS, tabSelectionListener);
				log.info("AI Chat Widget: Context tracking event listeners cleaned up");
			} catch (Exception e) {
				log.log(Level.WARNING, "AI Chat Widget: Error cleaning up tab selection listeners", e);
			}
		}

		// Clean up polling timer
		if (contextPollTimer != null) {
			try {
				contextPollTimer.stop();
				contextPollTimer.detach();
				log.info("AI Chat Widget: Context polling timer cleaned up");
			} catch (Exception e) {
				log.log(Level.WARNING, "AI Chat Widget: Error cleaning up polling timer", e);
			}
		}

		windowContainer = null;
		tabSelectionListener = null;
		contextPollTimer = null;
		lastKnownTabId = null;
	}

	/**
	 * Discover WindowContainer by walking up the component tree.
	 * <p>Component hierarchy: AIChatWidget -> Panelchildren -> Panel ->
	 * Anchorchildren -> Anchorlayout -> East -> Borderlayout -> ... -> Desktop
	 * <p>WindowContainer is typically a child of the Desktop's Center region.
	 *
	 * @return WindowContainer component, or null if not found
	 */
	private Component discoverWindowContainer() {
		try {

			// Walk up to Desktop
			Component current = this;
			org.zkoss.zk.ui.Desktop desktop = null;

			while (current != null) {
				desktop = current.getDesktop();
				if (desktop != null) {
					break;
				}
				current = current.getParent();
			}

			if (desktop == null) {
				return null;
			}

			// Find Borderlayout (main desktop layout)
			org.zkoss.zul.Borderlayout borderLayout = findComponentByType(
				desktop.getFirstPage(), org.zkoss.zul.Borderlayout.class, "layout");

			if (borderLayout == null) {
				return null;
			}

			// Get Center region (where WindowContainer lives)
			org.zkoss.zul.Center center = borderLayout.getCenter();
			if (center == null) {
				return null;
			}

			// Find WindowContainer (TabbedDocumentPane) in Center
			// Look for component with specific class name or ID pattern
			Component result = findWindowContainerInCenter(center);
			if (result == null) {
			}
			return result;

		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * Find WindowContainer within Center region.
	 * WindowContainer is typically an instance of TabbedDocumentPane.
	 *
	 * @param center Center region
	 * @return WindowContainer component, or null if not found
	 */
	private Component findWindowContainerInCenter(org.zkoss.zul.Center center) {
		// Try to find by class name (TabbedDocumentPane, WindowContainer, or Tabbox)
		for (Component child : center.getChildren()) {
			String className = child.getClass().getSimpleName();

			// Check for various WindowContainer implementations:
			// - TabbedDocumentPane (old iDempiere UI)
			// - Tabbox (current iDempiere UI structure)
			if (className.contains("TabbedDocument") ||
			    className.contains("WindowContainer") ||
			    className.equals("Tabbox")) {
				return child;
			}

			// Recursively search children
			Component found = findWindowContainerRecursive(child);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	/**
	 * Recursively search for WindowContainer in component tree.
	 *
	 * @param parent Parent component
	 * @return WindowContainer component, or null if not found
	 */
	private Component findWindowContainerRecursive(Component parent) {
		for (Component child : parent.getChildren()) {
			String className = child.getClass().getSimpleName();

			// Check for various WindowContainer implementations
			if (className.contains("TabbedDocument") ||
			    className.contains("WindowContainer") ||
			    className.equals("Tabbox")) {
				return child;
			}

			Component found = findWindowContainerRecursive(child);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	/**
	 * Find component by type and optional ID.
	 *
	 * @param page Page to search
	 * @param type Component type
	 * @param id Optional ID (can be null)
	 * @return Component, or null if not found
	 */
	@SuppressWarnings("unchecked")
	private <T extends Component> T findComponentByType(org.zkoss.zk.ui.Page page, Class<T> type, String id) {
		if (id != null) {
			try {
				Component comp = page.getFellow(id);
				if (type.isInstance(comp)) {
					return (T) comp;
				}
			} catch (Exception e) {
				// ID not found, continue
			}
		}

		// Recursively search all page components
		for (Component root : page.getRoots()) {
			T found = findComponentByTypeRecursive(root, type);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	/**
	 * Recursively find component by type.
	 */
	@SuppressWarnings("unchecked")
	private <T extends Component> T findComponentByTypeRecursive(Component parent, Class<T> type) {
		if (type.isInstance(parent)) {
			return (T) parent;
		}

		for (Component child : parent.getChildren()) {
			T found = findComponentByTypeRecursive(child, type);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	/**
	 * Handle tab selection event from WindowContainer.
	 * Extracts windowNo and tabNo from the selected tab and updates context.
	 *
	 * @param event Tab selection event
	 */
	private void handleTabSelectionEvent(Event event) {
		try {
			// Event target should be a Tab or Tabpanel
			Component target = event.getTarget();
			log.log(Level.FINE, "Tab selection event received from: " + target.getClass().getSimpleName());

			// Extract windowNo and tabNo from the selected tab
			// The exact approach depends on iDempiere's window implementation
			// Try reflection to get windowNo and tabNo from tab content

			if (target instanceof org.zkoss.zul.Tab) {
				org.zkoss.zul.Tab tab = (org.zkoss.zul.Tab) target;
				org.zkoss.zul.Tabpanel panel = tab.getLinkedPanel();

				if (panel != null) {
					extractContextFromTabpanel(panel);
				}
			} else if (target instanceof org.zkoss.zul.Tabpanel) {
				extractContextFromTabpanel((org.zkoss.zul.Tabpanel) target);
			}

		} catch (Exception e) {
			log.log(Level.FINE, "Error handling tab selection event", e);
		}
	}

	/**
	 * Extract windowNo and tabNo from a Tabpanel.
	 * Uses reflection to find ADWindow components and extract context.
	 *
	 * @param panel Tabpanel
	 */
	private void extractContextFromTabpanel(org.zkoss.zul.Tabpanel panel) {
		try {

			// Search for ADTabpanel which contains GridTab
			Component adTabpanel = findADWindowRecursive(panel, 0);

			if (adTabpanel != null) {

				try {
					// ADTabpanel has getGridTab() method which returns GridTab
					// GridTab has getWindowNo() and getTabNo() methods
					java.lang.reflect.Method getGridTab = adTabpanel.getClass().getMethod("getGridTab");
					Object gridTab = getGridTab.invoke(adTabpanel);

					if (gridTab != null) {

						// Get windowNo from GridTab
						java.lang.reflect.Method getWindowNo = gridTab.getClass().getMethod("getWindowNo");
						int windowNo = (Integer) getWindowNo.invoke(gridTab);

						// Get tabNo from GridTab
						java.lang.reflect.Method getTabNo = gridTab.getClass().getMethod("getTabNo");
						int tabNo = (Integer) getTabNo.invoke(gridTab);

						// Update context!
						setWindowContext(windowNo, tabNo);
						return;
					} else {
					}
				} catch (Exception e) {
				}
			} else {
			}
		} catch (Exception e) {
		}
	}

	/**
	 * Recursively search for ADTabpanel component in component tree.
	 * ADTabpanel contains GridTab which has windowNo and tabNo.
	 *
	 * @param parent Parent component to search
	 * @param depth Current recursion depth (for logging)
	 * @return ADTabpanel component, or null if not found
	 */
	/**
	 * Find ADTabpanel component in component tree.
	 * <p>Wrapper method for clarity - delegates to findADWindowRecursive.
	 *
	 * @param parent parent component to search from
	 * @return ADTabpanel component, or null if not found
	 */
	private Component findADTabpanel(Component parent) {
		return findADWindowRecursive(parent, 0);
	}

	/**
	 * Recursively search for ADTabpanel component.
	 * <p>ADTabpanel has the GridTab object which contains windowNo and tabNo.
	 *
	 * @param parent parent component
	 * @param depth current recursion depth
	 * @return ADTabpanel component, or null if not found
	 */
	private Component findADWindowRecursive(Component parent, int depth) {
		if (depth > 5) {
			// Reduced max depth since ADTabpanel is usually not very deep
			return null;
		}

		for (Component child : parent.getChildren()) {
			String className = child.getClass().getName();

			// Look for ADTabpanel which has GridTab
			if (className.equals("org.adempiere.webui.adwindow.ADTabpanel")) {
				return child;
			}

			// Recursively search children
			Component found = findADWindowRecursive(child, depth + 1);
			if (found != null) {
				return found;
			}
		}

		return null;
	}

	/**
	 * Detect and set the currently active tab on widget initialization.
	 * Called when widget is first attached to discover initial context.
	 */
	private void detectAndSetActiveTab() {
		try {

			if (windowContainer == null) {
				return;
			}

			// Find the selected/active tab in window container
			// Look for Tabs component and get selected tab
			Component tabsComponent = findTabsComponent(windowContainer);

			if (tabsComponent == null) {
				return;
			}


			if (tabsComponent instanceof org.zkoss.zul.Tabs) {
				org.zkoss.zul.Tabs tabs = (org.zkoss.zul.Tabs) tabsComponent;
				org.zkoss.zul.Tabbox tabbox = tabs.getTabbox();

				if (tabbox != null) {
					org.zkoss.zul.Tab selectedTab = (org.zkoss.zul.Tab) tabbox.getSelectedTab();

					if (selectedTab != null) {
						org.zkoss.zul.Tabpanel panel = selectedTab.getLinkedPanel();
						if (panel != null) {
							extractContextFromTabpanel(panel);
						} else {
						}
					} else {
					}
				} else {
				}
			} else {
			}
		} catch (Exception e) {
		}
	}

	/**
	 * Find Tabs component within WindowContainer.
	 */
	private Component findTabsComponent(Component parent) {
		if (parent instanceof org.zkoss.zul.Tabs) {
			return parent;
		}

		for (Component child : parent.getChildren()) {
			if (child instanceof org.zkoss.zul.Tabs) {
				return child;
			}

			Component found = findTabsComponent(child);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	// =========================================================================================
	// END SELF-MANAGING CONTEXT TRACKING
	// =========================================================================================

	/**
	 * Redact sensitive data from context
	 * @param context context object
	 * @param sensitiveFields array of sensitive field names
	 */
	private void redactSensitiveData(JSONObject context, String[] sensitiveFields) {
		if (context == null || !context.has("record_data")) {
			return;
		}

		JSONObject recordData = context.getJSONObject("record_data");
		for (String field : sensitiveFields) {
			// Case-sensitive check
			if (recordData.has(field)) {
				recordData.put(field, "[REDACTED]");
			}
			// Case-insensitive check
			for (String key : recordData.keySet()) {
				if (key.equalsIgnoreCase(field)) {
					recordData.put(key, "[REDACTED]");
				}
			}
		}
	}

	/**
	 * Update context indicator display
	 * @param hasContext true if context is available
	 */
	private void updateContextIndicator(boolean hasContext) {
		if (!contextEnabled || contextIndicator == null) {
			return;
		}

		boolean show;
		String contextInfo;

		if (chat instanceof MAIChat && ((MAIChat) chat).hasContext()) {
			// Context chat: show record identifier from the current thread root entry Subject (ADR-036 Phase 2b)
			show = true;
			String subject = null;
			if (currentThreadRootId > 0) {
				MChatEntry rootEntry = new MChatEntry(sessionCtx, currentThreadRootId, null);
				if (rootEntry.get_ID() > 0) {
					subject = rootEntry.getSubject();
				}
			}
			if (subject != null && !subject.trim().isEmpty()) {
				contextInfo = subject;
			} else {
				// Fall back to identifier from live context if Subject not yet written
				String identifier = resolveRecordIdentifier();
				contextInfo = identifier != null ? identifier : "Record";
			}
		} else if (hasContext && currentContext != null) {
			// Global chat with context: show window > tab name
			show = true;
			String windowName = "No window";
			String tabName = "";
			if (currentContext.has("window_metadata")) {
				JSONObject windowMeta = currentContext.getJSONObject("window_metadata");
				windowName = windowMeta.optString("name", "Unknown");
			}
			if (currentContext.has("tab_context")) {
				JSONObject tabCtx = currentContext.getJSONObject("tab_context");
				tabName = tabCtx.optString("tab_name", "Unknown");
			}
			contextInfo = windowName + " > " + tabName;
		} else {
			show = false;
			contextInfo = "No window open";
		}

		String display = show ? "block" : "none";
		String escapedInfo = Util.maskHTML(contextInfo, true);

		Clients.evalJavaScript(
			"var el = document.getElementById('aiContextIndicator_" + getUuid() + "');" +
			"if(el) { var div = el.querySelector('div'); if(div) div.style.display='" + display + "'; }" +
			"var info = document.getElementById('contextInfo_" + getUuid() + "');" +
			"if(info) info.textContent='" + escapedInfo + "';"
		);
	}

	// ========================================================================
	// Access Control UI (ADR-036)
	// ========================================================================

	/**
	 * Build HTML for access indicator based on access level
	 * @param access current access level
	 * @return HTML string for indicator
	 */
	private String buildAccessIndicatorHtml(ChatAccess access) {
		if (access == ChatAccess.OWNER || access == ChatAccess.WRITE) {
			// No indicator needed for full access
			return "<div id='accessBadge_" + getUuid() + "' class='ai-hidden'></div>";
		}

		if (access == ChatAccess.READ) {
			// Read-only badge
			return "<div id='accessBadge_" + getUuid() + "' class='ai-access-indicator'>" +
				"<i class='z-icon-Lock' style='font-size: 12px;'></i> " +
				"<span>" + Msg.getMsg(sessionCtx, "ReadOnly") + "</span>" +
				"</div>";
		}

		// No access - should not normally be shown
		return "<div id='accessBadge_" + getUuid() + "' class='ai-hidden'></div>";
	}

	/**
	 * Update access indicator and input state based on current access level
	 */
	private void updateAccessIndicator() {
		if (accessIndicator == null) {
			return;
		}

		// Update indicator HTML
		accessIndicator.setContent(buildAccessIndicatorHtml(currentAccess));

		// Disable input for read-only access
		boolean canWrite = currentAccess.ordinal() >= ChatAccess.WRITE.ordinal();
		inputBox.setDisabled(!canWrite);
		sendButton.setDisabled(!canWrite);
		newThreadButton.setDisabled(!canWrite);

		if (!canWrite) {
			inputBox.setPlaceholder(Msg.getMsg(sessionCtx, "ReadOnly"));
		} else {
			inputBox.setPlaceholder(Msg.getMsg(sessionCtx, "AIChatPlaceholder"));
		}

		log.log(Level.FINE, "Access indicator updated: " + currentAccess + ", canWrite=" + canWrite);
	}

	/**
	 * Get current access level
	 * @return current ChatAccess level
	 */
	public ChatAccess getCurrentAccess() {
		return currentAccess;
	}

	/**
	 * Get current context
	 * @return current context JSON or null
	 */
	public JSONObject getCurrentContext() {
		return currentContext;
	}

	/**
	 * Check if context is enabled
	 * @return true if context support is enabled
	 */
	public boolean isContextEnabled() {
		return contextEnabled;
	}

	/**
	 * Load Markdown rendering libraries (marked.js for Markdown, Prism.js for syntax highlighting)
	 */
	private void loadMarkdownLibraries() {
		// Load libraries via CDN using Clients.evalJavaScript
		// This runs once when the widget is initialized
		String script =
			"(function() {" +
			"  if (window.markedLoaded && window.prismLoaded) return;" +

			// Load marked.js (Markdown parser)
			"  if (!window.markedLoaded) {" +
			"    var markedScript = document.createElement('script');" +
			"    markedScript.src = 'https://cdn.jsdelivr.net/npm/marked@11.1.1/marked.min.js';" +
			"    markedScript.onload = function() { window.markedLoaded = true; };" +
			"    document.head.appendChild(markedScript);" +
			"  }" +

			// Load Prism.js CSS (syntax highlighting styles)
			"  if (!window.prismLoaded) {" +
			"    var prismCSS = document.createElement('link');" +
			"    prismCSS.rel = 'stylesheet';" +
			"    prismCSS.href = 'https://cdn.jsdelivr.net/npm/prismjs@1.29.0/themes/prism.min.css';" +
			"    document.head.appendChild(prismCSS);" +

			// Add custom CSS for markdown content
			"    var customCSS = document.createElement('style');" +
			"    customCSS.textContent = '" +
			"      .ai-markdown-content { line-height: 1.6; }" +
			"      .ai-markdown-content p { margin: 0.5em 0; }" +
			"      .ai-markdown-content h1 { font-size: 1.5em; font-weight: 600; margin: 1em 0 0.5em 0; }" +
			"      .ai-markdown-content h2 { font-size: 1.3em; font-weight: 600; margin: 0.9em 0 0.4em 0; }" +
			"      .ai-markdown-content h3 { font-size: 1.1em; font-weight: 600; margin: 0.8em 0 0.3em 0; }" +
			"      .ai-markdown-content code { " +
			"        background: #f5f5f5; " +
			"        padding: 2px 6px; " +
			"        border-radius: 3px; " +
			"        font-family: Consolas, Monaco, \"Courier New\", monospace; " +
			"        font-size: 0.9em; " +
			"      }" +
			"      .ai-markdown-content pre { " +
			"        background: #f5f5f5; " +
			"        border: 1px solid #e0e0e0; " +
			"        border-radius: 6px; " +
			"        padding: 12px; " +
			"        overflow-x: auto; " +
			"        margin: 0.8em 0; " +
			"      }" +
			"      .ai-markdown-content pre code { " +
			"        background: transparent; " +
			"        padding: 0; " +
			"        font-size: 0.85em; " +
			"      }" +
			"      .ai-markdown-content ul, .ai-markdown-content ol { " +
			"        margin: 0.5em 0; " +
			"        padding-left: 1.5em; " +
			"      }" +
			"      .ai-markdown-content li { margin: 0.3em 0; }" +
			"      .ai-markdown-content blockquote { " +
			"        border-left: 3px solid #e0e0e0; " +
			"        padding-left: 1em; " +
			"        margin: 0.8em 0; " +
			"        color: #666; " +
			"      }" +
			"      .ai-markdown-content a { color: #1976D2; text-decoration: none; }" +
			"      .ai-markdown-content a:hover { text-decoration: underline; }" +
			"      .ai-markdown-content table { " +
			"        border-collapse: collapse; " +
			"        margin: 0.8em 0; " +
			"        width: 100%; " +
			"      }" +
			"      .ai-markdown-content table th, .ai-markdown-content table td { " +
			"        border: 1px solid #e0e0e0; " +
			"        padding: 8px; " +
			"        text-align: left; " +
			"      }" +
			"      .ai-markdown-content table th { " +
			"        background: #f5f5f5; " +
			"        font-weight: 600; " +
			"      }" +
			"    ';" +
			"    document.head.appendChild(customCSS);" +

			// Load Prism.js core
			"    var prismScript = document.createElement('script');" +
			"    prismScript.src = 'https://cdn.jsdelivr.net/npm/prismjs@1.29.0/prism.min.js';" +
			"    prismScript.setAttribute('data-manual', '');" +

			// Load common language components
			"    prismScript.onload = function() {" +
			"      var languages = ['java', 'javascript', 'python', 'sql', 'json', 'xml', 'bash'];" +
			"      var loaded = 0;" +
			"      languages.forEach(function(lang) {" +
			"        var langScript = document.createElement('script');" +
			"        langScript.src = 'https://cdn.jsdelivr.net/npm/prismjs@1.29.0/components/prism-' + lang + '.min.js';" +
			"        langScript.onload = function() {" +
			"          loaded++;" +
			"          if (loaded === languages.length) window.prismLoaded = true;" +
			"        };" +
			"        document.head.appendChild(langScript);" +
			"      });" +
			"    };" +
			"    document.head.appendChild(prismScript);" +
			"  }" +
			"})();";

		Clients.evalJavaScript(script);
	}

	// ========================================================================
	// Stop Button / Request Cancellation (ADR-031)
	// ========================================================================

	/**
	 * Show the stop button and hide the send button.
	 * Called when AI processing starts.
	 */
	private void showStopButton() {
		sendButton.setSclass("ai-send-btn ai-hidden");
		stopButton.setSclass("ai-stop-btn ai-visible");
	}

	/**
	 * Show the send button and hide the stop button.
	 * Called when AI processing completes or is cancelled.
	 */
	private void showSendButton() {
		stopButton.setSclass("ai-stop-btn ai-hidden");
		sendButton.setSclass("ai-send-btn ai-visible");
	}

	/**
	 * Cancel the current AI request.
	 * Called when stop button is clicked.
	 */
	private void cancelCurrentRequest() {
		log.info("[CANCEL] Cancel request initiated, streamingInProgress=" + streamingInProgress);

		// SAFETY: Atomic cancellation to prevent race conditions
		if (requestCancelled.compareAndSet(false, true)) {
			// Only execute cancel logic once
			streamingInProgress = false;

			// Cancel the CompletableFuture if running (may not help much since streaming is async)
			if (currentRequest != null && !currentRequest.isDone()) {
				currentRequest.cancel(true);
				log.info("[CANCEL] CompletableFuture cancelled");
			}

			// Mark streaming message as cancelled and persist partial response
			if (currentStreamingMessage != null) {
				currentStreamingMessage.markCancelled();
				log.info("[CANCEL] Streaming message marked as cancelled");

				// Persist partial response to database
				persistCancelledResponse();
			}
		} else {
			log.info("[CANCEL] Cancel already in progress, ignoring duplicate request");
		}

		// Reset UI state
		hideLoading();
		showSendButton();
		sendButton.setDisabled(false);
		inputBox.setDisabled(false);
		inputBox.focus();
		currentStreamingMessage = null;
	}

	// Note: parseErrorMessage and formatKnownError methods have been moved to
	// com.cloudempiere.ai.error.AIErrorHandler for better separation of concerns
	// and to enable AD_Issue creation with error tracking.

	/**
	 * Persist the cancelled/partial AI response to the database.
	 * Called when user cancels a streaming request.
	 */
	private void persistCancelledResponse() {
		if (currentStreamingMessage == null) {
			return;
		}

		try {
			// Get partial markdown and HTML content
			String partialMarkdown = currentStreamingMessage.getContent();
			String partialHtml = currentStreamingMessage.getRenderedHtml();

			if (partialMarkdown == null) {
				partialMarkdown = "";
			}

			// If HTML not available (cancelled before completion), render markdown as fallback
			if (partialHtml == null || partialHtml.isEmpty()) {
				if (!partialMarkdown.isEmpty()) {
					java.util.Locale userLocale = org.compiere.util.Env.getLanguage(sessionCtx).getLocale();
					partialHtml = com.cloudempiere.ai.util.AIMessageRenderer.render(
						partialMarkdown, sessionCtx, getUuid(), userLocale);
				}
			}

			// Append cancellation notice
			String cancelNoticeMarkdown = "\n\n*AI request cancelled*";
			String cancelNoticeHtml = "<p><em>AI request cancelled</em></p>";

			String persistedMarkdown = partialMarkdown.isEmpty()
				? cancelNoticeMarkdown
				: partialMarkdown + cancelNoticeMarkdown;

			String persistedHtml = (partialHtml == null || partialHtml.isEmpty())
				? cancelNoticeHtml
				: partialHtml + cancelNoticeHtml;

			// Get MAIChat instance
			MAIChat aiChat = (chat instanceof MAIChat) ?
				(MAIChat) chat :
				new MAIChat(sessionCtx, chat.getCM_Chat_ID(), null);

			// Create AI chat entry with partial response (both markdown and HTML)
			MAIChatEntry aiEntry = MAIChatEntry.createAIResponse(
					aiChat, MAIProvider.getForUser(sessionCtx, null), persistedMarkdown, persistedHtml);

			// Set thread parent if applicable
			if (currentThreadRootId > 0) {
				aiEntry.setCM_ChatEntryParent_ID(currentThreadRootId);
			}

			aiEntry.saveEx();
			aiChat.saveEx();

			log.info("[CANCEL] Partial response persisted, MD len=" + persistedMarkdown.length() +
					", HTML len=" + persistedHtml.length());
		} catch (Exception e) {
			log.log(Level.WARNING, "Failed to persist cancelled response", e);
		}
	}

	/**
	 * Persist the error AI response to the database.
	 * Called when streaming encounters an error.
	 *
	 * <p>Stores both markdown (in CharacterData) and HTML (in ContentHTML).
	 *
	 * @param partialMarkdown the partial markdown content received before the error
	 * @param partialHtml the partial HTML content (already rendered) received before the error
	 * @param errorMessage the user-friendly error message (for logging only)
	 * @param threadRootId the thread root ID for proper threading
	 */
	private void persistErrorResponse(String partialMarkdown, String partialHtml,
			String errorMessage, int threadRootId) {
		try {
			String markdown = partialMarkdown;
			String html = partialHtml;

			if (markdown == null || markdown.isEmpty()) {
				// Fallback: use error message as markdown
				markdown = "**Error:** " + errorMessage;
			}

			if (html == null || html.isEmpty()) {
				// Fallback: render error message as HTML if no content
				html = "<p><strong>Error:</strong> " + Util.maskHTML(errorMessage, true) + "</p>";
			}

			// Get MAIChat instance
			MAIChat aiChat = (chat instanceof MAIChat) ?
				(MAIChat) chat :
				new MAIChat(sessionCtx, chat.getCM_Chat_ID(), null);

			// Create AI chat entry with error response (both markdown and HTML)
			MAIChatEntry aiEntry = MAIChatEntry.createAIResponse(aiChat, MAIProvider.getForUser(sessionCtx, null), markdown, html);

			// Set thread parent if applicable
			if (threadRootId > 0) {
				aiEntry.setCM_ChatEntryParent_ID(threadRootId);
			}

			aiEntry.saveEx();
			aiChat.saveEx();

			log.info("[ERROR] Error response persisted, MD len=" + markdown.length() +
					", HTML len=" + html.length());
		} catch (Exception e) {
			log.log(Level.WARNING, "Failed to persist error response", e);
		}
	}
}
