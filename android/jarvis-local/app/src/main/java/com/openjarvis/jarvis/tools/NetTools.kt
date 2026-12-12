package com.openjarvis.jarvis.tools

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.R
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.Login
import com.openjarvis.jarvis.core.LoginStore
import com.openjarvis.jarvis.core.Logins
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.SimpleTool
import com.openjarvis.jarvis.core.Text
import com.openjarvis.jarvis.core.ToolError
import com.openjarvis.jarvis.core.ToolRegistry
import com.openjarvis.jarvis.core.Web
import com.openjarvis.jarvis.store.Settings as JarvisSettings

/** Internet, VPN and logins: the tools added in version 4.0. */
object NetTools {
    fun register(
        registry: ToolRegistry,
        ctx: Context,
        launcher: Launcher,
        settings: JarvisSettings,
        logins: LoginStore,
        web: Web,
        needPermission: (String, String) -> Unit,
    ) {
        registry.add(
            SimpleTool(
                "pesquisar", "Pesquisa na internet e devolve os primeiros resultados (título, site e trecho).",
                listOf(Param("consulta", "string", "o que pesquisar", required = true)),
                describeWith = { "pesquisar \"${it.optString("consulta")}\" na internet" },
            ) { a -> web.search(a.optString("consulta")) },
        )
        registry.add(
            SimpleTool(
                "ler_site", "Lê o texto de uma página da internet.",
                listOf(Param("url", "string", "endereço começando com https://", required = true)),
                describeWith = { "ler o site ${it.optString("url")}" },
            ) { a -> web.page(a.optString("url")) },
        )
        registry.add(
            SimpleTool(
                "previsao_tempo", "Tempo agora e nos próximos dias. Sem cidade, usa a localização do celular.",
                listOf(Param("cidade", "string")),
                describeWith = { "ver a previsão do tempo" },
            ) { a ->
                val city = a.optString("cidade").trim()
                if (city.isNotEmpty()) return@SimpleTool web.weather(city)
                if (ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    needPermission(Manifest.permission.ACCESS_COARSE_LOCATION, "localização")
                    throw ToolError("Diga a cidade, ou permita a localização no Jarvis e peça de novo.")
                }
                val loc = lastLocation(ctx) ?: throw ToolError("Não tenho sua localização agora. Diga a cidade.")
                web.weather(null, loc.latitude, loc.longitude)
            },
        )
        registry.add(
            SimpleTool(
                "vpn", "VPN do celular: status (se está ligada), ligar ou desligar (abre o app de VPN escolhido).",
                listOf(Param("acao", "string", "status, ligar ou desligar")),
                kind = Kind.ACT,
                describeWith = { "mexer na VPN (${it.optString("acao", "status")})" },
            ) { a ->
                val on = Vpn.active(ctx)
                when (Text.fold(a.optString("acao", "status"))) {
                    "ligar", "ativar", "conectar" -> if (on) "A VPN já está ligada." else Vpn.open(ctx, settings, launcher, "ligar")
                    "desligar", "desativar", "desconectar" -> if (!on) "A VPN já está desligada." else Vpn.open(ctx, settings, launcher, "desligar")
                    else -> if (on) "A VPN está ligada." else "A VPN está desligada."
                }
            },
        )
        registry.add(
            SimpleTool(
                "entrar_no_app", "Abre um app ou site com o login que o usuário guardou no Jarvis. A senha nunca aparece para você.",
                listOf(Param("app", "string", "nome do app ou site", required = true)),
                kind = Kind.ACT,
                describeWith = { "entrar no ${it.optString("app")} com o seu login" },
            ) { a ->
                val said = a.optString("app")
                val login = Logins.match(logins.list(), said)
                    ?: throw ToolError("Não tenho login guardado para \"$said\". Guarde em Menu › Logins.")
                LoginHelper.notify(ctx, login)
                val tail = "Na notificação do Jarvis tem Copiar usuário e Copiar senha; a área de transferência se limpa sozinha em 1 minuto."
                val intent = LoginHelper.launchIntent(ctx, login) ?: return@SimpleTool "Não achei o app ${login.app} instalado. $tail"
                launcher.open(intent, "abrir ${login.app}")?.let { "$it $tail" } ?: "Abri o ${login.app}. $tail"
            },
        )
    }

    private fun lastLocation(ctx: Context): Location? {
        val manager = ctx.getSystemService(LocationManager::class.java)
        var best: Location? = null
        for (provider in manager.getProviders(true)) {
            val loc = try {
                manager.getLastKnownLocation(provider)
            } catch (e: SecurityException) {
                null
            }
            if (loc != null && (best == null || loc.time > best.time)) best = loc
        }
        return best
    }
}

