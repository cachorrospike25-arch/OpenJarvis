package com.openjarvis.jarvis.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Small helpers to build the screens in code (no extra libraries in the app). */
object Ui {
    val BG = Color.rgb(5, 7, 13)
    val CARD = Color.rgb(15, 22, 36)
    val TEXT = Color.rgb(230, 241, 255)
    val MUTED = Color.rgb(138, 160, 184)
    val ACCENT = Color.rgb(34, 211, 238)
    val WARN = Color.rgb(251, 191, 36)
    val DANGER = Color.rgb(248, 113, 113)
    val OK = Color.rgb(74, 222, 128)
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (stroke > 0) setStroke(stroke, strokeColor)
}

/** A screen with a back arrow, a title and a scrolling column. Returns the column. */
fun Activity.page(title: String): LinearLayout {
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Ui.BG)
        fitsSystemWindows = true
    }
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(16), dp(8))
    }
    bar.addView(TextView(this).apply {
        text = "←"
        textSize = 24f
        setTextColor(Ui.ACCENT)
        setPadding(dp(12), dp(4), dp(16), dp(4))
        contentDescription = "Voltar"
        setOnClickListener { finish() }
    })
    bar.addView(TextView(this).apply {
        text = title
        textSize = 20f
        setTextColor(Ui.TEXT)
        typeface = Typeface.DEFAULT_BOLD
    })
    root.addView(bar)
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(4), dp(16), dp(32))
    }
    root.addView(ScrollView(this).apply { addView(column) }, LinearLayout.LayoutParams(-1, 0, 1f))
    setContentView(root)
    return column
}

fun ViewGroup.label(s: CharSequence, size: Float = 15f, color: Int = Ui.TEXT, bold: Boolean = false, top: Int = 6): TextView {
    val t = TextView(context).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
        setPadding(0, context.dp(top), 0, context.dp(2))
        setTextIsSelectable(false)
    }
    addView(t)
    return t
}

fun ViewGroup.heading(s: String) = label(s, 17f, Ui.ACCENT, bold = true, top = 18)

fun ViewGroup.button(text: String, primary: Boolean = false, danger: Boolean = false, onClick: (View) -> Unit): Button {
    val b = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = 15f
        setTextColor(if (primary) Ui.BG else if (danger) Ui.DANGER else Ui.TEXT)
        background = rounded(if (primary) Ui.ACCENT else Ui.CARD, context.dp(12).toFloat(), if (primary) 0 else context.dp(1), if (danger) Ui.DANGER else Color.rgb(40, 55, 80))
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
        setOnClickListener(onClick)
    }
    addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(8) })
    return b
}

/** A row of small buttons. */
fun ViewGroup.buttons(vararg items: Pair<String, (View) -> Unit>): LinearLayout {
    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    for ((text, click) in items) {
        row.addView(Button(context).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setTextColor(if (text.startsWith("Apagar") || text.startsWith("Recusar")) Ui.DANGER else Ui.TEXT)
            background = rounded(Color.rgb(24, 34, 52), context.dp(10).toFloat())
            setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener(click)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = context.dp(6); topMargin = context.dp(6) })
    }
    addView(row)
    return row
}

fun ViewGroup.card(build: LinearLayout.() -> Unit): LinearLayout {
    val c = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Ui.CARD, context.dp(14).toFloat())
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(14))
    }
    c.build()
    addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(10) })
    return c
}

fun ViewGroup.toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
    val s = Switch(context).apply {
        this.text = text
        textSize = 15f
        setTextColor(Ui.TEXT)
        isChecked = checked
        setPadding(0, context.dp(10), 0, context.dp(10))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }
    addView(s, LinearLayout.LayoutParams(-1, -2))
    return s
}

fun ViewGroup.slider(max: Int, value: Int, onChange: (Int) -> Unit): SeekBar {
    val s = SeekBar(context).apply {
        this.max = max
        progress = value
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }
    addView(s, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(4) })
    return s
}

fun Context.field(hint: String, initial: String = "", multiline: Boolean = false, secret: Boolean = false): EditText =
    EditText(this).apply {
        this.hint = hint
        setText(initial)
        setTextColor(Ui.TEXT)
        setHintTextColor(Ui.MUTED)
        textSize = 15f
        inputType = when {
            secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        if (multiline) {
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
    }

fun Context.dialog(title: String, message: CharSequence, yes: String = "OK", no: String? = "Cancelar", onYes: () -> Unit = {}) {
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(yes) { _, _ -> onYes() }
        .apply { if (no != null) setNegativeButton(no, null) }
        .show()
}

/** A dialog with text fields; [onOk] gets their values. */
fun Context.form(title: String, fields: List<EditText>, note: String? = null, ok: String = "Salvar", onOk: (List<String>) -> Unit) {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), 0)
    }
    if (note != null) box.label(note, 13f, Ui.MUTED)
    fields.forEach { box.addView(it) }
    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title)
        .setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton(ok) { _, _ -> onOk(fields.map { it.text.toString() }) }
        .setNegativeButton("Cancelar", null)
        .show()
}
