package com.openjarvis.jarvis

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import com.openjarvis.jarvis.core.Brain
import com.openjarvis.jarvis.core.BrainMode
import com.openjarvis.jarvis.core.ClaudeEngine
import com.openjarvis.jarvis.core.ClaudeSettings
import com.openjarvis.jarvis.core.ConnectorConfig
import com.openjarvis.jarvis.core.ConnectorTool
import com.openjarvis.jarvis.core.Gate
import com.openjarvis.jarvis.core.JarvisTools
import com.openjarvis.jarvis.core.McpClient
import com.openjarvis.jarvis.core.RemoteTool
import com.openjarvis.jarvis.core.Sealer
import com.openjarvis.jarvis.core.Skill
import com.openjarvis.jarvis.core.SkillBook
import com.openjarvis.jarvis.core.SkillVersion
import com.openjarvis.jarvis.core.ToolRegistry
import com.openjarvis.jarvis.core.UrlHttp
import com.openjarvis.jarvis.core.Web
import com.openjarvis.jarvis.llm.Bundled
import com.openjarvis.jarvis.llm.ModelManager
import com.openjarvis.jarvis.service.SkillScheduler
import com.openjarvis.jarvis.store.Db
import com.openjarvis.jarvis.store.Keys
import com.openjarvis.jarvis.store.Settings
import com.openjarvis.jarvis.tools.Launcher
import com.openjarvis.jarvis.tools.NetTools
import com.openjarvis.jarvis.tools.PhoneTools
import com.openjarvis.jarvis.ui.SkillsActivity
import com.openjarvis.jarvis.voice.Ears
import com.openjarvis.jarvis.voice.Speaker
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Everything Jarvis keeps alive while the app process runs. */
class JarvisApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var db: Db
        private set
    lateinit var gate: Gate
        private set
    lateinit var skills: SkillBook
        private set
    lateinit var brain: Brain
        private set
    lateinit var claude: ClaudeEngine
        private set
    lateinit var models: ModelManager
        private set
    lateinit var launcher: Launcher
        private set
    lateinit var connectors: ConnectorHub
        private set
    val registry = ToolRegistry()

    val speaker: Speaker by lazy { Speaker(this, settings) }
    val ears: Ears by lazy { Ears(this, settings) }

    /** The chat screen asks for permissions when it is open. */
    @Volatile
    var permissionAsker: ((String) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        channels()
        settings = Settings(this)
        com.openjarvis.jarvis.llm.Guard.install(this, settings)
        db = Db(this, Sealer { Keys.get() })
        gate = Gate(db.log)
        skills = SkillBook(db.skills)
        launcher = Launcher(this)
        models = ModelManager(this, settings)
        PhoneTools.register(registry, this, launcher) { permission, what ->
            permissionAsker?.invoke(permission) ?: PhoneTools.permissionNotification(this, permission, what)
        }
        NetTools.register(registry, this, launcher, settings, db.logins, Web(UrlHttp()) { settings.webSearch }) { permission, what ->
            permissionAsker?.invoke(permission) ?: PhoneTools.permissionNotification(this, permission, what)
        }
        JarvisTools.register(registry, db.memories, skills, gate, ::skillProposed)
        connectors = ConnectorHub(this)
        connectors.refreshTools()
        claude = ClaudeEngine({ claudeSettings() }, registry, gate, db.memories)
        brain = Brain(
            { models.get() }, registry, gate, db.memories, skills,
            cloud = { claude },
            mode = { BrainMode.of(settings.brainMode) },
            hasLocalModel = { models.installed != null },
            rules = { settings.rules },
        )
        // Prepare the instructions right after the model loads (on its own thread: no lock waits).
        models.onLoaded = { thread(name = "jarvis-aquecer") { runCatching { brain.warmUp() } } }
        SkillScheduler.reschedule(this)
        // The APK with the AI inside: unpack it once, then load it.
        if (Bundled.pending(this)) {
            thread(name = "jarvis-ia-embutida") {
                Bundled.install(this, settings)
                preloadLocalModel()
                bundledDone?.invoke()
            }
        }
    }

    /** The chat screen refreshes when the built-in AI is ready. */
    @Volatile
    var bundledDone: (() -> Unit)? = null

    private fun skillProposed(v: SkillVersion, skill: Skill) {
        val pi = PendingIntent.getActivity(
            this, 3, Intent(this, SkillsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        getSystemService(NotificationManager::class.java).notify(
            90,
            Notification.Builder(this, CHANNEL_ACTIONS)
                .setSmallIcon(R.drawable.ic_notificacao)
                .setContentTitle("Nova habilidade esperando aprovação")
                .setContentText("\"${skill.name}\": toque para ler e aprovar.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LISTEN, "Jarvis ouvindo", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Aviso fixo enquanto o Jarvis escuta \"Ei, Jarvis\". O Android exige este aviso."
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ACTIONS, "Ações e confirmações", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Perguntas de confirmação e ações para concluir com um toque."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOAD, "Downloads de modelos", NotificationManager.IMPORTANCE_LOW),
        )
    }

    // ----------------------------------------------------------- Claude key

    @Volatile
    private var claudeKey: String? = null

    @Volatile
    private var claudeKeyRead = false

    /** The Claude API key, decrypted once and kept in memory while the app runs. */
    fun claudeKey(): String? {
        if (!claudeKeyRead) {
            claudeKey = settings.claudeKeySealed?.let { db.open(it) }?.takeIf { it.isNotBlank() }
            claudeKeyRead = true
        }
        return claudeKey
    }

    fun setClaudeKey(key: String?) {
        val k = key?.trim()?.takeIf { it.isNotEmpty() }
        settings.claudeKeySealed = k?.let { db.seal(it) }
        claudeKey = k
        claudeKeyRead = true
        claude.reset()
    }

    fun claudeSettings(): ClaudeSettings? = claudeKey()?.let {
        ClaudeSettings(it, settings.claudeModel, settings.webSearch, TimeZone.getDefault().id, settings.rules)
    }

    /** Loads the phone's model in advance only when it is the brain in use. */
    fun preloadLocalModel() {
        if (brain.activeBrain() == "local") models.preload()
    }

    /** New rules: the next answer already follows them. */
    fun rulesChanged() {
        brain.forgetModel()
        claude.reset()
    }

    /** Erases everything Jarvis learned and stored on this phone. */
    fun wipeAll() {
        setClaudeKey(null)
        brain.forgetModel()
        db.wipe()
        Keys.destroy()
        connectors.refreshTools()
        cacheDir.resolve("llm").deleteRecursively()
        SkillScheduler.reschedule(this)
    }

    companion object {
        const val CHANNEL_LISTEN = "ouvindo"
        const val CHANNEL_ACTIONS = "acoes"
        const val CHANNEL_DOWNLOAD = "downloads"

        fun of(context: Context) = context.applicationContext as JarvisApp

        fun isDefaultAssistant(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = context.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) return rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
            }
            val current = AndroidSettings.Secure.getString(context.contentResolver, "voice_interaction_service") ?: return false
            return current.startsWith(context.packageName + "/")
        }
    }
}

