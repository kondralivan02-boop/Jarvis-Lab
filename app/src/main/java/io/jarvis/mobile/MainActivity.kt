package io.jarvis.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.ActionEngine
import io.jarvis.mobile.agent.AgentOrchestrator
import io.jarvis.mobile.agent.runtime.AgentRuntime
import io.jarvis.mobile.agent.runtime.CompletionVerifier
import io.jarvis.mobile.agent.AgentExecutionGate
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.ConfirmationTicketGate
import io.jarvis.mobile.diagnostics.RuntimeDiagnostics
import io.jarvis.mobile.diagnostics.VoiceDiagnosticSession
import io.jarvis.mobile.files.AttachmentReader
import io.jarvis.mobile.openai.OpenAiAuthManager
import io.jarvis.mobile.openai.OpenAiClient
import io.jarvis.mobile.openai.OpenAiSession
import io.jarvis.mobile.openai.ModelPreference
import io.jarvis.mobile.security.OwnerGate
import io.jarvis.mobile.storage.ConversationStore
import io.jarvis.mobile.storage.ConversationUpdateGate
import io.jarvis.mobile.voice.VoiceController
import io.jarvis.mobile.voice.VoiceForegroundService
import io.jarvis.mobile.voice.LabHandsFreeStartPolicy
import io.jarvis.mobile.voice.LabMicrophonePrivacyGate
import io.jarvis.mobile.accessibility.AccessibilityConnectionPolicy
import io.jarvis.mobile.accessibility.JarvisAccessibilityStatus
import io.jarvis.mobile.voice.VoiceStartupTrace
import io.jarvis.mobile.voice.VoiceWakeNameStore
import io.jarvis.mobile.voice.VoiceStopPhrases
import io.jarvis.mobile.vision.ScreenCaptureService

class MainActivity : Activity() {
    private lateinit var orb: io.jarvis.mobile.ui.VoiceOrbView
    private var labTraceView: TextView? = null
    private var labTraceUpdatedAt = 0L
    private var labTraceRendered = ""
    private lateinit var commandStatus: TextView
    private var microphoneButton: Button? = null
    private var closeSettings: (() -> Unit)? = null
    private var settingsOpen = false
    private var settingsBackCallback: android.window.OnBackInvokedCallback? = null
    private val presentationHandler = android.os.Handler(Looper.getMainLooper())
    private var renderedState: io.jarvis.mobile.ui.RuntimePresentation.State? = null
    private val renderPresentation = object : Runnable {
        override fun run() {
            val state = io.jarvis.mobile.ui.RuntimePresentation.snapshot()
            if (state != renderedState) {
                renderedState = state
                orb.speaking = state.ttsSpeaking
                orb.contentDescription = if (state.ttsSpeaking) "Жарвис говорит" else "Жарвис"
                microphoneButton?.backgroundTintList = android.content.res.ColorStateList.valueOf(
                    if (state.userSpeaking) Color.rgb(85, 157, 151) else Color.rgb(35, 42, 49))
                voiceStatus?.text = if (microphoneMuted()) {
                    when {
                        state.ttsSpeaking -> "Говорю · микрофон выключен"
                        state.phase == io.jarvis.mobile.ui.RuntimePresentation.Phase.THINKING ||
                            state.phase == io.jarvis.mobile.ui.RuntimePresentation.Phase.EXECUTING ->
                            "Выполняю команду · микрофон выключен"
                        else -> "Микрофон выключен · Jarvis работает"
                    }
                } else if (state.ttsSpeaking) "Говорю" else when (state.phase) {
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.IDLE -> "Готов слушать"
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.LISTENING -> if (state.userSpeaking) "Слышу речь" else "Слушаю"
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.RECOGNIZING -> "Распознаю"
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.THINKING -> "Думаю"
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.EXECUTING -> "Выполняю"
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.COMPLETED -> if (state.confirmed) "Результат подтверждён" else "Ответ получен"
                    io.jarvis.mobile.ui.RuntimePresentation.Phase.ERROR -> "Ошибка / блокировка"
                }
                commandStatus.text = listOf(state.command.takeIf { it.isNotBlank() }?.let { "Команда: $it" },
                    state.action.takeIf { it.isNotBlank() }?.let { "Действие: $it" },
                    state.result.takeIf { it.isNotBlank() }).filterNotNull().joinToString("\n")
                commandStatus.visibility = if (commandStatus.text.isBlank()) View.GONE else View.VISIBLE
            }
            val traceView = labTraceView
            val now = android.os.SystemClock.elapsedRealtime()
            if (traceView?.visibility == View.VISIBLE && now - labTraceUpdatedAt >= 1000L) {
                labTraceUpdatedAt = now
                val trace = io.jarvis.mobile.diagnostics.VoiceTaskTrace.detailedDiagnostic()
                    .lines().takeLast(5).joinToString("\n")
                if (trace != labTraceRendered) {
                    labTraceRendered = trace
                    traceView.text = trace
                }
            }
            presentationHandler.postDelayed(this, 200L)
        }
    }

