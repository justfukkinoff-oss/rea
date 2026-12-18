package tools.rea.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private enum class Screen {
        LOADING,
        CHAT,
        SETUP,
    }

    private lateinit var root: View
    private lateinit var chatRoot: View
    private lateinit var setupRoot: View
    private lateinit var loadingOverlay: View
    private lateinit var loadingSpinner: ProgressBar
    private lateinit var loadingTitle: TextView
    private lateinit var loadingDetail: TextView
    private lateinit var loadingRetryButton: MaterialButton

    private lateinit var newChatButton: AppCompatImageButton
    private lateinit var settingsButton: AppCompatImageButton
    private lateinit var engineDot: View
    private lateinit var engineStatus: TextView
    private lateinit var retryEngineButton: MaterialButton
    private lateinit var messagesRecycler: RecyclerView
    private lateinit var emptyState: View
    private lateinit var chipAddFile: Chip
    private lateinit var chipWhatCan: Chip
    private lateinit var chipInspectApk: Chip
    private lateinit var workspaceStrip: View
    private lateinit var workspaceFiles: LinearLayout
    private lateinit var attachButton: AppCompatImageButton
    private lateinit var inputEdit: EditText
    private lateinit var sendButton: AppCompatImageButton

    private lateinit var setupBackButton: AppCompatImageButton
    private lateinit var setupTitle: TextView
    private lateinit var setupSubtitle: TextView
    private lateinit var providerChips: ChipGroup
    private lateinit var baseUrlLayout: TextInputLayout
    private lateinit var baseUrlEdit: TextInputEditText
    private lateinit var modelLayout: TextInputLayout
    private lateinit var modelEdit: TextInputEditText
    private lateinit var apiKeyLayout: TextInputLayout
    private lateinit var apiKeyEdit: TextInputEditText
    private lateinit var setupError: TextView
    private lateinit var saveSettingsButton: MaterialButton
    private lateinit var licensesButton: MaterialButton

    private lateinit var settings: SettingsStore
    private lateinit var workspace: WorkspaceStore
    private lateinit var runtimeInstaller: RuntimeInstaller
    private var engine: ReaEngine? = null
    private lateinit var adapter: ChatAdapter

    private val messages = mutableListOf<ChatMessage>()
    private var nextMessageId = 1L
    private var activeAssistantId: Long? = null
    private var activeAssistantBuilder: StringBuilder? = null
    private var flushScheduled = false
    private var discardTurn = false
    private var busy = false
    private var cancelRequested = false
    private var engineReady = false
    private var engineStarting = false
    private var engineFailed = false
    private var engineVersion: String? = null
    private var currentScreen = Screen.LOADING
    private var setupReturnToChat = false
    private var suppressProviderEvents = false
    private var currentProviderId = "openrouter"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val copyExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "rea-file-copy").apply { isDaemon = true }
    }
    private val flushRunnable = Runnable {
        flushScheduled = false
        flushAssistantNow()
    }

    private val openFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handlePickedUris(uris)
    }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (currentScreen == Screen.SETUP && setupReturnToChat) {
                hideKeyboard()
                showChatScreen()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        settings = SettingsStore(this)
        workspace = WorkspaceStore(this, File(filesDir, "workspace"))
        try {
            workspace.ensure()
        } catch (_: Exception) {
        }
        runtimeInstaller = RuntimeInstaller(this)

        bindViews()
        setupInsets()
        setupChat()
        setupSetup()
        onBackPressedDispatcher.addCallback(this, backCallback)

        val width = resources.displayMetrics.widthPixels
        adapter = ChatAdapter((width * 0.84f).toInt())
        messagesRecycler.layoutManager = LinearLayoutManager(this)
        messagesRecycler.adapter = adapter
        messagesRecycler.itemAnimator = null

        updateEmptyState()
        updateComposer()
        updateEngineStatus()

        if (settings.hasConfig) {
            bootstrapEngine()
        } else {
            showSetupScreen(fromChat = false)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        copyExecutor.shutdownNow()
        engine?.stop()
        engine = null
        super.onDestroy()
    }

    private fun bindViews() {
        root = findViewById(R.id.root)
        chatRoot = findViewById(R.id.chatRoot)
        setupRoot = findViewById(R.id.setupRoot)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        loadingSpinner = findViewById(R.id.loadingSpinner)
        loadingTitle = findViewById(R.id.loadingTitle)
        loadingDetail = findViewById(R.id.loadingDetail)
        loadingRetryButton = findViewById(R.id.loadingRetryButton)

        newChatButton = findViewById(R.id.newChatButton)
        settingsButton = findViewById(R.id.settingsButton)
        engineDot = findViewById(R.id.engineDot)
        engineStatus = findViewById(R.id.engineStatus)
        retryEngineButton = findViewById(R.id.retryEngineButton)
        messagesRecycler = findViewById(R.id.messagesRecycler)
        emptyState = findViewById(R.id.emptyState)
        chipAddFile = findViewById(R.id.chipAddFile)
        chipWhatCan = findViewById(R.id.chipWhatCan)
        chipInspectApk = findViewById(R.id.chipInspectApk)
        workspaceStrip = findViewById(R.id.workspaceStrip)
        workspaceFiles = findViewById(R.id.workspaceFiles)
        attachButton = findViewById(R.id.attachButton)
        inputEdit = findViewById(R.id.inputEdit)
        sendButton = findViewById(R.id.sendButton)

        setupBackButton = findViewById(R.id.setupBackButton)
        setupTitle = findViewById(R.id.setupTitle)
        setupSubtitle = findViewById(R.id.setupSubtitle)
        providerChips = findViewById(R.id.providerChips)
        baseUrlLayout = findViewById(R.id.baseUrlLayout)
        baseUrlEdit = findViewById(R.id.baseUrlEdit)
        modelLayout = findViewById(R.id.modelLayout)
        modelEdit = findViewById(R.id.modelEdit)
        apiKeyLayout = findViewById(R.id.apiKeyLayout)
        apiKeyEdit = findViewById(R.id.apiKeyEdit)
        setupError = findViewById(R.id.setupError)
        saveSettingsButton = findViewById(R.id.saveSettingsButton)
        licensesButton = findViewById(R.id.licensesButton)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun setupChat() {
        attachButton.setOnClickListener { openFilePicker() }
        sendButton.setOnClickListener {
            if (busy) cancelTurn() else sendInput()
        }
        newChatButton.setOnClickListener { confirmNewChat() }
        settingsButton.setOnClickListener {
            if (busy) {
                Toast.makeText(this, R.string.wait_for_answer, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showSetupScreen(fromChat = true)
        }
        retryEngineButton.setOnClickListener { retryEngine() }
        loadingRetryButton.setOnClickListener { retryEngine() }
        chipAddFile.setOnClickListener { openFilePicker() }
        chipWhatCan.setOnClickListener { sendPrompt(getString(R.string.prompt_what_can)) }
        chipInspectApk.setOnClickListener { onInspectApkClicked() }
    }

    private fun setupSetup() {
        providerChips.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressProviderEvents) return@setOnCheckedStateChangeListener
            val chipId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            selectProvider(providerIdForChip(chipId))
        }
        saveSettingsButton.setOnClickListener { saveSettingsAndStart() }
        licensesButton.setOnClickListener { showLicenses() }
        setupBackButton.setOnClickListener {
            hideKeyboard()
            if (settings.hasConfig) showChatScreen()
        }
    }

    private fun chipIdFor(providerId: String): Int = when (providerId) {
        "openrouter" -> R.id.chipOpenRouter
        "openai" -> R.id.chipOpenAI
        "deepseek" -> R.id.chipDeepSeek
        "groq" -> R.id.chipGroq
        "xai" -> R.id.chipXai
        "ollama" -> R.id.chipOllama
        else -> R.id.chipCustom
    }

    private fun providerIdForChip(chipId: Int): String = when (chipId) {
        R.id.chipOpenRouter -> "openrouter"
        R.id.chipOpenAI -> "openai"
        R.id.chipDeepSeek -> "deepseek"
        R.id.chipGroq -> "groq"
        R.id.chipXai -> "xai"
        R.id.chipOllama -> "ollama"
        else -> "custom"
    }

    private fun showSetupScreen(fromChat: Boolean) {
        setupReturnToChat = fromChat
        currentScreen = Screen.SETUP
        loadingOverlay.visibility = View.GONE
        chatRoot.visibility = View.GONE
        setupRoot.visibility = View.VISIBLE

        val preset = Providers.byId(settings.providerId.ifBlank { "openrouter" })
        currentProviderId = preset.id
        suppressProviderEvents = true
        providerChips.check(chipIdFor(preset.id))
        suppressProviderEvents = false

        if (settings.hasConfig) {
            baseUrlEdit.setText(settings.baseUrl)
            modelEdit.setText(settings.model)
            apiKeyEdit.setText(settings.apiKey)
        } else {
            baseUrlEdit.setText(preset.baseUrl)
            modelEdit.setText(preset.defaultModel)
            apiKeyEdit.setText("")
        }
        baseUrlLayout.error = null
        modelLayout.error = null
        setupError.visibility = View.GONE
        baseUrlLayout.helperText = getString(
            if (preset.id == "ollama") R.string.base_url_helper_ollama else R.string.base_url_helper,
        )
        setupBackButton.visibility = if (fromChat && settings.hasConfig) View.VISIBLE else View.GONE
        setupTitle.setText(if (fromChat) R.string.settings_title else R.string.setup_title)
        setupSubtitle.setText(if (fromChat) R.string.app_tagline else R.string.setup_subtitle)
    }

    private fun selectProvider(providerId: String) {
        currentProviderId = providerId
        val preset = Providers.byId(providerId)
        if (providerId != "custom") {
            baseUrlEdit.setText(preset.baseUrl)
            modelEdit.setText(preset.defaultModel)
        }
        baseUrlLayout.error = null
        modelLayout.error = null
        setupError.visibility = View.GONE
        baseUrlLayout.helperText = getString(
            if (providerId == "ollama") R.string.base_url_helper_ollama else R.string.base_url_helper,
        )
        if (providerId == "custom") baseUrlEdit.requestFocus()
    }

    private fun showChatScreen() {
        currentScreen = Screen.CHAT
        setupRoot.visibility = View.GONE
        chatRoot.visibility = View.VISIBLE
        loadingOverlay.visibility = View.GONE
        refreshWorkspace()
        updateEmptyState()
        updateComposer()
        updateEngineStatus()
    }

    private fun saveSettingsAndStart() {
        val url = baseUrlEdit.text?.toString()?.trim().orEmpty()
        val model = modelEdit.text?.toString()?.trim().orEmpty()
        val key = apiKeyEdit.text?.toString()?.trim().orEmpty()

        var errorRes: Int? = null
        if (!isValidBaseUrl(url)) {
            baseUrlLayout.error = getString(R.string.setup_error_url)
            errorRes = R.string.setup_error_url
        } else {
            baseUrlLayout.error = null
        }
        if (model.isEmpty()) {
            modelLayout.error = getString(R.string.setup_error_model)
            if (errorRes == null) errorRes = R.string.setup_error_model
        } else {
            modelLayout.error = null
        }
        if (errorRes != null) {
            setupError.setText(errorRes)
            setupError.visibility = View.VISIBLE
            return
        }
        setupError.visibility = View.GONE
        settings.save(url, model, key, currentProviderId.ifBlank { "custom" })
        hideKeyboard()

        val active = engine
        if (active != null && active.isReady) {
            sendConfigure()
            showChatScreen()
            return
        }
        bootstrapEngine()
    }

    private fun isValidBaseUrl(url: String): Boolean {
        if (url.any { it.isWhitespace() }) return false
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    private fun sendConfigure() {
        val command = JSONObject()
            .put("type", "configure")
            .put("baseUrl", settings.baseUrl)
            .put("model", settings.model)
            .put("apiKey", settings.apiKey)
        engine?.send(command)
    }

    private fun bootstrapEngine() {
        if (engineStarting) return
        if (!settings.hasConfig) {
            showSetupScreen(fromChat = false)
            return
        }
        val existing = engine
        if (existing != null && existing.isReady) {
            sendConfigure()
            showChatScreen()
            return
        }
        engineStarting = true
        engineFailed = false
        val installed = runtimeInstaller.isInstalled()
        showLoading(
            title = getString(if (installed) R.string.starting_engine else R.string.unpacking_title),
            detail = getString(if (installed) R.string.starting_detail else R.string.first_launch_detail),
        )

        val installerThread = Thread({
            try {
                runtimeInstaller.install { count ->
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        if (loadingOverlay.visibility == View.VISIBLE && loadingSpinner.visibility == View.VISIBLE) {
                            loadingDetail.text = getString(R.string.unpacking_files, count)
                        }
                    }
                }
            } catch (error: Throwable) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    engineStarting = false
                    engineFailed = true
                    val reason = error.message?.trim().orEmpty()
                    if (reason.isEmpty()) {
                        showLoadingError(getString(R.string.engine_error_body))
                    } else {
                        showLoadingError(getString(R.string.could_not_unpack, reason))
                    }
                }
                return@Thread
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (!settings.hasConfig) {
                    engineStarting = false
                    showSetupScreen(fromChat = false)
                    return@post
                }
                startEngineProcess()
            }
        }, "rea-runtime-install")
        installerThread.isDaemon = true
        installerThread.start()
    }

    private fun startEngineProcess() {
        engine?.stop()
        engine = null
        val nativeDir = File(applicationInfo.nativeLibraryDir)
        val prootBinary = File(nativeDir, "libproot.so")
        val prootLoader = File(nativeDir, "libproot-loader.so")
        val resolvConf = File(filesDir, "resolv.conf")
        writeResolvConf(resolvConf)
        showLoading(getString(R.string.starting_engine), getString(R.string.starting_detail))
        val newEngine = ReaEngine(
            prootBinary = prootBinary,
            prootLoader = prootLoader,
            rootfsDir = File(runtimeInstaller.runtimeDir, "rootfs"),
            runtimeDir = runtimeInstaller.runtimeDir,
            workspaceDir = workspace.directory,
            cacheDir = cacheDir,
            filesDir = filesDir,
            resolvConf = resolvConf,
            listener = object : ReaEngine.Listener {
                override fun onEvent(event: JSONObject) {
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) handleEngineEvent(event)
                    }
                }

                override fun onState(state: ReaEngine.State, message: String?) {
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) handleEngineState(state, message)
                    }
                }
            },
        )
        engine = newEngine
        newEngine.start()
    }

    private fun writeResolvConf(target: File) {
        val servers = mutableListOf<String>()
        try {
            val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = connectivity?.activeNetwork
            val properties = if (active != null) connectivity.getLinkProperties(active) else null
            properties?.dnsServers?.forEach { address ->
                val host = address.hostAddress?.trim().orEmpty()
                if (host.isNotEmpty()) servers.add(host)
            }
        } catch (_: Exception) {
        }
        if (servers.isEmpty()) {
            servers.add("8.8.8.8")
            servers.add("1.1.1.1")
        }
        val content = servers.distinct().take(4).joinToString("\n") { "nameserver $it" } + "\n"
        try {
            target.parentFile?.mkdirs()
            target.writeText(content)
        } catch (_: Exception) {
        }
    }

    private fun retryEngine() {
        if (engineStarting) return
        val current = engine
        if (current != null) {
            current.stop()
            engine = null
        }
        engineReady = false
        engineFailed = false
        engineStarting = false
        cancelRequested = false
        busy = false
        discardTurn = false
        val hadConfig = settings.hasConfig
        if (hadConfig) {
            bootstrapEngine()
        } else {
            hideLoading()
            showSetupScreen(fromChat = false)
        }
    }

    private fun showLoading(title: String, detail: String) {
        loadingOverlay.visibility = View.VISIBLE
        loadingSpinner.visibility = View.VISIBLE
        loadingTitle.text = title
        loadingDetail.text = detail
        loadingRetryButton.visibility = View.GONE
    }

    private fun hideLoading() {
        loadingOverlay.visibility = View.GONE
    }

    private fun showLoadingError(message: String) {
        loadingOverlay.visibility = View.VISIBLE
        loadingSpinner.visibility = View.GONE
        loadingTitle.setText(R.string.engine_error_title)
        val safe = message.trim().take(900)
        loadingDetail.text = if (safe.isEmpty()) {
            getString(R.string.engine_error_body)
        } else {
            safe + "\n\n" + getString(R.string.engine_error_body)
        }
        loadingRetryButton.visibility = View.VISIBLE
    }

    private fun handleEngineState(state: ReaEngine.State, message: String?) {
        when (state) {
            ReaEngine.State.READY -> {
                engineReady = true
                engineStarting = false
                engineFailed = false
                cancelRequested = false
                if (!settings.hasConfig) {
                    engineReady = false
                    showSetupScreen(fromChat = false)
                    return
                }
                sendConfigure()
                hideLoading()
                showChatScreen()
            }
            ReaEngine.State.FAILED -> handleEngineFailure(message ?: getString(R.string.engine_stopped))
            else -> {
            }
        }
    }

    private fun handleEngineFailure(message: String) {
        if (engineFailed) return
        engineFailed = true
        engineStarting = false
        engineReady = false
        cancelRequested = false
        discardTurn = false
        busy = false
        mainHandler.removeCallbacks(flushRunnable)
        flushScheduled = false
        activeAssistantId = null
        activeAssistantBuilder = null
        stopRunningTools()
        updateComposer()
        updateEngineStatus()
        val text = message.trim().ifEmpty { getString(R.string.engine_stopped) }
        if (loadingOverlay.visibility == View.VISIBLE || currentScreen != Screen.CHAT) {
            showLoadingError(text)
        } else {
            addErrorMessage(text)
        }
    }

    private fun updateEngineStatus() {
        val dotColor: Int
        val label: String
        var showRetry = false
        when {
            busy -> {
                dotColor = ContextCompat.getColor(this, R.color.rea_amber)
                label = getString(if (cancelRequested) R.string.stopping else R.string.engine_working)
            }
            engineReady -> {
                dotColor = ContextCompat.getColor(this, R.color.rea_success)
                val version = engineVersion
                label = if (!version.isNullOrBlank() && version != "unknown") {
                    getString(R.string.engine_ready, version)
                } else {
                    getString(R.string.engine_ready_plain)
                }
            }
            else -> {
                dotColor = ContextCompat.getColor(this, R.color.rea_error_strong)
                label = getString(R.string.engine_offline)
                showRetry = engineFailed && currentScreen == Screen.CHAT
            }
        }
        engineDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        engineStatus.text = label
        engineStatus.setTextColor(
            ContextCompat.getColor(this, if (!engineReady && !busy) R.color.rea_error else R.color.rea_text_muted),
        )
        retryEngineButton.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private fun updateComposer() {
        val showStop = busy
        sendButton.setImageResource(if (showStop) R.drawable.ic_stop else R.drawable.ic_send)
        sendButton.contentDescription = getString(if (showStop) R.string.stop else R.string.send)
        val color = ContextCompat.getColor(this, if (showStop) R.color.rea_amber else R.color.rea_accent)
        sendButton.backgroundTintList = ColorStateList.valueOf(color)
        sendButton.isEnabled = showStop || engineReady
        sendButton.alpha = if (sendButton.isEnabled) 1f else 0.4f
    }

    private fun handleEngineEvent(event: JSONObject) {
        when (event.optString("type")) {
            "ready" -> {
                val version = event.optString("reaVersion").trim()
                if (version.isNotEmpty() && version != "unknown") engineVersion = version
            }
            "assistant_start" -> {
                if (!discardTurn) resetActiveAssistant()
            }
            "assistant_delta" -> {
                if (!discardTurn) appendAssistantDelta(event.optString("text"))
            }
            "tool_start" -> {
                if (!discardTurn) {
                    resetActiveAssistant()
                    val args = event.optJSONObject("arguments") ?: JSONObject()
                    addToolStart(
                        callId = event.optString("callId"),
                        name = event.optString("name").ifBlank { "tool" },
                        detail = summarizeArguments(args),
                    )
                }
            }
            "tool_end" -> {
                if (!discardTurn) {
                    finishTool(
                        callId = event.optString("callId"),
                        name = event.optString("name").ifBlank { "tool" },
                        ok = event.optBoolean("ok", false),
                        detail = event.optString("detail"),
                    )
                }
            }
            "error" -> {
                if (!discardTurn) {
                    resetActiveAssistant()
                    val text = event.optString("message").trim().ifEmpty { "Something went wrong. Try again." }
                    addErrorMessage(text)
                }
            }
            "done" -> handleDone(event.optString("reason"))
            else -> {
            }
        }
    }

    private fun appendAssistantDelta(delta: String) {
        if (delta.isEmpty()) return
        if (activeAssistantId == null) {
            val id = nextMessageId++
            messages.add(ChatMessage(id = id, role = MessageRole.ASSISTANT, text = ""))
            activeAssistantId = id
            activeAssistantBuilder = StringBuilder()
        }
        activeAssistantBuilder?.append(delta)
        if (!busy) {
            busy = true
            updateComposer()
            updateEngineStatus()
        }
        if (!flushScheduled) {
            flushScheduled = true
            mainHandler.postDelayed(flushRunnable, 33L)
        }
    }

    private fun flushPendingNow() {
        mainHandler.removeCallbacks(flushRunnable)
        flushScheduled = false
        flushAssistantNow()
    }

    private fun flushAssistantNow() {
        val id = activeAssistantId ?: return
        val builder = activeAssistantBuilder ?: return
        val index = messages.indexOfFirst { it.id == id }
        if (index < 0) return
        val text = builder.toString()
        if (messages[index].text == text) return
        val follow = !messagesRecycler.canScrollVertically(1)
        messages[index] = messages[index].copy(text = text)
        adapter.submitList(messages.toList())
        if (follow) {
            messagesRecycler.post {
                if (messages.isNotEmpty()) messagesRecycler.scrollToPosition(messages.size - 1)
            }
        }
    }

    private fun resetActiveAssistant() {
        flushPendingNow()
        activeAssistantId = null
        activeAssistantBuilder = null
    }

    private fun summarizeArguments(args: JSONObject): String {
        if (args.length() == 0) return "Preparing request"
        val parts = mutableListOf<String>()
        val keys = args.keys()
        while (keys.hasNext() && parts.size < 3) {
            val key = keys.next()
            val raw: Any? = args.opt(key)
            val value = when (raw) {
                null, JSONObject.NULL -> "null"
                is String -> raw.replace(Regex("\\s+"), " ").take(60)
                is JSONObject, is JSONArray -> raw.toString().take(60)
                else -> raw.toString().take(60)
            }
            parts.add("$key=$value")
        }
        return parts.joinToString(", ").take(160)
    }

    private fun addToolStart(callId: String, name: String, detail: String) {
        val id = nextMessageId++
        messages.add(
            ChatMessage(
                id = id,
                role = MessageRole.TOOL,
                tool = ToolInfo(
                    callId = callId,
                    name = name,
                    state = "Running",
                    detail = detail,
                    isError = false,
                    isRunning = true,
                ),
            ),
        )
        if (!busy) {
            busy = true
            updateComposer()
            updateEngineStatus()
        }
        publish()
    }

    private fun finishTool(callId: String, name: String, ok: Boolean, detail: String) {
        val cleanDetail = detail.replace(Regex("\\s+"), " ").trim().take(240)
            .ifEmpty { if (ok) "Finished without errors" else "The tool reported a failure" }
        val state = if (ok) "Done" else "Failed"
        var index = -1
        for (i in messages.indices.reversed()) {
            val tool = messages[i].tool ?: continue
            if (tool.isRunning && (callId.isNotEmpty() && tool.callId == callId || callId.isEmpty() && tool.name == name)) {
                index = i
                break
            }
        }
        if (index < 0) {
            for (i in messages.indices.reversed()) {
                val tool = messages[i].tool ?: continue
                if (tool.isRunning && tool.name == name) {
                    index = i
                    break
                }
            }
        }
        if (index >= 0) {
            val current = messages[index].tool ?: return
            messages[index] = messages[index].copy(
                tool = current.copy(state = state, detail = cleanDetail, isError = !ok, isRunning = false),
            )
        } else {
            messages.add(
                ChatMessage(
                    id = nextMessageId++,
                    role = MessageRole.TOOL,
                    tool = ToolInfo(
                        callId = callId,
                        name = name,
                        state = state,
                        detail = cleanDetail,
                        isError = !ok,
                        isRunning = false,
                    ),
                ),
            )
        }
        publish()
    }

    private fun stopRunningTools() {
        var changed = false
        for (i in messages.indices) {
            val tool = messages[i].tool ?: continue
            if (tool.isRunning) {
                messages[i] = messages[i].copy(
                    tool = tool.copy(
                        state = "Stopped",
                        detail = "Stopped before this step finished.",
                        isError = true,
                        isRunning = false,
                    ),
                )
                changed = true
            }
        }
        if (changed) publish()
    }

    private fun handleDone(reason: String) {
        flushPendingNow()
        val wasDiscard = discardTurn
        activeAssistantId = null
        activeAssistantBuilder = null
        cancelRequested = false
        if (wasDiscard) {
            discardTurn = false
            busy = false
            engine?.send(JSONObject().put("type", "reset"))
        } else {
            stopRunningTools()
            busy = false
        }
        updateComposer()
        updateEngineStatus()
        if (!wasDiscard) publish()
    }

    private fun addErrorMessage(text: String) {
        val clean = text.trim().ifEmpty { "Something went wrong. Try again." }
        messages.add(ChatMessage(id = nextMessageId++, role = MessageRole.ERROR, text = clean))
        publish(forceScroll = true)
    }

    private fun publish(forceScroll: Boolean = false) {
        val follow = forceScroll || !messagesRecycler.canScrollVertically(1)
        adapter.submitList(messages.toList())
        updateEmptyState()
        if (follow && messages.isNotEmpty()) {
            messagesRecycler.post {
                if (messages.isNotEmpty()) messagesRecycler.scrollToPosition(messages.size - 1)
            }
        }
    }

    private fun updateEmptyState() {
        emptyState.visibility = if (messages.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun sendPrompt(text: String) {
        if (busy) return
        inputEdit.setText(text)
        inputEdit.setSelection(inputEdit.text.length)
        sendInput()
    }

    private fun onInspectApkClicked() {
        if (busy) return
        val files = try {
            workspace.list()
        } catch (_: Exception) {
            emptyList()
        }
        if (files.isEmpty()) {
            Toast.makeText(this, R.string.prompt_inspect_workspace_empty, Toast.LENGTH_SHORT).show()
            openFilePicker()
        } else {
            sendPrompt(getString(R.string.prompt_inspect_workspace))
        }
    }

    private fun sendInput() {
        if (busy) return
        if (!engineReady) {
            addErrorMessage(getString(R.string.engine_offline))
            return
        }
        val text = inputEdit.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        val active = engine ?: return
        val sent = active.send(JSONObject().put("type", "chat").put("text", text))
        if (!sent) {
            addErrorMessage(getString(R.string.engine_offline))
            return
        }
        inputEdit.setText("")
        mainHandler.removeCallbacks(flushRunnable)
        flushScheduled = false
        activeAssistantId = null
        activeAssistantBuilder = null
        cancelRequested = false
        messages.add(ChatMessage(id = nextMessageId++, role = MessageRole.USER, text = text))
        busy = true
        publish(forceScroll = true)
        updateComposer()
        updateEngineStatus()
    }

    private fun cancelTurn() {
        if (!busy) return
        cancelRequested = true
        engine?.send(JSONObject().put("type", "cancel"))
        updateEngineStatus()
    }

    private fun confirmNewChat() {
        if (messages.isEmpty() && !busy) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.new_chat_confirm_title)
            .setMessage(R.string.new_chat_confirm_body)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.start_new_chat) { _, _ -> startNewChat() }
            .show()
    }

    private fun startNewChat() {
        resetActiveAssistant()
        messages.clear()
        activeAssistantId = null
        activeAssistantBuilder = null
        cancelRequested = false
        if (busy) {
            discardTurn = true
            cancelRequested = true
            engine?.send(JSONObject().put("type", "cancel"))
        } else {
            engine?.send(JSONObject().put("type", "reset"))
        }
        publish(forceScroll = true)
        updateComposer()
        updateEngineStatus()
    }

    private fun openFilePicker() {
        try {
            openFiles.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_file_manager, Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.no_file_manager, Toast.LENGTH_LONG).show()
        }
    }

    private fun handlePickedUris(uris: List<Uri>?) {
        if (uris.isNullOrEmpty()) return
        copyExecutor.execute {
            val addedNames = mutableListOf<String>()
            var lastError: String? = null
            for (uri in uris) {
                try {
                    val file = workspace.copyFromUri(uri)
                    addedNames.add(file.name)
                } catch (error: Exception) {
                    lastError = error.message ?: "Unknown error"
                }
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                refreshWorkspace()
                if (lastError != null) {
                    Toast.makeText(this, getString(R.string.copy_failed, lastError), Toast.LENGTH_LONG).show()
                } else if (addedNames.size == 1) {
                    Toast.makeText(this, getString(R.string.file_added, addedNames.first()), Toast.LENGTH_SHORT).show()
                } else if (addedNames.size > 1) {
                    Toast.makeText(this, getString(R.string.files_added, addedNames.size), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun refreshWorkspace() {
        val files = try {
            workspace.list()
        } catch (_: Exception) {
            emptyList()
        }
        workspaceStrip.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
        while (workspaceFiles.childCount > 1) {
            workspaceFiles.removeViewAt(workspaceFiles.childCount - 1)
        }
        val maxChipWidth = (resources.displayMetrics.widthPixels * 0.74f).toInt()
        for (file in files) {
            val chip = layoutInflater.inflate(R.layout.item_workspace_chip, workspaceFiles, false) as Chip
            chip.text = file.name
            chip.maxLines = 1
            chip.ellipsize = TextUtils.TruncateAt.MIDDLE
            chip.maxWidth = maxChipWidth
            chip.setOnClickListener {
                inputEdit.setText(getString(R.string.ask_about_file_prompt, file.name))
                inputEdit.setSelection(inputEdit.text.length)
                inputEdit.requestFocus()
                inputEdit.post {
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(inputEdit, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            chip.setOnCloseIconClickListener { confirmRemoveFile(file.name) }
            workspaceFiles.addView(chip)
        }
        val addChip = layoutInflater.inflate(R.layout.item_workspace_chip, workspaceFiles, false) as Chip
        addChip.text = getString(R.string.add_file_chip)
        addChip.chipIcon = null
        addChip.isCloseIconVisible = false
        addChip.setOnClickListener { openFilePicker() }
        workspaceFiles.addView(addChip)
    }

    private fun confirmRemoveFile(name: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.remove_file_title)
            .setMessage(getString(R.string.remove_file_body, name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ ->
                copyExecutor.execute {
                    workspace.remove(name)
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) refreshWorkspace()
                    }
                }
            }
            .show()
    }

    private fun showLicenses() {
        val loader = Thread({
            val body = try {
                assets.open("licenses.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (_: Throwable) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                showLicensesDialog(body ?: getString(R.string.licenses_load_failed))
            }
        }, "rea-licenses")
        loader.isDaemon = true
        loader.start()
    }

    private fun showLicensesDialog(body: String) {
        val content = TextView(this).apply {
            setText(body)
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.rea_text))
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setLineSpacing(0f, 1.15f)
        }
        val scroll = ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }
        val height = (resources.displayMetrics.heightPixels * 0.62f).toInt()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.licenses_title)
            .setView(scroll)
            .setPositiveButton(R.string.close, null)
            .show()
            .window
            ?.setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), height)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(root.windowToken, 0)
        inputEdit.clearFocus()
    }
}
