package wiki.ica.xiaomiao.mcluaide.client;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.blaze3d.platform.InputConstants;
import imgui.ImGui;
import imgui.type.ImString;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.MultilineTextField;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import wiki.ica.xiaomiao.mcluaide.client.mixin.MultiLineEditBoxAccessor;
import wiki.ica.xiaomiao.mcluaide.client.mixin.MultilineTextFieldAccessor;
import wiki.ica.xiaomiao.mcluaide.client.mixin.StringViewAccessor;
import wiki.ica.xiaomiao.mcluaide.McLuaIdeMod;
import wiki.ica.xiaomiao.mcluaide.network.LuaProtocol;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import wiki.ica.xiaomiao.mcluaide.api.client.McLuaIdeWindowApi;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Editing state and tool actions shared by the main and split ImGui editors. */
final class LuaIdeController {
	private final net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
	private final Font font = minecraft.font;
	private int width, height;
	private static final List<String> BASE_COMPLETIONS = buildCompletions();
	private static final Path CONFIG_DIRECTORY = FabricLoader.getInstance().getConfigDir().resolve("mc_lua_ide");

	private static List<String> buildCompletions() {
		List<String> completions = new ArrayList<>(List.of(
			"and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto",
			"if", "in", "local", "nil", "not", "or", "repeat", "return", "then", "true", "until", "while",
			"assert", "error", "ipairs", "next", "pairs", "pcall", "print", "select", "tonumber", "tostring", "type", "xpcall",
			"math.abs", "math.ceil", "math.floor", "math.max", "math.min", "math.random", "math.sqrt",
			"string.find", "string.format", "string.gsub", "string.len", "string.lower", "string.sub", "string.upper",
			"table.concat", "table.insert", "table.remove", "table.sort"));
		return List.copyOf(completions);
	}

	private static List<String> completions(List<String> variables) {
		List<String> completions = new ArrayList<>(BASE_COMPLETIONS);
		completions.addAll(LuaApiDocumentation.symbols());
		completions.addAll(variables);
		return completions;
	}

	private final ImGuiIdeScreen nativeOwner;
	private String nativeActivatedTool;
	private boolean nativeOpening;
	private boolean nativeDebugRun = true;
	private String scriptName = "";
	private final Map<String, OpenDocument> openDocuments = new LinkedHashMap<>();
	private OpenDocument currentDocument;
	private final LuaFileRecovery fileRecovery;
	private final Map<String, RecoveryTracking> recoveryTracking = new HashMap<>();
	private final Deque<LuaFileRecovery.Entry> recoveryRestoreQueue = new ArrayDeque<>();
	private boolean recoveryClosed, recoveryRestoring;
	private long nextRecoverySnapshot;
	private String reportedRecoveryFailure = "";
	private final LuaBreakpointStore breakpointStore;
	private final LuaFunctionFolding.State draftFunctionFolds = new LuaFunctionFolding.State();
	private String observedDebuggerStop = "", pendingDebuggerReveal = "";
	private String pendingDebuggerLocation = "";
	private int pendingDebuggerLine;
	private LuaAiAgent.Problem aiProblem, aiRuntimeProblem, aiRunSource;
	private long observedAiCallbackError;
	private LuaAiAgent.Mark hoveredAiMark;
	private long observedMcpRevision;
	private final LuaAiController ai = new LuaAiController(new LuaAiController.Host() {
		public LuaAiAgent.Problem currentProblem() { return currentAiProblem(); }
		public LuaAiAgent.Workspace workspace() { return aiWorkspace(); }
		public void dispatch(Runnable action) { minecraft.execute(action); }
		public void log(String text) { appendAiOutput(text); }
		public LuaAiAnalysisHistory analysisHistory(LuaAiAgent.Problem problem) {
			return aiRunSource != null && outputExecution != null
					&& aiRunSource.path().equals(problem.path()) && aiRunSource.source().equals(problem.source())
					? outputExecution.aiAnalysisHistory() : null;
		}
	});
	private final MarkdownManualDocument.Document manualDocument = MarkdownManualDocument.load();
	private MultiLineEditBox editor;
	private ScriptManager.ScriptExecution runningExecution;
	private ScriptManager.ScriptExecution outputExecution;
	private ScriptManager.ExecutionResult observedExecutionResult;
	private long observedOutputLineCount;
	private boolean outputVisible;
	private final List<String> outputLines = new ArrayList<>();
	private final ImString outputSearch = new ImString(256);
	private final ImString outputText = new ImString(256);
	private boolean focusOutputSearch, outputInputActive;
	private LuaPersonalizationScreen personalizationPanel;
	private LuaGitScreen gitPanel;
	private LuaApiExportScreen exportPanel;
	private final Deque<String> undoHistory = new ArrayDeque<>();
	private final Deque<String> redoHistory = new ArrayDeque<>();
	private String lastSnapshot = "";
	private String lastSavedSource = "";
	private String cachedSource = "";
	private boolean sourceLoaded;
	private boolean sourceLoading;
	private boolean internalTextChange;
	private LuaPersonalizationSettings personalization = LuaPersonalizationSettings.load();
	private LuaSyntaxHighlighter.Theme theme = personalization.theme;
	private float codeScale = personalization.fontPercent / 100.0F;
	private Font codeFont;
	private boolean manualOpen;
	private LuaInsertOverlay insertOverlay;
	private LuaApiDocsOverlay apiDocsOverlay;
	private final Map<ToolWindow, LuaExtensionWindow> extensionWindows = new LinkedHashMap<>();
	private static final Path EXTENSION_LAYOUT_FILE = CONFIG_DIRECTORY.resolve("extension-window-layout.properties");
	private LuaVariableOverlay variableOverlay;
	private LuaFileOverlay fileOverlay;
	private LuaFileOverlay datapackOverlay;
	private LuaResourcePackToolOverlay resourceDirectoryOverlay;
	private LuaResourcePackToolOverlay resourceJsonOverlay;
	private LuaResourcePackToolOverlay resourcePngOverlay;
	private LuaComponentEditorOverlay componentEditorOverlay;
	private LuaDatapackJsonEditorOverlay datapackJsonEditorOverlay;
	private LuaTextJsonOverlay textJsonOverlay;
	private LuaMinecraftUiEditorOverlay minecraftUiEditorOverlay;
	private ComponentInsertionTarget componentInsertionTarget;
	private TextJsonInsertionTarget textJsonInsertionTarget;
	private final Set<ToolWindow> shortcutOpenedTools = new HashSet<>();
	private List<String> suggestions = List.of();
	private int selectedSuggestion;
	private int completionStart;
	private int functionSuggestionRevision;
	private Map<String, String> functionSuggestionTooltips = Map.of();
	private Map<String, LuaArgumentCompletion.Choice> argumentSuggestionChoices = Map.of();
	private Map<String, LuaArgumentCompletion.Choice> moduleSuggestionChoices = Map.of();
	private final LuaModuleCompletion moduleCompletion = new LuaModuleCompletion();
	private final Map<String, ModuleSource> moduleSources = new LinkedHashMap<>();
	private final Set<String> moduleSourceRequests = new HashSet<>();
	private final Map<String, Long> moduleSourceFailures = new HashMap<>();
	private final Map<LuaInsertCatalog.Kind, List<LuaInsertCatalog.Entry>> argumentCatalogs = new LinkedHashMap<>();
	private final Set<LuaInsertCatalog.Kind> argumentCatalogRequests = new HashSet<>();
	private int argumentCatalogRevision = -1;
	private int argumentApiRevision = -1;
	private String dismissedSuggestionSource;
	private int dismissedSuggestionCursor = -1;
	private int completionEnd;
	private double animatedSuggestionSelection;
	private double animatedSuggestionScroll;
	private double targetSuggestionScroll;
	private long suggestionAnimationNanos;
	private boolean suggestionAnimationReady;
	private final AtomicInteger validationRevision = new AtomicInteger();
	private List<LuaSyntaxHighlighter.ErrorRange> editorErrorRanges = List.of();
	private Set<Integer> errorLineNumbers = Set.of();
	private Set<Integer> warningLineNumbers = Set.of();
	private String syntaxMessage = LuaUiText.text("正在检查语法…");
	private String validationDetail = LuaUiText.text("正在检查 Lua 语法和 MC API 参数…");
	private int syntaxColor = 0xFFFFFF55;
	private String status = LuaUiText.text("Tab 补全 · Ctrl+F 搜索 · Ctrl+F1 API 文档 · Ctrl+S 保存 · Ctrl+Enter 运行");

	private static final class ToolWindow {
		private enum Kind { MANUAL, INSERT, API_DOCS, COMPONENT_EDITOR, DATAPACK_JSON_EDITOR, TEXT_JSON, MINECRAFT_UI, FILES, DATAPACK_FILES, RESOURCE_FILES, RESOURCE_JSON, RESOURCE_PNG, OUTPUT, VARIABLES, GIT, PERSONALIZATION, EXPORT, EXTENSION }
		private static final Map<String, ToolWindow> TOKENS = new LinkedHashMap<>();
		static final ToolWindow MANUAL = builtin(Kind.MANUAL);
		static final ToolWindow INSERT = builtin(Kind.INSERT);
		static final ToolWindow API_DOCS = builtin(Kind.API_DOCS);
		static final ToolWindow COMPONENT_EDITOR = builtin(Kind.COMPONENT_EDITOR);
		static final ToolWindow DATAPACK_JSON_EDITOR = builtin(Kind.DATAPACK_JSON_EDITOR);
		static final ToolWindow TEXT_JSON = builtin(Kind.TEXT_JSON);
		static final ToolWindow MINECRAFT_UI = builtin(Kind.MINECRAFT_UI);
		static final ToolWindow FILES = builtin(Kind.FILES);
		static final ToolWindow DATAPACK_FILES = builtin(Kind.DATAPACK_FILES);
		static final ToolWindow RESOURCE_FILES = builtin(Kind.RESOURCE_FILES);
		static final ToolWindow RESOURCE_JSON = builtin(Kind.RESOURCE_JSON);
		static final ToolWindow RESOURCE_PNG = builtin(Kind.RESOURCE_PNG);
		static final ToolWindow OUTPUT = builtin(Kind.OUTPUT);
		static final ToolWindow VARIABLES = builtin(Kind.VARIABLES);
		static final ToolWindow GIT = builtin(Kind.GIT);
		static final ToolWindow PERSONALIZATION = builtin(Kind.PERSONALIZATION);
		static final ToolWindow EXPORT = builtin(Kind.EXPORT);
		final Kind kind;
		final String id;
		private ToolWindow(Kind kind, String id) { this.kind = kind; this.id = id; }
		private static ToolWindow builtin(Kind kind) {
			ToolWindow tool = new ToolWindow(kind, "");
			TOKENS.put(kind.name(), tool); return tool;
		}
		static ToolWindow extension(String id) {
			return TOKENS.computeIfAbsent("EXT:" + id, ignored -> new ToolWindow(Kind.EXTENSION, id));
		}
		static ToolWindow valueOf(String name) {
			if (name.startsWith("EXT:")) return extension(name.substring(4));
			ToolWindow tool = TOKENS.get(name);
			if (tool == null) throw new IllegalArgumentException(name);
			return tool;
		}
		String name() { return kind == Kind.EXTENSION ? "EXT:" + id : kind.name(); }
	}
	private List<ToolWindow> toolWindows() {
		List<ToolWindow> result = new ArrayList<>();
		for (ToolWindow.Kind kind : ToolWindow.Kind.values())
			if (kind != ToolWindow.Kind.EXTENSION) result.add(ToolWindow.valueOf(kind.name()));
		result.addAll(extensionWindows.keySet());
		return result;
	}

	private enum ScaleTarget {
		FONT,
		INTERFACE
	}

	private record ComponentInsertionTarget(String source, int start, int end) {
	}

	private record TextJsonInsertionTarget(String script, String source, int start, int end) {
	}

	LuaIdeController(ImGuiIdeScreen owner) {
		this.nativeOwner = owner;
		this.fileRecovery = owner.recoveryStore();
		this.breakpointStore = LuaBreakpointClient.store();
	}

	void init(int width, int height) {
		this.width = width;
		this.height = height;
		codeFont = personalization.editorFont(minecraft);
		editor = MultiLineEditBox.builder().setShowBackground(false).setShowDecorations(false)
				.setCursorColor(personalization.cursorColor)
				.build(codeFont, 900, 532, Component.translatable("screen.mc_lua_ide.editor"));
		editor.setCharacterLimit(LuaProtocol.MAX_SCRIPT_CHARS);
		editor.active = false;
		editor.setFocused(true);
		LuaSyntaxHighlighter.register(editor);
		LuaSyntaxHighlighter.setTheme(editor, theme);
		LuaSyntaxHighlighter.setScale(editor, codeScale);
		LuaSyntaxHighlighter.setPersonalization(editor, personalization);
		LuaEditorViewport.register(editor, codeFont, personalization.codeWordWrap);
		updateEditorFlowWidth();
		editor.setValueListener(value -> {
			if (!value.equals(cachedSource) && currentDocument != null) {
				ai.edited(aiPath(currentDocument)); hoveredAiMark = null; aiRuntimeProblem = null;
				currentDocument.mcpMarks = List.of();
			}
			if (currentDocument != null && !currentDocument.json && sourceLoaded) {
				boolean hasBreakpoints = !breakpointStore.lines(currentDocument.name).isEmpty();
				// Document loads set cachedSource before setValue; undo/indent edits do not.
				breakpointStore.edit(currentDocument.name, cachedSource, value);
				if (hasBreakpoints) LuaBreakpointClient.changed();
			}
			cachedSource = value;
			if (currentDocument != null && currentDocument.binary()) return;
			recordHistory(value);
			refreshSuggestions();
			scheduleValidation(value);
		});
		if (insertOverlay == null) {
			insertOverlay = new LuaInsertOverlay(minecraft, font, this::insertCatalogEntry);
		}
		insertOverlay.resize(width, height);
		if (apiDocsOverlay == null) {
			apiDocsOverlay = new LuaApiDocsOverlay(minecraft, font, this::insertApiTemplate);
		}
		apiDocsOverlay.resize(width, height);
		if (variableOverlay == null) variableOverlay = new LuaVariableOverlay(font);
		variableOverlay.resize(width, height);
		if (componentEditorOverlay == null) {
			componentEditorOverlay = new LuaComponentEditorOverlay(minecraft, font,
					this::insertComponentPatch, message -> status = message);
		}
		componentEditorOverlay.setFunctionDocument(this::isFunctionDocument);
		componentEditorOverlay.resize(width, height);
		if (datapackJsonEditorOverlay == null) {
			datapackJsonEditorOverlay = new LuaDatapackJsonEditorOverlay(minecraft, font,
					this::insertDatapackJson, message -> status = message,
					() -> currentDatapackJsonCategory() != null ? currentDocument.name : null,
					this::currentDatapackJson);
		}
		datapackJsonEditorOverlay.resize(width, height);
		if (textJsonOverlay == null) {
			textJsonOverlay = new LuaTextJsonOverlay(minecraft, font,
					this::insertTextJson, message -> status = message);
		}
		textJsonOverlay.setFunctionDocument(this::isFunctionDocument);
		textJsonOverlay.resize(width, height);
		if (minecraftUiEditorOverlay == null) {
			minecraftUiEditorOverlay = new LuaMinecraftUiEditorOverlay(minecraft, font,
					this::insertMinecraftUiTemplate, message -> status = message);
		}
		minecraftUiEditorOverlay.resize(width, height);
		if (fileOverlay == null) {
			fileOverlay = new LuaFileOverlay(minecraft, font, scriptName, this::openScript,
					message -> status = message);
		}
		fileOverlay.resize(width, height);
		if (datapackOverlay == null) {
			datapackOverlay = new LuaFileOverlay(minecraft, font, "", this::openDatapackFile,
					message -> status = message, LuaFileOverlay.Mode.DATAPACK, this::onDatapackRenamed);
		}
		datapackOverlay.resize(width, height);
		if (resourceDirectoryOverlay == null) resourceDirectoryOverlay = new LuaResourcePackToolOverlay(
				minecraft, font, LuaResourcePackToolOverlay.Kind.DIRECTORY, this::openResourcePackFile,
				ignored -> { }, this::currentResourcePng, message -> status = message, this::canChangeResourcePath);
		if (resourceJsonOverlay == null) resourceJsonOverlay = new LuaResourcePackToolOverlay(
				minecraft, font, LuaResourcePackToolOverlay.Kind.JSON, ignored -> { },
				this::replaceResourceJsonSource, this::currentResourcePng, this::resourceJsonMessage,
				ignored -> true, () -> currentDocument != null && currentDocument.resource && !currentDocument.binary()
						? currentDocument.name : "");
		if (resourcePngOverlay == null) resourcePngOverlay = new LuaResourcePackToolOverlay(
				minecraft, font, LuaResourcePackToolOverlay.Kind.PNG, ignored -> { },
				ignored -> { }, this::currentResourcePng, message -> status = message, ignored -> true);
		resourceDirectoryOverlay.resize(width, height);
		resourceJsonOverlay.resize(width, height);
		resourcePngOverlay.resize(width, height);
		initializeExtensionWindows();
		LuaFunctionFolding.bind(textField(), draftFunctionFolds);
		restoreLastRun();
	}

	private boolean isScriptRunning() {
		return runningExecution != null && runningExecution.isRunning();
	}

	private void applyCodeFolding(LuaFunctionFolding.Action action) {
		if (!sourceLoaded || isJsonDocument() || isFunctionDocument() || editor == null || !editor.visible
				|| !LuaFunctionFolding.apply(textField(), action)) {
			status = LuaUiText.text("请先打开 Lua 文件，代码折叠仅改变显示，不修改源代码");
			return;
		}
		clearSuggestions();
		editor.setScrollAmount(editor.scrollAmount());
		rememberCurrentDocument();
		status = switch (action) {
			case EXPAND_ALL -> LuaUiText.text("已展开全部代码");
			case COLLAPSE_ALL -> LuaUiText.text("已折叠全部可折叠代码（函数、if 和数组／表）");
			case COLLAPSE_FUNCTIONS -> LuaUiText.text("已折叠全部函数代码");
		};
	}

	private void applyScale(ScaleTarget type, int percent) {
		if (type == ScaleTarget.FONT) setFontScale(percent / 100f, Integer.toString(percent));
	}

	private void setFontScale(float scale, String label) {
		codeScale = Math.max(0.10F, Math.min(3.0F, scale));
		personalization.fontPercent = Math.round(codeScale * 100);
		savePersonalization();
		LuaSyntaxHighlighter.setScale(editor, codeScale);
		updateEditorFlowWidth();
		editor.refreshScrollAmount();
		((MultiLineEditBoxAccessor) editor).mcLuaIde$scrollToCursor();
		status = "字号已切换为：" + label;
	}

	private void setTheme(LuaSyntaxHighlighter.Theme newTheme, String label) {
		theme = newTheme;
		personalization.theme = newTheme;
		savePersonalization();
		LuaSyntaxHighlighter.setTheme(editor, newTheme);
		status = "配色已切换为：" + label;
	}

	private void openPersonalization() {
		if (personalizationPanel == null) {
			personalizationPanel = new LuaPersonalizationScreen(this, personalization);
			personalizationPanel.openEmbedded(width, height);
		} else personalizationPanel.reopen();

		activateTool(ToolWindow.PERSONALIZATION);

	}