    private lateinit var conversationScroll: ScrollView
    private lateinit var messageContainer: LinearLayout
    private lateinit var input: EditText
    private lateinit var auth: OpenAiAuthManager
    private lateinit var orchestrator: AgentOrchestrator
    private lateinit var voice: VoiceController
    private lateinit var ownerGate: OwnerGate
    private lateinit var modelPreference: ModelPreference
    private lateinit var conversationStore: ConversationStore
    private lateinit var attachmentReader: AttachmentReader
    private lateinit var attachmentStatus: TextView
    private lateinit var modelSpinner: Spinner
    private lateinit var runtimeInfo: TextView
    private lateinit var emptyChatHint: TextView
    private var voiceStatus: TextView? = null
    private var voiceModeButton: Button? = null
    private var microphonePrivacyButton: ImageButton? = null
    private var accessibilityStatus: TextView? = null
    private var handsFreeSwitch: android.widget.Switch? = null
    private var resumedForHandsFree = false
    private var voiceModeStartRequested = false
    private var voiceModeStopPending = false
    private var session: OpenAiSession? = null
    private var selectedModel: String? = null
    private var modelOptions: List<Pair<String, String>> = emptyList()
    private var pendingConfirmation: Action? = null
    private var pendingConfirmationTicket: ConfirmationTicketGate.Ticket? = null
    @Volatile
    private var pendingAttachment: AttachmentReader.Attachment? = null
    private val attachmentGeneration =
        java.util.concurrent.atomic.AtomicLong(0L)
    private val commandGeneration =
        java.util.concurrent.atomic.AtomicLong(0L)
    private var lastCopyableError: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = OpenAiAuthManager(this)
        ownerGate = OwnerGate(this)
        modelPreference = ModelPreference(this)
        conversationStore = ConversationStore(this)
        attachmentReader = AttachmentReader(this)
        orchestrator = AgentOrchestrator(ActionEngine(this), OpenAiClient(auth))
        session = auth.existingSession()
        selectedModel = null
        voice = VoiceController(
            context = this,
            onText = { text -> runOnUiThread { input.setText(text); send(text) } },
            onStatus = { status ->
                val clean = status.trim()
                if (clean.isNotEmpty()) runOnUiThread { voiceStatus?.text = clean }
            }
        )
        setContentView(buildUi())
        requestRuntimePermissions()
        updateRuntimeInfo()
        // Lab local-only voice should not make unsolicited catalog requests on UI startup.
        // Explicit ChatGPT sign-in and text requests retain their usual behavior.
        val labLocalOnly = BuildConfig.APPLICATION_ID.endsWith(".lab") &&
            getSharedPreferences("hearing", MODE_PRIVATE).getBoolean("local_only", false)
        session?.takeIf { it.subject.isNotBlank() && !labLocalOnly }?.let {
            loadModels(it)
        }
        restoreConversationPreview()
        offerConversationAfterUpdate()
    }

    private fun offerConversationAfterUpdate() {
        val prefs = getSharedPreferences("jarvis_build_acknowledgement", MODE_PRIVATE)
        val gate = ConversationUpdateGate(
            readBuild = { prefs.getString("build", null) },
            writeBuild = { prefs.edit().putString("build", it).apply() }
        )
        val build = BuildConfig.BUILD_REF + ":" + BuildConfig.VERSION_CODE
        if (!gate.onLaunch(build, conversationStore.load(1).isNotEmpty())) return
        AlertDialog.Builder(this)
            .setMessage("Жарвис обновлён. Начать новый чат или сохранить предыдущую переписку?")
            .setPositiveButton("Очистить чат") { _, _ ->
                gate.respond(ConversationUpdateGate.Choice.CLEAR) { newConversation() }
            }
            .setNegativeButton("Сохранить переписку") { _, _ ->
                gate.respond(ConversationUpdateGate.Choice.KEEP) { newConversation() }
            }
            .setOnCancelListener {
                gate.respond(ConversationUpdateGate.Choice.DISMISS) { newConversation() }
            }
            .show()
    }

    private fun updateRuntimeInfo() {
        val current = session
        runtimeInfo.text = buildString {
            append("Версия: ").append(BuildConfig.VERSION_NAME)
            append("\nСборка: ").append(BuildConfig.BUILD_REF)
            append("\nБезопасность: ").append(ownerGate.mode)
            append("\nУстройство: ").append(ownerGate.deviceFingerprint())
            append("\nOpenAI: ")
            append(if (current == null) "не подключён" else "сессия сохранена")
            current?.takeIf { it.subject.isNotBlank() }?.let {
                append("\nАккаунт: ").append(ownerGate.accountFingerprint(it))
            }
            append("\nOwnerGate: ").append(ownerGate.authorizationStatus(current))
            modelOptions.firstOrNull { it.first == selectedModel }?.second?.let {
                append("\nМодель: ").append(it)
            }
        }
    }

    private fun restoreConversationPreview() {
        conversationStore.load(12).forEach { message ->
            val prefix = if (message.role == "user") "YOU: " else "AI: "
            append(prefix + message.text)
        }
    }

    // Convert layout spacing from density-independent pixels.
    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun buildUi(): View {
        val screen = FrameLayout(this).apply { setBackgroundColor(Color.rgb(13, 17, 23)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            setBackgroundColor(Color.rgb(13, 17, 23))
        }
        screen.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Everyday controls stay visible. Diagnostics are available on demand,
        // without removing their underlying functions.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val assistantTitle = TextView(this).apply {
            text = if (BuildConfig.APPLICATION_ID.endsWith(".lab"))
                VoiceWakeNameStore.displayName(this@MainActivity) else "Jarvis"
            textSize = 21f
            setTextColor(Color.WHITE)
        }
        header.addView(
            assistantTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(button("Новый чат") { newConversation() })
        val settingsButton = button("Настройки") {}
        header.addView(settingsButton)
        root.addView(header)
        if (BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab") {
            root.addView(TextView(this).apply {
                text = "JARVIS LAB · " + BuildConfig.BUILD_REF.take(8) +
                    "\nГолос → маршрут → действие → проверка. Cognitive Android: HOLD"
                textSize = 12f
                setTextColor(Color.rgb(156, 173, 181))
                setPadding(dp(8), dp(4), dp(8), dp(4))
            })
            val labTools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            labTools.addView(button("Трасса голоса") {
                labTraceView?.let { trace ->
                    trace.visibility = if (trace.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    labTraceUpdatedAt = 0L
                }
            })
            labTools.addView(button("Когнитивная диагностика") {
                startActivity(Intent().setClassName(this, "io.jarvis.mobile.lab.LabCognitiveDiagnosticActivity"))
            })
            labTools.addView(button("Проба громкости") {
                startActivity(Intent().setClassName(this, "io.jarvis.mobile.lab.LabVolumeProbeActivity"))
            })
            root.addView(HorizontalScrollView(this).apply { addView(labTools) })
            labTraceView = TextView(this).apply {
                text = "Событий голоса пока нет. Включи голосовой режим и произнеси команду."
                textSize = 11f
                maxLines = 5
                setTextColor(Color.rgb(156, 173, 181))
                setTextIsSelectable(true)
                visibility = View.GONE
            }.also { root.addView(it) }
        }

        orb = io.jarvis.mobile.ui.VoiceOrbView(this)
        root.addView(orb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(132)))
        voiceStatus = TextView(this).apply {
            text = "Готов слушать"
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(203, 215, 221))
            textSize = 18f
        }
        root.addView(voiceStatus)
        commandStatus = TextView(this).apply {
            textSize = 13f
            maxLines = 5
            setTextColor(Color.rgb(156, 173, 181))
            setPadding(dp(8), dp(10), dp(8), dp(10))
            visibility = View.GONE
            setTextIsSelectable(true)
        }
        root.addView(commandStatus)
        val voiceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(8))
        }
        val voiceToggle = button("Голосовой режим") { toggleVoiceMode() }
        voiceToggle.contentDescription = "Включить или выключить голосовой режим"
        voiceModeButton = voiceToggle
        voiceRow.addView(voiceToggle)
        voiceRow.addView(button("Стоп") { stopCurrentCommand() }.apply {
            contentDescription = "Отменить команду и остановить голос"
        })
        if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            val toggle = ImageButton(this).apply {
                setBackground(GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.rgb(43, 43, 43))
                    setStroke(dp(1), Color.rgb(62, 62, 62))
                })
                setPadding(dp(10), dp(10), dp(10), dp(10))
                isFocusable = true
                setOnClickListener { toggleMicrophonePrivacy() }
            }
            microphonePrivacyButton = toggle
            voiceRow.addView(toggle, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginStart = dp(6)
            })
            updateMicrophonePrivacyUi()
        }
        root.addView(voiceRow)


        val settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        settingsPanel.addView(TextView(this).apply {
            text = "Настройки и диагностика"
            textSize = 16f
            setTextColor(Color.WHITE)
        })
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controls.addView(button("ChatGPT") { connectOpenAi() })
        controls.addView(button("Диагностика") { showDiagnosticMenu() })
        controls.addView(button("Копировать ошибку") { copyLastError() })
        controls.addView(button("Accessibility") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        controls.addView(button("Уведомления") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        controls.addView(button("Screen vision") { requestScreenVision() })
        val controlsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(controls)
        }
        settingsPanel.addView(controlsScroll)
        if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            accessibilityStatus = TextView(this).apply {
                setTextColor(Color.rgb(203, 215, 221))
                textSize = 13f
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }.also { settingsPanel.addView(it) }
            refreshAccessibilityStatus()
        }
        if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            settingsPanel.addView(TextView(this).apply {
                text = "Как ко мне обращаться?"
                textSize = 16f
                setTextColor(Color.WHITE)
            })
            val wakeNameInput = EditText(this).apply {
                setSingleLine(true)
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
                filters = arrayOf(android.text.InputFilter.LengthFilter(16))
                hint = "Имя для голосового обращения"
                setText(VoiceWakeNameStore.displayName(this@MainActivity))
            }
            settingsPanel.addView(wakeNameInput)
            val wakeNameHint = TextView(this).apply {
                text = "Одно слово, 2–16 букв. Слишком короткое имя может распознаваться неверно."
                textSize = 12f
                setTextColor(Color.LTGRAY)
            }
            val wakeNameControls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            wakeNameControls.addView(button("Сохранить имя") {
                if (VoiceWakeNameStore.save(this, wakeNameInput.text.toString())) {
                    val selected = VoiceWakeNameStore.displayName(this)
                    assistantTitle.text = selected
                    wakeNameInput.setText(selected)
                    wakeNameHint.text = "Имя сохранено: «" + selected + "». Произнеси его в начале команды."
                } else {
                    wakeNameHint.text = "Не удалось сохранить. Используй одно слово из 2–16 букв, не команду «Стоп»."
                }
            })
            wakeNameControls.addView(button("Сбросить") {
                if (VoiceWakeNameStore.reset(this)) {
                    val current = VoiceWakeNameStore.displayName(this)
                    assistantTitle.text = current
                    wakeNameInput.setText(current)
                    wakeNameHint.text = "Имя сброшено. Голосовой вызов: «" + current + "»."
                } else {
                    wakeNameHint.text = "Не удалось сохранить сброс имени."
                }
            })
            settingsPanel.addView(wakeNameControls)
            settingsPanel.addView(wakeNameHint)
        }
        io.jarvis.mobile.cell.CellSettings.attach(this, settingsPanel)
        io.jarvis.mobile.localbrain.LocalBrainFeature.attach(this, settingsPanel)
        io.jarvis.mobile.agent.runtime.CognitiveRuntimeSettings.attach(this, settingsPanel)
        if (io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            settingsPanel.addView(android.widget.Switch(this).apply {
                text = "Локальный русский слух (экспериментальный)"
                isChecked = getSharedPreferences("hearing", MODE_PRIVATE).getBoolean("local_enabled", false)
                setOnCheckedChangeListener { _, enabled ->
                    getSharedPreferences("hearing", MODE_PRIVATE).edit().putBoolean("local_enabled", enabled).apply()
                    if (enabled) maybePrewarmLocalHearing()
                    else io.jarvis.mobile.hearing.HearingBackendWarmup.releaseIdle()
                }
            })
        }
        if (io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            settingsPanel.addView(android.widget.Switch(this).apply {
                text = "Резервный системный STT при ошибке локального слуха"
                isChecked = getSharedPreferences("hearing", MODE_PRIVATE).getBoolean("system_fallback", true)
                setOnCheckedChangeListener { _, enabled ->
                    getSharedPreferences("hearing", MODE_PRIVATE).edit().putBoolean("system_fallback", enabled).apply()
                }
            })
        }
        if (io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            settingsPanel.addView(android.widget.Switch(this).apply {
                text = "Только локальные голосовые команды (без OpenAI)"
                isChecked = getSharedPreferences("hearing", MODE_PRIVATE).getBoolean("local_only", false)
                setOnCheckedChangeListener { _, enabled ->
                    getSharedPreferences("hearing", MODE_PRIVATE).edit().putBoolean("local_only", enabled).apply()
                }
            })
            settingsPanel.addView(TextView(this).apply {
                text = "Перезапусти голосовой режим. Резервный системный STT может использовать сеть."
                textSize = 12f
                setTextColor(Color.LTGRAY)
            })
        }
        if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            val option = android.widget.Switch(this).apply {
                text = "Без кнопки: слушать «Джарвис» после открытия Lab"
                isChecked = getSharedPreferences(LabHandsFreeStartPolicy.PREFERENCES, MODE_PRIVATE)
                    .getBoolean(LabHandsFreeStartPolicy.ENABLED_KEY, false)
                setOnCheckedChangeListener { _, enabled ->
                    getSharedPreferences(LabHandsFreeStartPolicy.PREFERENCES, MODE_PRIVATE)
                        .edit().putBoolean(LabHandsFreeStartPolicy.ENABLED_KEY, enabled).apply()
                    if (enabled) {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 11)
                        } else {
                            maybeStartHandsFreeVoice()
                        }
                    } else if ((VoiceForegroundService.serviceRunning || voiceModeStartRequested) &&
                        !voiceModeStopPending) {
                        toggleVoiceMode()
                    }
                }
            }
            handsFreeSwitch = option
            settingsPanel.addView(option)
            settingsPanel.addView(TextView(this).apply {
                text = "Только после твоего согласия. Микрофон работает с видимым уведомлением. " +
                    "При закрытии приложения режим остаётся активен, если Android разрешает. " +
                    "После перезагрузки телефон может потребовать снова открыть Lab. " +
                    "Расход батареи ещё не измерен."
                textSize = 12f
                setTextColor(Color.LTGRAY)
            })
        }
        runtimeInfo = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setTextIsSelectable(true)
        }
        settingsPanel.addView(runtimeInfo)
        val modelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modelRow.addView(TextView(this).apply {
            text = "Модель:"
            setTextColor(Color.LTGRAY)
            textSize = 14f
        })
        modelSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                listOf("не загружена")
            ).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val picked = modelOptions.getOrNull(position) ?: return
                    selectedModel = picked.first
                    modelPreference.set(picked.first)
                    updateRuntimeInfo()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        modelRow.addView(
            modelSpinner,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        )
        settingsPanel.addView(modelRow)


        val settingsScreen = ScrollView(this).apply {
            visibility = View.GONE
            isFillViewport = true
            setPadding(dp(16), dp(12), dp(16), dp(16))
            addView(settingsPanel)
        }
        val backButton = button("‹ Назад") { closeSettings?.invoke() }
        settingsPanel.addView(backButton, 0)
        screen.addView(settingsScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        closeSettings = {
            settingsScreen.visibility = View.GONE
            root.visibility = View.VISIBLE
            settingsOpen = false
            unregisterSettingsBack()
        }
        settingsButton.setOnClickListener {
            if (settingsScreen.visibility == View.VISIBLE) closeSettings?.invoke()
            else {
                root.visibility = View.GONE
                settingsScreen.visibility = View.VISIBLE
                settingsOpen = true
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    val callback = android.window.OnBackInvokedCallback { closeSettings?.invoke() }
                    settingsBackCallback = callback
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
                }
                updateRuntimeInfo()
            }
        }

        attachmentStatus = TextView(this).apply {
            text = ""
            visibility = View.GONE
            setTextColor(Color.GRAY)
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(attachmentStatus)

        conversationScroll =
            ScrollView(this).apply {
                isFillViewport = true
            }

        messageContainer =
            LinearLayout(this).apply {
                orientation =
                    LinearLayout.VERTICAL
                setPadding(dp(4), dp(12), dp(4), dp(12))
            }

        conversationScroll.addView(
            messageContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val conversationFrame = FrameLayout(this)
        conversationFrame.addView(
            conversationScroll,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        emptyChatHint = TextView(this).apply {
            text = "Чем могу помочь?"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), 0)
        }
        conversationFrame.addView(
            emptyChatHint,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            conversationFrame,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        row.addView(
            button("＋") {
                pickAttachment()
            }.apply { contentDescription = "Прикрепить файл" }
        )

        input = EditText(this).apply {
            hint = "Сообщение…"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(false)
            minLines = 1
            maxLines = 4
            textSize = 16f
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minHeight = dp(48)
            overScrollMode = View.OVER_SCROLL_NEVER
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.rgb(40, 40, 40))
            }
        }

        row.addView(
            input,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        )

        row.addView(
            button("🎙") {
                if (VoiceForegroundService.serviceRunning || voiceModeStartRequested || voiceModeStopPending) {
                    voiceStatus?.text = if (VoiceForegroundService.serviceRunning && VoiceStartupTrace.isListeningReady())
                        "Голосовой режим уже слушает. Скажите «" + VoiceWakeNameStore.displayName(this) + "»."
                    else "Голосовой режим запускается или останавливается. Подожди готовности микрофона."
                } else if (microphoneMuted()) {
                    voiceStatus?.text = "Микрофон отключён вручную"
                } else {
                    voice.listen()
                }
            }.apply { contentDescription = "Продиктовать сообщение"; microphoneButton = this }
        )

        row.addView(
            button("↑") {
                send(input.text.toString())
            }.apply { contentDescription = "Отправить сообщение" }
        )

        root.addView(row)

        return screen
    }

    private fun button(text: String, click: () -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        minWidth = dp(44)
        minimumWidth = dp(44)
        minHeight = dp(44)
        minimumHeight = dp(44)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(Color.rgb(43, 43, 43))
            setStroke(dp(1), Color.rgb(62, 62, 62))
        }
        setOnClickListener { click() }
    }

    private fun copyLastError() {
        val error = lastCopyableError

        if (error.isNullOrBlank()) {
            append("SYSTEM: Ошибок для копирования пока нет")
            return
        }

        val clipboard =
            getSystemService(
                CLIPBOARD_SERVICE
            ) as ClipboardManager

        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                "Jarvis error",
                error
            )
        )

        append("SYSTEM: Последняя ошибка скопирована")
    }

    private fun rememberCopyableError(line: String) {
        if (
            COPYABLE_ERROR_MARKERS.any {
                marker ->
                line.contains(
                    marker,
                    ignoreCase = true
                )
            }
        ) {
            lastCopyableError = line
        }
    }

    private fun showDiagnosticMenu() {
        val recording = VoiceDiagnosticSession.isActive()
        val hasCapture = VoiceDiagnosticSession.hasReport()
        val choices = if (hasCapture) {
            arrayOf(
                if (recording) "Завершить запись речи и скопировать отчёт"
                else "Скопировать завершённую запись и отчёт",
                "Скопировать отчёт без речевых фраз",
                "Отменить запись и удалить фразы"
            )
        } else {
            arrayOf(
                "Скопировать полный отчёт",
                "Начать запись распознанных фраз на 2 минуты"
            )
        }
        val speechNotice =
            "Обычный отчёт не содержит личных фраз. Расширенную запись включай " +
                "только для контролируемого теста: распознанные слова попадут " +
                "в буфер обмена при завершении."
        // AlertDialog does not show setItems choices when setMessage is also used.
        // Keep this primary dialog list-only; explain privacy before opt-in.
        AlertDialog.Builder(this)
            .setTitle("Диагностика Жарвиса")
            .setItems(choices) { _, option ->
                if (hasCapture) {
                    when (option) {
                        0 -> {
                            VoiceDiagnosticSession.stopForExport()
                            runSelfTest(includeSpeechTrace = true)
                        }
                        1 -> runSelfTest()
                        2 -> {
                            VoiceDiagnosticSession.cancel()
                            append("ДИАГНОСТИКА: запись речи удалена")
                        }
                    }
                } else {
                    when (option) {
                        0 -> runSelfTest()
                        1 -> {
                            AlertDialog.Builder(this)
                                .setTitle("Запись речи на 2 минуты")
                                .setMessage(speechNotice)
                                .setNegativeButton("Отмена", null)
                                .setPositiveButton("Начать") { _, _ ->
                                    VoiceDiagnosticSession.begin()
                                    append("ДИАГНОСТИКА: запись распознанной речи включена на 2 минуты. " +
                                        "Повтори команду и открой «Диагностика» ещё раз.")
                                }
                                .show()
                        }
                    }
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun runSelfTest(includeSpeechTrace: Boolean = false) {
        val captureGeneration = VoiceDiagnosticSession.captureGeneration()
        Thread {
            runCatching { RuntimeDiagnostics(this).runDetailed() }
                .onSuccess { report ->
                    runOnUiThread {
                        // The raw transcript is read only after the passive report was
                        // generated; failed export must not consume the private capture.
                        val copySucceeded = runCatching {
                            val speechTrace = if (includeSpeechTrace) {
                                VoiceDiagnosticSession.snapshotForExportIfCurrent(captureGeneration)
                            } else ""
                            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText("Диагностика Jarvis", report + speechTrace)
                            )
                        }.isSuccess
                        if (copySucceeded) {
                            if (includeSpeechTrace) VoiceDiagnosticSession.cancelIfCurrent(captureGeneration)
                            append("ДИАГНОСТИКА: расширенный отчёт скопирован в буфер")
                        } else {
                            append(
                                if (includeSpeechTrace) {
                                    "ДИАГНОСТИКА: копирование не удалось, запись временно сохранена"
                                } else {
                                    "ДИАГНОСТИКА: не удалось скопировать отчёт"
                                }
                            )
                        }
                    }
                }
                .onFailure {
                    runOnUiThread {
                        append("ДИАГНОСТИКА: ошибка формирования отчёта, запись не удалена")
                    }
                }
        }.start()
    }

    private fun newConversation() {
        stopCurrentCommand()
        commandGeneration.incrementAndGet()
        attachmentGeneration.incrementAndGet()
        // Revoke cross-channel approvals and in-flight results from the old chat.
        // This also prevents a slow voice worker from minting a late ticket.
        AgentCommandCancellation.cancel()
        io.jarvis.mobile.ui.RuntimePresentation.reset()
        conversationStore.clear()
        ConfirmationTicketGate.discard(pendingConfirmationTicket)
        pendingConfirmationTicket = null
        pendingConfirmation = null
        pendingAttachment = null
        attachmentStatus.visibility = View.GONE
        input.setText("")
        messageContainer.removeAllViews()
        emptyChatHint.visibility = View.VISIBLE
        voiceStatus?.text = "Новый чат"
    }

    private fun pickAttachment() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        startActivityForResult(
            intent,
            REQUEST_ATTACHMENT
        )
    }

    private fun requestScreenVision() {
        val manager = getSystemService(
            MediaProjectionManager::class.java
        )
        startActivityForResult(
            manager.createScreenCaptureIntent(),
            REQUEST_SCREEN_VISION
        )
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(
            requestCode,
            resultCode,
            data
        )

        when (requestCode) {
            REQUEST_ATTACHMENT -> {
                if (
                    resultCode != RESULT_OK ||
                    data?.data == null
                ) {
                    return
                }

                val uri = data.data ?: return
                val takeFlags = data.flags and
                    Intent.FLAG_GRANT_READ_URI_PERMISSION

                if (takeFlags != 0) {
                    runCatching {
                        contentResolver
                            .takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                    }
                }

                val generation =
                    attachmentGeneration.incrementAndGet()
                pendingAttachment = null
                attachmentStatus.visibility = View.VISIBLE
                attachmentStatus.text =
                    "Вложение: загрузка…"

                Thread {
                    runCatching {
                        attachmentReader.read(uri)
                    }
                        .onSuccess { attachment ->
                            if (
                                attachmentGeneration.get() !=
                                generation
                            ) {
                                return@onSuccess
                            }
                            pendingAttachment = attachment
                            runOnUiThread {
                                if (
                                    attachmentGeneration.get() !=
                                    generation
                                ) {
                                    return@runOnUiThread
                                }
                                attachmentStatus.text =
                                    "Вложение: " +
                                        attachment.name
                                append(
                                    "FILE: " +
                                        attachment.name
                                )
                            }
                        }
                        .onFailure { error ->
                            if (
                                attachmentGeneration.get() !=
                                generation
                            ) {
                                return@onFailure
                            }
                            pendingAttachment = null
                            runOnUiThread {
                                if (
                                    attachmentGeneration.get() !=
                                    generation
                                ) {
                                    return@runOnUiThread
                                }
                                attachmentStatus.text =
                                    "Вложение: ошибка"
                                append(
                                    "FILE ERROR: " +
                                        (
                                            error.message
                                                ?: "unknown"
                                            )
                                )
                            }
                        }
                }.start()
            }

            REQUEST_SCREEN_VISION -> {
                if (
                    resultCode != RESULT_OK ||
                    data == null
                ) {
                    append(
                        "SCREEN VISION: доступ не выдан"
                    )
                    return
                }

                val serviceIntent = Intent(
                    this,
                    ScreenCaptureService::class.java
                )
                    .setAction(
                        ScreenCaptureService.ACTION_START
                    )
                    .putExtra(
                        ScreenCaptureService.EXTRA_RESULT_CODE,
                        resultCode
                    )
                    .putExtra(
                        ScreenCaptureService.EXTRA_DATA,
                        data
                    )

                startForegroundService(
                    serviceIntent
                )
                append(
                    "SCREEN VISION: сессия разрешена"
                )
            }
        }
    }

    private fun refreshAccessibilityStatus() {
        if (!BuildConfig.APPLICATION_ID.endsWith(".lab")) return
        val state = JarvisAccessibilityStatus.snapshot(this)
        accessibilityStatus?.text = when (state) {
            AccessibilityConnectionPolicy.State.CONNECTED ->
                "Управление экраном: подключено"
            AccessibilityConnectionPolicy.State.ENABLED_NOT_CONNECTED ->
                "Управление экраном включено в Android, но служба ещё не подключилась"
            AccessibilityConnectionPolicy.State.DISABLED ->
                "Управление экраном отключено. Включи Jarvis Lab control в настройках Android"
            AccessibilityConnectionPolicy.State.UNKNOWN ->
                "Статус управления экраном неизвестен. Проверь системные настройки"
        }
    }

    private fun microphoneMuted(): Boolean =
        BuildConfig.APPLICATION_ID.endsWith(".lab") &&
            !LabMicrophonePrivacyGate.mayCapture(
                isLab = true,
                muted = getSharedPreferences(LabMicrophonePrivacyGate.PREFERENCES, MODE_PRIVATE)
                    .getBoolean(LabMicrophonePrivacyGate.MUTED_KEY, false)
            )

    private fun updateMicrophonePrivacyUi() {
        if (!BuildConfig.APPLICATION_ID.endsWith(".lab")) return
        val muted = microphoneMuted()
        microphonePrivacyButton?.setImageResource(
            if (muted) R.drawable.ic_jarvis_microphone_off else R.drawable.ic_jarvis_microphone
        )
        microphonePrivacyButton?.contentDescription =
            if (muted) "Включить микрофон Jarvis" else "Выключить микрофон Jarvis, не останавливая помощника"
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            microphonePrivacyButton?.stateDescription =
                if (muted) "Микрофон выключен" else "Микрофон включён"
        }
        microphoneButton?.isEnabled = !muted
        handsFreeSwitch?.isEnabled = !muted
        if (muted) voiceStatus?.text = "Микрофон выключен · Jarvis работает"
    }

    private fun toggleMicrophonePrivacy() {
        if (!BuildConfig.APPLICATION_ID.endsWith(".lab")) return
        val prefs = getSharedPreferences(LabMicrophonePrivacyGate.PREFERENCES, MODE_PRIVATE)
        val disable = !microphoneMuted()
        // Write first: pending callbacks must see the veto before any further capture.
        if (!prefs.edit().putBoolean(LabMicrophonePrivacyGate.MUTED_KEY, disable).commit()) {
            voiceStatus?.text = "Не удалось сохранить настройку микрофона"
            return
        }
        if (disable) {
            // This is NOT the STOP button: never cancel an agent task or TTS.
            voice.stopMicrophoneCapture()
            io.jarvis.mobile.hearing.HearingBackendWarmup.releaseIdle()
        }
        if (VoiceForegroundService.serviceRunning) {
            runCatching {
                startService(Intent(this, VoiceForegroundService::class.java)
                    .setAction(VoiceForegroundService.ACTION_MICROPHONE_PRIVACY_CHANGED))
            }.onFailure { error ->
                append("MICROPHONE PRIVACY ERROR: " + error.javaClass.simpleName)
                voiceStatus?.text = "Изменение захвата не подтверждено службой"
            }
        }
        updateMicrophonePrivacyUi()
    }

    private fun toggleVoiceMode() {
        if (voiceModeStopPending) {
            voiceStatus?.text = "Голосовой режим останавливается…"
            return
        }
        if (VoiceForegroundService.serviceRunning || voiceModeStartRequested) {
            // Do not allow dictation to start until the old service has stopped.
            voiceModeStopPending = true
            voiceModeStartRequested = false
            // Explicit STOP is also an opt-out: returning to Lab must not
            // silently reopen the microphone after the user stopped it.
            if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
                getSharedPreferences(LabHandsFreeStartPolicy.PREFERENCES, MODE_PRIVATE)
                    .edit().putBoolean(LabHandsFreeStartPolicy.ENABLED_KEY, false).apply()
                handsFreeSwitch?.isChecked = false
            }
            runCatching {
                startService(
                    Intent(this, VoiceForegroundService::class.java)
                        .setAction(VoiceForegroundService.ACTION_STOP)
                )
            }.onSuccess {
                voiceModeButton?.text = "Останавливаю…"
                voiceStatus?.text = "Остановка голосового режима запрошена"
                waitForVoiceModeStop(16)
            }.onFailure { error ->
                voiceModeStopPending = false
                voiceModeButton?.text = "Остановить голос"
                voiceStatus?.text = "Не удалось остановить голосовой режим"
                append("VOICE MODE ERROR: " + (error.message ?: "stop failed"))
            }
            return
        }
        if (microphoneMuted()) {
            voiceStatus?.text = "Микрофон отключён вручную"
            return
        }
        startVoiceMode()
    }

    private fun waitForVoiceModeStart(remainingChecks: Int) {
        voiceModeButton?.postDelayed({
            if (!voiceModeStartRequested || voiceModeStopPending) return@postDelayed
            when {
                VoiceForegroundService.serviceRunning && VoiceStartupTrace.isListeningReady() -> {
                    voiceModeStartRequested = false
                    voiceModeButton?.text = "Остановить голос"
                    voiceStatus?.text = "Слушаю «" + VoiceWakeNameStore.displayName(this) + "»"
                }
                remainingChecks == 0 -> {
                    voiceModeStartRequested = false
                    voiceModeButton?.text = if (VoiceForegroundService.serviceRunning) "Остановить голос" else "Голосовой режим"
                    voiceStatus?.text = if (VoiceForegroundService.serviceRunning)
                        "Микрофон ещё не готов. Проверь диагностику запуска слуха."
                    else "Запуск голосового режима не подтверждён"
                }
                else -> {
                    if (VoiceForegroundService.serviceRunning)
                        voiceStatus?.text = "Подготавливаю микрофон и локальную модель…"
                    waitForVoiceModeStart(remainingChecks - 1)
                }
            }
        }, 300L)
    }

    private fun waitForVoiceModeStop(remainingChecks: Int) {
        voiceModeButton?.postDelayed({
            if (!voiceModeStopPending) return@postDelayed
            val active = VoiceForegroundService.serviceRunning
            if (!active || remainingChecks == 0) {
                voiceModeStopPending = false
                voiceModeButton?.text =
                    if (active) "Остановить голос" else "Голосовой режим"
                voiceStatus?.text = when {
                    microphoneMuted() && active -> "Микрофон выключен · Jarvis работает"
                    microphoneMuted() -> "Микрофон отключён вручную"
                    active -> "Остановка не подтверждена"
                    else -> "Голосовой режим выключен"
                }
            } else {
                waitForVoiceModeStop(remainingChecks - 1)
            }
        }, 300L)
    }

    /**
     * Lab-only, opt-in native model warmup before the voice button is pressed.
     * No AudioRecord is created here. Native resources expire if unused.
     */
    private fun maybePrewarmLocalHearing() {
        if (!BuildConfig.APPLICATION_ID.endsWith(".lab") || microphoneMuted()) return
        // The active engine already owns its decoder; never allocate a second one.
        if (VoiceForegroundService.serviceRunning || voiceModeStartRequested || voiceModeStopPending) return
        if (!getSharedPreferences("hearing", MODE_PRIVATE).getBoolean("local_enabled", false)) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        if (!ownerGate.canExecuteAndroidActions(session)) return
        val appContext = applicationContext
        io.jarvis.mobile.hearing.HearingBackendWarmup.prewarm {
            io.jarvis.mobile.hearing.LabHearingBackendFactory.create(appContext)
        }
    }

    override fun onResume() {
        super.onResume()
        resumedForHandsFree = true
        refreshAccessibilityStatus()
        updateMicrophonePrivacyUi()
        maybePrewarmLocalHearing()
        presentationHandler.removeCallbacks(renderPresentation)
        presentationHandler.post(renderPresentation)
        val active = VoiceForegroundService.serviceRunning
        if (active) voiceModeStartRequested = false
        if (voiceModeStopPending) {
            voiceModeButton?.text = "Останавливаю…"
            voiceStatus?.text = if (microphoneMuted())
                "Отключаю микрофон…" else "Остановка голосового режима запрошена"
            return
        }
        voiceModeButton?.text =
            if (active || voiceModeStartRequested) "Остановить голос"
            else "Голосовой режим"
        voiceStatus?.text = when {
            microphoneMuted() && active -> "Микрофон выключен · Jarvis работает"
            microphoneMuted() -> "Микрофон отключён вручную"
            active && VoiceStartupTrace.isListeningReady() -> "Слушаю «" + VoiceWakeNameStore.displayName(this) + "»"
            active -> "Подготавливаю микрофон и локальную модель…"
            voiceModeStartRequested -> "Запускаю голосовой режим…"
            else -> "Голосовой режим выключен"
        }
        if (BuildConfig.APPLICATION_ID.endsWith(".lab")) {
            val optedIn = getSharedPreferences(LabHandsFreeStartPolicy.PREFERENCES, MODE_PRIVATE)
                .getBoolean(LabHandsFreeStartPolicy.ENABLED_KEY, false)
            // The notification STOP action can change the preference while
            // this Activity is not visible.
            if (handsFreeSwitch?.isChecked != optedIn) handsFreeSwitch?.isChecked = optedIn
            maybeStartHandsFreeVoice()
        }
    }

    /** A saved opt-in is NOT permission to start a microphone service from background. */
    private fun maybeStartHandsFreeVoice() {
        val optedIn = getSharedPreferences(LabHandsFreeStartPolicy.PREFERENCES, MODE_PRIVATE)
            .getBoolean(LabHandsFreeStartPolicy.ENABLED_KEY, false)
        if (!optedIn || !resumedForHandsFree || !BuildConfig.APPLICATION_ID.endsWith(".lab") || microphoneMuted()) return
        val ownerAuthorized = runCatching {
            ownerGate.canExecuteAndroidActions(session)
        }.getOrDefault(false)
        val eligible = LabHandsFreeStartPolicy.shouldStart(
            isLab = BuildConfig.APPLICATION_ID.endsWith(".lab"),
            optedIn = optedIn,
            activityVisible = resumedForHandsFree,
            microphoneGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            ownerAuthorized = ownerAuthorized,
            serviceRunning = VoiceForegroundService.serviceRunning,
            startRequested = voiceModeStartRequested,
            stopPending = voiceModeStopPending
        )
        if (eligible) startVoiceMode()
        else if (!ownerAuthorized && !VoiceForegroundService.serviceRunning)
            voiceStatus?.text = "Фоновое ожидание требует авторизации владельца"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 || requestCode == 11) maybeStartHandsFreeVoice()
    }

    private fun startVoiceMode() {
        if (microphoneMuted()) { voiceStatus?.text = "Микрофон отключён вручную"; return }
        if (VoiceForegroundService.serviceRunning) {
            voiceModeStartRequested = false
            voiceModeButton?.text = "Остановить голос"
            voiceStatus?.text = "Голосовой режим уже включён"
            return
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            append("VOICE MODE: нужно разрешение на микрофон")
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 11)
            return
        }

        // Measure from the button request, including one-shot microphone release.
        VoiceStartupTrace.begin()
        // The one-shot dictation recognizer must release the microphone first.
        voice.cancelListening()
        val intent = Intent(this, VoiceForegroundService::class.java)
            .setAction(VoiceForegroundService.ACTION_START)
        voiceModeStartRequested = true
        runCatching {
            startForegroundService(intent)
        }.onSuccess {
            voiceModeButton?.text = "Остановить голос"
            voiceStatus?.text = "Подготавливаю микрофон и локальную модель…"
            waitForVoiceModeStart(50)
        }.onFailure { error ->
            voiceModeStartRequested = false
            voiceModeButton?.text = "Голосовой режим"
            voiceStatus?.text = "Не удалось включить голосовой режим"
            append("VOICE MODE ERROR: " + (error.message ?: "start failed"))
        }
    }

    private fun connectOpenAi() {
        auth.beginSignIn { result ->
            runOnUiThread {
                result.onSuccess {
                    session = it
                    selectedModel = null
                    updateRuntimeInfo()
                    loadModels(it)
                }.onFailure {
                    append("OPENAI ERROR: ${it.message}")
                }
            }
        }
    }

    private fun loadModels(s: OpenAiSession) {
        Thread {
            runCatching { OpenAiClient(auth).listModels(s) }
                .onSuccess { models ->
                    runOnUiThread {
                        session = auth.existingSession()
                        modelOptions = models
                        if (models.isEmpty()) {
                            selectedModel = null
                            modelPreference.set(null)
                            updateRuntimeInfo()
                            return@runOnUiThread
                        }

                        val saved = modelPreference.get()
                        val selectedIndex = models
                            .indexOfFirst { it.first == saved }
                            .takeIf { it >= 0 }
                            ?: 0

                        selectedModel = models[selectedIndex].first
                        modelPreference.set(selectedModel)

                        modelSpinner.adapter = ArrayAdapter(
                            this,
                            android.R.layout.simple_spinner_item,
                            models.map { it.second }
                        ).apply {
                            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                        }
                        modelSpinner.setSelection(selectedIndex, false)
                        updateRuntimeInfo()
                    }
                }
                .onFailure {
                    runOnUiThread {
                        append("MODEL ERROR: " + (it.message ?: "unknown"))
                    }
                }
        }.start()
    }

    private fun send(text: String) {
        val typed = text.trim()
        val attachment = pendingAttachment

        if (
            typed.isBlank() &&
            attachment == null
        ) {
            return
        }

        val command = if (typed.isBlank()) {
            "Проанализируй вложение."
        } else {
            typed
        }

        append("YOU: " + command)
        input.setText("")

        // Cancellation must work while the agent gate is busy and without
        // requiring a new OpenAI request or a fresh authenticated session.
        if (attachment == null && VoiceStopPhrases.matches(command, VoiceWakeNameStore.selectedName(this))) {
            stopCurrentCommand()
            AgentCommandCancellation.cancel()
            commandGeneration.incrementAndGet()
            ConfirmationTicketGate.discard(pendingConfirmationTicket)
            pendingConfirmationTicket = null
            pendingConfirmation = null
            if (VoiceForegroundService.serviceRunning) {
                startService(
                    Intent(this, VoiceForegroundService::class.java)
                        .setAction(VoiceForegroundService.ACTION_CANCEL_COMMAND)
                )
            }
            append("SYSTEM: Команда отменена; уже отправленное Android-действие нельзя отозвать")

            return
        }

        val s = session
        if (s == null && BuildConfig.APPLICATION_ID != "io.jarvis.mobile.lab") {
            append("SYSTEM: Connect ChatGPT first")
            return
        }

        runCatching {
            ownerGate.requireAssistantAccess(s)
        }
            .onFailure { error ->
                append(
                    "SECURITY: " +
                        (error.message ?: "unknown")
                )
                append(
                    "DEVICE FP: " +
                        ownerGate.deviceFingerprint()
                )
                if (s != null && s.subject.isNotBlank()) {
                    append(
                        "ACCOUNT FP: " +
                            ownerGate.accountFingerprint(s)
                    )
                }
                return
            }

        val normalized = command.lowercase()
        val pending = pendingConfirmation

        if (
            pending != null &&
            normalized in CONFIRM_WORDS
        ) {
            if (!AgentExecutionGate.tryAcquire()) {
                append("SYSTEM: Предыдущая команда ещё выполняется")
                return
            }

            val confirmationTicket = pendingConfirmationTicket
            if (confirmationTicket == null || !ConfirmationTicketGate.consume(confirmationTicket, pending)) {
                ConfirmationTicketGate.discard(pendingConfirmationTicket)
                pendingConfirmationTicket = null
                pendingConfirmation = null
                AgentExecutionGate.release()
                append("SYSTEM: Подтверждение устарело или отменено. Повтори запрос.")
                return
            }
            pendingConfirmationTicket = null
            pendingConfirmation = null
            val generation = commandGeneration.incrementAndGet()
            // Keep the accepted action bound to its issuing command, even if STOP races.
            val cancellationEpoch = confirmationTicket.cancellationEpoch
            val commandIsActive = {
                commandGeneration.get() == generation &&
                    AgentCommandCancellation.isActive(cancellationEpoch)
            }
            Thread {
                try {
                    if (!commandIsActive()) {
                        return@Thread
                    }
                    val execution = AgentRuntime.confirm(
                        orchestrator = orchestrator,
                        action = pending,
                        allowAndroidActions = ownerGate.canExecuteAndroidActions(s),
                        confirmationTicket = confirmationTicket
                    )
                    val verdict = CompletionVerifier.local(
                        pending, execution, "Действие выполнено и подтверждено."
                    )
                    if (!commandIsActive()) {
                        return@Thread
                    }
                    runOnUiThread {
                        if (!commandIsActive()) return@runOnUiThread
                        execution
                            .onSuccess { result -> append("ACTION: " + result) }
                            .onFailure { error ->
                                append(
                                    "ACTION ERROR: " +
                                        (error.message ?: "unknown")
                                )
                            }
                        voice.speak(verdict.reply)
                    }
                } finally {
                    AgentExecutionGate.release()
                }
            }.start()
            return
        }

        if (
            pending != null &&
            normalized in CANCEL_WORDS
        ) {
            ConfirmationTicketGate.discard(pendingConfirmationTicket)
            pendingConfirmationTicket = null
            pendingConfirmation = null
            append("SYSTEM: Действие отменено")
            voice.speak("Отменено")
            return
        }

        if (pending != null) {
            ConfirmationTicketGate.discard(pendingConfirmationTicket)
            pendingConfirmationTicket = null
            pendingConfirmation = null
            append(
                "SYSTEM: Предыдущее ожидавшее " +
                    "подтверждения действие отменено " +
                    "новой командой"
            )
        }

        // Any new user command supersedes a pending confirmation in either
        // channel, including one held by the foreground voice service.
        ConfirmationTicketGate.invalidateAll()
        val localMatch = AgentRuntime.matchLocal(command, attachment != null)

        if (localMatch != null) {
            if (!AgentExecutionGate.tryAcquire()) {
                append("SYSTEM: Предыдущая команда ещё выполняется")
                return
            }

            pendingAttachment = null
            attachmentStatus.visibility = View.GONE
            val generation = commandGeneration.incrementAndGet()
            val cancellationEpoch = AgentCommandCancellation.snapshot()
            val commandIsActive = {
                commandGeneration.get() == generation &&
                    AgentCommandCancellation.isActive(cancellationEpoch)
            }

            Thread {
                try {
                    if (!commandIsActive()) {
                        return@Thread
                    }
                    val localOutcome = AgentRuntime.executeLocal(
                        orchestrator = orchestrator,
                        store = conversationStore,
                        command = command,
                        match = localMatch,
                        allowAndroidActions = ownerGate.canExecuteAndroidActions(s),
                        shouldContinue = commandIsActive
                    )
                    val execution = localOutcome.result
                    val reply = localOutcome.reply
                    if (!commandIsActive()) return@Thread

                    runOnUiThread {
                        if (!commandIsActive()) return@runOnUiThread
                        append("AI: " + reply)

                        execution
                            .onSuccess { result ->
                                append("ACTION: " + result)
                            }
                            .onFailure { error ->
                                append(
                                    "ACTION ERROR: " +
                                        (
                                            error.message
                                                ?: "unknown"
                                            )
                                )
                            }

                        voice.speak(reply)
                    }
                } finally {
                    AgentExecutionGate.release()
                }
            }.start()
            return
        }

        val cloudSession = s ?: run {
            append("SYSTEM: Connect ChatGPT for cloud requests; local commands work offline")
            return
        }
        val model = selectedModel ?: run {
            append(
                "SYSTEM: Loading account model list…"
            )
            loadModels(cloudSession)
            return
        }

        if (!AgentExecutionGate.tryAcquire()) {
            append("SYSTEM: Предыдущая команда ещё выполняется")
            return
        }

        pendingAttachment = null
        attachmentStatus.visibility = View.GONE
        val generation = commandGeneration.incrementAndGet()
        val cancellationEpoch = AgentCommandCancellation.snapshot()
        val commandIsActive = {
            commandGeneration.get() == generation &&
                AgentCommandCancellation.isActive(cancellationEpoch)
        }

        Thread {
            try {
                runCatching {
                val fresh = cloudSession

                val attachmentName =
                    attachment?.name

                val attachmentText =
                    when (attachment) {
                        is AttachmentReader.Attachment.Text ->
                            attachment.text
                        is AttachmentReader.Attachment.Pdf ->
                            "PDF rendered locally as first " +
                                attachment.pageDataUrls.size +
                                " page images."
                        else ->
                            null
                    }

                val attachmentImages =
                    when (attachment) {
                        is AttachmentReader.Attachment.Image ->
                            listOf(attachment.dataUrl)
                        is AttachmentReader.Attachment.Pdf ->
                            attachment.pageDataUrls
                        else ->
                            emptyList()
                    }

                AgentRuntime.plan(
                    orchestrator = orchestrator,
                    store = conversationStore,
                    session = fresh,
                    model = model,
                    command = command,
                    allowAndroidActions = ownerGate.canExecuteAndroidActions(fresh),
                    attachmentName = attachmentName,
                    attachmentText = attachmentText,
                    attachmentImageDataUrls = attachmentImages,
                    shouldContinue = commandIsActive
                )
            }
                .onSuccess { outcome ->
                    if (!commandIsActive()) {
                        return@onSuccess
                    }
                    runOnUiThread {
                        if (!commandIsActive()) return@runOnUiThread
                        if (outcome.reply.isNotBlank()) {
                            append(
                                "AI: " +
                                    outcome.reply
                            )
                        }

                        outcome.results.forEach {
                            result ->
                            append(
                                "ACTION: " +
                                    result
                            )
                        }

                        if (
                            outcome.openAiRequestCount >
                            0
                        ) {
                            append(
                                "SYSTEM: OpenAI requests: " +
                                    outcome.openAiRequestCount
                            )
                        }

                        ConfirmationTicketGate.discard(pendingConfirmationTicket)
                        pendingConfirmationTicket = outcome.pendingConfirmation
                            ?.let { ConfirmationTicketGate.issue(it, cancellationEpoch, outcome.confirmationText, outcome.operationBinding) }
                        if (outcome.pendingConfirmation != null && pendingConfirmationTicket == null) {
                            pendingConfirmation = null
                            append("SYSTEM: Контекст изменился до подтверждения. Повтори запрос.")
                            return@runOnUiThread
                        }
                        pendingConfirmation = outcome.pendingConfirmation

                        val confirmation =
                            outcome.confirmationText

                        if (
                            outcome.pendingConfirmation !=
                            null &&
                            !confirmation.isNullOrBlank()
                        ) {
                            append(
                                "CONFIRM: " +
                                    confirmation
                            )
                            append(
                                "SYSTEM: Скажи " +
                                    "«подтверждаю» " +
                                    "или «отмена»"
                            )

                            val spoken =
                                if (
                                    outcome.reply
                                        .isBlank()
                                ) {
                                    confirmation +
                                        ". Подтвердить?"
                                } else {
                                    outcome.reply +
                                        ". " +
                                        confirmation +
                                        ". Подтвердить?"
                                }

                            voice.speak(spoken)
                        } else {
                            voice.speak(
                                outcome.reply
                            )
                        }
                    }
                }
                .onFailure { error ->
                    if (!commandIsActive()) {
                        return@onFailure
                    }
                    runCatching {
                        RuntimeDiagnostics(this).recordAgentFailure(
                            RuntimeDiagnostics.AgentFailureStage.TEXT, error
                        )
                    }
                    runOnUiThread {
                        if (!commandIsActive()) return@runOnUiThread
                        append(
                            "ERROR: " +
                                (
                                    error.message
                                        ?: "unknown"
                                    )
                        )
                    }
                }
            } finally {
                AgentExecutionGate.release()
            }
        }.start()
    }

    private fun append(line: String) {
        if (
            Looper.myLooper() !=
            Looper.getMainLooper()
        ) {
            runOnUiThread {
                append(line)
            }
            return
        }

        rememberCopyableError(line)
        if (line.startsWith("ERROR:") || line.startsWith("ACTION ERROR:") || line.startsWith("SECURITY:"))
            io.jarvis.mobile.ui.RuntimePresentation.error(line.substringAfter(":").trim())

        val kind = when {
            line.startsWith("YOU: ") ->
                MessageKind.USER
            line.startsWith("AI: ") ->
                MessageKind.ASSISTANT
            else ->
                MessageKind.SYSTEM
        }

        val visibleText = when (kind) {
            MessageKind.USER ->
                line.removePrefix("YOU: ")
            MessageKind.ASSISTANT ->
                line.removePrefix("AI: ")
            MessageKind.SYSTEM ->
                line
        }

        val bubble = TextView(this).apply {
            text = visibleText
            textSize = when (kind) {
                MessageKind.SYSTEM -> 12f
                else -> 16f
            }
            setTextColor(
                when (kind) {
                    MessageKind.SYSTEM ->
                        Color.LTGRAY
                    else ->
                        Color.WHITE
                }
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
            maxWidth = (
                resources.displayMetrics
                    .widthPixels * 0.84f
                ).toInt()

            background =
                GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(
                        when (kind) {
                            MessageKind.USER -> Color.rgb(47, 47, 47)
                            MessageKind.ASSISTANT -> Color.TRANSPARENT
                            MessageKind.SYSTEM -> Color.TRANSPARENT
                        }
                    )
                }

            setTextIsSelectable(true)
            setOnLongClickListener {
                val clipboard =
                    getSystemService(
                        CLIPBOARD_SERVICE
                    ) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        "Jarvis message",
                        visibleText
                    )
                )
                true
            }
        }

        val params =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (
                    kind ==
                    MessageKind.USER
                ) {
                    Gravity.END
                } else {
                    Gravity.START
                }
                setMargins(
                    dp(4),
                    dp(6),
                    dp(4),
                    dp(6)
                )
            }

        emptyChatHint.visibility = View.GONE
        messageContainer.addView(
            bubble,
            params
        )

        while (
            messageContainer.childCount >
            MAX_VISIBLE_MESSAGES
        ) {
            messageContainer.removeViewAt(0)
        }

        conversationScroll.post {
            conversationScroll.fullScroll(
                View.FOCUS_DOWN
            )
        }
    }

    private fun requestRuntimePermissions() {
        val wanted = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.RECORD_AUDIO
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.CAMERA
        }
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.CALL_PHONE
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.READ_CONTACTS
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 10)
    }

    override fun onPause() {
        resumedForHandsFree = false
        presentationHandler.removeCallbacks(renderPresentation)
        super.onPause()
    }

    // API 33+ uses OnBackInvokedDispatcher above. This override is solely the API 26–32 fallback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy fallback for API 26–32")
    override fun onBackPressed() {
        if (settingsOpen) closeSettings?.invoke() else super.onBackPressed()
    }

    private fun unregisterSettingsBack() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            settingsBackCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        settingsBackCallback = null
    }

    private fun stopCurrentCommand() {
        AgentCommandCancellation.cancel()
        commandGeneration.incrementAndGet()
        ConfirmationTicketGate.discard(pendingConfirmationTicket)
        pendingConfirmationTicket = null
        pendingConfirmation = null
        voice.cancelListening()
        io.jarvis.mobile.accessibility.JarvisAccessibilityService.instance?.clearGestureIndicator()
        io.jarvis.mobile.ui.RuntimePresentation.stop()
        if (VoiceForegroundService.serviceRunning || voiceModeStartRequested) {
            voiceModeStopPending = true
            voiceModeStartRequested = false
            runCatching { startService(Intent(this, VoiceForegroundService::class.java)
                .setAction(VoiceForegroundService.ACTION_STOP)) }
                .onSuccess { waitForVoiceModeStop(16) }
                .onFailure {
                    voiceModeStopPending = false
                    voiceModeButton?.text = if (VoiceForegroundService.serviceRunning) "Остановить голос" else "Голосовой режим"
                    io.jarvis.mobile.ui.RuntimePresentation.error("Остановка голосового сервиса не подтверждена")
                    append("VOICE MODE ERROR: Остановка сервиса не подтверждена")
                }
        }
    }

    override fun onDestroy() {
        if (BuildConfig.APPLICATION_ID.endsWith(".lab"))
            io.jarvis.mobile.hearing.HearingBackendWarmup.releaseIdle()
        commandGeneration.incrementAndGet()
        attachmentGeneration.incrementAndGet()
        voiceModeStopPending = false
        presentationHandler.removeCallbacks(renderPresentation)
        unregisterSettingsBack()
        closeSettings = null
        voice.destroy()
        super.onDestroy()
    }

    private enum class MessageKind {
        USER,
        ASSISTANT,
        SYSTEM
    }

    companion object {
        private const val MAX_VISIBLE_MESSAGES = 80
        private const val REQUEST_SCREEN_VISION = 42
        private const val REQUEST_ATTACHMENT = 43

        private val COPYABLE_ERROR_MARKERS = listOf(
            "ERROR:",
            "ACTION ERROR:",
            "OPENAI ERROR:",
            "MODEL ERROR:",
            "FILE ERROR:",
            "SECURITY:",
            "FAIL",
            "BLOCKED",
            "NOT_CONFIGURED",
            "UNVERIFIED"
        )

        private val CONFIRM_WORDS = setOf(
            "подтверждаю",
            "да подтверждаю",
            "да, подтверждаю",
            "подтвердить",
            "confirm"
        )
        private val CANCEL_WORDS = setOf(
            "отмена",
            "отменить",
            "не надо",
            "cancel"
        )
    }
}
