package com.jng.beltzelur

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private val navy = Color.parseColor("#0B2545")
    private val ice = Color.parseColor("#EEF3F8")
    private val ink = Color.parseColor("#13203A")
    private val muted = Color.parseColor("#5E6B80")
    private val blue = Color.parseColor("#1D5FD1")

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4)

    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var modelChip: TextView
    private var loadId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = navy

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ice) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(navy)
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }
        header.addView(text("Beltzelur", 26f, Color.WHITE, bold = true))
        status = text("", 13f, Color.parseColor("#AFC2DE"))
        header.addView(status)

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        modelChip = chip("") { pickModel() }
        chips.addView(modelChip)
        chips.addView(chip("Actualizar") { load() })
        chips.addView(chip("Avisos") { alertSettings() })
        chips.addView(chip("+ Zona") { addSpot() })
        header.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        root.addView(header)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(28)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 && !Alerts.canNotify(this)) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        Alerts.schedule(this)
        load()
    }

    override fun onDestroy() {
        super.onDestroy()
        pool.shutdownNow()
    }

    // ---------- Carga y pintado ----------

    private fun load() {
        val id = ++loadId
        val spots = Store.spots(this)
        val model = Store.model(this)
        modelChip.text = "Modelo: " + SnowApi.label(model) + " ▾"
        status.text = "Cargando previsión…"
        list.removeAllViews()
        if (spots.isEmpty()) {
            list.addView(text("No hay zonas. Pulsa «+ Zona» para añadir una.", 15f, muted))
            status.text = ""
            return
        }
        var pending = spots.size
        var errors = 0
        for (spot in spots) {
            val card = card()
            list.addView(card)
            card.addView(titleRow(spot, null))
            card.addView(text("Cargando…", 13f, muted))
            pool.execute {
                val res = runCatching { SnowApi.fetch(spot, model) }
                main.post {
                    if (id != loadId || isFinishing) return@post
                    card.removeAllViews()
                    res.onSuccess { fillCard(card, spot, it) }
                    res.onFailure {
                        errors++
                        card.addView(titleRow(spot, null))
                        card.addView(text("No se pudo cargar: ${it.message ?: "error de red"}", 13f, Color.parseColor("#B3261E")))
                    }
                    pending--
                    if (pending == 0) {
                        val hora = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
                        status.text = if (errors == 0) "Actualizado a las $hora · datos de Open-Meteo"
                        else "Actualizado a las $hora · $errors zona(s) con error"
                    }
                }
            }
        }
    }

    private fun fillCard(card: LinearLayout, spot: Spot, days: List<Day>) {
        val window = Store.days(this)
        val threshold = Store.threshold(this)
        val limit = LocalDate.now().plusDays(window.toLong() - 1)
        val inWindow = days.filter { !LocalDate.parse(it.date).isAfter(limit) }
        val total = inWindow.sumOf { it.snowCm ?: 0.0 }

        card.addView(titleRow(spot, total))

        val next = days.firstOrNull { (it.snowCm ?: 0.0) >= 1.0 }
        val summary = if (next == null) "Sin nieve prevista en ${days.size} días"
        else "Próxima nevada: ${shortDate(next.date)} · ${cm(next.snowCm ?: 0.0)}"
        card.addView(text(summary, 14f, if (next == null) muted else ink).apply { setPadding(0, dp(2), 0, dp(8)) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        days.forEachIndexed { i, d -> row.addView(dayColumn(d, i, threshold, LocalDate.parse(d.date).isAfter(limit))) }
        card.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })

        card.setOnLongClickListener { spotOptions(spot); true }
    }

    private fun titleRow(spot: Spot, total: Double?): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(text(spot.name, 18f, ink, bold = true))
        left.addView(text("${spot.alt} m", 13f, muted))
        row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        if (total != null) {
            val w = Store.days(this)
            val badge = text("${cm(total)}\nen $w días", 13f, if (total >= 1) Color.WHITE else muted, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = round(if (total >= 1) blue else Color.parseColor("#E3E9F1"), 10)
            }
            row.addView(badge)
        }
        return row
    }

    private fun dayColumn(d: Day, index: Int, threshold: Int, outside: Boolean): View {
        val date = LocalDate.parse(d.date)
        val snow = d.snowCm ?: 0.0
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            alpha = if (outside) 0.55f else 1f
        }
        val wd = if (index == 0) "hoy" else date.dayOfWeek.getDisplayName(TextStyle.SHORT, ES).trimEnd('.')
        col.addView(text(wd, 12f, muted))
        col.addView(text("${date.dayOfMonth}", 15f, ink, bold = true))

        val (bg, fg) = when {
            snow >= 15 -> Pair(Color.parseColor("#0B3D91"), Color.WHITE)
            snow >= threshold -> Pair(blue, Color.WHITE)
            snow >= 1 -> Pair(Color.parseColor("#9CC3F5"), ink)
            snow > 0 -> Pair(Color.parseColor("#D6E6FB"), ink)
            else -> Pair(Color.parseColor("#E9EDF2"), muted)
        }
        val snowTxt = when {
            d.snowCm == null -> "–"
            snow == 0.0 -> "0"
            snow < 1 -> "<1"
            else -> "${snow.roundToInt()}"
        }
        col.addView(text(snowTxt, 17f, fg, bold = true).apply {
            gravity = Gravity.CENTER
            background = round(bg, 8)
            setPadding(0, dp(6), 0, dp(6))
        }, LinearLayout.LayoutParams(dp(50), -2).apply { topMargin = dp(4); bottomMargin = dp(4) })
        col.addView(text("cm", 11f, muted))

        val tmin = d.tMin?.roundToInt()?.toString() ?: "–"
        val tmax = d.tMax?.roundToInt()?.toString() ?: "–"
        col.addView(text("$tmin/$tmax°", 12f, ink))
        if (d.prob != null) col.addView(text("${d.prob}%", 11f, muted))
        if (d.freezeMin != null) col.addView(text("0° ${d.freezeMin}", 11f, muted))
        return col
    }

    // ---------- Diálogos ----------

    private fun pickModel() {
        val keys = SnowApi.MODELS.keys.toList()
        val names = keys.map { SnowApi.label(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Modelo meteorológico")
            .setSingleChoiceItems(names, keys.indexOf(Store.model(this))) { dlg, which ->
                Store.setModel(this, keys[which])
                dlg.dismiss()
                load()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun alertSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val on = CheckBox(this).apply { text = "Avisos activados (revisa cada 6 h)"; isChecked = Store.alertsOn(this@MainActivity) }
        val thr = numberField(Store.threshold(this))
        val days = numberField(Store.days(this))
        box.addView(on)
        box.addView(text("Avisar si un día nieva al menos (cm):", 14f, ink).apply { setPadding(0, dp(10), 0, 0) })
        box.addView(thr)
        box.addView(text("Vigilar los próximos (días, 1-16):", 14f, ink).apply { setPadding(0, dp(10), 0, 0) })
        box.addView(days)
        box.addView(text("Usa el modelo elegido arriba. Solo avisa una vez por zona y día.", 12f, muted).apply { setPadding(0, dp(8), 0, 0) })

        fun save() {
            val t = thr.text.toString().toIntOrNull()?.coerceIn(1, 200) ?: 5
            val d = days.text.toString().toIntOrNull()?.coerceIn(1, 16) ?: 10
            Store.setAlerts(this, t, d, on.isChecked)
            Alerts.schedule(this)
        }

        AlertDialog.Builder(this)
            .setTitle("Avisos de nieve")
            .setView(box)
            .setPositiveButton("Guardar") { _, _ -> save(); load() }
            .setNeutralButton("Comprobar ahora") { _, _ ->
                save()
                if (!Alerts.canNotify(this)) toast("Activa los permisos de notificación de la app")
                toast("Comprobando…")
                pool.execute {
                    val r = runCatching { Alerts.check(applicationContext) }
                    main.post {
                        r.onSuccess { toast(if (it == 0) "Sin avisos nuevos" else "$it aviso(s) nuevos") }
                        r.onFailure { toast("Error: ${it.message}") }
                        load()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun addSpot() {
        val input = EditText(this).apply {
            hint = "Ej.: Aizkorri, Irati, Valdezcaray…"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this)
            .setTitle("Añadir zona")
            .setView(box)
            .setPositiveButton("Buscar") { _, _ ->
                val q = input.text.toString().trim()
                if (q.length < 2) return@setPositiveButton
                toast("Buscando…")
                pool.execute {
                    val r = runCatching { SnowApi.search(q) }
                    main.post {
                        r.onSuccess { if (it.isEmpty()) toast("No se ha encontrado «$q»") else chooseResult(it) }
                        r.onFailure { toast("Error: ${it.message}") }
                    }
                }
            }
            .setNeutralButton("Zonas por defecto") { _, _ ->
                Store.resetSpots(this); load()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun chooseResult(results: List<Place>) {
        val names = results.map { "${it.name} (${it.elev} m)\n${it.detail}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Elige el lugar")
            .setItems(names) { _, which ->
                val p = results[which]
                askAltitude("Altitud para ${p.name}", p.elev) { alt ->
                    val list = Store.spots(this).toMutableList()
                    list.add(Spot("u" + System.currentTimeMillis(), p.name, p.lat, p.lon, alt))
                    Store.saveSpots(this, list)
                    load()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun spotOptions(spot: Spot) {
        val all = Store.spots(this)
        val idx = all.indexOfFirst { it.id == spot.id }
        AlertDialog.Builder(this)
            .setTitle(spot.name)
            .setItems(arrayOf("Cambiar altitud", "Subir", "Bajar", "Borrar")) { _, which ->
                val list = all.toMutableList()
                when (which) {
                    0 -> askAltitude("Altitud de ${spot.name}", spot.alt) { alt ->
                        list[idx] = spot.copy(alt = alt); Store.saveSpots(this, list); load()
                    }
                    1 -> if (idx > 0) { list.add(idx - 1, list.removeAt(idx)); Store.saveSpots(this, list); load() }
                    2 -> if (idx < list.size - 1) { list.add(idx + 1, list.removeAt(idx)); Store.saveSpots(this, list); load() }
                    3 -> { list.removeAt(idx); Store.saveSpots(this, list); load() }
                }
            }
            .show()
    }

    private fun askAltitude(title: String, current: Int, done: (Int) -> Unit) {
        val f = numberField(current)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(text("La previsión se ajusta a esta altura (m). Para una cima, pon la de la cima.", 13f, muted))
            addView(f)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Guardar") { _, _ -> done(f.text.toString().toIntOrNull()?.coerceIn(0, 5000) ?: current) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- Utilidades de interfaz ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun round(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(Color.WHITE, 14)
        elevation = dp(1).toFloat()
        setPadding(dp(14), dp(12), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    private fun chip(label: String, onClick: () -> Unit) = text(label, 14f, Color.WHITE, bold = true).apply {
        background = round(Color.parseColor("#1E3A63"), 18)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        minHeight = dp(40)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun numberField(value: Int) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(value.toString())
        setSelection(text.length)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