	private void openGitScreen() {
		if (gitPanel == null) {
			gitPanel = new LuaGitScreen(this);
			gitPanel.openEmbedded(width, height);
		} else gitPanel.reopen();

		activateTool(ToolWindow.GIT);

	}

	boolean hasUnsavedDocuments() {
		if (currentDocument != null) rememberCurrentDocument();
		return openDocuments.values().stream().anyMatch(OpenDocument::dirty);
	}

	/** Reload only saved server documents. Edits made while a Git request was in flight are preserved. */
	void gitWorkspaceRestored() {
		if (!isCurrentIde()) return;
		if (currentDocument != null) rememberCurrentDocument();
		for (OpenDocument document : openDocuments.values()) {
			if (document.resource || document.dirty()) continue;
			document.readRevision++; document.loading = false;
			if (document.preview != null) document.preview.close(minecraft);
			document.preview = null;
			document.loaded = false;
			document.undo.clear(); document.redo.clear();
		}
		moduleSources.clear(); moduleSourceFailures.clear();
		if (currentDocument != null && !currentDocument.resource && !currentDocument.dirty() && !currentDocument.loading)
			restoreCurrentDocument();
		if (fileOverlay != null) fileOverlay.refreshScripts();
		if (datapackOverlay != null) datapackOverlay.refreshScripts();
	}

	/** Apply authoritative MCP saves to loaded and background tabs, without losing unsaved edits. */
	void syncMcpFiles() {
		if (editor == null || !isCurrentIde()) return;
		rememberCurrentDocument();
		if (observedMcpRevision != LuaMcpFileSync.revision()) {
			observedMcpRevision = LuaMcpFileSync.revision();
			for (var update : LuaMcpFileSync.snapshots()) {
				moduleSources.remove(update.change().name()); moduleSourceFailures.remove(update.change().name());
			}
			if (fileOverlay != null) fileOverlay.refreshScripts();
		}
		for (OpenDocument document : openDocuments.values()) {
			if (document.json || document.resource) continue;
			var update = LuaMcpFileSync.latest(document.name);
			if (update == null || update.revision() <= document.mcpRevision) continue;
			document.mcpRevision = update.revision();
			// Never a dialog: the IDE stays usable. Unsaved edits are not lost, they stay in undo, and the changed code is highlighted.
			boolean overUnsaved = document.dirty() && !document.source.equals(update.change().source());
			applyMcpUpdate(document, update);
			if (overUnsaved) status = LuaUiText.text("MCP 修改了 ") + document.displayName() + " · " + LuaUiText.text("未保存的内容可用 Ctrl+Z 找回，修改处已标色，悬浮按 Esc 清除");
		}
	}

	private void applyMcpUpdate(OpenDocument document, LuaMcpFileSync.Update update) {
		String before = document.source, source = update.change().source();
		boolean changed = !before.equals(source);
		if (document.loaded && changed) { document.undo.addLast(before); LuaTextHistory.trim(document.undo); document.redo.clear(); }
		document.cursor = wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges.hash(before).equals(update.change().beforeHash())
				? wiki.ica.xiaomiao.mcluaide.network.LuaTextChanges.mapCursor(update.change().edits(), document.cursor, source.length())
				: LuaTextHistory.mapCursor(before, source, document.cursor);
		if (changed && document.loaded) {
			breakpointStore.edit(document.name, before, source);
			LuaBreakpointClient.changed();
		}
		document.readRevision++; document.loading = false; document.loaded = true;
		document.source = document.savedSource = document.lastSnapshot = source;
		document.mcpMarks = update.dismissed() ? List.of() : mcpMarks(document, update.change());
		document.mcpSource = source; document.mcpRevision = update.revision();
		moduleSources.remove(document.name); moduleSourceFailures.remove(document.name);
		if (document == currentDocument) {
			restoreCurrentDocument(); clearSuggestions();
		}
		status = "MCP 已同步：" + document.displayName() + " · 修改处已标色，悬浮按 Esc 清除";
	}
	private List<LuaAiAgent.Mark> mcpMarks(OpenDocument document, wiki.ica.xiaomiao.mcluaide.network.LuaMcpFileChanged change) {
		List<LuaAiAgent.Mark> marks = new ArrayList<>(); String source = change.source();
		for (var edit : change.edits()) {
			int start = edit.start(), end = edit.end();
			boolean removed = start == end;
			if (removed) { start = Math.max(0, start - (start == source.length() ? 1 : 0)); end = Math.min(source.length(), start + 1); }
			if (start > 0 && start < source.length() && Character.isLowSurrogate(source.charAt(start))) start--;
			if (end > 0 && end < source.length() && Character.isLowSurrogate(source.charAt(end))) end++;
			if (start < end) marks.add(new LuaAiAgent.Mark(aiPath(document), "", start, end,
					removed ? "MCP 在此位置删除了代码。文件已同步到服务器保存版本。" : "这段代码由 MCP 修改，已同步到服务器保存版本。", "mcp"));
		}
		return List.copyOf(marks);
	}
	private void clearMcpMarks() {
		LuaMcpFileSync.dismissAll();
		for (var document : openDocuments.values()) document.mcpMarks = List.of();
	}

	void closePersonalizationPanel(LuaPersonalizationScreen panel) {
		if (personalizationPanel == panel) personalizationPanel = null;
	}

	void closeGitPanel(LuaGitScreen panel) {
		if (gitPanel == panel) gitPanel = null;
	}

	void closeExportPanel(LuaApiExportScreen panel) {
		if (exportPanel == panel) exportPanel = null;
	}

	void setPersonalization(LuaPersonalizationSettings settings) {
		personalization = settings;
		theme = settings.theme;
		codeScale = settings.fontPercent / 100.0F;
		LuaEditorBackground.reload();
		LuaSyntaxHighlighter.setTheme(editor, theme);
		LuaSyntaxHighlighter.setScale(editor, codeScale);
		LuaSyntaxHighlighter.setPersonalization(editor, personalization);
		LuaEditorViewport.register(editor, codeFont, personalization.codeWordWrap);
		updateEditorFlowWidth();
		status = LuaUiText.text("个性化设置已保存并应用");
	}

	private void savePersonalization() {
		try { personalization.save(); }
		catch (java.io.IOException error) { status = LuaUiText.text("保存个性化设置失败：") + error.getMessage(); }
	}

	private void toggleManual() {
		manualOpen = !manualOpen;
		if (manualOpen) activateTool(ToolWindow.MANUAL);
	}

	private void toggleInsertOverlay() {
		if (insertOverlay == null) return;
		if (isFunctionDocument()) { toggleFunctionInsertOverlay(); return; }
		shortcutOpenedTools.remove(ToolWindow.INSERT);
		componentInsertionTarget = null;
		LuaCursorContext.Argument argument = currentArgumentContext();
		if (insertOverlay.isOpen() && argument != null && insertOverlay.kind() != argument.kind()) {
			selectArgumentRange(argument);
			insertOverlay.open(argument.kind(), argument.query());
			insertOverlay.requestKeyboardFocus();
			activateTool(ToolWindow.INSERT);
			status = "已根据光标切换到" + argument.kind().label();
			syncOverlayState();
			return;
		}
		boolean opening = !insertOverlay.isOpen();

		if (opening) {

			selectArgumentRange(argument);
			insertOverlay.open(argument == null ? null : argument.kind(),
					argument == null ? "" : argument.query());
			activateTool(ToolWindow.INSERT);
			clearSuggestions();
			status = argument == null
					? LuaUiText.text("插入器已打开 · 输入文字搜索 · Ctrl+I 关闭")
					: "已识别 " + argument.symbol() + " 的参数" + (argument.index() + 1)
							+ " · 自动切换到" + argument.kind().label();
		} else {
			insertOverlay.close();
			status = LuaUiText.text("已关闭插入器");
		}
		syncOverlayState();
	}

	private void toggleApiDocs() {
		if (apiDocsOverlay == null) return;
		shortcutOpenedTools.remove(ToolWindow.API_DOCS);

		if (apiDocsOverlay.isOpen()) {
			apiDocsOverlay.close();
			status = LuaUiText.text("已关闭 API 文档");
		} else {
			apiDocsOverlay.open();
			activateTool(ToolWindow.API_DOCS);
			status = LuaUiText.text("API 文档已打开 · 可按中文、英文或拼音首字母筛选");
		}
		syncOverlayState();
	}

	private void toggleTextJsonEditor() {
		if (textJsonOverlay == null) return;
		shortcutOpenedTools.remove(ToolWindow.TEXT_JSON);
		textJsonInsertionTarget = null;

		if (textJsonOverlay.isOpen()) {
			textJsonOverlay.close();
			status = LuaUiText.text("已关闭文本 JSON 编辑器");
		} else {
			textJsonOverlay.open();
			activateTool(ToolWindow.TEXT_JSON);
			clearSuggestions();
			status = LuaUiText.text("文本 JSON 编辑器已打开 · 可设置十六进制颜色、字体和格式效果");
		}
		syncOverlayState();
	}

	private boolean formattingCode, reloadingResourcePacks, reloadingDatapacks;
	private String toolNotice = "";
	private long toolNoticeUntil;
	private void showToolNotice(String message) {
		status = message; toolNotice = message;
		toolNoticeUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
	}

	private void formatCurrentCode() {
		if (formattingCode) { status = LuaUiText.text("正在整理代码…"); return; }
		if (!sourceLoaded || currentDocument == null || currentDocument.binary()) {
			status = LuaUiText.text("请先打开一个可编辑的代码文件"); return;
		}
		OpenDocument document = currentDocument;
		String source = editor.getValue();
		formattingCode = true;
		toolNoticeUntil = 0;
		status = LuaUiText.text("正在整理代码…");
		CompletableFuture.supplyAsync(() -> {
			try { return LuaCodeFormatter.format(source, document.name, document.json); }
			catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
		}).whenComplete((formatted, error) -> minecraft.execute(() -> {
			formattingCode = false;
			if (error != null) { showToolNotice(LuaUiText.text("整理失败：") + ScriptManager.message(error)); return; }
			if (currentDocument != document || !editor.getValue().equals(source)) {
				status = "文件已切换或内容已修改，未应用整理结果，请重试"; return;
			}
			if (source.equals(formatted)) { status = LuaUiText.text("代码缩进已整齐，无需修改"); return; }
			if (formatted.length() > LuaProtocol.MAX_SCRIPT_CHARS) { status = "整理后的文件超过编辑上限"; return; }
			int caret = LuaCodeFormatter.mapCaret(source, formatted, textField().cursor());
			replaceRange(0, source.length(), formatted);
			textField().seekCursor(Whence.ABSOLUTE, caret);
			clearSuggestions();
			showToolNotice(LuaUiText.text("已按 4 个空格整理代码 · Ctrl+Z 可撤销 · 尚未保存"));
		}));
	}

	private void reloadClientResourcePacks() {
		if (reloadingResourcePacks) { status = LuaUiText.text("资源包正在重载…"); return; }
		reloadingResourcePacks = true;
		toolNoticeUntil = 0;
		status = "正在重载客户端资源包（仅加载已启用的资源包，未保存内容不会生效）…";
		try {
			minecraft.getResourcePackRepository().reload();
			minecraft.reloadResourcePacks().whenComplete((ignored, error) -> minecraft.execute(() -> {
				reloadingResourcePacks = false;
				showToolNotice(error == null ? LuaUiText.text("资源包重载完成，插入 ID 列表已更新") : LuaUiText.text("资源包重载失败：") + ScriptManager.message(error));
			}));
		} catch (RuntimeException error) {
			reloadingResourcePacks = false; showToolNotice(LuaUiText.text("资源包重载失败：") + ScriptManager.message(error));
		}
	}

	private void reloadServerDatapacks() {
		if (reloadingDatapacks) { status = LuaUiText.text("数据包正在重载…"); return; }
		reloadingDatapacks = true;
		toolNoticeUntil = 0;
		status = "正在重载服务器数据包（请先保存；维度等动态注册表修改仍可能需要重进存档）…";
		ScriptManager.reloadDatapacks().whenComplete((message, error) -> minecraft.execute(() -> {
			reloadingDatapacks = false;
			showToolNotice(error == null ? message : LuaUiText.text("数据包重载失败：") + ScriptManager.message(error));
		}));
	}

	private void exportCurrentApiDocumentation() {
		if (exportPanel == null) {
			exportPanel = new LuaApiExportScreen(this);

			exportPanel.openEmbedded(width, height);

		} else exportPanel.reopen();

		activateTool(ToolWindow.EXPORT);

		refreshExportDocumentation(exportPanel);
	}

	private void refreshExportDocumentation(LuaApiExportScreen targetPanel) {
		ScriptManager.refreshApiDocumentation().whenComplete((count, failure) -> minecraft.execute(() -> {
			if (failure != null) {
				targetPanel.setFailure(ScriptManager.message(failure));
				return;
			}
			List<LuaApiDocumentation.DocumentEntry> functions = LuaApiDocumentation.allEntries();
			List<LuaApiDocumentation.DocumentPage> pages = LuaApiDocumentation.allPages();
			targetPanel.setMarkdown(LuaApiMarkdownExporter.render(functions, pages),
					functions.size(), pages.size());
		}));
	}

	void setExportStatus(String message) { status = message; }

	private void toggleFunctionInsertOverlay() {
		var connection = minecraft.getConnection();
		McFunctionCursorContext.Target target = connection == null
				? McFunctionCursorContext.at(textField().value(), textField().cursor())
				: McFunctionCursorContext.at(textField().value(), textField().cursor(),
						connection.getCommands(), connection.getSuggestionsProvider());

		if (insertOverlay.isOpen() && target != null && insertOverlay.kind() != target.kind()) {
			openFunctionInsertTarget(target);
			status = "已切换到" + target.kind().label() + "；将插入原始 ID";
		} else if (insertOverlay.isOpen()) {
			insertOverlay.close();
			status = LuaUiText.text("已关闭插入器");
		} else {
			openFunctionInsertTarget(target);
			activateTool(ToolWindow.INSERT);
			status = target == null ? LuaUiText.text("已打开 ID 插入器；可手动切换类型")
					: "已识别命令参数为" + target.kind().label() + "；将插入原始 ID";
		}
		syncOverlayState();
	}

	private void openFunctionInsertTarget(McFunctionCursorContext.Target target) {
		if (target != null) {
			MultilineTextField field = textField();
			field.setSelecting(false);
			field.seekCursor(Whence.ABSOLUTE, target.start());
			field.setSelecting(true);
			field.seekCursor(Whence.ABSOLUTE, target.end());
			field.setSelecting(false);
		}
		insertOverlay.open(target == null ? null : target.kind(), target == null ? "" : target.query());
		insertOverlay.requestKeyboardFocus();
		clearSuggestions();
	}

	private void toggleDatapackJsonEditor() {
		if (datapackJsonEditorOverlay == null) return;
		shortcutOpenedTools.remove(ToolWindow.DATAPACK_JSON_EDITOR);

		if (datapackJsonEditorOverlay.isOpen()) {
			datapackJsonEditorOverlay.close();
			status = "已关闭数据包 JSON 编辑器";
		} else {
			datapackJsonEditorOverlay.open();
			activateTool(ToolWindow.DATAPACK_JSON_EDITOR);
			status = "数据包 JSON 编辑：选择类型、导入当前文件，或读取当前游戏中的示例";
		}
		syncOverlayState();
	}

	private void toggleMinecraftUiEditor() {
		if (minecraftUiEditorOverlay == null) return;
		shortcutOpenedTools.remove(ToolWindow.MINECRAFT_UI);

		if (minecraftUiEditorOverlay.isOpen()) {
			minecraftUiEditorOverlay.close();
			status = "已关闭 Minecraft UI 编辑器";
		} else {
			minecraftUiEditorOverlay.open();
			activateTool(ToolWindow.MINECRAFT_UI);
			clearSuggestions();
			status = "Minecraft UI 编辑器已打开 · 可编辑组件、保存模板并插入代码";
		}
		syncOverlayState();
	}

	private boolean openApiDocumentation(String symbol) {
		if (apiDocsOverlay == null || !apiDocsOverlay.openAt(symbol)) return false;
		shortcutOpenedTools.add(ToolWindow.API_DOCS);
		activateTool(ToolWindow.API_DOCS);

		if (insertOverlay != null) insertOverlay.releaseKeyboardFocus();
		status = "已定位 API 文档：" + symbol;
		syncOverlayState();
		return true;
	}

	private void openShortcutWindow(LuaWindowShortcuts.Target target) {
		if (target == LuaWindowShortcuts.Target.NONE) return;

		if (apiDocsOverlay != null) apiDocsOverlay.releaseKeyboardFocus();
		if (insertOverlay != null) insertOverlay.releaseKeyboardFocus();
		if (componentEditorOverlay != null) componentEditorOverlay.releaseKeyboardFocus();
		if (datapackJsonEditorOverlay != null) datapackJsonEditorOverlay.releaseKeyboardFocus();
		if (textJsonOverlay != null) textJsonOverlay.releaseKeyboardFocus();
		if (minecraftUiEditorOverlay != null) minecraftUiEditorOverlay.releaseKeyboardFocus();
		if (fileOverlay != null) fileOverlay.releaseKeyboardFocus();
		if (datapackOverlay != null) datapackOverlay.releaseKeyboardFocus();
		for (ToolWindow tool : List.of(ToolWindow.RESOURCE_FILES, ToolWindow.RESOURCE_JSON, ToolWindow.RESOURCE_PNG)) {
			LuaResourcePackToolOverlay overlay = resourceTool(tool);
			if (overlay != null) overlay.releaseKeyboardFocus();
		}
		clearSuggestions();
		ToolWindow tool = ToolWindow.valueOf(target.tool);
		switch (target) {
			case API_DOCS -> {
				if (openApiDocumentation(apiSymbolAtCursor())) return;
				tool = ToolWindow.API_DOCS;
				apiDocsOverlay.open();
				status = "已打开 API 文档";
			}
			case INSERT -> {
				tool = ToolWindow.INSERT;
				componentInsertionTarget = null;
				textJsonInsertionTarget = null;
				if (isFunctionDocument()) {
					var connection = minecraft.getConnection();
					openFunctionInsertTarget(connection == null
							? McFunctionCursorContext.at(textField().value(), textField().cursor())
							: McFunctionCursorContext.at(textField().value(), textField().cursor(),
									connection.getCommands(), connection.getSuggestionsProvider()));
				} else {
					LuaCursorContext.Argument argument = currentArgumentContext();
					selectArgumentRange(argument);
					insertOverlay.open(argument == null ? null : argument.kind(), argument == null ? "" : argument.query());
					insertOverlay.requestKeyboardFocus();
				}
				status = LuaUiText.text("已打开插入器 · 输入搜索，回车插入");
			}
			case OUTPUT -> {
				tool = ToolWindow.OUTPUT;
				if (!outputVisible) toggleOutputConsole();
			}
			case COMPONENT_EDITOR -> {
				tool = ToolWindow.COMPONENT_EDITOR;
				LuaCursorContext.ComponentArgument argument = currentItemComponentsArgumentContext();
				if (argument != null) { openComponentEditorForArgument(argument); return; }
				if (!componentEditorOverlay.isOpen()) {
					componentInsertionTarget = null;
					componentEditorOverlay.open();
				}
				componentEditorOverlay.requestKeyboardFocus();
				status = "已打开数据组件编辑器";
			}
			case MANUAL -> {
				if (!manualOpen) toggleManual();
			}
			case FILES -> { if (!fileOverlay.isOpen()) fileOverlay.open(); fileOverlay.requestKeyboardFocus(); }
			case DATAPACK_FILES -> { if (!datapackOverlay.isOpen()) datapackOverlay.open(); datapackOverlay.requestKeyboardFocus(); }
			case RESOURCE_FILES, RESOURCE_JSON, RESOURCE_PNG -> {
				if (!toolOpen(tool)) {
					if (target == LuaWindowShortcuts.Target.RESOURCE_JSON) toggleResourceJson();
					else toggleResourceTool(resourceTool(tool), tool);
				}
				resourceTool(tool).requestKeyboardFocus();
			}
			case DATAPACK_JSON_EDITOR -> {
				if (!datapackJsonEditorOverlay.isOpen()) toggleDatapackJsonEditor();
				datapackJsonEditorOverlay.requestKeyboardFocus();
			}
			case TEXT_JSON -> {
				LuaCursorContext.TextJsonArgument argument = currentTextJsonArgumentContext();
				if (argument != null) { openTextJsonEditorForArgument(argument); break; }
				if (!textJsonOverlay.isOpen()) toggleTextJsonEditor();
				textJsonOverlay.requestKeyboardFocus();
			}
			case MINECRAFT_UI -> {
				if (!minecraftUiEditorOverlay.isOpen()) toggleMinecraftUiEditor();
				minecraftUiEditorOverlay.requestKeyboardFocus();
			}
			case VARIABLES -> {
				if (!variableOverlay.isOpen()) toggleVariableOverlay();
			}
			case BREAKPOINTS, COLOR -> {
				if (!extensionWindows.containsKey(tool)) return;
				setExtensionWindowOpen(tool.id, true);

			}
			case GIT -> openGitScreen();
			case PERSONALIZATION -> openPersonalization();
			case NONE -> { return; }
		}
		shortcutOpenedTools.add(tool);
		activateTool(tool);
		syncOverlayState();
	}

