package com.openjarvis.jarvis

import android.Manifest
import android.app.Activity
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
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** What Jarvis can do on the phone. Every function runs on a worker thread. */
class PhoneTools(
    private val activity: Activity,
    private val askPermission: (String) -> Unit,
) {
    private val ctx: Context get() = activity
    private val br = Locale.forLanguageTag("pt-BR")

    fun run(name: String, a: JSONObject): String = when (name) {
        "status_celular" -> status()
        "ler_notificacoes" -> notifications(a.optInt("limite", 15))
        "buscar_contato" -> contacts(a.optString("nome"))
        "ler_sms" -> readSms(a.optInt("limite", 5))
        "agenda" -> agenda(a.optInt("dias", 1))
        "ligar" -> call(a.opt("numero"))
        "enviar_sms" -> sendSms(a.opt("numero"), a.optString("texto"))
        "mensagem_whatsapp" -> whatsapp(a.opt("numero"), a.optString("texto"))
        "postar" -> post(a.optString("rede"), a.optString("texto"))
        "abrir" -> open(a.optString("app_ou_link"))
        "rota" -> navigate(a.optString("destino"))
        "lanterna" -> torch(a.optBoolean("ligar", true))
        "volume" -> volume(a.optString("tipo", "music"), a.optInt("nivel", 7))
        "alarme" -> alarm(a.optInt("hora", -1), a.optInt("minuto", 0), a.optString("nome", "Jarvis"))
        "timer" -> timer(a.optInt("segundos", 0), a.optString("nome", "Jarvis"))
        "localizacao" -> location()
        else -> throw ToolError("Ferramenta desconhecida: $name")
    }

    // ---------------------------------------------------------------- helpers

    private fun need(permission: String, what: String) {
        if (ctx.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            askPermission(permission)
            throw ToolError("Preciso da permissão de $what. Pedi agora na tela: toque em Permitir e peça de novo.")
        }
    }

    private fun start(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            throw ToolError("Nenhum app do celular abre isso.")
        }
    }

    private fun view(uri: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))

    private fun enc(text: String): String = Uri.encode(text)

    // ------------------------------------------------------------------ read

    private fun status(): String {
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return "Não consegui ler a bateria."
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
        return "bateria ${level * 100 / scale}%, ${if (plugged) "carregando" else "na bateria"}, temperatura $temp°C"
    }

    private fun notifications(limit: Int): String {
        val items = NotificationReader.recent(limit.coerceIn(1, 40))
            ?: run {
                activity.runOnUiThread { (activity as? MainActivity)?.offerNotificationAccess() }
                throw ToolError("Preciso do acesso às notificações. Mostrei o aviso na tela.")
            }
        return items.joinToString("\n").ifEmpty { "Nenhuma notificação." }
    }

    private fun contacts(name: String): String {
        need(Manifest.permission.READ_CONTACTS, "contatos")
        val query = Logic.fold(name.trim())
        if (query.isEmpty()) throw ToolError("Falta o nome.")
        val found = linkedSetOf<String>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext() && found.size < 10) {
                val contact = c.getString(0) ?: continue
                if (Logic.fold(contact).contains(query)) found.add("$contact: ${c.getString(1)}")
            }
        }
        return found.joinToString("\n").ifEmpty { "Nenhum contato encontrado com \"$name\"." }
    }

    private fun readSms(limit: Int): String {
        need(Manifest.permission.READ_SMS, "ler SMS")
        val format = SimpleDateFormat("dd/MM HH:mm", br)
        val lines = mutableListOf<String>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            null, null, "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && lines.size < limit.coerceIn(1, 20)) {
                lines.add("${format.format(Date(c.getLong(2)))} de ${c.getString(0)}: ${c.getString(1)}")
            }
        }
        return lines.joinToString("\n").ifEmpty { "Nenhum SMS." }
    }

    private fun agenda(days: Int): String {
        need(Manifest.permission.READ_CALENDAR, "agenda")
        val start = System.currentTimeMillis()
        val end = start + days.coerceIn(1, 14) * 24L * 3600 * 1000
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(start.toString()).appendPath(end.toString()).build()
        val format = SimpleDateFormat("EEE dd/MM HH:mm", br)
        val lines = mutableListOf<String>()
        ctx.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
            null, null, "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && lines.size < 20) {
                val whenText = if (c.getInt(2) == 1) "dia todo" else format.format(Date(c.getLong(1)))
                lines.add("$whenText: ${c.getString(0)}")
            }
        }
        return lines.joinToString("\n").ifEmpty { "Nada na agenda." }
    }

    private fun location(): String {
        need(Manifest.permission.ACCESS_COARSE_LOCATION, "localização")
        val manager = ctx.getSystemService(LocationManager::class.java)
        var best: Location? = null
        for (provider in manager.getProviders(true)) {
            val loc = try { manager.getLastKnownLocation(provider) } catch (e: SecurityException) { null }
            if (loc != null && (best == null || loc.time > best.time)) best = loc
        }
        val loc = best ?: return "Sem localização recente. Ative a localização e abra o mapa uma vez."
        val address = runCatching {
            @Suppress("DEPRECATION")
            Geocoder(ctx, br).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.getAddressLine(0)
        }.getOrNull()
        return listOfNotNull(address, "latitude ${loc.latitude}, longitude ${loc.longitude}").joinToString("; ")
    }

    // ------------------------------------------------------------------- act

    private fun call(number: Any?): String {
        val n = Logic.normalizeNumber(number)
        need(Manifest.permission.CALL_PHONE, "fazer ligações")
        start(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + enc(n))))
        return "Ligando para $n."
    }

    private fun sendSms(number: Any?, text: String): String {
        val n = Logic.normalizeNumber(number)
        if (text.isBlank()) throw ToolError("Mensagem vazia.")
        need(Manifest.permission.SEND_SMS, "enviar SMS")
        val sms = if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        sms.sendMultipartTextMessage(n, null, sms.divideMessage(text), null, null)
        return "SMS enviado para $n."
    }

    private fun whatsapp(number: Any?, text: String): String {
        val n = Logic.normalizeNumber(number).removePrefix("+")
        view("https://wa.me/$n" + if (text.isNotBlank()) "?text=" + enc(text) else "")
        return "Conversa do WhatsApp aberta com a mensagem; falta tocar em enviar."
    }

    private fun post(network: String, text: String): String {
        if (text.isBlank()) throw ToolError("Texto vazio.")
        when (Logic.fold(network.trim())) {
            "x", "twitter" -> view("https://x.com/intent/post?text=" + enc(text))
            "whatsapp" -> view("https://wa.me/?text=" + enc(text))
            "telegram" -> try {
                view("tg://msg?text=" + enc(text))
            } catch (e: ToolError) {
                share(text)
            }
            else -> {
                share(text)
                return "Abri o menu Compartilhar com o texto; escolha a rede e publique."
            }
        }
        return "Postagem aberta no $network com o texto; falta tocar em publicar."
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        start(Intent.createChooser(send, "Publicar com"))
    }

    private fun open(target: String): String {
        val wanted = Logic.fold(target.trim())
        if (wanted.isEmpty()) throw ToolError("Falta o nome do app.")
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val match = apps.firstOrNull { Logic.fold(it.loadLabel(pm).toString()) == wanted }
            ?: apps.firstOrNull { Logic.fold(it.loadLabel(pm).toString()).contains(wanted) }
        if (match != null) {
            val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
                ?: throw ToolError("Não consegui abrir ${match.loadLabel(pm)}.")
            start(intent)
            return "Abri ${match.loadLabel(pm)}."
        }
        val link = APP_LINKS[wanted]
            ?: target.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: ("https://www.google.com/search?q=" + enc(target))
        view(link)
        return "Abri $target."
    }

    private fun navigate(destination: String): String {
        if (destination.isBlank()) throw ToolError("Falta o destino.")
        try {
            view("google.navigation:q=" + enc(destination))
        } catch (e: ToolError) {
            view("geo:0,0?q=" + enc(destination))
        }
        return "Rota para $destination aberta."
    }

    private fun torch(on: Boolean): String {
        val manager = ctx.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: throw ToolError("Este celular não tem lanterna.")
        manager.setTorchMode(id, on)
        return if (on) "Lanterna ligada." else "Lanterna desligada."
    }

    private fun volume(kind: String, level: Int): String {
        val stream = when (kind) {
            "music", "musica", "midia" -> AudioManager.STREAM_MUSIC
            "ring", "toque" -> AudioManager.STREAM_RING
            "alarm", "alarme" -> AudioManager.STREAM_ALARM
            "notification", "notificacao" -> AudioManager.STREAM_NOTIFICATION
            "call", "chamada" -> AudioManager.STREAM_VOICE_CALL
            else -> throw ToolError("Tipo de volume inválido.")
        }
        val audio = ctx.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(stream)
        val value = (level.coerceIn(0, 15) * max / 15.0).roundToInt()
        try {
            audio.setStreamVolume(stream, value, AudioManager.FLAG_SHOW_UI)
        } catch (e: SecurityException) {
            throw ToolError("O modo Não perturbe impede mudar esse volume.")
        }
        return "Volume de $kind em ${level.coerceIn(0, 15)} de 15."
    }

    private fun alarm(hour: Int, minute: Int, label: String): String {
        if (hour !in 0..23 || minute !in 0..59) throw ToolError("Horário inválido.")
        start(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
        )
        return "Alarme criado para %02d:%02d.".format(hour, minute)
    }

    private fun timer(seconds: Int, label: String): String {
        if (seconds !in 1..86_400) throw ToolError("Tempo inválido.")
        start(
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
        )
        return "Timer de $seconds segundos iniciado."
    }

    companion object {
        val NEEDS_CONFIRMATION = setOf("ligar", "enviar_sms", "postar")

        private val APP_LINKS = mapOf(
            "whatsapp" to "https://wa.me/",
            "instagram" to "https://www.instagram.com/",
            "facebook" to "https://www.facebook.com/",
            "tiktok" to "https://www.tiktok.com/",
            "x" to "https://x.com/",
            "twitter" to "https://x.com/",
            "youtube" to "https://www.youtube.com/",
            "spotify" to "spotify:",
            "telegram" to "tg://",
            "claude" to "https://claude.ai/",
        )

        private fun schema(props: JSONObject = JSONObject(), vararg required: String): JSONObject =
            JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required.toList()))

        private fun str(description: String? = null) =
            JSONObject().put("type", "string").also { if (description != null) it.put("description", description) }

        private fun int(description: String? = null) =
            JSONObject().put("type", "integer").also { if (description != null) it.put("description", description) }

        private fun tool(name: String, description: String, input: JSONObject) =
            JSONObject().put("name", name).put("description", description).put("input_schema", input)

        fun definitions(): JSONArray = JSONArray()
            .put(tool("status_celular", "Bateria e carga do celular.", schema()))
            .put(tool("ler_notificacoes", "Lê as notificações recentes (WhatsApp, Instagram, e-mail...).", schema(JSONObject().put("limite", int()))))
            .put(tool("buscar_contato", "Procura um contato pelo nome e devolve o número.", schema(JSONObject().put("nome", str()), "nome")))
            .put(tool("ler_sms", "Lê os SMS recebidos, do mais novo para o mais antigo.", schema(JSONObject().put("limite", int()))))
            .put(tool("agenda", "Compromissos da agenda do celular a partir de agora.", schema(JSONObject().put("dias", int("quantos dias olhar (1 = hoje)")))))
            .put(tool("ligar", "Faz uma ligação telefônica.", schema(JSONObject().put("numero", str()), "numero")))
            .put(tool("enviar_sms", "Envia um SMS de verdade.", schema(JSONObject().put("numero", str()).put("texto", str()), "numero", "texto")))
            .put(tool("mensagem_whatsapp", "Abre o WhatsApp na conversa com o número, com a mensagem já escrita (o usuário toca em enviar).", schema(JSONObject().put("numero", str()).put("texto", str()), "numero")))
            .put(tool("postar", "Abre a postagem pronta: rede 'x', 'telegram', 'whatsapp' ou outra (Instagram, Facebook, LinkedIn: abre o menu Compartilhar).", schema(JSONObject().put("rede", str()).put("texto", str()), "rede", "texto")))
            .put(tool("abrir", "Abre um app pelo nome (Spotify, Instagram, Câmera...) ou um link.", schema(JSONObject().put("app_ou_link", str()), "app_ou_link")))
            .put(tool("rota", "Abre a rota até um destino no mapa.", schema(JSONObject().put("destino", str()), "destino")))
            .put(tool("lanterna", "Liga ou desliga a lanterna.", schema(JSONObject().put("ligar", JSONObject().put("type", "boolean")))))
            .put(tool("volume", "Ajusta o volume de 0 a 15. tipo: music, ring, alarm, notification ou call.", schema(JSONObject().put("tipo", str()).put("nivel", int()), "nivel")))
            .put(tool("alarme", "Cria um alarme no relógio.", schema(JSONObject().put("hora", int()).put("minuto", int()).put("nome", str()), "hora")))
            .put(tool("timer", "Inicia um timer (contagem regressiva).", schema(JSONObject().put("segundos", int()).put("nome", str()), "segundos")))
            .put(tool("localizacao", "Endereço aproximado de onde o celular está.", schema()))
            .put(JSONObject().put("type", "web_search_20260318").put("name", "web_search").put("max_uses", 3))
    }
}
