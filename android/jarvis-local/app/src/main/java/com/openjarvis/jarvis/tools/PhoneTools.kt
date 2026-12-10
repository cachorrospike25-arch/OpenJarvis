package com.openjarvis.jarvis.tools

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.R
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.SimpleTool
import com.openjarvis.jarvis.core.Text
import com.openjarvis.jarvis.core.ToolError
import com.openjarvis.jarvis.core.ToolRegistry
import com.openjarvis.jarvis.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Opens other apps. Android lets an app open screens from the background
 * only when it is the default assistant, has "Sobrepor a outros apps", or is
 * on screen. Otherwise Jarvis posts a notification to finish with one tap,
 * and says so, instead of pretending it worked.
 */
class Launcher(private val context: Context) {
    @Volatile
    var foreground = false

    /** Set while the assistant overlay is showing: it can open apps. */
    @Volatile
    var assistant: ((Intent) -> Unit)? = null

    val canOpenFromBackground: Boolean get() = Settings.canDrawOverlays(context) || JarvisApp.isDefaultAssistant(context)

    /** Returns null when it opened, or a sentence telling the user to tap the notification. */
    fun open(intent: Intent, what: String): String? {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assistant?.let {
            it(intent)
            return null
        }
        if (foreground || canOpenFromBackground) {
            try {
                context.startActivity(intent)
                return null
            } catch (e: ActivityNotFoundException) {
                throw ToolError("Nenhum app do celular abre isso.")
            } catch (e: SecurityException) {
                // Fall through to the notification.
            }
        }
        val pi = PendingIntent.getActivity(context, what.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        context.getSystemService(NotificationManager::class.java).notify(
            50 + (what.hashCode() and 0xff),
            Notification.Builder(context, JarvisApp.CHANNEL_ACTIONS)
                .setSmallIcon(R.drawable.ic_notificacao)
                .setContentTitle("Toque para concluir")
                .setContentText(what)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .build(),
        )
        return "Deixei uma notificação: toque nela para $what. (O Android só me deixa abrir apps sozinho se eu for o assistente padrão.)"
    }
}

/** What Jarvis can do on the phone. All of it works without internet, except routes and links. */
object PhoneTools {
    private val br = Locale.forLanguageTag("pt-BR")

    private val APP_LINKS = mapOf(
        "whatsapp" to "https://wa.me/", "instagram" to "https://www.instagram.com/", "facebook" to "https://www.facebook.com/",
        "tiktok" to "https://www.tiktok.com/", "x" to "https://x.com/", "twitter" to "https://x.com/",
        "youtube" to "https://www.youtube.com/", "spotify" to "spotify:", "telegram" to "tg://",
    )

    fun register(registry: ToolRegistry, ctx: Context, launcher: Launcher, needPermission: (String, String) -> Unit) {
        fun need(permission: String, what: String) {
            if (ctx.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                needPermission(permission, what)
                throw ToolError("Preciso da permissão de $what. Abra o Jarvis e toque em Permitir; depois peça de novo.")
            }
        }

        fun open(intent: Intent, what: String, done: String): String = launcher.open(intent, what) ?: done

        fun view(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri))

        registry.add(SimpleTool("status_celular", "Bateria do celular e se está carregando.") { status(ctx) })

        registry.add(
            SimpleTool(
                "buscar_contato", "Procura um contato pelo nome e devolve o número.",
                listOf(Param("nome", "string", required = true)),
                describeWith = { "procurar o contato ${it.optString("nome")}" },
            ) { a ->
                need(Manifest.permission.READ_CONTACTS, "contatos")
                contacts(ctx, a.optString("nome"))
            },
        )

        registry.add(
            SimpleTool(
                "agenda", "Compromissos da agenda a partir de agora.",
                listOf(Param("dias", "integer", "quantos dias olhar (1 = hoje)")),
                describeWith = { "ver a agenda de ${it.optInt("dias", 1)} dia(s)" },
            ) { a ->
                need(Manifest.permission.READ_CALENDAR, "agenda")
                agenda(ctx, a.optInt("dias", 1))
            },
        )