	/** Only an enabled IDE Alt+F4 chord may cancel the native close request. */
	boolean handleAltFunctionClose(int modifiers) {
		LuaWindowShortcuts.Target target = personalization.windowShortcuts.match(InputConstants.KEY_F4, modifiers);
		if ((modifiers & LuaWindowShortcuts.ALT) == 0 || target == LuaWindowShortcuts.Target.NONE) return false;
		openShortcutWindow(target);
		return true;
	}

	private void openScript(String name) {
		if (!nativeOpening) { nativeOwner.open(ImGuiIdeDocument.Kind.LUA, name, true); return; }
		if (!ScriptManager.isValidName(name)) {
			status = "无法打开脚本：路径格式无效";
			return;
		}
		openDocument(name, false);
	}

	private void toggleResourceJson() {
		if (currentDocument != null && currentDocument.resource && !currentDocument.binary())
			resourceJsonOverlay.setJsonSource(editor.getValue());
		toggleResourceTool(resourceJsonOverlay, ToolWindow.RESOURCE_JSON);
	}
	private void toggleResourceTool(LuaResourcePackToolOverlay overlay, ToolWindow tool) {
		if (overlay == null) return;
		shortcutOpenedTools.remove(tool);

		if (overlay.isOpen()) overlay.close();
		else { overlay.open(); activateTool(tool); }
		syncOverlayState();
	}

	private LuaResourcePngCanvas currentResourcePng() {
		return currentDocument != null && currentDocument.resource ? currentDocument.pngCanvas : null;
	}

	private boolean canChangeResourcePath(String path) {
		for (OpenDocument document : openDocuments.values()) {
			if (document.resource && (document.name.equals(path) || document.name.startsWith(path + "/"))) return false;
		}
		return true;
	}

	private void resourceJsonMessage(String message) {
		if ("resource-json-refresh".equals(message)) {
			if (currentDocument != null && currentDocument.resource && !currentDocument.binary())
				resourceJsonOverlay.setJsonSource(editor.getValue());
			else status = LuaUiText.text("请先从 resourcepacks 目录打开 JSON 文件");
		} else status = message;
	}

	private void replaceResourceJsonSource(String source) {
		if (currentDocument == null || !currentDocument.resource || currentDocument.binary()) {
			status = LuaUiText.text("请先从 resourcepacks 目录打开 JSON 文件");
			return;
		}
		editor.setValue(source);
		cachedSource = source;
		currentDocument.source = source;
		scheduleValidation(source);
		status = LuaUiText.text("已同步至主编辑区 · Ctrl+S 保存");
	}

	private void openResourcePackFile(String path) {
		if (!nativeOpening) { nativeOwner.open(ImGuiIdeDocument.Kind.RESOURCEPACK, path, true); return; }
		if (path == null || !(LuaResourcePackWorkspace.editableText(path) || path.endsWith(".png") || path.endsWith(".ogg"))) {
			status = "支持编辑资源包 JSON、.mcmeta、PNG，以及预览 OGG 音频";
			return;
		}
		openDocument(path, true, true);
		if (path.endsWith(".png") && !resourcePngOverlay.isOpen()) {
			resourcePngOverlay.open();
			activateTool(ToolWindow.RESOURCE_PNG);
		}
	}

	private void openDatapackFile(String path) {
		if (!nativeOpening) { nativeOwner.open(ImGuiIdeDocument.Kind.DATAPACK, path, true); return; }
		if (path == null || !(path.endsWith(".json") || path.endsWith("/pack.mcmeta")
				|| path.endsWith(".mcfunction") || path.endsWith(".png")
				|| path.endsWith(".ogg") || path.endsWith(".nbt"))) {
			status = "无法打开：仅支持 JSON、mcfunction、PNG、OGG 与 NBT";
			return;
		}
		openDocument(path, true);
	}

	private void onDatapackRenamed(LuaFileOverlay.RenameResult renamed) {
		nativeOwner.datapackRenamed(renamed);
		rememberCurrentDocument();
		List<OpenDocument> documents = new ArrayList<>(openDocuments.values());
		openDocuments.clear();
		for (OpenDocument document : documents) {
			if (document.json && !document.resource && (document.name.equals(renamed.oldPath())
					|| renamed.directory() && document.name.startsWith(renamed.oldPath() + "/"))) {
				if (document.preview != null) {
					document.preview.close(minecraft);
					document.preview = null;
					document.loaded = false;
				}
				document.name = renamed.newPath() + document.name.substring(renamed.oldPath().length());
			}
			openDocuments.put(document.key(), document);
		}
		if (currentDocument != null && currentDocument.json && !currentDocument.resource) {
			scriptName = currentDocument.name;
			datapackOverlay.setCurrentScript(currentDocument.name);
			if (currentDocument.binary() && !currentDocument.loaded) restoreCurrentDocument();
		}

	}

	private void openDocument(String name, boolean json) {
		openDocument(name, json, false);
	}

	private void openDocument(String name, boolean json, boolean resource) {
		String key = (resource ? "resourcepack:" : json ? "datapack:" : "lua:") + name;
		if (!openDocuments.containsKey(key) && openDocuments.size() >= 32) {
			status = LuaUiText.text("最多同时打开 32 个文件；请先关闭一些标签");
			return;
		}
		rememberCurrentDocument();
		if (currentDocument != null && currentDocument.binary()) {
			LuaOggPreviewPlayer.stop();
			if (currentDocument.preview != null) currentDocument.preview.close(minecraft);
		}
		currentDocument = openDocuments.computeIfAbsent(key, ignored -> new OpenDocument(name, json, resource));
		scriptName = name;
		fileOverlay.setCurrentScript(json ? "" : name);
		datapackOverlay.setCurrentScript(json && !resource ? name : "");
		LuaSyntaxHighlighter.setJsonMode(editor, json && !name.endsWith(".mcfunction"));
		LuaSyntaxHighlighter.setFunctionMode(editor, json && name.endsWith(".mcfunction"));
		clearSuggestions();
		LuaFunctionFolding.bind(textField(), json ? null : currentDocument.functionFolds);
		restoreCurrentDocument();
		if (resource && !currentDocument.binary() && currentDocument.loaded)
			resourceJsonOverlay.setJsonSource(currentDocument.source);
		restoreBackgroundRun();

		syncOverlayState();
	}

	private void rememberCurrentDocument() {
		if (currentDocument == null || editor == null) return;
		OpenDocument document = currentDocument;
		if (document.binary()) return;
		if (!sourceLoaded) return;
		document.source = editor.getValue();
		document.savedSource = lastSavedSource;
		document.cursor = textField().cursor();
		document.scroll = editor.scrollAmount();
		document.lastSnapshot = lastSnapshot;
		document.undo.clear();
		document.undo.addAll(undoHistory);
		document.redo.clear();
		document.redo.addAll(redoHistory);
	}

	private void restoreCurrentDocument() {
		OpenDocument document = currentDocument;
		if (document == null || editor == null) return;
		if (document.binary()) {
			if (document.preview != null) document.preview.activate(minecraft);
			validationRevision.incrementAndGet();
			clearSuggestions();
			LuaSyntaxHighlighter.clearErrors(editor);
			sourceLoaded = false;
			sourceLoading = document.loading;
			internalTextChange = true;
			try { editor.setValue(""); }
			finally { internalTextChange = false; }
			editor.visible = false;

			syntaxMessage = document.resource && document.name.endsWith(".png") ? LuaUiText.text("● PNG 画布") : LuaUiText.text("● 只读预览");
			validationDetail = document.resource && document.name.endsWith(".png") ? LuaUiText.text("资源包图片可编辑 · 工具在独立窗口") : LuaUiText.text("PNG 图片 / OGG 音频 / NBT 树形内容");
			syntaxColor = 0xFF8CCFC6;
			if (!document.loaded && !document.loading) loadDocument(document);
			else status = "正在预览 " + document.displayName();
			syncOverlayState();
			return;
		}
		editor.visible = true;
		sourceLoaded = document.loaded;
		sourceLoading = document.loading;
		cachedSource = document.source;
		lastSavedSource = document.savedSource;
		undoHistory.clear();
		undoHistory.addAll(document.undo);
		redoHistory.clear();
		redoHistory.addAll(document.redo);
		restoreDocumentFolds(document);
		internalTextChange = true;
		try { editor.setValue(document.source); }
		finally { internalTextChange = false; }
		lastSnapshot = document.lastSnapshot;
		textField().seekCursor(Whence.ABSOLUTE,
				document.json ? Math.max(0, Math.min(document.cursor, document.source.length()))
						: document.functionFolds.visibleCursor(document.cursor));
		editor.setScrollAmount(document.scroll);
		if (document.loaded) {
			scheduleValidation(document.source);
			status = "正在编辑 " + document.displayName()
					+ (document.source.equals(document.savedSource) ? "" : " · 尚未保存");
		} else if (!document.loading) {
			loadDocument(document);
		}
		syncOverlayState();
	}

	private void restoreDocumentFolds(OpenDocument document) {
		if (!document.json && document.loaded && document.pendingFolds != null) {
			document.functionFolds.restore(document.source, document.pendingFolds);
			document.cursor = document.functionFolds.visibleCursor(document.cursor);
			document.pendingFolds = null;
		}
	}

	private void loadDocument(OpenDocument document) {
		long readRevision = ++document.readRevision;
		document.loading = true;
		if (currentDocument == document) sourceLoading = true;
		status = (document.resource ? "正在从客户端读取 " : "正在从服务器读取 ") + document.displayName() + "…";
		if (document.resource && document.name.endsWith(".ogg")) {
			CompletableFuture.supplyAsync(() -> {
				try { return LuaResourcePackWorkspace.readOgg(document.name); }
				catch (java.io.IOException error) { throw new java.util.concurrent.CompletionException(error); }
			}).whenComplete((bytes, failure) -> minecraft.execute(() -> {
				document.loading = false;
				if (!openDocuments.containsValue(document) || !isCurrentIde()) return;
				if (failure != null) {
					if (currentDocument == document) { sourceLoading = false; status = "音频预览失败：" + ScriptManager.message(failure); }
					return;
				}
				document.preview = new LuaBinaryPreview(minecraft, document.name, bytes);
				document.loaded = true;
				if (currentDocument == document) { sourceLoading = false; status = "已打开 OGG 音频预览：" + document.displayName(); }
			}));
			return;
		}
		if (document.resource && document.name.endsWith(".png")) {
			try {
				document.pngCanvas = new LuaResourcePngCanvas(minecraft, document.name);
				document.loaded = true;
				sourceLoading = false;
				status = "已打开 PNG 画布：" + document.displayName();
			} catch (Exception error) { sourceLoading = false; status = "打开 PNG 失败：" + error.getMessage(); }
			document.loading = false;
			return;
		}
		if (document.resource && !CollaborationClient.enabled()) {
			try {
				String source = LuaResourcePackWorkspace.readText(document.name);
				if (source.length() > LuaProtocol.MAX_SCRIPT_CHARS)
					throw new java.io.IOException("文本超过主编辑器 " + LuaProtocol.MAX_SCRIPT_CHARS + " 字符限制");
				document.source = source;
				document.savedSource = source;
				document.lastSnapshot = source;
				document.loaded = true;
				if (currentDocument == document) {
					sourceLoaded = true; sourceLoading = false;
					cachedSource = source; lastSavedSource = source; lastSnapshot = source;
					internalTextChange = true;
					try { editor.setValue(source); } finally { internalTextChange = false; }
					textField().seekCursor(Whence.ABSOLUTE, Math.min(document.cursor, source.length()));
					editor.setScrollAmount(document.scroll);
					resourceJsonOverlay.setJsonSource(source);
					scheduleValidation(source);
					status = "已打开客户端资源包 JSON：" + document.displayName();
				}
			} catch (Exception error) { sourceLoading = false; status = "打开 JSON 失败：" + error.getMessage(); }
			document.loading = false;
			return;
		}
		if (document.binary()) {
			ScriptManager.readDatapackPreview(document.name).whenComplete((bytes, failure) ->
					minecraft.execute(() -> {
					if (document.readRevision != readRevision) return;
					document.loading = false;
					if (failure != null) {
						if (currentDocument == document) {
							sourceLoading = false;
							status = "预览失败：" + ScriptManager.message(failure);
						}
						return;
					}
					document.preview = new LuaBinaryPreview(minecraft, document.name, bytes);
					document.loaded = true;
					if (currentDocument == document && isCurrentIde()) {
						sourceLoading = false;
						status = "已加载只读预览：" + document.displayName();
						syncOverlayState();
					}
				}));
			return;
		}
		(document.resource ? ScriptManager.collaborationResource(document.name).thenCompose(source -> {
			if (source != null) return CompletableFuture.completedFuture(source);
			try { return CompletableFuture.completedFuture(LuaResourcePackWorkspace.readText(document.name)); }
			catch (java.io.IOException error) { return CompletableFuture.failedFuture(error); }
		}) : document.json ? ScriptManager.readDatapackFile(document.name) : ScriptManager.read(document.name))
				.whenComplete((source, failure) -> minecraft.execute(() -> {
			if (document.readRevision != readRevision) return;
			document.loading = false;
			if (failure != null) {
				if (currentDocument == document) {
					sourceLoading = false;
					status = "加载失败：" + ScriptManager.message(failure);
				}
				return;
			}
			document.loaded = true;
			document.source = source;
			document.savedSource = source;
			document.lastSnapshot = source;
			if (currentDocument != document || !isCurrentIde() || editor == null) return;
			restoreDocumentFolds(document);
			sourceLoaded = true;
			sourceLoading = false;
			cachedSource = source;
			lastSavedSource = source;
			lastSnapshot = source;
			internalTextChange = true;
			try { editor.setValue(source); }
			finally { internalTextChange = false; }
			textField().seekCursor(Whence.ABSOLUTE, Math.min(document.cursor, source.length()));
			editor.setScrollAmount(document.scroll);
			if (document.resource) resourceJsonOverlay.setJsonSource(source);
			clearSuggestions();
			scheduleValidation(source);
			status = "已从服务器读取 " + document.displayName();
			syncOverlayState();
		}));
	}

	private void syncOverlayState() {
		editor.active = sourceLoaded && currentDocument != null && !currentDocument.binary();
	}

	private boolean toolOpen(ToolWindow tool) {
		return switch (tool.kind) {
			case EXTENSION -> extensionWindows.get(tool).isOpen();
			case MANUAL -> manualOpen;
			case INSERT -> insertOverlay != null && insertOverlay.isOpen();
			case API_DOCS -> apiDocsOverlay != null && apiDocsOverlay.isOpen();
			case COMPONENT_EDITOR -> componentEditorOverlay != null && componentEditorOverlay.isOpen();
			case DATAPACK_JSON_EDITOR -> datapackJsonEditorOverlay != null && datapackJsonEditorOverlay.isOpen();
			case TEXT_JSON -> textJsonOverlay != null && textJsonOverlay.isOpen();
			case MINECRAFT_UI -> minecraftUiEditorOverlay != null && minecraftUiEditorOverlay.isOpen();
			case FILES -> fileOverlay != null && fileOverlay.isOpen();
			case DATAPACK_FILES -> datapackOverlay != null && datapackOverlay.isOpen();
			case RESOURCE_FILES -> resourceDirectoryOverlay != null && resourceDirectoryOverlay.isOpen();
			case RESOURCE_JSON -> resourceJsonOverlay != null && resourceJsonOverlay.isOpen();
			case RESOURCE_PNG -> resourcePngOverlay != null && resourcePngOverlay.isOpen();
			case OUTPUT -> outputVisible;
			case VARIABLES -> variableOverlay != null && variableOverlay.isOpen();
			case GIT -> gitPanel != null;
			case PERSONALIZATION -> personalizationPanel != null;
			case EXPORT -> exportPanel != null;
		};
	}

	private void activateTool(ToolWindow tool) {
		nativeActivatedTool = tool.name();
	}

	private String toolWindowLabel(ToolWindow tool) {
		return switch (tool.kind) {
			case EXTENSION -> extensionWindows.get(tool).title();
			case MANUAL -> LuaUiText.text("使用手册");
			case INSERT -> LuaUiText.text("插入窗口");
			case API_DOCS -> LuaUiText.text("API 文档");
			case COMPONENT_EDITOR -> LuaUiText.text("数据组件编辑器");
			case DATAPACK_JSON_EDITOR -> LuaUiText.text("数据包 JSON 编辑器");
			case TEXT_JSON -> LuaUiText.text("文本 JSON 编辑器");
			case MINECRAFT_UI -> LuaUiText.text("Minecraft UI 编辑器");
			case FILES -> LuaUiText.text("Lua 目录");
			case DATAPACK_FILES -> LuaUiText.text("datapack 目录");
			case RESOURCE_FILES -> LuaUiText.text("resourcepacks 目录");
			case RESOURCE_JSON -> LuaUiText.text("资源包 JSON 编辑器");
			case RESOURCE_PNG -> LuaUiText.text("图片工具");
			case OUTPUT -> LuaUiText.text("运行日志");
			case VARIABLES -> LuaUiText.text("变量显示");
			case GIT -> "Git";
			case PERSONALIZATION -> LuaUiText.text("个性化");
			case EXPORT -> "导出 API";
		};
	}

	private void updateEditorFlowWidth() {
		if (editor == null) return;
		MultilineTextFieldAccessor fieldAccess = (MultilineTextFieldAccessor) textField();
		int flowWidth = LuaEditorViewport.flowWidth(personalization.codeWordWrap, editor.getWidth(), characterWidthScale());
		if (fieldAccess.mcLuaIde$getWidth() == flowWidth) return;
		fieldAccess.mcLuaIde$setWidth(flowWidth);
		fieldAccess.mcLuaIde$reflowDisplayLines();
		editor.refreshScrollAmount();
	}