/** Android does not let one app switch another app's VPN on: Jarvis sees it and opens the right app. */
object Vpn {
    fun active(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }.getOrDefault(false)

    fun appName(ctx: Context, pkg: String?): String? = pkg?.let {
        runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(it, 0)).toString() }.getOrNull()
    }

    /** Opens the chosen VPN app (or Android's VPN settings) and says what to tap. */
    fun open(ctx: Context, settings: JarvisSettings, launcher: Launcher, what: String): String {
        val pkg = settings.vpnApp
        val intent = pkg?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
        val name = appName(ctx, pkg)
        if (intent != null && name != null) {
            return launcher.open(intent, "$what a VPN no $name") ?: "Abri o $name: toque em ${if (what == "ligar") "conectar" else "desconectar"}."
        }
        return launcher.open(Intent(Settings.ACTION_VPN_SETTINGS), "$what a VPN")
            ?: "Abri as configurações de VPN do Android. Para eu abrir direto o seu app de VPN, escolha ele em Menu › Internet e VPN."
    }
}

/** The login notification: open the app, copy the user, copy the password. */
object LoginHelper {
    const val ACTION_COPY = "com.openjarvis.jarvis.COPIAR_LOGIN"
    const val EXTRA_ID = "id"
    const val EXTRA_FIELD = "campo"
    private const val NOTIFICATION = 70

    fun launchIntent(ctx: Context, login: Login): Intent? {
        if (login.app.startsWith("https://")) return Intent(Intent.ACTION_VIEW, android.net.Uri.parse(login.app))
        val pm = ctx.packageManager
        login.pkg?.let { p -> pm.getLaunchIntentForPackage(p)?.let { return it } }
        val wanted = Text.fold(login.app)
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val match = apps.firstOrNull { Text.fold(it.loadLabel(pm).toString()) == wanted }
            ?: apps.firstOrNull { Text.fold(it.loadLabel(pm).toString()).contains(wanted) }
        return match?.let { pm.getLaunchIntentForPackage(it.activityInfo.packageName) }
    }

    private fun copyAction(ctx: Context, login: Login, field: String, title: String): Notification.Action {
        val i = Intent(ctx, LoginReceiver::class.java).setAction(ACTION_COPY).putExtra(EXTRA_ID, login.id).putExtra(EXTRA_FIELD, field)
        val pi = PendingIntent.getBroadcast(ctx, (login.id * 2 + if (field == "senha") 1 else 0).toInt(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_notificacao), title, pi)
        // The phone must be unlocked to copy (Android 12+).
        if (Build.VERSION.SDK_INT >= 31) b.setAuthenticationRequired(true)
        return b.build()
    }

    fun notify(ctx: Context, login: Login) {
        val n = Notification.Builder(ctx, JarvisApp.CHANNEL_ACTIONS)
            .setSmallIcon(R.drawable.ic_notificacao)
            .setContentTitle("Login: ${login.app}")
            .setContentText("Toque em copiar e cole no app.")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(ctx, JarvisApp.CHANNEL_ACTIONS).setSmallIcon(R.drawable.ic_notificacao).setContentTitle("Login guardado no Jarvis").build(),
            )
            .addAction(copyAction(ctx, login, "usuario", "Copiar usuário"))
            .addAction(copyAction(ctx, login, "senha", "Copiar senha"))
            .setTimeoutAfter(10 * 60 * 1000L)
            .setAutoCancel(false)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIFICATION, n)
    }

    /** Copies one field, marked as sensitive (Android hides its preview), and clears it after a minute. */
    fun copy(ctx: Context, text: String, label: String) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
        }
        cm.setPrimaryClip(clip)
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                val now = cm.primaryClip
                if (now != null && now.description.label == label) {
                    if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, 60_000L)
    }
}

class LoginReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != LoginHelper.ACTION_COPY) return
        val app = JarvisApp.of(context)
        val login = app.db.logins.list().firstOrNull { it.id == intent.getLongExtra(LoginHelper.EXTRA_ID, -1) } ?: return
        val password = intent.getStringExtra(LoginHelper.EXTRA_FIELD) == "senha"
        LoginHelper.copy(context, if (password) login.password else login.user, if (password) "Senha do Jarvis" else "Usuário do Jarvis")
        if (Build.VERSION.SDK_INT < 33) {
            android.widget.Toast.makeText(context, if (password) "Senha copiada" else "Usuário copiado", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