        registry.add(
            SimpleTool(
                "ligar", "Faz uma ligação telefônica (pede confirmação).",
                listOf(Param("numero", "string", required = true)),
                kind = Kind.ACT, confirm = true,
                describeWith = { "ligar para ${it.optString("numero")}" },
            ) { a ->
                val n = Text.normalizeNumber(a.optString("numero"))
                need(Manifest.permission.CALL_PHONE, "fazer ligações")
                open(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(n))), "ligar para $n", "Ligando para $n.")
            },
        )

        registry.add(
            SimpleTool(
                "enviar_sms", "Abre o SMS com a mensagem escrita (o usuário toca em enviar).",
                listOf(Param("numero", "string", required = true), Param("texto", "string", required = true)),
                kind = Kind.ACT,
                describeWith = { "escrever um SMS para ${it.optString("numero")}" },
            ) { a ->
                val n = Text.normalizeNumber(a.optString("numero"))
                val text = a.optString("texto").ifBlank { throw ToolError("Mensagem vazia.") }
                open(
                    Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(n))).putExtra("sms_body", text),
                    "enviar o SMS para $n", "Abri o SMS para $n com a mensagem; falta só tocar em enviar.",
                )
            },
        )

        registry.add(
            SimpleTool(
                "mensagem_whatsapp", "Abre o WhatsApp com a mensagem escrita (o usuário toca em enviar).",
                listOf(Param("numero", "string"), Param("texto", "string", required = true)),
                kind = Kind.ACT,
                describeWith = { "escrever no WhatsApp" },
            ) { a ->
                val raw = a.optString("numero")
                val n = if (raw.isBlank()) "" else Text.normalizeNumber(raw).removePrefix("+")
                val text = a.optString("texto")
                open(view("https://wa.me/$n?text=" + Uri.encode(text)), "enviar a mensagem no WhatsApp", "Abri o WhatsApp com a mensagem; falta só tocar em enviar.")
            },
        )

        registry.add(
            SimpleTool(
                "postar", "Abre a postagem pronta: rede x, telegram, whatsapp ou outra (abre o Compartilhar).",
                listOf(Param("rede", "string", required = true), Param("texto", "string", required = true)),
                kind = Kind.ACT,
                describeWith = { "preparar a postagem no ${it.optString("rede")}" },
            ) { a ->
                val text = a.optString("texto").ifBlank { throw ToolError("Texto vazio.") }
                val intent = when (Text.fold(a.optString("rede").trim())) {
                    "x", "twitter" -> view("https://x.com/intent/post?text=" + Uri.encode(text))
                    "whatsapp" -> view("https://wa.me/?text=" + Uri.encode(text))
                    "telegram" -> view("tg://msg?text=" + Uri.encode(text))
                    else -> Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Publicar com")
                }
                open(intent, "publicar o texto", "Abri a postagem com o texto; falta só tocar em publicar.")
            },
        )

        registry.add(
            SimpleTool(
                "abrir", "Abre um app pelo nome (Spotify, Câmera...) ou um link.",
                listOf(Param("app_ou_link", "string", required = true)),
                kind = Kind.ACT,
                describeWith = { "abrir ${it.optString("app_ou_link")}" },
            ) { a -> openApp(ctx, a.optString("app_ou_link"), ::open) },
        )

        registry.add(
            SimpleTool(
                "rota", "Abre a rota até um destino no mapa.",
                listOf(Param("destino", "string", required = true)),
                kind = Kind.ACT,
                describeWith = { "abrir a rota até ${it.optString("destino")}" },
            ) { a ->
                val dest = a.optString("destino").ifBlank { throw ToolError("Falta o destino.") }
                open(view("geo:0,0?q=" + Uri.encode(dest)), "ver a rota até $dest", "Abri o mapa com $dest.")
            },
        )

        registry.add(
            SimpleTool(
                "lanterna", "Liga ou desliga a lanterna.",
                listOf(Param("ligar", "boolean")),
                kind = Kind.ACT,
                describeWith = { if (it.optBoolean("ligar", true)) "ligar a lanterna" else "desligar a lanterna" },
            ) { a -> torch(ctx, a.optBoolean("ligar", true)) },
        )

        registry.add(
            SimpleTool(
                "volume", "Ajusta o volume de 0 a 15. tipo: musica, toque, alarme ou notificacao.",
                listOf(Param("nivel", "integer", required = true), Param("tipo", "string")),
                kind = Kind.ACT,
                describeWith = { "mudar o volume para ${it.optInt("nivel")}" },
            ) { a -> volume(ctx, a.optString("tipo", "musica"), a.optInt("nivel", 7)) },
        )

        registry.add(
            SimpleTool(
                "alarme", "Cria um alarme no relógio.",
                listOf(Param("hora", "integer", required = true), Param("minuto", "integer"), Param("nome", "string")),
                kind = Kind.ACT,
                describeWith = { "criar um alarme para %02d:%02d".format(it.optInt("hora"), it.optInt("minuto")) },
            ) { a ->
                val h = a.optInt("hora", -1)
                val m = a.optInt("minuto", 0)
                if (h !in 0..23 || m !in 0..59) throw ToolError("Horário inválido.")
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("nome", "Jarvis").ifBlank { "Jarvis" })
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                open(intent, "criar o alarme das %02d:%02d".format(h, m), "Alarme criado para %02d:%02d.".format(h, m))
            },
        )

        registry.add(
            SimpleTool(
                "timer", "Inicia um timer (contagem regressiva).",
                listOf(Param("segundos", "integer", required = true), Param("nome", "string")),
                kind = Kind.ACT,
                describeWith = { "iniciar um timer de ${duration(it.optInt("segundos"))}" },
            ) { a ->
                val s = a.optInt("segundos", 0)
                if (s !in 1..86_400) throw ToolError("Tempo inválido.")
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, s)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("nome", "Jarvis").ifBlank { "Jarvis" })
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                open(intent, "iniciar o timer de ${duration(s)}", "Timer de ${duration(s)} iniciado.")
            },
        )

        registry.add(
            SimpleTool("localizacao", "Onde o celular está (endereço aproximado).", describeWith = { "ver a localização" }) {
                need(Manifest.permission.ACCESS_COARSE_LOCATION, "localização")
                location(ctx)
            },
        )
    }

    fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { if (it == 1) "1 hora" else "$it horas" },
            m.takeIf { it > 0 }?.let { if (it == 1) "1 minuto" else "$it minutos" },
            s.takeIf { it > 0 }?.let { if (it == 1) "1 segundo" else "$it segundos" },
        ).joinToString(" e ")
    }

    private fun status(ctx: Context): String {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return "Não consegui ler a bateria."
        val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return "A bateria está em ${level * 100 / scale}%" + if (plugged) " e carregando." else "."
    }

    private fun contacts(ctx: Context, name: String): String {
        val query = Text.fold(name.trim())
        if (query.isEmpty()) throw ToolError("Falta o nome.")
        val found = linkedSetOf<String>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext() && found.size < 8) {
                val contact = c.getString(0) ?: continue
                if (Text.fold(contact).contains(query)) found.add("$contact: ${c.getString(1)}")
            }
        }
        return found.joinToString("\n").ifEmpty { "Nenhum contato com \"$name\"." }
    }

    private fun agenda(ctx: Context, days: Int): String {
        val start = System.currentTimeMillis()
        val end = start + days.coerceIn(1, 14) * 24L * 3600 * 1000
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(start.toString()).appendPath(end.toString()).build()
        val format = SimpleDateFormat("EEE dd/MM HH:mm", br)
        val lines = mutableListOf<String>()
        ctx.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
            null, null, "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && lines.size < 12) {
                val whenText = if (c.getInt(2) == 1) "dia todo" else format.format(Date(c.getLong(1)))
                lines.add("$whenText: ${c.getString(0)}")
            }
        }
        return lines.joinToString("\n").ifEmpty { "Nada na agenda." }
    }

    private fun location(ctx: Context): String {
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
        val loc = best ?: return "Não tenho localização recente. Ative a localização e abra o mapa uma vez."
        val address = runCatching {
            @Suppress("DEPRECATION")
            Geocoder(ctx, br).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.getAddressLine(0)
        }.getOrNull()
        return address ?: "latitude %.5f, longitude %.5f (sem internet não sei o endereço)".format(loc.latitude, loc.longitude)
    }

    private fun torch(ctx: Context, on: Boolean): String {
        val manager = ctx.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: throw ToolError("Este celular não tem lanterna.")
        try {
            manager.setTorchMode(id, on)
        } catch (e: Exception) {
            throw ToolError("A câmera está em uso; não consegui mexer na lanterna.")
        }
        return if (on) "Lanterna ligada." else "Lanterna desligada."
    }

    private fun volume(ctx: Context, kind: String, level: Int): String {
        val stream = when (Text.fold(kind)) {
            "toque", "ring", "campainha" -> AudioManager.STREAM_RING
            "alarme", "alarm" -> AudioManager.STREAM_ALARM
            "notificacao", "notification" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        val audio = ctx.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(stream)
        val wanted = level.coerceIn(0, 15)
        try {
            audio.setStreamVolume(stream, (wanted * max / 15.0).roundToInt(), AudioManager.FLAG_SHOW_UI)
        } catch (e: SecurityException) {
            throw ToolError("O modo Não perturbe não deixa mudar esse volume.")
        }
        return "Volume em $wanted de 15."
    }

    private fun openApp(ctx: Context, target: String, open: (Intent, String, String) -> String): String {
        val wanted = Text.fold(target.trim())
        if (wanted.isEmpty()) throw ToolError("Falta o nome do app.")
        val unsafe = Regex("^\\s*(javascript|intent|file|content|data):", RegexOption.IGNORE_CASE)
        if (unsafe.containsMatchIn(target)) throw ToolError("Esse tipo de link eu não abro.")
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val match = apps.firstOrNull { Text.fold(it.loadLabel(pm).toString()) == wanted }
            ?: apps.firstOrNull { Text.fold(it.loadLabel(pm).toString()).contains(wanted) }
        if (match != null) {
            val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
                ?: throw ToolError("Não consegui abrir ${match.loadLabel(pm)}.")
            val label = match.loadLabel(pm).toString()
            return open(intent, "abrir $label", "Abri $label.")
        }
        val link = APP_LINKS[wanted] ?: target.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: throw ToolError("Não achei o app \"$target\" no celular.")
        return open(Intent(Intent.ACTION_VIEW, Uri.parse(link)), "abrir $target", "Abri $target.")
    }

    /** Asks for a permission from the screen, or leaves a notification that opens it. */
    fun permissionNotification(ctx: Context, permission: String, what: String) {
        val intent = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_PERMISSION, permission)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(ctx, permission.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ctx.getSystemService(NotificationManager::class.java).notify(
            70 + (permission.hashCode() and 0xf),
            Notification.Builder(ctx, JarvisApp.CHANNEL_ACTIONS)
                .setSmallIcon(R.drawable.ic_notificacao)
                .setContentTitle("O Jarvis precisa de permissão")
                .setContentText("Toque para permitir: $what")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build(),
        )
    }
}