	private LuaCursorContext.Argument currentArgumentContext() {
		if (editor == null) return null;
		MultilineTextField field = textField();
		return LuaCursorContext.argumentAt(field.value(), field.cursor());
	}

	private LuaCursorContext.ComponentArgument currentItemComponentsArgumentContext() {
		if (editor == null) return null;
		MultilineTextField field = textField();
		return LuaCursorContext.itemComponentsArgumentAt(field.value(), field.cursor());
	}

	private LuaResourcePackToolOverlay resourceTool(ToolWindow tool) {
		return switch (tool.kind) {
			case RESOURCE_FILES -> resourceDirectoryOverlay;
			case RESOURCE_JSON -> resourceJsonOverlay;
			case RESOURCE_PNG -> resourcePngOverlay;
			default -> null;
		};
	}

	private LuaCursorContext.TextJsonArgument currentTextJsonArgumentContext() {
		if (editor == null) return null;
		MultilineTextField field = textField();
		return LuaCursorContext.textJsonArgumentAt(field.value(), field.cursor());
	}

	private void openTextJsonEditorForArgument(LuaCursorContext.TextJsonArgument argument) {
		if (textJsonOverlay == null) return;
		shortcutOpenedTools.add(ToolWindow.TEXT_JSON);
		MultilineTextField field = textField();
		String source = field.value();
		int start = Math.max(0, Math.min(source.length(), argument.replacementStart()));
		int end = Math.max(start, Math.min(source.length(), argument.replacementEnd()));
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, start);
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, end);
		field.setSelecting(false);
		textJsonInsertionTarget = new TextJsonInsertionTarget(scriptName, source, start, end);

		if (insertOverlay != null) insertOverlay.releaseKeyboardFocus();
		textJsonOverlay.open();
		textJsonOverlay.requestKeyboardFocus();
		activateTool(ToolWindow.TEXT_JSON);
		clearSuggestions();
		status = "已识别 " + argument.symbol() + " 的参数" + (argument.index() + 1)
				+ " 为 JSON 文本 · 插入时替换当前参数";
		syncOverlayState();
	}

	private void openComponentEditorForArgument(LuaCursorContext.ComponentArgument argument) {
		if (componentEditorOverlay == null) return;
		shortcutOpenedTools.add(ToolWindow.COMPONENT_EDITOR);
		MultilineTextField field = textField();
		String source = field.value();
		int start = Math.max(0, Math.min(source.length(), argument.replacementStart()));
		int end = Math.max(start, Math.min(source.length(), argument.replacementEnd()));
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, start);
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, end);
		field.setSelecting(false);
		componentInsertionTarget = new ComponentInsertionTarget(source, start, end);

		if (insertOverlay != null) insertOverlay.releaseKeyboardFocus();
		componentEditorOverlay.openForContext(argument.targetKind(), argument.targetId());
		componentEditorOverlay.requestKeyboardFocus();
		activateTool(ToolWindow.COMPONENT_EDITOR);
		clearSuggestions();
		String target = argument.targetKind() == null ? ""
				: " · " + argument.targetKind().label()
						+ (argument.targetId().isBlank() ? "" : " " + argument.targetId());
		status = "已识别 " + argument.symbol() + " 的参数" + (argument.index() + 1)
				+ " 为物品堆叠组件" + target + " · 编辑后可直接替换当前参数";
		syncOverlayState();
	}

	private void openArgumentCompletion(LuaCursorContext.Argument argument) {
		shortcutOpenedTools.add(ToolWindow.INSERT);
		selectArgumentRange(argument);

		insertOverlay.open(argument.kind(), argument.query());
		clearSuggestions();
		status = "Tab 参数补全 · " + argument.symbol() + " 参数" + (argument.index() + 1)
				+ "需要" + argument.kind().label();
		syncOverlayState();
	}

	private void selectArgumentRange(LuaCursorContext.Argument argument) {
		if (argument == null) return;
		MultilineTextField field = textField();
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, argument.replacementStart());
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, argument.replacementEnd());
		field.setSelecting(false);
	}

	private void insertApiTemplate(String template) {
		if (template == null || template.isBlank()) return;
		MultilineTextField field = textField();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		int selectionStart = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int selectionEnd = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		String source = field.value();
		int lineStart = source.lastIndexOf('\n', selectionStart - 1) + 1;
		int replaceStart = source.substring(lineStart, selectionStart).isBlank() ? lineStart : selectionStart;
		String sourceAfterSelection = source.substring(0, replaceStart) + source.substring(selectionEnd);
		boolean needsLeadingNewline = replaceStart > 0
				&& sourceAfterSelection.charAt(replaceStart - 1) != '\n';
		String layoutSource = sourceAfterSelection;
		int templateStart = replaceStart;
		if (needsLeadingNewline) {
			layoutSource = sourceAfterSelection.substring(0, replaceStart) + "\n"
					+ sourceAfterSelection.substring(replaceStart);
			templateStart++;
		}
		String baseIndent = LuaIndentation.indentForNewLine(layoutSource, templateStart);
		String formatted = indentTemplate(template, baseIndent);
		boolean suffixStartsOnNewLine = selectionEnd < source.length() && source.charAt(selectionEnd) == '\n';
		String replacement = (needsLeadingNewline ? "\n" : "") + formatted
				+ (suffixStartsOnNewLine ? "" : "\n");
		replaceRange(replaceStart, selectionEnd, replacement);
		status = "已从 API 文档插入 Lua 模板 · 自动使用四空格缩进";
		refreshSuggestions();
	}

	private void insertComponentPatch(String componentsLua) {
		if (componentsLua == null || componentsLua.isBlank()) return;
		MultilineTextField field = textField();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		int start;
		int end;
		if (componentInsertionTarget != null && field.value().equals(componentInsertionTarget.source())) {
			start = componentInsertionTarget.start();
			end = componentInsertionTarget.end();
		} else {
			start = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
			end = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		}
		componentInsertionTarget = null;
		boolean command = isFunctionDocument();
		String formatted = command ? componentsLua : LuaIndentation.formatPaste(componentsLua, field.value(), start);
		replaceRange(start, end, formatted);
		clearSuggestions();
		status = command ? "已插入命令组件格式 · 已通过服务器编解码校验" : "已插入数据组件表 · 导出前已通过服务器编解码校验";
	}

	private void insertTextJson(String luaJsonString) {
		if (luaJsonString == null || luaJsonString.isBlank()) return;
		MultilineTextField field = textField();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		int start = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int end = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		if (textJsonInsertionTarget != null) {
			TextJsonInsertionTarget target = textJsonInsertionTarget;
			textJsonInsertionTarget = null;
			if (!scriptName.equals(target.script()) || !field.value().equals(target.source())) {
				status = "源文件或参数已变化，请重新将光标放在 JSON 文本参数中按 Ctrl+I";
				return;
			}
			start = target.start();
			end = target.end();
		}
		replaceRange(start, end, luaJsonString);
		clearSuggestions();
		status = isFunctionDocument() ? "已插入文本组件 JSON" : "已插入 Minecraft 文本组件 JSON 字符串";
	}

	private String currentDatapackJsonCategory() {
		return currentDocument != null && currentDocument.json && !currentDocument.resource
				? DatapackJsonDocumentCategory.fromPath(currentDocument.name) : null;
	}

	private String currentDatapackJson() {
		return currentDatapackJsonCategory() != null && editor != null ? textField().value() : null;
	}

	private void insertDatapackJson(String category, String json) {
		if (!category.equals(currentDatapackJsonCategory()) || editor == null) {
			status = "请先在 datapack 目录中打开同类型的 JSON 文件，再插入配置";
			return;
		}
		replaceRange(0, textField().value().length(), json);
		clearSuggestions();
		status = "数据包 JSON 已写入当前编辑器；请检查文件名与内容后保存";
	}

	private void insertMinecraftUiTemplate(String fields) {
		if (fields == null || fields.isBlank()) return;
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) textField();
		int start = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int end = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		LuaUiDefinitionInsertion.Edit edit = LuaUiDefinitionInsertion.plan(textField().value(), start, end, fields);
		replaceRange(edit.start(), edit.end(), edit.text());
		clearSuggestions();
		status = edit.filledExistingTable() ? "已填入 UI 表内代码" : "已插入 UI 定义表";
	}

	private static String indentTemplate(String template, String baseIndent) {
		String normalized = template.replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
		StringBuilder result = new StringBuilder(normalized.length() + baseIndent.length() * 4);
		String[] lines = normalized.split("\n", -1);
		for (int index = 0; index < lines.length; index++) {
			if (index > 0) result.append('\n');
			String line = lines[index];
			if (line.isBlank()) continue;
			result.append(baseIndent);
			int offset = 0;
			while (offset < line.length() && (line.charAt(offset) == ' ' || line.charAt(offset) == '\t')) {
				result.append(line.charAt(offset) == '\t' ? LuaIndentation.INDENT : " ");
				offset++;
			}
			result.append(line.substring(offset));
		}
		return result.toString();
	}

	private void recordHistory(String value) {
		if (internalTextChange || value.equals(lastSnapshot)) {
			return;
		}
		undoHistory.addLast(lastSnapshot);
		LuaTextHistory.trim(undoHistory);
		redoHistory.clear();
		lastSnapshot = value;
	}

	private void scheduleValidation(String source) {
		aiProblem = null;
		int revision = validationRevision.incrementAndGet();
		boolean json = currentDocument != null && currentDocument.json;
		boolean function = json && currentDocument.name.endsWith(".mcfunction");
		syntaxMessage = "● 正在检查…";
		validationDetail = function ? "命令函数文本；暂不检查命令语义"
				: json ? "正在检查 JSON 格式…" : "正在检查 Lua 语法、变量作用域、表达式和 API 参数…";
		syntaxColor = 0xFFFFFF55;
		editorErrorRanges = List.of();
		errorLineNumbers = Set.of();
		warningLineNumbers = Set.of();
		LuaSyntaxHighlighter.clearErrors(editor);
		CompletableFuture.supplyAsync(() -> {
			if (revision != validationRevision.get()) {
				return null;
			}
			return function ? new LuaCodeAnalyzer.Analysis(List.of())
					: json ? JsonCodeAnalyzer.analyze(source) : LuaCodeAnalyzer.analyze(scriptName, source);
		}, CompletableFuture.delayedExecutor(250, TimeUnit.MILLISECONDS)).whenComplete((analysis, failure) ->
				minecraft.execute(() -> {
					if (revision != validationRevision.get()) {
						return;
					}
					if (failure != null) {
						editorErrorRanges = List.of();
						errorLineNumbers = Set.of();
						warningLineNumbers = Set.of();
						syntaxMessage = "✗ 检查失败";
						validationDetail = "检查器发生错误：" + ScriptManager.message(failure);
						syntaxColor = 0xFFFF5555;
						LuaSyntaxHighlighter.clearErrors(editor);
					} else if (analysis.diagnostics().isEmpty()) {
						editorErrorRanges = List.of();
						errorLineNumbers = Set.of();
						warningLineNumbers = Set.of();
						syntaxMessage = function ? "● 命令未检查" : "✓ 检查通过";
						validationDetail = function ? "命令函数文本未检查命令语义"
								: json ? "JSON 格式正确" : "未发现静态错误；动态加载的值仍需在运行时检查";
						syntaxColor = function ? 0xFFFFFF55 : 0xFF55FF55;
						LuaSyntaxHighlighter.clearErrors(editor);
					} else {
						LuaCodeAnalyzer.Diagnostic first = analysis.first();
						errorLineNumbers = Set.copyOf(analysis.diagnostics().stream()
								.filter(diagnostic -> diagnostic.severity() == LuaCodeAnalyzer.Severity.ERROR)
								.map(LuaCodeAnalyzer.Diagnostic::line)
								.filter(line -> line > 0)
								.toList());
						warningLineNumbers = Set.copyOf(analysis.diagnostics().stream()
								.filter(diagnostic -> diagnostic.severity() == LuaCodeAnalyzer.Severity.WARNING)
								.map(LuaCodeAnalyzer.Diagnostic::line).filter(line -> line > 0).toList());
						syntaxMessage = analysis.errorCount() > 0 ? "✗ " + analysis.errorCount() + " 个错误"
								+ (analysis.warningCount() > 0 ? " / " + analysis.warningCount() + " 个警告" : "")
								: "⚠ " + analysis.warningCount() + " 个警告";
						validationDetail = first.displayMessage()
								+ (analysis.diagnostics().size() > 1 ? "（另有 "
								+ (analysis.diagnostics().size() - 1) + " 个问题）" : "");
						syntaxColor = analysis.errorCount() > 0 ? 0xFFFF5555 : 0xFFE6AD45;
						editorErrorRanges = analysis.diagnostics().stream()
								.map(diagnostic -> new LuaSyntaxHighlighter.ErrorRange(
										diagnostic.start(), diagnostic.end(), diagnostic.severity() == LuaCodeAnalyzer.Severity.WARNING))
								.sorted(java.util.Comparator.comparingInt(LuaSyntaxHighlighter.ErrorRange::start)
										.thenComparing(LuaSyntaxHighlighter.ErrorRange::warning))
								.toList();
						LuaSyntaxHighlighter.setErrors(editor, editorErrorRanges);
						if (currentDocument != null && sourceLoaded && analysis.errorCount() > 0) {
							var errors = analysis.diagnostics().stream().filter(d -> d.severity() == LuaCodeAnalyzer.Severity.ERROR).limit(12).toList();
							aiProblem = new LuaAiAgent.Problem(aiPath(currentDocument), source,
									String.join("\n", errors.stream().map(LuaCodeAnalyzer.Diagnostic::displayMessage).toList()),
									errors.stream().map(LuaCodeAnalyzer.Diagnostic::line).toList());
						}
					}
				}));
	}

	boolean keyPressed(KeyEvent event) {
		LuaWindowShortcuts.Target shortcut = personalization.windowShortcuts.match(event.key(), event.modifiers());
		if (shortcut != LuaWindowShortcuts.Target.NONE) {
			openShortcutWindow(shortcut);
			return true;
		}
		var debugAction = LuaDebugKeyBindings.match(event);
		if (debugAction != null) {
			performDebuggerAction(debugAction);
			return true;
		}
		if (event.hasControlDown() && event.key() == InputConstants.KEY_I && isFunctionDocument()) {
			toggleFunctionInsertOverlay();
			if (insertOverlay != null && insertOverlay.isOpen()) shortcutOpenedTools.add(ToolWindow.INSERT);
			return true;
		}
		if (event.hasControlDown() && event.key() == InputConstants.KEY_I && currentDatapackJsonCategory() != null) {

			datapackJsonEditorOverlay.openForDocument(currentDatapackJsonCategory(), currentDatapackJson());
			activateTool(ToolWindow.DATAPACK_JSON_EDITOR);
			shortcutOpenedTools.add(ToolWindow.DATAPACK_JSON_EDITOR);
			clearSuggestions();
			syncOverlayState();
			return true;
		}
		if (event.hasControlDown() && event.key() == InputConstants.KEY_I && !isJsonDocument()) {
			LuaCursorContext.ComponentArgument componentArgument = currentItemComponentsArgumentContext();
			LuaCursorContext.TextJsonArgument textArgument = currentTextJsonArgumentContext();
			LuaCursorContext.Argument idArgument = currentArgumentContext();
			if (idArgument != null && idArgument.kind() == LuaInsertCatalog.Kind.ENCHANTMENT) {
				textJsonInsertionTarget = null;
				toggleInsertOverlay();
				if (insertOverlay != null && insertOverlay.isOpen()) shortcutOpenedTools.add(ToolWindow.INSERT);
			} else if (textArgument != null) {
				openTextJsonEditorForArgument(textArgument);
			} else if (componentArgument != null) {
				textJsonInsertionTarget = null;
				openComponentEditorForArgument(componentArgument);
			} else {
				textJsonInsertionTarget = null;
				toggleInsertOverlay();
				if (insertOverlay != null && insertOverlay.isOpen()) shortcutOpenedTools.add(ToolWindow.INSERT);
			}
			return true;
		}
		if (currentDocument == null || !sourceLoaded && !currentDocument.binary()) return false;
		if (currentResourcePng() != null && event.hasControlDown()) {
			if (event.key() == InputConstants.KEY_Z) {
				if (event.hasShiftDown()) currentResourcePng().redo(); else currentResourcePng().undo();
				return true;
			}
			if (event.key() == InputConstants.KEY_Y) { currentResourcePng().redo(); return true; }
		}
		if (event.key() == InputConstants.KEY_F1 && (event.modifiers() & 15) == 0) {
			toggleManual();
			if (manualOpen) shortcutOpenedTools.add(ToolWindow.MANUAL);
			return true;
		}
		if (editor.isFocused() && textField().hasSelection()) clearSuggestions();
		if (editor.isFocused() && event.hasControlDown() && event.key() == InputConstants.KEY_V) {
			pasteSmart();
			return true;
		}
		if (event.hasControlDown() && event.key() == InputConstants.KEY_Z) {
			if (event.hasShiftDown()) redo(); else undo();
			return true;
		}
		if (event.hasControlDown() && event.key() == InputConstants.KEY_Y) {
			redo();
			return true;
		}
		if (editor.isFocused() && (!isJsonDocument() || isFunctionDocument())
				&& event.hasControlDown() && event.key() == InputConstants.KEY_SLASH) {
			toggleCurrentLineComment();
			return true;
		}
		if (editor.isFocused() && !event.hasShiftDown() && !suggestions.isEmpty() && event.key() == InputConstants.KEY_UP) {
			moveSuggestionSelection(-1);
			return true;
		}
		if (editor.isFocused() && !event.hasShiftDown() && !suggestions.isEmpty() && event.key() == InputConstants.KEY_DOWN) {
			moveSuggestionSelection(1);
			return true;
		}
		if (editor.isFocused() && !event.hasShiftDown() && event.key() == InputConstants.KEY_RIGHT) {
			MultilineTextField field = textField();
			MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
			if (access.mcLuaIde$getCursor() != access.mcLuaIde$getSelectCursor()) {
				int end = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
				field.setSelecting(false);
				field.seekCursor(Whence.ABSOLUTE, end);
				refreshSuggestions();
				return true;
			}
		}
		if (editor.isFocused() && event.key() == InputConstants.KEY_TAB) {
			if (isFunctionDocument()) {
				if (!suggestions.isEmpty()) applySelectedSuggestion();
				else if (textField().value().substring(textField().value().lastIndexOf('\n',
						textField().cursor() - 1) + 1, textField().cursor()).isBlank())
					textField().insertText("    ");
				else refreshFunctionSuggestions();
			} else if (isJsonDocument()) {
				textField().insertText("    ");
			} else if (suggestions.isEmpty()) {
				LuaCursorContext.Argument argument = currentArgumentContext();
				if (argument != null) {
					openArgumentCompletion(argument);
				} else {
					textField().insertText("    ");
					status = "已插入 4 个空格";
				}
			} else {
				applySelectedSuggestion();
			}
			return true;
		}
		if (editor.isFocused() && !suggestions.isEmpty() && event.key() == InputConstants.KEY_ESCAPE) {
			dismissedSuggestionSource = textField().value();
			dismissedSuggestionCursor = textField().cursor();
			clearSuggestions();
			return true;
		}
		if (editor.isFocused() && !isJsonDocument() && event.key() == InputConstants.KEY_RETURN) {
			insertIndentedNewline();
			refreshSuggestions();
			return true;
		}
		boolean handled = editor.keyPressed(event);
		if (handled && editor.isFocused()) {
			refreshSuggestions();
		}
		return handled;
	}

	private boolean charTyped(CharacterEvent event) {
		if (!sourceLoaded || currentDocument == null || currentDocument.binary()) return false;
		boolean handled = editor.charTyped(event);
		if (handled && editor.isFocused()) {
			int codepoint = event.codepoint();
			if (codepoint == 'd' || codepoint == 'e' || codepoint == 'f' || codepoint == 'l'
					|| codepoint == '}' || codepoint == ')' || codepoint == ']') {
				reindentCurrentClosingLine(true);
			}
			refreshSuggestions();
		}
		return handled;
	}

	private void undo() {
		if (undoHistory.isEmpty()) {
			status = "没有可撤销的修改";
			return;
		}
		String previous = undoHistory.removeLast();
		redoHistory.addLast(editor.getValue());
		LuaTextHistory.trim(redoHistory);
		applyHistory(previous);
		status = "已撤销";
	}

	private void redo() {
		if (redoHistory.isEmpty()) {
			status = "没有可重做的修改";
			return;
		}
		String next = redoHistory.removeLast();
		undoHistory.addLast(editor.getValue());
		LuaTextHistory.trim(undoHistory);
		applyHistory(next);
		status = "已重做";
	}

	private void applyHistory(String source) {
		int cursor = LuaTextHistory.mapCursor(editor.getValue(), source, textField().cursor());
		double scroll = editor.scrollAmount();
		int horizontal = LuaEditorViewport.offset(editor);
		internalTextChange = true;
		try {
			editor.setValue(source);
			textField().setSelecting(false);
			textField().seekCursor(Whence.ABSOLUTE, cursor);
			editor.setScrollAmount(scroll);
			LuaEditorViewport.restoreOffset(editor, horizontal);
		} finally { internalTextChange = false; }
		lastSnapshot = source;
		clearSuggestions();
		scheduleValidation(source);
	}

	private void toggleCurrentLineComment() {
		if (currentDocument != null && currentDocument.json
				&& !currentDocument.name.endsWith(".mcfunction")) {
			status = "JSON 不支持行注释";
			return;
		}
		String marker = currentDocument != null && currentDocument.name.endsWith(".mcfunction") ? "#" : "--";
		MultilineTextField field = textField();
		String source = field.value();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		int selectionStart = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int selectionEnd = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int lineStart = source.lastIndexOf('\n', selectionStart - 1) + 1;
		int effectiveEnd = selectionEnd > selectionStart && selectionEnd > 0 && source.charAt(selectionEnd - 1) == '\n'
				? selectionEnd - 1 : selectionEnd;
		int lineEnd = source.indexOf('\n', effectiveEnd);
		if (lineEnd < 0) {
			lineEnd = source.length();
		}
		String block = source.substring(lineStart, lineEnd);
		String[] lines = block.split("\n", -1);
		boolean allCommented = true;
		for (String line : lines) {
			if (!line.isBlank() && !line.stripLeading().startsWith(marker)) {
				allCommented = false;
				break;
			}
		}
		String transformed = allCommented
				? block.replaceAll("(?m)^([\\t ]*)" + marker + " ?", "$1")
				: block.replaceAll("(?m)^([\\t ]*)(?=\\S)", "$1" + marker + " ");
		replaceRange(lineStart, lineEnd, transformed);
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, lineStart);
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, lineStart + transformed.length());
		field.setSelecting(false);
		status = allCommented ? "已取消所选行注释" : "已注释所选行";
	}

	private void replaceRange(int start, int end, String replacement) {
		MultilineTextField field = textField();
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, start);
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, end);
		field.insertText(replacement);
		field.setSelecting(false);
	}

	private void refreshSuggestions() {
		if (editor != null && textField().hasSelection()) {
			clearSuggestions();
			return;
		}
		if (isFunctionDocument()) {
			refreshFunctionSuggestions();
			return;
		}
		if (currentDocument != null && currentDocument.json) {
			clearSuggestions();
			return;
		}
		if (editor == null || !editor.isFocused()) {
			clearSuggestions();
			return;
		}
		MultilineTextField field = textField();
		String source = field.value();
		int cursor = field.cursor();
		if (cursor == dismissedSuggestionCursor && source.equals(dismissedSuggestionSource)) { clearSuggestions(); return; }
		dismissedSuggestionSource = null;
		dismissedSuggestionCursor = -1;
		LuaCursorContext.Parameter parameter = LuaCursorContext.parameterAt(source, cursor);
		if (parameter != null) {
			refreshArgumentSuggestions(source, cursor, parameter);
			return;
		}
		argumentSuggestionChoices = Map.of();
		moduleSuggestionChoices = Map.of();
		int start = cursor;
		while (start > 0) {
			char character = source.charAt(start - 1);
			if (!Character.isLetterOrDigit(character) && character != '_' && character != '.' && character != ':') {
				break;
			}
			start--;
		}
		String prefix = source.substring(start, cursor);
		if (prefix.isEmpty()) {
			clearSuggestions();
			return;
		}
		completionStart = start;
		completionEnd = cursor;
		String previousSelection = suggestions.isEmpty() ? null
				: suggestions.get(Math.max(0, Math.min(selectedSuggestion, suggestions.size() - 1)));
		List<String> visibleVariables = LuaCodeAnalyzer.visibleVariables(source, cursor);
		Set<String> variableNames = Set.copyOf(visibleVariables);
		LuaFunctionModel functions = functionModel();
		moduleSuggestionChoices = moduleChoices(source, cursor, prefix);
		List<String> nextSuggestions = java.util.stream.Stream.concat(java.util.stream.Stream.concat(completions(visibleVariables).stream(),
				functions == null ? java.util.stream.Stream.empty() : functions.symbols(cursor).stream()), moduleSuggestionChoices.keySet().stream())
				.filter(value -> (value.regionMatches(true, 0, prefix, 0, prefix.length())
						|| moduleSuggestionChoices.containsKey(value) && value.replace(':', '.').regionMatches(true, 0,
								prefix.replace(':', '.'), 0, prefix.length())
						|| functions != null && functions.find(value, cursor) != null
						&& functions.find(value, cursor).displayName().regionMatches(true, 0, prefix, 0, prefix.length()))
						&& !value.equalsIgnoreCase(prefix))
				.distinct()
				.sorted(Comparator.comparingInt((String value) -> variableNames.contains(value) ? 0 : 1)
						.thenComparingInt(String::length).thenComparing(String::compareTo))
				.toList();
		if (nextSuggestions.isEmpty()) {
			clearSuggestions();
			return;
		}
		suggestions = nextSuggestions;
		int preservedIndex = previousSelection == null ? -1 : suggestions.indexOf(previousSelection);
		selectedSuggestion = preservedIndex >= 0 ? preservedIndex : 0;
		if (!suggestionAnimationReady || preservedIndex < 0) {
			resetSuggestionAnimation();
		} else {
			animatedSuggestionSelection = Math.max(0.0,
					Math.min(animatedSuggestionSelection, suggestions.size() - 1.0));
			animatedSuggestionScroll = Math.max(0.0,
					Math.min(animatedSuggestionScroll, suggestions.size() - 1.0));
			targetSuggestionScroll = Math.max(0.0,
					Math.min(targetSuggestionScroll, suggestions.size() - 1.0));
		}
	}

	private void refreshArgumentSuggestions(String source, int cursor, LuaCursorContext.Parameter parameter) {
		if (argumentCatalogRevision != ScriptManager.catalogRevision()) {
			argumentCatalogRevision = ScriptManager.catalogRevision();
			argumentCatalogs.clear();
			argumentCatalogRequests.clear();
		}
		argumentApiRevision = LuaApiDocumentation.revision();
		LuaInsertCatalog.Kind kind = LuaArgumentCompletion.kind(parameter);
		List<LuaInsertCatalog.Entry> catalog = kind == null ? List.of() : argumentCatalog(kind);
		List<LuaArgumentCompletion.Choice> choices = LuaArgumentCompletion.suggest(source, cursor, parameter, catalog);
		moduleSuggestionChoices = parameter.quoted() ? Map.of() : moduleChoices(source, cursor, parameter.query());
		if (!moduleSuggestionChoices.isEmpty()) {
			List<LuaArgumentCompletion.Choice> combined = new ArrayList<>(choices);
			boolean reference = LuaCodeAnalyzer.parameterType(parameter) == LuaCodeAnalyzer.ExpectedType.FUNCTION;
			for (var choice : moduleSuggestionChoices.values()) combined.add(reference
					? new LuaArgumentCompletion.Choice(choice.insertion(), choice.label(), choice.tooltip(), choice.rank(), false) : choice);
			choices = combined;
		}
		if (!parameter.quoted() && parameter.query().contains(".")) {
			List<LuaArgumentCompletion.Choice> withStandardLibraries = new ArrayList<>(choices);
			for (String symbol : BASE_COMPLETIONS) if (symbol.regionMatches(true, 0, parameter.query(), 0, parameter.query().length())
					&& !symbol.equals(parameter.query()))
				withStandardLibraries.add(new LuaArgumentCompletion.Choice(symbol, symbol, "Lua 标准库函数", 2));
			choices = withStandardLibraries;
		}
		if (choices.isEmpty()) { clearSuggestions(); return; }
		String previous = suggestions.isEmpty() ? null : suggestions.get(Math.clamp(selectedSuggestion, 0, suggestions.size() - 1));
		completionStart = parameter.start();
		completionEnd = parameter.end();
		Map<String, LuaArgumentCompletion.Choice> indexed = new LinkedHashMap<>();
		for (var choice : choices) indexed.putIfAbsent(choice.insertion(), choice);
		argumentSuggestionChoices = Map.copyOf(indexed);
		functionSuggestionTooltips = Map.of();
		suggestions = List.copyOf(indexed.keySet());
		int preserved = previous == null ? -1 : suggestions.indexOf(previous);
		selectedSuggestion = preserved < 0 ? 0 : preserved;
		if (!suggestionAnimationReady || preserved < 0) resetSuggestionAnimation();
	}

	private List<LuaInsertCatalog.Entry> argumentCatalog(LuaInsertCatalog.Kind kind) {
		List<LuaInsertCatalog.Entry> cached = argumentCatalogs.get(kind);
		if (cached == null) {
			cached = LuaInsertCatalog.load(kind, minecraft);
			argumentCatalogs.put(kind, cached);
		}
		if (!kind.registryId().isEmpty() && argumentCatalogRequests.add(kind)) {
			int revision = argumentCatalogRevision;
			ScriptManager.registryCatalog(kind.registryId()).whenComplete((remote, error) -> minecraft.execute(() -> {
				if (revision != argumentCatalogRevision || revision != ScriptManager.catalogRevision()) return;
				if (error == null && remote != null) {
					argumentCatalogs.put(kind, LuaResourceAssetCatalog.merge(remote, argumentCatalogs.getOrDefault(kind, List.of())));
					if (isCurrentIde() && editor != null && editor.isFocused() && !isJsonDocument() && !isFunctionDocument()) {
						LuaCursorContext.Parameter current = LuaCursorContext.parameterAt(textField().value(), textField().cursor());
						if (current != null && LuaArgumentCompletion.kind(current) == kind) refreshSuggestions();
					}
				}
			}));
		}
		return argumentCatalogs.getOrDefault(kind, cached);
	}

	private String suggestionLabel(String value) {
		var choice = argumentSuggestionChoices.get(value);
		if (choice == null) choice = moduleSuggestionChoices.get(value);
		if (choice != null) return choice.label();
		var functions = functionModel();
		var function = functions == null ? null : functions.find(value, textField().cursor());
		return function == null ? LuaApiDocumentation.completionLabel(value) : function.label();
	}

	private Map<String, LuaArgumentCompletion.Choice> moduleChoices(String source, int cursor, String prefix) {
		if (prefix.isEmpty()) return Map.of();
		Map<String, LuaArgumentCompletion.Choice> result = new LinkedHashMap<>();
		// event.xxx, position.xxx, entry.xxx and s:upper: members of variables whose shape is known statically.
		for (var choice : LuaMemberCompletion.choices(source, cursor, prefix)) result.putIfAbsent(choice.insertion(), choice);
		for (var variable : LuaCodeAnalyzer.visibleVariableValues(source, cursor).entrySet()) {
			String alias = variable.getKey(), module = variable.getValue().moduleName();
			if (module == null || !(prefix.startsWith(alias + ".") || prefix.startsWith(alias + ":"))) continue;
			for (var choice : moduleCompletion.choices(alias, module, prefix, this::moduleSource))
				result.putIfAbsent(choice.insertion(), choice);
		}
		return result;
	}

	private String moduleSource(String module) {
		OpenDocument opened = openDocuments.get("lua:" + module);
		if (opened != null && opened.loaded) return opened == currentDocument && editor != null ? textField().value() : opened.source;
		ModuleSource cached = moduleSources.get(module);
		long now = System.nanoTime();
		if ((cached == null || now - cached.readAt > TimeUnit.SECONDS.toNanos(30))
				&& moduleSourceRequests.size() < 16 && now >= moduleSourceFailures.getOrDefault(module, 0L)
				&& moduleSourceRequests.add(module)) {
			ScriptManager.read(module).whenComplete((source, failure) -> minecraft.execute(() -> {
				moduleSourceRequests.remove(module);
				if (failure != null) {
					moduleSourceFailures.put(module, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
					return;
				}
				moduleSourceFailures.remove(module);
				// Keep client completion memory bounded, independently of script limits.
				if (source.length() <= LuaProtocol.MAX_SCRIPT_CHARS) {
					moduleSources.put(module, new ModuleSource(source, System.nanoTime()));
					int chars = moduleSources.values().stream().mapToInt(value -> value.source.length()).sum();
					while (moduleSources.size() > 64 || chars > 20_000_000) {
						String first = moduleSources.keySet().iterator().next(); chars -= moduleSources.remove(first).source.length();
					}
				} else moduleSourceFailures.put(module, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
				if (isCurrentIde() && editor != null && editor.isFocused() && !isJsonDocument()) refreshSuggestions();
			}));
		}
		return cached == null ? null : cached.source;
	}

	private record ModuleSource(String source, long readAt) { }

	private void refreshFunctionSuggestions() {
		argumentSuggestionChoices = Map.of();
		if (editor == null || !editor.isFocused() || textField().hasSelection() || minecraft.getConnection() == null) {
			clearSuggestions();
			return;
		}
		MultilineTextField field = textField();
		String source = field.value();
		int cursor = field.cursor();
		int lineStart = source.lastIndexOf('\n', cursor - 1) + 1;
		int commandStart = lineStart;
		while (commandStart < cursor && Character.isWhitespace(source.charAt(commandStart))) commandStart++;
		if (commandStart >= cursor || source.charAt(commandStart) == '#') {
			clearSuggestions();
			return;
		}
		if (source.charAt(commandStart) == '$') commandStart++;
		if (commandStart >= cursor) { clearSuggestions(); return; }
		String command = source.substring(commandStart, cursor);
		int absoluteCommandStart = commandStart;
		OpenDocument document = currentDocument;
		int revision = ++functionSuggestionRevision;
		try {
			var connection = minecraft.getConnection();
			var dispatcher = connection.getCommands();
			var parsed = dispatcher.parse(command, connection.getSuggestionsProvider());
			dispatcher.getCompletionSuggestions(parsed, command.length()).whenComplete((result, error) ->
					minecraft.execute(() -> {
						if (revision != functionSuggestionRevision || currentDocument != document || !isFunctionDocument()
								|| editor == null || !editor.isFocused() || !source.equals(textField().value())
								|| textField().hasSelection() || cursor != textField().cursor()) return;
						if (error != null || result == null || result.isEmpty()) {
							clearSuggestions();
							return;
						}
						String previous = suggestions.isEmpty() ? null
								: suggestions.get(Math.max(0, Math.min(selectedSuggestion, suggestions.size() - 1)));
						completionStart = absoluteCommandStart + result.getRange().getStart();
						completionEnd = absoluteCommandStart + result.getRange().getEnd();
						if (completionStart < 0 || completionEnd > source.length() || completionStart > cursor) {
							clearSuggestions(); return;
						}
						String typed = source.substring(completionStart, cursor);
						List<String> next = result.getList().stream().map(Suggestion::getText)
								.filter(value -> !value.equalsIgnoreCase(typed)).distinct().toList();
						if (next.isEmpty()) { clearSuggestions(); return; }
						Map<String, String> tooltips = new LinkedHashMap<>();
						for (Suggestion suggestion : result.getList()) if (suggestion.getTooltip() != null)
							tooltips.put(suggestion.getText(), suggestion.getTooltip().getString());
						functionSuggestionTooltips = Map.copyOf(tooltips);
						suggestions = next;
						int preserved = previous == null ? -1 : next.indexOf(previous);
						selectedSuggestion = preserved < 0 ? 0 : preserved;
						resetSuggestionAnimation();
					}));
		} catch (RuntimeException failure) {
			clearSuggestions();
		}
	}

	private void moveSuggestionSelection(int direction) {
		if (suggestions.isEmpty() || direction == 0) return;
		selectedSuggestion = Math.max(0,
				Math.min(suggestions.size() - 1, selectedSuggestion + direction));
	}

	private void clearSuggestions() {
		functionSuggestionRevision++;
		functionSuggestionTooltips = Map.of();
		argumentSuggestionChoices = Map.of();
		moduleSuggestionChoices = Map.of();
		suggestions = List.of();
		selectedSuggestion = 0;
		suggestionAnimationReady = false;
		suggestionAnimationNanos = 0L;
	}

	private void resetSuggestionAnimation() {
		animatedSuggestionSelection = selectedSuggestion;
		animatedSuggestionScroll = 0.0;
		targetSuggestionScroll = 0.0;
		suggestionAnimationNanos = System.nanoTime();
		suggestionAnimationReady = true;
	}

	private void applySelectedSuggestion() {
		if (editor == null || suggestions.isEmpty()) return;
		if (textField().hasSelection()) {
			clearSuggestions();
			return;
		}
		String completion = suggestions.get(selectedSuggestion);
		String completionLabel = suggestionLabel(completion);
		MultilineTextField field = textField();
		String source = field.value();
		var argumentChoice = argumentSuggestionChoices.get(completion);
		boolean apiFunction = !isFunctionDocument() && LuaArgumentCompletion.shouldInsertCall(
				argumentChoice, moduleSuggestionChoices.get(completion),
				LuaApiDocumentation.find(completion) != null
						|| functionModel() != null && functionModel().find(completion, field.cursor()) != null);
		boolean alreadyCalled = completionEnd < source.length() && source.charAt(completionEnd) == '(';
		String replacement = apiFunction && !alreadyCalled ? completion + "()" : completion;
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, completionStart);
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, completionEnd);
		field.insertText(replacement);
		field.setSelecting(false);
		if (apiFunction && !alreadyCalled) {
			field.seekCursor(Whence.ABSOLUTE, completionStart + completion.length() + 1);
		}
		clearSuggestions();
		status = "已补全：" + (isFunctionDocument() ? completion : completionLabel);
		refreshSuggestions();
	}

	private void insertIndentedNewline() {
		reindentCurrentClosingLine(false);
		MultilineTextField field = textField();
		String source = field.value();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		int cursor = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		String indent = LuaIndentation.indentForNewLine(source, cursor);
		field.insertText("\n" + indent);
	}

	private void pasteSmart() {
		String clipboard = minecraft.keyboardHandler.getClipboard();
		if (clipboard.isEmpty()) {
			return;
		}
		MultilineTextField field = textField();
		if (isJsonDocument()) {
			field.insertText(clipboard);
			status = isFunctionDocument() ? "已粘贴命令函数文本" : "已粘贴 JSON 文本";
			return;
		}
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		String source = field.value();
		int selectionStart = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int selectionEnd = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int replaceStart = selectionStart;
		boolean multiline = LuaIndentation.pasteWillBeMultiline(clipboard);
		if (multiline) {
			int lineStart = source.lastIndexOf('\n', selectionStart - 1) + 1;
			if (source.substring(lineStart, selectionStart).isBlank()) {
				replaceStart = lineStart;
			}
		}
		String formatted = LuaIndentation.formatPaste(clipboard, source, replaceStart);
		field.setSelecting(false);
		field.seekCursor(Whence.ABSOLUTE, replaceStart);
		field.setSelecting(true);
		field.seekCursor(Whence.ABSOLUTE, selectionEnd);
		field.insertText(formatted);
		field.setSelecting(false);
		clearSuggestions();
		int lineCount = formatted.split("\n", -1).length;
		status = multiline ? "已智能整理并粘贴 " + lineCount + " 行 Lua 代码" : "已粘贴";
	}

	private void insertCatalogEntry(LuaInsertCatalog.Entry entry) {
		MultilineTextField field = textField();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		int selectionStart = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int selectionEnd = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		String source = field.value();
		String inserted = isFunctionDocument() || isInsideQuotedString(source, selectionStart)
				? entry.value() : "\"" + entry.value().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
		replaceRange(selectionStart, selectionEnd, inserted);
		clearSuggestions();
		status = "已插入：" + entry.value();
	}

	private boolean insertPickedColor(LuaColorModel color) {
		if (!sourceLoaded || currentDocument == null || currentDocument.binary()) return false;
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) textField();
		int start = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		int end = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
		String value = color.text();
		if (color.stringOutput() && !isFunctionDocument() && !isInsideQuotedString(editor.getValue(), start)) value = "\"" + value + "\"";
		replaceRange(start, end, value); clearSuggestions(); status = "已插入颜色：" + color.text();
		return true;
	}

	private boolean isInsideQuotedString(String source, int cursor) {
		int safeCursor = Math.max(0, Math.min(cursor, source.length()));
		int lineStart = source.lastIndexOf('\n', safeCursor - 1) + 1;
		char quote = 0;
		boolean escaped = false;
		for (int index = lineStart; index < safeCursor; index++) {
			char character = source.charAt(index);
			if (escaped) {
				escaped = false;
				continue;
			}
			if (character == '\\' && quote != 0) {
				escaped = true;
			} else if (quote == 0 && (character == '\'' || character == '\"')) {
				quote = character;
			} else if (character == quote) {
				quote = 0;
			}
		}
		return quote != 0;
	}

	private boolean reindentCurrentClosingLine(boolean showStatus) {
		MultilineTextField field = textField();
		MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) field;
		if (access.mcLuaIde$getCursor() != access.mcLuaIde$getSelectCursor()) {
			return false;
		}
		String source = field.value();
		int cursor = field.cursor();
		int lineStart = source.lastIndexOf('\n', cursor - 1) + 1;
		int lineEnd = source.indexOf('\n', cursor);
		if (lineEnd < 0) lineEnd = source.length();
		String line = source.substring(lineStart, lineEnd);
		if (!source.substring(cursor, lineEnd).isBlank()
				|| !LuaIndentation.startsWithClosingToken(source, lineStart, lineEnd)) {
			return false;
		}
		int leadingLength = line.length() - line.stripLeading().length();
		String desiredIndent = LuaIndentation.desiredIndentForLine(source, lineStart);
		if (leadingLength <= desiredIndent.length()) {
			return false;
		}
		int contentCursorOffset = cursor - lineStart - leadingLength;
		internalTextChange = true;
		try {
			replaceRange(lineStart, lineStart + leadingLength, desiredIndent);
		} finally {
			internalTextChange = false;
		}
		field.seekCursor(Whence.ABSOLUTE,
				lineStart + desiredIndent.length() + Math.max(0, contentCursorOffset));
		lastSnapshot = field.value();
		if (showStatus) {
			status = "已自动对齐结束关键字";
		}
		return true;
	}

	private MultilineTextField textField() {
		return ((MultiLineEditBoxAccessor) editor).mcLuaIde$getTextField();
	}

	private boolean isJsonDocument() {
		return currentDocument != null && currentDocument.json && !currentDocument.binary();
	}

	private boolean isFunctionDocument() {
		return currentDocument != null && currentDocument.json && !currentDocument.resource
				&& currentDocument.name.endsWith(".mcfunction");
	}

	private void toggleRun() {
		if (currentDocument != null && currentDocument.resource) {
			status = "资源包文件不能运行；Ctrl+S 保存后需重新加载资源包";
			return;
		}
		if (currentDocument != null && currentDocument.binary()) {
			status = "二进制预览文件不能运行";
			return;
		}
		if (currentDocument != null && currentDocument.json && !isFunctionDocument() && !isScriptRunning()) {
			status = "JSON 文件不能运行；请先保存，数据包变更需重载";
			return;
		}
		if (runningExecution != null && runningExecution.isRunning()) {
			status = runningExecution.displayName().endsWith(".mcfunction")
					? "原版函数无法中途停止，请等待本次运行结束"
					: "正在停止 " + runningExecution.displayName() + "…";
			runningExecution.stop();
			return;
		}
		if (isFunctionDocument()) runFunction();
		else runScript();
	}

	private void runFunction() {
		if (!sourceLoaded) {
			status = "函数文件尚未从服务器加载完成";
			return;
		}
		ScriptManager.ScriptExecution active = ScriptManager.activeExecution();
		if (active != null) {
			if (active.name().equals(scriptName)) {
				attachExecution(active);
				status = "已恢复后台运行的 " + active.displayName();
			} else status = "已有文件在后台运行：" + active.displayName();
			return;
		}
		outputLines.clear();

		outputVisible = true;

		status = "正在运行 " + scriptName + "…";
		try {
			OpenDocument document = currentDocument;
			String source = editor.getValue();
			runningExecution = ScriptManager.startFunction(scriptName, source,
					line -> { }, result -> { });
			trackRunSave(runningExecution, document, source);
			attachExecution(runningExecution);

		} catch (Exception error) {
			status = "运行失败：" + error.getMessage();
			appendOutput("✗ " + error.getMessage());
			runningExecution = null;

		}
	}

	private void runScript() {
		if (currentDocument != null && currentDocument.json) {
			status = "数据包文件不能作为 Lua 运行";
			return;
		}
		if (currentDocument == null) {
			status = "请先在文件窗口新建或读取一个脚本";
			return;
		}
		if (!sourceLoaded) {
			status = "脚本尚未从服务器加载完成";
			return;
		}
		ScriptManager.ScriptExecution active = ScriptManager.activeExecution();
		if (active != null) {
			if (active.name().equals(scriptName)) {
				attachExecution(active);
				status = "脚本仍在后台运行，已恢复运行日志";
			} else {
				status = "已有文件在后台运行：" + active.displayName();
			}
			return;
		}
		outputLines.clear();

		outputVisible = true;

		status = "正在运行 " + scriptName + ".lua…";
		try {
			String source = editor.getValue();
			runningExecution = !nativeDebugRun
					? ScriptManager.startNormal(scriptName, source, line -> { }, result -> { })
					: ScriptManager.start(scriptName, source, line -> { }, result -> { });
			trackRunSave(runningExecution, currentDocument, source);
			attachExecution(runningExecution);

		} catch (Exception error) {
			status = "运行失败：" + error.getMessage();
			appendOutput("✗ " + error.getMessage());
			runningExecution = null;

		}
	}

	private void restoreBackgroundRun() {
		ScriptManager.ScriptExecution active = ScriptManager.activeExecution();
		if (active == null || !active.name().equals(scriptName)) return;
		attachExecution(active);
		status = "已恢复后台运行的 " + active.displayName() + " 及其实时日志";
	}

	private void restoreLastRun() {
		ScriptManager.ScriptExecution latest = ScriptManager.lastExecution();
		if (latest == null) return;
		if (latest != outputExecution) attachExecution(latest);
		else {
			// removed() cancels pending/in-flight analysis; replay state through the per-run receipt.
			observedExecutionResult = null;
			observedAiCallbackError = 0;
			outputVisible = true;
			activateTool(ToolWindow.OUTPUT);

		}
		syncExecutionState();
		if (latest.isRunning()) status = "已恢复后台运行的 " + latest.displayName() + " 及其实时日志";
		else status = "已恢复上次运行日志：" + latest.displayName()
				+ (latest.result() != null && latest.result().error() != null ? "（运行报错）" : "（已结束）");
	}

	private void attachExecution(ScriptManager.ScriptExecution execution) {
		if (outputExecution != execution) {
			ai.cancel(false); // Do not send a previous run's queued error or append its reply to the new log.
			aiRuntimeProblem = null;
		}
		aiRunSource = new LuaAiAgent.Problem(execution.displayName().endsWith(".mcfunction")
				? "datapack/" + execution.name() : "lua/" + execution.name() + ".lua", execution.originalSource(), "", List.of());
		observedAiCallbackError = 0;
		outputExecution = execution;
		runningExecution = execution.isRunning() ? execution : null;
		observedExecutionResult = null;
		outputLines.clear();
		outputLines.addAll(execution.outputLines());
		observedOutputLineCount = execution.outputLineCount();

		outputVisible = true;
		activateTool(ToolWindow.OUTPUT);

	}

	private void syncExecutionState() {
		if (outputExecution == null) return;
		var callbackError = outputExecution.reportedError();
		if (callbackError != null && callbackError.sequence() != observedAiCallbackError && aiRunSource != null) {
			observedAiCallbackError = callbackError.sequence();
			aiRuntimeProblem = new LuaAiAgent.Problem(aiRunSource.path(), aiRunSource.source(), callbackError.message(), LuaAiController.runtimeLines(callbackError.message()));
			ai.runtimeError(aiRuntimeProblem);
		}
		long lineCount = outputExecution.outputLineCount();
		if (lineCount != observedOutputLineCount) {
			outputLines.clear();
			outputLines.addAll(outputExecution.outputLines());
			observedOutputLineCount = lineCount;
		}
		ScriptManager.ExecutionResult result = outputExecution.result();
		if (result == null || result == observedExecutionResult) return;
		observedExecutionResult = result;
		runningExecution = null;

		if (result.stopped()) status = "脚本已停止";
		else if (result.error() != null) status = "运行失败：" + result.error();
		else status = outputExecution.displayName().endsWith(".mcfunction")
				? "函数执行完成" : "脚本执行完成";
		if (result.error() != null && aiRunSource != null) {
			aiRuntimeProblem = new LuaAiAgent.Problem(aiRunSource.path(), aiRunSource.source(), result.error(), LuaAiController.runtimeLines(result.error()));
			ai.runtimeError(aiRuntimeProblem);
		}
	}

	private void toggleOutputConsole() {

		if (outputVisible) {
			outputVisible = false;
			return;
		}
		ScriptManager.ScriptExecution active = ScriptManager.activeExecution();
		if (active != null && active.name().equals(scriptName) && active != outputExecution) {
			attachExecution(active);
			status = "已打开后台运行脚本的实时日志";
			return;
		}
		outputVisible = true;
		activateTool(ToolWindow.OUTPUT);
		status = outputLines.isEmpty() ? "运行日志已打开 · 当前还没有输出" : "运行日志已打开";

	}

	private void appendOutput(String output) {
		outputLines.addAll(List.of(output.split("\\R", -1)));
		while (outputLines.size() > 200) {
			outputLines.removeFirst();
		}
	}

	private static String aiPath(OpenDocument document) {
		return document.resource ? "resourcepacks/" + document.name : document.json ? "datapack/" + document.name : "lua/" + document.name + ".lua";
	}

	private LuaAiAgent.Problem currentAiProblem() {
		if (currentDocument == null || currentDocument.binary() || !sourceLoaded) return null;
		String path = aiPath(currentDocument), source = editor.getValue();
		if (aiProblem != null && aiProblem.path().equals(path) && aiProblem.source().equals(source)) return aiProblem;
		if (aiRuntimeProblem != null && aiRuntimeProblem.path().equals(path) && aiRuntimeProblem.source().equals(source)) return aiRuntimeProblem;
		return null;
	}

	private void appendAiOutput(String text) {
		if (outputExecution != null) { outputExecution.appendIdeMessage(text); syncExecutionState(); }
		else appendOutput(text);
		outputVisible = true; activateTool(ToolWindow.OUTPUT);
	}

	private LuaAiAgent.Workspace aiWorkspace() {
		// Capture unsaved buffers and docs on the client thread. The worker sees no mutable IDE collections.
		Map<String, String> open = new LinkedHashMap<>(), docs = new HashMap<>();
		for (OpenDocument document : openDocuments.values()) if (document.loaded && !document.binary())
			open.put(aiPath(document), document == currentDocument ? editor.getValue() : document.source);
		for (String symbol : LuaApiDocumentation.symbols()) {
			var entry = LuaApiDocumentation.find(symbol);
			if (entry != null) docs.put(symbol, entry.signature() + "\n作用：" + entry.rawSummary() + "\n返回：" + entry.rawReturns() + "\n" + entry.rawDetails()
					+ "\n参数：" + entry.parameterDescriptions() + "\n" + LuaApiDocumentation.usageTemplate(symbol));
		}
		var connection = minecraft.getConnection();
		return new LuaAiAgent.Workspace() {
			private <T> CompletableFuture<T> remote(java.util.function.Supplier<CompletableFuture<T>> operation) {
				CompletableFuture<T> result = new CompletableFuture<>();
				minecraft.execute(() -> {
					if (connection == null || minecraft.getConnection() != connection) { result.completeExceptionally(new IllegalStateException("连接已改变")); return; }
					try { operation.get().whenComplete((value, error) -> { if (error != null) result.completeExceptionally(error); else result.complete(value); }); }
					catch (Exception error) { result.completeExceptionally(error); }
				}); return result;
			}
			public CompletableFuture<List<String>> list() {
				var lua = remote(ScriptManager::listScripts).exceptionally(error -> List.of());
				var data = remote(ScriptManager::listDatapackTree).exceptionally(error -> List.of());
				return lua.thenCombine(data, (scripts, entries) -> {
					List<String> paths = new ArrayList<>(open.keySet());
					scripts.forEach(name -> paths.add("lua/" + name + ".lua"));
					entries.stream().filter(entry -> !entry.directory()).forEach(entry -> paths.add("datapack/" + entry.path()));
					return paths;
				}).thenApplyAsync(paths -> {
					try { LuaResourcePackWorkspace.list().stream().filter(entry -> !entry.directory()).forEach(entry -> paths.add("resourcepacks/" + entry.path())); }
					catch (Exception ignored) { }
					return paths.stream().filter(LuaAiAgent::textPath).distinct().sorted().limit(4000).toList();
				});
			}
			public CompletableFuture<String> read(String path) {
				if (open.containsKey(path)) return CompletableFuture.completedFuture(open.get(path));
				if (!LuaAiAgent.textPath(path)) return CompletableFuture.failedFuture(new IllegalArgumentException("不允许的文件路径"));
				if (path.startsWith("lua/")) return remote(() -> ScriptManager.read(path.substring(4, path.length() - 4)));
				if (path.startsWith("datapack/")) return remote(() -> ScriptManager.readDatapackFile(path.substring(9)));
				return CompletableFuture.supplyAsync(() -> {
					try { return LuaResourcePackWorkspace.readText(path.substring(14)); }
					catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
				});
			}
			public String api(String symbol) { return docs.getOrDefault(symbol, "当前没有这个 API，请不要编造调用方式"); }
		};
	}

	private void initializeExtensionWindows() {
		Properties saved = readExtensionLayout();
		List<McLuaIdeWindowApi.Definition> definitions = new ArrayList<>(McLuaIdeWindowApi.definitions());
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "color_picker")
				.title(Component.literal(LuaUiText.text("取色"))).size(480, 430).minimumSize(220, 230)
				.content(context -> new LuaColorWindow(context, this::insertPickedColor)).build());
		// Reuse the host-managed frame, without exposing a built-in tool as a third-party registration.
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "breakpoint_debugger")
				.title(Component.literal(LuaUiText.text("断点调试"))).size(300, 220).minimumSize(190, 160)
				.content(context -> new LuaBreakpointWindow(context.font(), this::performDebuggerAction,
						this::openDebuggerLocation, this::isBreakpointDocument, this::pausedSourceChanged)).build());
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "server_resource_pack")
				.title(Component.literal(LuaUiText.text("服务器资源包"))).size(500, 340).minimumSize(280, 240)
				.content(LuaServerPackWindow::new).build());
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "mcp_client")
				.title(Component.literal(LuaUiText.text("MCP 服务器 · 客户端"))).size(530, 380).minimumSize(280, 180)
				.content(context -> new LuaMcpWindow(context, false)).build());
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "mcp_server")
				.title(Component.literal(LuaUiText.text("MCP 服务器 · 服务端"))).size(530, 380).minimumSize(280, 180)
				.content(context -> new LuaMcpWindow(context, true)).build());
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "ai_tools")
				.title(Component.literal(LuaUiText.text("AI工具"))).size(550, 430).minimumSize(280, 180)
				.content(context -> new LuaAiWindow(context, ai)).build());
		definitions.add(McLuaIdeWindowApi.window("mc_lua_ide", "file_recovery")
				.title(Component.literal(LuaUiText.text("文件恢复"))).size(460, 300).minimumSize(250, 160)
				.content(context -> new LuaFileRecoveryWindow(context, fileRecovery, this::requestRecovery)).build());
		for (McLuaIdeWindowApi.Definition definition : definitions) {
			ToolWindow tool = ToolWindow.extension(definition.id());
			LuaExtensionWindow window = extensionWindows.get(tool);
			if (window == null) {
				window = new LuaExtensionWindow(font, definition, new McLuaIdeWindowApi.Context() {
					public net.minecraft.client.Minecraft minecraft() { return minecraft; }
					public Font font() { return font; }
					public String documentName() { return currentDocument == null ? "" : currentDocument.name; }
					public String source() { return editor == null ? "" : editor.getValue(); }
					public String selectedText() {
						if (editor == null) return "";
						MultilineTextFieldAccessor access = (MultilineTextFieldAccessor) textField();
						int start = Math.min(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
						int end = Math.max(access.mcLuaIde$getCursor(), access.mcLuaIde$getSelectCursor());
						return source().substring(start, end);
					}
					public boolean insertText(String text) {
						if (text == null || !sourceLoaded || currentDocument == null || currentDocument.binary()) return false;
						textField().insertText(text); return true;
					}
					public void copyText(String text) { minecraft.keyboardHandler.setClipboard(text == null ? "" : text); }
					public void close() { setExtensionWindowOpen(definition.id(), false); }
				});
				extensionWindows.put(tool, window);
				window.resize(width, height);
				window.loadLayout(saved);
			} else window.resize(width, height);
		}
	}

	private Properties readExtensionLayout() {
		Properties saved = new Properties();
		if (Files.isRegularFile(EXTENSION_LAYOUT_FILE)) {
			try (var reader = Files.newBufferedReader(EXTENSION_LAYOUT_FILE, StandardCharsets.UTF_8)) { saved.load(reader); }
			catch (Exception error) { McLuaIdeMod.LOGGER.warn("Could not read extension window layout", error); }
		}
		return saved;
	}

	/** Internal bridge for the public client window API. Does not grant server access. */
	boolean setExtensionWindowOpen(String id, boolean open) {
		ToolWindow tool = ToolWindow.extension(id);
		LuaExtensionWindow window = extensionWindows.get(tool);
		if (window == null) return false;
		if (open) {
			window.open();
			activateTool(tool);
		} else window.close();
		return true;
	}

	private void toggleVariableOverlay() {

		if (variableOverlay.isOpen()) {
			variableOverlay.close();

		}
		else {
			variableOverlay.open();

			activateTool(ToolWindow.VARIABLES);
		}

	}

	private LuaFunctionModel functionModel() {
		if (editor == null || isJsonDocument()) return null;
		var state = LuaFunctionFolding.state(textField());
		return state == null ? null : state.model(textField().value());
	}

	boolean isBreakpointDocument() {
		return editor != null && currentDocument != null && !currentDocument.json && sourceLoaded;
	}
	void performDebuggerAction(LuaDebugKeyBindings.Action action) {
		if (!action.editorOnly) { LuaBreakpointClient.control(action.command); return; }
		if (!isBreakpointDocument()) { status = "断点只适用于已加载的 Lua 脚本"; return; }
		if (action == LuaDebugKeyBindings.Action.CLEAR_BREAKPOINTS) {
			breakpointStore.clear(currentDocument.name); LuaBreakpointClient.changed(); status = "已清空当前文件的断点";
		} else toggleBreakpoint(LuaSyntaxHighlighter.logicalLineAt(editor, editor.getValue(), textField().cursor()));
	}
	private boolean pausedSourceChanged() {
		var state = LuaBreakpointClient.state();
		return isBreakpointDocument() && state.paused() && state.source().equals(currentDocument.name)
				&& !state.hash().equals(breakpointStore.hash(currentDocument.name));
	}
	private int pausedLine() {
		var state = LuaBreakpointClient.state();
		return isBreakpointDocument() && state.paused() && state.source().equals(currentDocument.name)
				&& !pausedSourceChanged() ? state.line() : -1;
	}
	private void toggleBreakpoint(int line) {
		if (!isBreakpointDocument()) { status = "断点只适用于已加载的 Lua 脚本"; return; }
		try {
			boolean added = breakpointStore.toggle(currentDocument.name, line, editor.getValue());
			LuaBreakpointClient.changed();
			status = (added ? "已添加" : "已移除") + "断点：" + currentDocument.name + ".lua:" + line
					+ " · " + LuaDebugKeyBindings.runHint();
		} catch (IllegalStateException error) { status = error.getMessage(); }
	}
	private void revealDebuggerStop() {
		var state = LuaBreakpointClient.state();
		if (!state.paused() || state.line() < 1) return;
		String stop = state.id() + ":" + state.sequence();
		if (!stop.equals(observedDebuggerStop)) {
			observedDebuggerStop = stop;
			pendingDebuggerReveal = state.source();
			if (currentDocument == null || currentDocument.json || !currentDocument.name.equals(state.source()))
				openDocument(state.source(), false);
		}
		if (!pendingDebuggerReveal.isEmpty() && isBreakpointDocument() && currentDocument.name.equals(pendingDebuggerReveal)) {
			pendingDebuggerReveal = "";
			if (pausedSourceChanged()) return;
			int start = LuaBreakpointStore.lineStart(editor.getValue(), state.line());
			if (start >= 0) {
				textField().setSelecting(false);
				textField().seekCursor(Whence.ABSOLUTE, start);
				int visual = 0;
				for (Object row : textField().iterateLines()) {
					if (((StringViewAccessor) row).mcLuaIde$getBeginIndex() >= start) break;
					visual++;
				}
				int y = visual * scaledCodeLineHeight();
				if (y < editor.scrollAmount() || y + scaledCodeLineHeight() > editor.scrollAmount() + editor.getHeight() - 8)
					editor.setScrollAmount(Math.max(0, y - editor.getHeight() / 3));
				clearSuggestions();
			}
		}
	}

	private void openDebuggerLocation(String name, int line) {
		if (line < 1 || !wiki.ica.xiaomiao.mcluaide.network.LuaScriptNames.isValid(name)) return;
		openDocument(name, false);
		if (currentDocument == null || currentDocument.json || !currentDocument.name.equals(name)) return;
		pendingDebuggerLocation = name;
		pendingDebuggerLine = line;
		revealDebuggerLocation();
	}

	private void revealDebuggerLocation() {
		if (pendingDebuggerLocation.isEmpty() || !isBreakpointDocument()) return;
		if (!currentDocument.name.equals(pendingDebuggerLocation)) { pendingDebuggerLocation = ""; return; }
		pendingDebuggerLocation = "";
		int start = LuaBreakpointStore.lineStart(editor.getValue(), pendingDebuggerLine);
		if (start < 0) { status = "该文件已变化，目标行不存在"; return; }
		textField().setSelecting(false);
		textField().seekCursor(Whence.ABSOLUTE, start);
		int visual = 0;
		for (Object row : textField().iterateLines()) {
			if (((StringViewAccessor) row).mcLuaIde$getBeginIndex() >= start) break;
			visual++;
		}
		editor.setScrollAmount(Math.max(0, visual * scaledCodeLineHeight() - editor.getHeight() / 3));
		clearSuggestions();
		status = "已跳转到 " + currentDocument.name + ".lua:" + pendingDebuggerLine
				+ (pausedSourceChanged() ? " · 当前代码与运行版本不同" : "");
	}

	private int scaledCodeLineHeight() {
		return Math.max(1, Math.round(codeFont.lineHeight * codeScale * personalization.lineHeight));
	}

	private float characterWidthScale() {
		return codeScale * personalization.cellWidth;
	}

	void tick() {
		syncMcpFiles();
		if (!isCurrentIde()) return;
		if (System.nanoTime() >= nextRecoverySnapshot) {
			nextRecoverySnapshot = System.nanoTime() + 1_000_000_000L;
			snapshotRecovery();
		}
		revealDebuggerStop();
		revealDebuggerLocation();
		if (editor != null && editor.isFocused() && !isJsonDocument() && !isFunctionDocument()
				&& (argumentCatalogRevision != ScriptManager.catalogRevision()
						|| argumentApiRevision != LuaApiDocumentation.revision())) {
			argumentCatalogRevision = ScriptManager.catalogRevision();
			argumentApiRevision = LuaApiDocumentation.revision();
			argumentCatalogs.clear(); argumentCatalogRequests.clear();
			refreshSuggestions();
		}
		shortcutOpenedTools.removeIf(tool -> !toolOpen(tool));
		syncExecutionState();
		ai.tick();
		if (insertOverlay != null) insertOverlay.tick();
		if (apiDocsOverlay != null) apiDocsOverlay.tick();
		if (variableOverlay != null) variableOverlay.tick();
		extensionWindows.values().forEach(LuaExtensionWindow::tick);
		if (componentEditorOverlay != null) componentEditorOverlay.tick();
		if (datapackJsonEditorOverlay != null) datapackJsonEditorOverlay.tick();
		if (textJsonOverlay != null) textJsonOverlay.tick();
		if (minecraftUiEditorOverlay != null) minecraftUiEditorOverlay.tick();
		if (fileOverlay != null) fileOverlay.tick();
		if (datapackOverlay != null) datapackOverlay.tick();
		if (resourceDirectoryOverlay != null) resourceDirectoryOverlay.tick();
		if (resourceJsonOverlay != null) resourceJsonOverlay.tick();
		if (resourcePngOverlay != null) resourcePngOverlay.tick();
		if (gitPanel != null) gitPanel.tick();
		if (personalizationPanel != null) personalizationPanel.tick();
		if (exportPanel != null) exportPanel.tick();
	}

	private static boolean isEditorIdentifierCharacter(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	private static boolean isOpeningDelimiter(char value) {
		return value == '(' || value == '[' || value == '{';
	}

	private static boolean isClosingDelimiter(char value) {
		return value == ')' || value == ']' || value == '}';
	}

	private static int matchingDelimiter(String source, int offset) {
		char selected = source.charAt(offset);
		char opening = selected == ')' ? '(' : selected == ']' ? '[' : selected == '}' ? '{' : selected;
		char closing = opening == '(' ? ')' : opening == '[' ? ']' : '}';
		int direction = isOpeningDelimiter(selected) ? 1 : -1;
		int depth = 0;
		char quote = 0;
		boolean escaped = false;
		for (int index = offset; index >= 0 && index < source.length(); index += direction) {
			char value = source.charAt(index);
			if (quote != 0) {
				if (escaped) escaped = false;
				else if (value == '\\') escaped = true;
				else if (value == quote) quote = 0;
				continue;
			}
			if (value == '"' || value == '\'') {
				quote = value;
				continue;
			}
			if (value == (direction > 0 ? opening : closing)) depth++;
			else if (value == (direction > 0 ? closing : opening) && --depth == 0) return index;
		}
		return -1;
	}

	private static int[] quotedRangeAt(String source, int offset) {
		int lineStart = Math.max(source.lastIndexOf('\n', offset - 1), source.lastIndexOf('\r', offset - 1)) + 1;
		int lineEnd = source.indexOf('\n', offset);
		if (lineEnd < 0) lineEnd = source.length();
		char quote = 0;
		int opening = -1;
		boolean escaped = false;
		for (int index = lineStart; index < lineEnd; index++) {
			char value = source.charAt(index);
			if (quote == 0) {
				if (value == '"' || value == '\'') {
					quote = value;
					opening = index;
				}
				continue;
			}
			if (escaped) {
				escaped = false;
				continue;
			}
			if (value == '\\') {
				escaped = true;
				continue;
			}
			if (value == quote) {
				if (offset >= opening && offset <= index) return new int[]{opening, index + 1};
				quote = 0;
				opening = -1;
			}
		}
		return quote != 0 && offset >= opening ? new int[]{opening, lineEnd} : null;
	}

	private String apiSymbolAtCursor() {
		if (editor == null) return null;
		MultilineTextField field = textField();
		String source = field.value();
		if (source.isEmpty()) return null;
		int cursor = Math.max(0, Math.min(source.length(), field.cursor()));
		int offset = cursor;
		if (offset >= source.length() || !isApiSymbolCharacter(source.charAt(offset))) {
			offset = Math.min(source.length() - 1, cursor - 1);
			while (offset >= 0 && Character.isWhitespace(source.charAt(offset))) offset--;
			if (offset >= 0 && source.charAt(offset) == '(') {
				offset--;
				while (offset >= 0 && Character.isWhitespace(source.charAt(offset))) offset--;
			}
		}
		return documentedApiSymbolAround(source, offset);
	}

	private String documentedApiSymbolAround(String source, int offset) {
		if (offset < 0 || offset >= source.length() || !isApiSymbolCharacter(source.charAt(offset))) {
			return null;
		}
		int start = offset;
		int finish = offset + 1;
		while (start > 0 && isApiSymbolCharacter(source.charAt(start - 1))) start--;
		while (finish < source.length() && isApiSymbolCharacter(source.charAt(finish))) finish++;
		String symbol = source.substring(start, finish);
		var model = functionModel();
		if (model != null && model.identifierAt(offset)
				&& (model.find(symbol, offset) != null || !model.variableTooltip(symbol, offset).isEmpty())) return symbol;
		return LuaApiDocumentation.find(symbol) == null ? null : symbol;
	}

	private boolean isApiSymbolCharacter(char character) {
		return Character.isLetterOrDigit(character) || character == '_' || character == '.' || character == ':';
	}

	private void trackRunSave(ScriptManager.ScriptExecution execution, OpenDocument document, String source) {
		aiRunSource = new LuaAiAgent.Problem(aiPath(document), source, "", List.of());
		execution.saved().thenRun(() -> minecraft.execute(() -> {
			document.savedSource = source;
			if (currentDocument == document) lastSavedSource = source;
			snapshotRecovery();
		}));
	}

	private static final class RecoveryTracking {
		final String id;
		String source, savedSource;
		long imageRevision = -1;
		RecoveryTracking(String id) { this.id = id; }
	}

	private void snapshotRecovery() {
		if (recoveryClosed || editor == null) return;
		fileRecovery.retryFailures();
		rememberCurrentDocument();
		for (OpenDocument document : openDocuments.values()) {
			RecoveryTracking tracked = recoveryTracking.get(document.key());
			if (!document.dirty()) {
				if (tracked != null && document.loaded) clearRecoveryDraft(document.key());
				continue;
			}
			if (tracked == null) {
				tracked = new RecoveryTracking(java.util.UUID.randomUUID().toString());
				recoveryTracking.put(document.key(), tracked);
			}
			long imageRevision = document.pngCanvas == null ? -1 : document.pngCanvas.document().recoveryRevision();
			if (document.source.equals(tracked.source) && document.savedSource.equals(tracked.savedSource)
					&& imageRevision == tracked.imageRevision) continue;
			var metadata = new LuaIdeSession.Document(document.name, document.json, document.resource, document.cursor, document.scroll);
			var image = document.pngCanvas == null ? null : document.pngCanvas.document().recoveryImage();
			fileRecovery.save(new LuaFileRecovery.Draft(new LuaFileRecovery.Entry(tracked.id, metadata, System.currentTimeMillis(), image != null),
					document.source, document.savedSource, image));
			tracked.source = document.source; tracked.savedSource = document.savedSource; tracked.imageRevision = imageRevision;
		}
		String failure = fileRecovery.failure();
		if (!failure.isEmpty() && !failure.equals(reportedRecoveryFailure)) status = failure;
		reportedRecoveryFailure = failure;
	}

	private void clearRecoveryDraft(String key) {
		RecoveryTracking tracked = recoveryTracking.remove(key);
		if (tracked != null) fileRecovery.discard(tracked.id);
	}

	private void requestRecovery(LuaFileRecovery.Entry entry) {
		if (recoveryClosed || recoveryRestoreQueue.stream().anyMatch(e -> e.id().equals(entry.id()))) return;
		recoveryRestoreQueue.addLast(entry);
		if (!recoveryRestoring) restoreNextRecovery();
	}

	private void restoreNextRecovery() {
		if (recoveryClosed || recoveryRestoreQueue.isEmpty()) { recoveryRestoring = false; return; }
		recoveryRestoring = true;
		var entry = recoveryRestoreQueue.removeFirst();
		status = "正在恢复 " + entry.name() + "…";
		fileRecovery.read(entry.id()).whenComplete((draft, error) -> minecraft.execute(() -> {
			if (recoveryClosed) { recoveryRestoreQueue.clear(); recoveryRestoring = false; return; }
			try {
				if (error != null) throw new java.io.IOException(ScriptManager.message(error));
				if (fileRecovery.entries().stream().noneMatch(e -> e.id().equals(entry.id()))) return;
				rememberCurrentDocument();
				String key = draft.entry().document().key();
				OpenDocument old = openDocuments.get(key);
				// Never replace newer edits, including another recovered version of the same path.
				if (old != null && old.dirty()) { status = "未恢复 " + entry.name() + "：该标签有未保存修改，请先保存或关闭"; return; }
				if (old == null && openDocuments.size() >= LuaIdeSession.MAX_DOCUMENTS) { status = "恢复暂停：请先关闭一些标签（最多 32 个）"; return; }
				if (old == null) {
					var d = draft.entry().document(); old = new OpenDocument(d.name(), d.json(), d.resource());
					openDocuments.put(key, old);
				}
				if (old.pngCanvas != null) old.pngCanvas.close();
				old.pngCanvas = draft.image() == null ? null : new LuaResourcePngCanvas(minecraft, old.name, draft.image());
				old.readRevision++; old.loading = false; old.loaded = true;
				old.source = draft.source(); old.savedSource = draft.savedSource(); old.lastSnapshot = old.source;
				old.cursor = draft.entry().document().cursor(); old.scroll = draft.entry().document().scroll();
				old.undo.clear(); old.redo.clear();
				// A recoverable draft belongs to this session only after the user restores it.
				recoveryTracking.put(key, new RecoveryTracking(entry.id()));
				if (old == currentDocument) currentDocument = null; // do not re-copy disk text over the restored draft
				openDocument(old.name, old.json, old.resource);
				status = "已恢复 " + entry.name() + " · 请检查内容后 Ctrl+S 保存（原文件未更改）";
				snapshotRecovery();
			} catch (Exception failure) { status = "恢复失败：" + ScriptManager.message(failure); }
			finally { restoreNextRecovery(); }
		}));
	}

	private CompletableFuture<Void> saveDocumentForClose(OpenDocument document) {
		if (!document.dirty()) return CompletableFuture.completedFuture(null);
		try {
			if (document.pngCanvas != null) {
				document.pngCanvas.save();
				return CompletableFuture.completedFuture(null);
			}
			String source = document.source;
			CompletableFuture<Void> saved;
			if (document.resource) {
				LuaResourcePackWorkspace.saveText(document.name, source);
				saved = CompletableFuture.completedFuture(null);
			} else saved = document.json ? ScriptManager.saveDatapackFile(document.name, source) : ScriptManager.save(document.name, source);
			return saved.thenRun(() -> {
				document.savedSource = source;
				if (currentDocument == document) lastSavedSource = source;
			});
		} catch (Exception error) { return CompletableFuture.failedFuture(error); }
	}

	private boolean isCurrentIde() {
		return minecraft.screen == nativeOwner || minecraft.screen == null && GameControl.overlay(minecraft) == nativeOwner;
	}
	record NativeTool(String id, String title) { }
	record NativeDocument(String name, boolean json, boolean resource, String source, String saved, int cursor, boolean binary) { }
	List<NativeTool> nativeTools() {
		return toolWindows().stream().map(tool -> new NativeTool(tool.name(), toolWindowLabel(tool))).toList();
	}
	/** The extension window behind a tool pane id ("EXT:..."), or null. */
	LuaExtensionWindow nativeExtension(String id) {
		try { return extensionWindows.get(ToolWindow.valueOf(id)); } catch (RuntimeException ignored) { return null; }
	}
	List<String> nativeOpenTools() { return toolWindows().stream().filter(this::toolOpen).map(ToolWindow::name).toList(); }
	void nativeOpenTool(String id) {
		ToolWindow tool = ToolWindow.valueOf(id);
		if (toolOpen(tool)) return;
		switch (tool.kind) {
			case FILES -> fileOverlay.open();
			case DATAPACK_FILES -> datapackOverlay.open();
			case RESOURCE_FILES -> resourceDirectoryOverlay.open();
			case RESOURCE_JSON -> toggleResourceJson();
			case RESOURCE_PNG -> resourcePngOverlay.open();
			case DATAPACK_JSON_EDITOR -> toggleDatapackJsonEditor();
			case COMPONENT_EDITOR -> {
				var argument = currentItemComponentsArgumentContext();
				if (argument != null) openComponentEditorForArgument(argument); else componentEditorOverlay.open();
			}
			case TEXT_JSON -> {
				var argument = currentTextJsonArgumentContext();
				if (argument != null) openTextJsonEditorForArgument(argument); else textJsonOverlay.open();
			}
			case MINECRAFT_UI -> minecraftUiEditorOverlay.open();
			case INSERT -> toggleInsertOverlay();
			case API_DOCS -> toggleApiDocs();
			case MANUAL -> manualOpen = true;
			case VARIABLES -> toggleVariableOverlay();
			case OUTPUT -> outputVisible = true;
			case GIT -> openGitScreen();
			case PERSONALIZATION -> openPersonalization();
			case EXPORT -> exportCurrentApiDocumentation();
			case EXTENSION -> setExtensionWindowOpen(tool.id, true);
		}

	}
	/**
	 * Ctrl+Enter in an insertable window: inserts what it offers and returns true when the host can close it now. Windows that
	 * validate first (datapack JSON) close themselves after the insertion; the component editor handles the key itself.
	 */
	boolean nativeInsertAndClose(String id) {
		return switch (id) {
			case "INSERT" -> insertOverlay.insertSelected();
			case "TEXT_JSON" -> textJsonOverlay.insertNow();
			case "MINECRAFT_UI" -> minecraftUiEditorOverlay.insertNow();
			case "API_DOCS" -> apiDocsOverlay.insertSelectedTemplate();
			case "DATAPACK_JSON_EDITOR" -> { datapackJsonEditorOverlay.insertAndClose(); yield false; }
			default -> false;
		};
	}
	void nativeCloseTool(String id) {
		ToolWindow tool = ToolWindow.valueOf(id);
		switch (tool.kind) {
			case FILES -> fileOverlay.close(); case DATAPACK_FILES -> datapackOverlay.close();
			case RESOURCE_FILES -> resourceDirectoryOverlay.close(); case RESOURCE_JSON -> resourceJsonOverlay.close();
			case RESOURCE_PNG -> resourcePngOverlay.close(); case DATAPACK_JSON_EDITOR -> datapackJsonEditorOverlay.close();
			case COMPONENT_EDITOR -> componentEditorOverlay.close(); case TEXT_JSON -> textJsonOverlay.close();
			case MINECRAFT_UI -> minecraftUiEditorOverlay.close(); case INSERT -> insertOverlay.close();
			case API_DOCS -> apiDocsOverlay.close(); case MANUAL -> manualOpen = false;
			case VARIABLES -> variableOverlay.close(); case OUTPUT -> outputVisible = false;
			case GIT -> gitPanel = null; case PERSONALIZATION -> personalizationPanel = null; case EXPORT -> exportPanel = null;
			case EXTENSION -> setExtensionWindowOpen(tool.id, false);
		}
	}
	private void prepareCodeInput() {
		editor.setFocused(true);
	}
	/** Draws the active tool in its ImGui pane. */
	void nativeDrawToolImGui(String id) {
		ToolWindow tool=ToolWindow.valueOf(id);
		switch(tool.kind){
			case FILES->fileOverlay.renderImGui();case DATAPACK_FILES->datapackOverlay.renderImGui();
			case RESOURCE_FILES->resourceDirectoryOverlay.renderImGui();case RESOURCE_JSON->resourceJsonOverlay.renderImGui();case RESOURCE_PNG->resourcePngOverlay.renderImGui();
			case DATAPACK_JSON_EDITOR->datapackJsonEditorOverlay.renderImGui();case COMPONENT_EDITOR->componentEditorOverlay.renderImGui();case TEXT_JSON->textJsonOverlay.renderImGui();case MINECRAFT_UI->minecraftUiEditorOverlay.renderImGui();
			case INSERT->insertOverlay.renderImGui();case API_DOCS->apiDocsOverlay.renderImGui();case VARIABLES->variableOverlay.renderImGui();
			case GIT->{if(gitPanel!=null)gitPanel.renderImGui();}case PERSONALIZATION->{if(personalizationPanel!=null)personalizationPanel.renderImGui();}case EXPORT->{if(exportPanel!=null)exportPanel.renderImGui();}
			case EXTENSION->{var window=extensionWindows.get(tool);if(window!=null)window.renderImGui();}
			case MANUAL->nativeManualImGui();
			case OUTPUT -> drawRunLog();
		}
	}

	void focusOutputSearch() { focusOutputSearch = true; }
	boolean outputInputActive() { return outputInputActive; }

	private void drawRunLog() {
		NativeUi.action("复制全部", () -> NativeUi.copy(String.join("\n", outputLines)));
		ImGui.sameLine();
		NativeUi.action("清空日志", outputLines::clear);
		if (focusOutputSearch) {
			ImGui.setKeyboardFocusHere();
			focusOutputSearch = false;
		}
		ImGui.setNextItemWidth(-1);
		boolean searchChanged = ImGui.inputTextWithHint("##log_search",
				LuaUiText.text("搜索日志…", "Search logs…"), outputSearch);
		boolean searchActive = ImGui.isItemActive();
		boolean textActive = NativeUi.log("##logs", outputLines, outputSearch.get(), searchChanged, outputText);
		outputInputActive = searchActive || textActive;
	}

	private void nativeManualImGui(){
		NativeUi.action("复制全文",()->NativeUi.copy(manualDocument.lines().stream().map(MarkdownManualDocument.Line::text).collect(java.util.stream.Collectors.joining("\n"))));
		int lastBlock=-1,index=0;
		for(var line:manualDocument.lines()){
			imgui.ImGui.pushID(index++);
			if(line.kind()==MarkdownManualDocument.Kind.CODE){
				if(line.codeBlockIndex()!=lastBlock){lastBlock=line.codeBlockIndex();var block=manualDocument.codeBlocks().get(lastBlock);
					NativeUi.action("插入",()->nativeInsert(block.source()));imgui.ImGui.sameLine();NativeUi.action("复制",()->NativeUi.copy(block.source()));
					NativeUi.code("##example",block.source(),Math.max(65,Math.min(400,block.source().lines().count()*imgui.ImGui.getTextLineHeightWithSpacing()+15)));
				}
			}else if(line.kind()==MarkdownManualDocument.Kind.SPACE)imgui.ImGui.dummy(0,4);
			else {
				var kind=line.kind();
				if(kind==MarkdownManualDocument.Kind.HEADING||kind==MarkdownManualDocument.Kind.SUBHEADING){imgui.ImGui.dummy(0,2);imgui.ImGui.separator();}
				if(kind==MarkdownManualDocument.Kind.HEADING)imgui.ImGui.textColored(1f,.83f,.5f,1f,line.text());
				else if(kind==MarkdownManualDocument.Kind.SUBHEADING)imgui.ImGui.textColored(.95f,.9f,.65f,1f,line.text());
				else if(kind==MarkdownManualDocument.Kind.QUOTE)imgui.ImGui.textDisabled(line.text());
				else imgui.ImGui.textWrapped(line.text());
			}
			imgui.ImGui.popID();
		}
	}
	void nativeDrawBinaryImGui(){if(currentDocument!=null){if(currentDocument.pngCanvas!=null)currentDocument.pngCanvas.renderImGui();else if(currentDocument.preview!=null)currentDocument.preview.renderImGui(minecraft);}}
	NativeDocument nativeSnapshot() {
		if (currentDocument == null) return null;
		rememberCurrentDocument();
		return new NativeDocument(currentDocument.name, currentDocument.json, currentDocument.resource,
				currentDocument.source, currentDocument.savedSource, currentDocument.cursor, currentDocument.binary());
	}
	void nativeBind(ImGuiIdeDocument document) {
		String key = (document.kind == ImGuiIdeDocument.Kind.LUA ? "lua:" : document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK ? "resourcepack:" : "datapack:") + document.path;
		if (document.binary()) {
			if (currentDocument == null || !currentDocument.key().equals(key)) {
				nativeOpening = true;
				try { if (document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK) openResourcePackFile(document.path); else openDatapackFile(document.path); }
				finally { nativeOpening = false; }
			}
			return;
		}
		if (currentDocument == null || !currentDocument.key().equals(key)) {
			rememberCurrentDocument();
			currentDocument = openDocuments.computeIfAbsent(key, ignored -> new OpenDocument(document.path, !document.lua(), document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK));
			currentDocument.loaded = true; currentDocument.source = document.source; currentDocument.savedSource = document.saved;
			currentDocument.cursor = document.restoreOffset; sourceLoaded = true; scriptName = document.path;
			if (document.restoredMetadata != null) {
				currentDocument.pendingFolds = document.restoredMetadata.folds(); currentDocument.scroll = document.restoredMetadata.scroll();
				document.restoredMetadata = null;
			}
			LuaSyntaxHighlighter.setJsonMode(editor, !document.lua() && !document.path.endsWith(".mcfunction"));
			LuaSyntaxHighlighter.setFunctionMode(editor, document.path.endsWith(".mcfunction"));
			LuaFunctionFolding.bind(textField(), document.lua() ? currentDocument.functionFolds : null);
			clearSuggestions();
			restoreCurrentDocument();
			fileOverlay.setCurrentScript(document.lua() ? document.path : "");
			datapackOverlay.setCurrentScript(document.kind == ImGuiIdeDocument.Kind.DATAPACK ? document.path : "");
			if (document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK) resourceJsonOverlay.setJsonSource(document.source);
		} else if (!textField().value().equals(document.source)) {
			// The text changed elsewhere (another view of the same file, MCP): keep this view's caret where it was.
			int cursor = nativeCursor(), anchor = nativeAnchor();
			editor.setValue(document.source); currentDocument.source = document.source;
			int length = document.source.length();
			nativeSelect(Math.min(anchor, length), Math.min(cursor, length));
		}
		currentDocument.savedSource = document.saved;
		lastSavedSource = document.saved;
	}
	int nativeCursor() { return editor == null ? 0 : textField().cursor(); }
	void nativeReplace(int start, int end, String text) {
		nativeSelect(start, end); textField().insertText(text);
	}
	void nativeSelect(int start, int end) {
		var field = textField(); int size = field.value().length(); field.setSelecting(false); field.seekCursor(Whence.ABSOLUTE, Math.clamp(start,0,size));
		field.setSelecting(true); field.seekCursor(Whence.ABSOLUTE, Math.clamp(end,0,size)); field.setSelecting(false);
	}
	int nativeAnchor(){return ((MultilineTextFieldAccessor)textField()).mcLuaIde$getSelectCursor();}
	Component nativeHighlight(int start,int end,int line){return LuaSyntaxHighlighter.highlight(editor,textField().value(),textField().value().substring(start,end),start,line);}
	LuaFunctionFolding.State nativeFolds(){return currentDocument==null||currentDocument.json?null:currentDocument.functionFolds;}
	void nativeToggleFold(int line){LuaFunctionFolding.toggle(textField(),line);}
	void nativeToggleBreakpoint(int line){toggleBreakpoint(line);}
	/** Conditions, hit counts and log messages of the breakpoints in the current document, by line. */
	Map<Integer, wiki.ica.xiaomiao.mcluaide.network.LuaBreakpoints.Option> nativeBreakpointOptions() {
		return isBreakpointDocument() ? breakpointStore.options(currentDocument.name) : Map.of();
	}
	/** Sets a breakpoint's conditions (creating the breakpoint when needed); false with a message in the status on failure. */
	boolean nativeSetBreakpointOption(int line, wiki.ica.xiaomiao.mcluaide.network.LuaBreakpoints.Option option) {
		if (!isBreakpointDocument()) { status = "断点只适用于已加载的 Lua 脚本"; return false; }
		try {
			breakpointStore.setOption(currentDocument.name, line, option, editor.getValue());
			LuaBreakpointClient.changed();
			status = "已更新断点：" + currentDocument.name + ".lua:" + line;
			return true;
		} catch (IllegalStateException error) { status = error.getMessage(); return false; }
	}
	/** Name (without extension) of the current document, as the server knows it. */
	String nativeDocumentName() { return currentDocument == null ? "" : currentDocument.name; }
	Set<Integer> nativeBreakpoints(){return isBreakpointDocument()?breakpointStore.lines(currentDocument.name):Set.of();}
	int nativePausedLine(){return pausedLine();}
	List<LuaAiAgent.Mark> nativeMarks(){if(currentDocument==null)return List.of();var marks=new ArrayList<>(ai.marks(aiPath(currentDocument),textField().value()));if(textField().value().equals(currentDocument.mcpSource))marks.addAll(currentDocument.mcpMarks);return marks;}
	void nativeDismissMarks(){ai.clearMarks();clearMcpMarks();}
	void nativeCodeKey(KeyEvent event){prepareCodeInput();clearSuggestions();keyPressed(event);}
	void nativeCodeCharacter(CharacterEvent event){prepareCodeInput();charTyped(event);}
	record NativeCompletion(String insertion,String label,String tooltip){}
	List<NativeCompletion> nativeCompletions(){
		prepareCodeInput();refreshSuggestions();return suggestions.stream().map(value->{
			var choice=argumentSuggestionChoices.getOrDefault(value,moduleSuggestionChoices.get(value));
			return new NativeCompletion(value,suggestionLabel(value),choice!=null?choice.tooltip():functionSuggestionTooltips.getOrDefault(value,""));
		}).toList();
	}
	void nativeAcceptCompletion(String value){prepareCodeInput();refreshSuggestions();int index=suggestions.indexOf(value);if(index>=0){selectedSuggestion=index;applySelectedSuggestion();}}
	void nativeSmartSelect(int offset){
		var field=textField();String source=field.value();if(source.isEmpty())return;offset=Math.clamp(offset,0,source.length()-1);
		int start=offset,end=offset+1;char current=source.charAt(offset);int[] quoted=quotedRangeAt(source,offset);
		if(quoted!=null){start=current==source.charAt(quoted[0])?quoted[0]:quoted[0]+1;end=current==source.charAt(quoted[1]-1)?quoted[1]:quoted[1]-1;}
		else if(isEditorIdentifierCharacter(current)){while(start>0&&isEditorIdentifierCharacter(source.charAt(start-1)))start--;while(end<source.length()&&isEditorIdentifierCharacter(source.charAt(end)))end++;}
		else if(Character.isWhitespace(current)){while(start>0&&source.charAt(start-1)!='\n'&&Character.isWhitespace(source.charAt(start-1)))start--;while(end<source.length()&&source.charAt(end)!='\n'&&Character.isWhitespace(source.charAt(end)))end++;}
		else if(isOpeningDelimiter(current)||isClosingDelimiter(current)){int match=matchingDelimiter(source,offset);if(match>=0){start=Math.min(offset,match);end=Math.max(offset,match)+1;}}
		nativeSelect(start,end);
	}
	void nativeInsert(String text) { textField().insertText(text); }
	boolean nativeDirty(String name, boolean json, boolean resource) {
		var doc = openDocuments.get((resource ? "resourcepack:" : json ? "datapack:" : "lua:") + name);
		return doc != null && doc.dirty();
	}
	CompletableFuture<Void> nativeSave() { rememberCurrentDocument(); return currentDocument == null ? CompletableFuture.completedFuture(null) : saveDocumentForClose(currentDocument); }
	String nativeStatus() { return status; }
	LuaPersonalizationSettings nativePersonalization(){return personalization;}
	boolean nativeShortcutTool(String id){return !id.startsWith("NATIVE_")&&shortcutOpenedTools.contains(ToolWindow.valueOf(id));}
	void nativeOpenApi(String symbol){apiDocsOverlay.openAt(symbol);nativeActivatedTool="API_DOCS";}
	void nativeDebugMode(boolean debug) { nativeDebugRun = debug; }
	void nativeRun(boolean debug) { nativeDebugRun = debug; toggleRun(); }
	boolean nativeResizeLocked() { return personalization.resizeDockWhenLocked; }
	String nativeTakeActivatedTool() { String tool = nativeActivatedTool; nativeActivatedTool = null; return tool; }
	LuaIdeSession.Document nativeMetadata(ImGuiIdeDocument document) {
		rememberCurrentDocument();
		var doc = openDocuments.get((document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK ? "resourcepack:" : document.lua() ? "lua:" : "datapack:") + document.path);
		return doc == null ? new LuaIdeSession.Document(document.path, !document.lua(), document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK, document.restoreOffset, 0)
				: new LuaIdeSession.Document(doc.name, doc.json, doc.resource, doc.cursor, doc.scroll, doc.pendingFolds != null ? doc.pendingFolds : doc.functionFolds.snapshot(doc.source));
	}
	void nativeForget(ImGuiIdeDocument document, boolean discard) {
		var key = (document.kind == ImGuiIdeDocument.Kind.RESOURCEPACK ? "resourcepack:" : document.lua() ? "lua:" : "datapack:") + document.path;
		var doc = openDocuments.remove(key);
		if (doc != null) {
			if (doc.preview != null) doc.preview.close(minecraft);
			if (doc.pngCanvas != null) doc.pngCanvas.close();
			if (discard) clearRecoveryDraft(key);
			if (currentDocument == doc) { currentDocument = null; sourceLoaded = false; editor.setValue(""); }
		}
	}
	void nativeDispose() {
		ai.cancel(false); snapshotRecovery();
		recoveryClosed = true;
		extensionWindows.values().forEach(LuaExtensionWindow::dispose); LuaOggPreviewPlayer.stop();
		for (var document : openDocuments.values()) { if (document.preview != null) document.preview.close(minecraft); if (document.pngCanvas != null) document.pngCanvas.close(); }
	}
	void nativeDiscardAll() {
		recoveryClosed = true;
		for (String key : List.copyOf(recoveryTracking.keySet())) clearRecoveryDraft(key);
	}
	void nativeCommand(String command) {
		if (command.startsWith("font:")) { applyScale(ScaleTarget.FONT, Integer.parseInt(command.substring(5))); return; }
		if (command.startsWith("theme:")) { var selected = LuaSyntaxHighlighter.Theme.valueOf(command.substring(6)); setTheme(selected, selected.name()); return; }
		switch (command) {
			case "format" -> formatCurrentCode(); case "reload_resources" -> reloadClientResourcePacks(); case "reload_datapacks" -> reloadServerDatapacks();
			case "settings" -> nativeOwner.openServerSettings();
			case "expand_all" -> applyCodeFolding(LuaFunctionFolding.Action.EXPAND_ALL);
			case "fold_all" -> applyCodeFolding(LuaFunctionFolding.Action.COLLAPSE_ALL);
			case "fold_functions" -> applyCodeFolding(LuaFunctionFolding.Action.COLLAPSE_FUNCTIONS);
		}
	}

	private static final class OpenDocument {
		String name;
		final boolean json;
		final boolean resource;
		LuaBinaryPreview preview;
		LuaResourcePngCanvas pngCanvas;
		String source = "";
		String savedSource = "";
		String lastSnapshot = "";
		boolean loaded;
		boolean loading;
		long readRevision;
		long mcpRevision;
		String mcpSource = "";
		List<LuaAiAgent.Mark> mcpMarks = List.of();
		int cursor;
		double scroll;
		final Deque<String> undo = new ArrayDeque<>();
		final Deque<String> redo = new ArrayDeque<>();
		final LuaFunctionFolding.State functionFolds = new LuaFunctionFolding.State();
		LuaFunctionFolding.Snapshot pendingFolds;

		OpenDocument(String name, boolean json, boolean resource) {
			this.name = name;
			this.json = json;
			this.resource = resource;
		}

		String key() { return (resource ? "resourcepack:" : json ? "datapack:" : "lua:") + name; }
		boolean binary() { return json && (name.endsWith(".png") || name.endsWith(".ogg") || name.endsWith(".nbt")); }
		boolean dirty() { return pngCanvas != null && pngCanvas.document().dirty()
				|| loaded && !binary() && !source.equals(savedSource); }
		String displayName() { return json ? name : name + ".lua"; }
		String tabLabel() {
			if (!json) return displayName();
			int slash = name.lastIndexOf('/');
			return (slash < 0 ? name : name.substring(slash + 1)) + " · "
					+ (resource ? "resourcepacks/" : "datapack/") + name.split("/", 2)[0];
		}
	}

}