/** The connectors the user added, and the tools they give Jarvis. */
class ConnectorHub(private val app: JarvisApp) {
    private val clients = ConcurrentHashMap<String, McpClient>()
    private val http = UrlHttp()

    fun list(): List<ConnectorConfig> = app.db.connectors()

    fun save(cfg: ConnectorConfig) {
        app.db.saveConnector(cfg)
        clients.remove(cfg.id)
        refreshTools()
    }

    fun delete(id: String) {
        app.db.deleteConnector(id)
        clients.remove(id)
        refreshTools()
    }

    fun refreshTools() {
        val tools = runCatching { list() }.getOrDefault(emptyList()).flatMap { cfg ->
            cfg.tools.filter { it.on }.map { remote -> ConnectorTool(cfg, remote, http) { client(cfg) } }
        }
        app.registry.setConnectorTools(tools)
    }

    private fun client(cfg: ConnectorConfig) = clients.getOrPut(cfg.id) { McpClient(cfg.url, cfg.token, http) }

    /** Connects to an MCP server and returns its name and tools (network; worker thread). */
    fun discover(url: String, token: String): Pair<String, List<RemoteTool>> {
        val c = McpClient(url, token, http)
        val name = c.connect()
        val tools = c.listTools()
        // Only the first 12 start visible: a long list makes the local model slow and confused.
        return name to tools.mapIndexed { i, t -> t.copy(on = i < MAX_VISIBLE) }
    }

    companion object {
        const val MAX_VISIBLE = 12
    }
}
