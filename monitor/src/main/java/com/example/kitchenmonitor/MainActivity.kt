package com.example.kitchenmonitor

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Kitchen monitor: watches the central hub from an Android 10 phone on the same network.
 * Tabs: screens (live state + controls), log (operations feed), report (cumulative delays).
 * It works in parallel with the hub's own pages; it does not replace them.
 */
class MainActivity : AppCompatActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val cText = Color.parseColor("#1F2A24")
    private val cGray = Color.parseColor("#5A6B61")
    private val cGreen = Color.parseColor("#2E7D32")
    private val cAmber = Color.parseColor("#C77700")
    private val cRed = Color.parseColor("#C62828")
    private val cBlue = Color.parseColor("#1565C0")
    private val cDark = Color.parseColor("#1D3B2A")

    private var host = ""
    private var pin = ""
    private var tab = 0                  // 0 screens, 1 log, 2 report
    private var logFilter = "all"
    private var period = "today"

    private var lastStatus: JSONObject? = null
    private var lastLogs: JSONObject? = null
    private var lastReport: JSONObject? = null
    private var connected = false

    private lateinit var connView: TextView
    private lateinit var noticeView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private val tabViews = ArrayList<TextView>()

    @Volatile private var busy = false
    private var active = false

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            refresh()
            ui.postDelayed(this, 2000)
        }
    }

    // ------------------------------------------------------------------ setup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        host = prefs.getString("host", "") ?: ""
        pin = prefs.getString("pin", "") ?: ""

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#F3F1EA"))
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(cDark)
        bar.setPadding(dp(14), dp(10), dp(14), dp(10))
        bar.addView(tv("مراقبة المطبخ", 18f, Color.WHITE, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        connView = tv("غير متصل", 13f, Color.parseColor("#FFB4A9"), true)
        connView.setPadding(dp(8), 0, dp(12), 0)
        bar.addView(connView)
        val gear = tv("الإعدادات", 14f, Color.WHITE, true)
        gear.setPadding(dp(10), dp(6), dp(10), dp(6))
        gear.setOnClickListener { showSettings(true) }
        bar.addView(gear)
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))

        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        val names = arrayOf("الشاشات", "السجل", "التقرير")
        for (i in names.indices) {
            val t = tv(names[i], 15f, cDark, true)
            t.gravity = Gravity.CENTER
            t.setPadding(0, dp(12), 0, dp(12))
            t.setOnClickListener { selectTab(i) }
            tabViews.add(t)
            tabs.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        root.addView(tabs, LinearLayout.LayoutParams(MATCH, WRAP))

        noticeView = tv("", 13f, cAmber, true)
        noticeView.setPadding(dp(14), dp(6), dp(14), dp(6))
        root.addView(noticeView, LinearLayout.LayoutParams(MATCH, WRAP))

        scroll = ScrollView(this)
        body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(12), dp(6), dp(12), dp(24))
        scroll.addView(body, ViewGroup.LayoutParams(MATCH, WRAP))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

        setContentView(root)
        paintTabs()
        render()
        if (host.isEmpty()) showSettings(false)
    }

    override fun onResume() {
        super.onResume()
        active = true
        ui.removeCallbacks(tick)
        ui.post(tick)
    }

    override fun onPause() {
        super.onPause()
        active = false
        ui.removeCallbacks(tick)
    }

    // ------------------------------------------------------------------ small view helpers

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun tv(text: String, size: Float = 15f, color: Int = cText, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(null, Typeface.BOLD)
        return t
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        val bg = GradientDrawable()
        bg.setColor(Color.WHITE)
        bg.cornerRadius = dp(12).toFloat()
        c.background = bg
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.setMargins(0, 0, 0, dp(10))
        c.layoutParams = lp
        return c
    }

    private fun btn(label: String, color: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.setTextColor(Color.WHITE)
        b.textSize = 13f
        b.isAllCaps = false
        val d = GradientDrawable()
        d.setColor(Color.parseColor(color))
        d.cornerRadius = dp(8).toFloat()
        b.background = d
        b.setOnClickListener { onClick() }
        return b
    }

    private fun cell(): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(0, WRAP, 1f)
        lp.setMargins(dp(3), 0, dp(3), 0)
        return lp
    }

    private fun row(): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.setPadding(0, dp(8), 0, 0)
        return r
    }

    private fun mmss(sec: Long): String {
        val s = if (sec < 0) 0L else sec
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    private fun hms(sec: Long): String {
        val s = if (sec < 0) 0L else sec
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ tabs and data

    private fun paintTabs() {
        for (i in tabViews.indices) {
            tabViews[i].setBackgroundColor(Color.parseColor(if (i == tab) "#FFFFFF" else "#E4E0D3"))
        }
    }

    private fun selectTab(i: Int) {
        tab = i
        paintTabs()
        if (i == 2) loadReport()
        refresh()
        render()
    }

    private fun refresh() {
        if (host.isEmpty() || busy) return
        busy = true
        val h = HubClient(host, pin)
        val wantLogs = tab == 1
        val filter = logFilter
        io.execute {
            val st = h.get("/api/status")
            val logs = if (wantLogs) h.get("/api/logs?limit=200&type=" + filter) else null
            ui.post {
                busy = false
                connected = st != null
                if (st != null) lastStatus = st
                if (logs != null) lastLogs = logs
                updateConn()
                render()
            }
        }
    }

    private fun loadReport() {
        if (host.isEmpty()) return
        val h = HubClient(host, pin)
        val q = rangeQuery()
        io.execute {
            val r = h.get("/api/report.json" + q)
            ui.post {
                if (r != null) lastReport = r
                if (tab == 2) render()
            }
        }
    }

    private fun rangeQuery(): String {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        val today = f.format(cal.time)
        return when (period) {
            "today" -> "?from=" + today + "&to=" + today
            "7" -> {
                cal.add(Calendar.DAY_OF_YEAR, -6)
                "?from=" + f.format(cal.time) + "&to=" + today
            }
            else -> ""
        }
    }

    private fun updateConn() {
        if (connected) {
            connView.text = "متصل"
            connView.setTextColor(Color.parseColor("#9BE7A8"))
            noticeView.text = ""
        } else {
            connView.text = "غير متصل"
            connView.setTextColor(Color.parseColor("#FFB4A9"))
            noticeView.text = if (host.isEmpty()) "" else "تعذّر الاتصال بالمركز ($host) — تأكد أن الهاتف على نفس الشبكة"
        }
    }

    private fun render() {
        val y = scroll.scrollY
        body.removeAllViews()
        if (host.isEmpty()) {
            body.addView(tv("اضغط «الإعدادات» وأدخل عنوان المركز (مثل 192.168.1.119:3000)", 16f, cGray, true))
            return
        }
        when (tab) {
            0 -> renderScreens()
            1 -> renderLogs()
            else -> renderReport()
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    // ------------------------------------------------------------------ tab 1: screens

    private fun renderScreens() {
        val d = lastStatus
        if (d == null) {
            body.addView(tv(if (connected) "جارٍ التحميل..." else "لا توجد بيانات بعد", 15f, cGray, true))
            return
        }
        val info = card()
        val db = d.optJSONObject("db")
        val count = if (db != null) db.optInt("count") else 0
        info.addView(tv("قاعدة البيانات: " + count + " صنف · نقل تلقائي بعد " + d.optInt("failoverS") + " ث · الطابور: " + (d.optJSONArray("queue")?.length() ?: 0), 13f, cGray))
        if (db != null) {
            val err = db.optString("error")
            if (err.isNotEmpty()) info.addView(tv("مشكلة في قاعدة البيانات: " + err, 13f, cRed, true))
            val warns = db.optJSONArray("warnings")
            if (warns != null) {
                for (i in 0 until warns.length()) info.addView(tv("تحذير: " + warns.optString(i), 12f, cAmber))
            }
        }
        body.addView(info)

        val screens = d.optJSONArray("screens") ?: JSONArray()
        for (i in 0 until screens.length()) {
            body.addView(screenCard(screens.getJSONObject(i), screens))
        }

        val queue = d.optJSONArray("queue") ?: JSONArray()
        val qc = card()
        qc.addView(tv("الطابور (" + queue.length() + ")", 16f, cDark, true))
        if (queue.length() == 0) {
            qc.addView(tv("فارغ", 14f, cGray))
        } else {
            for (i in 0 until queue.length()) {
                val t = queue.getJSONObject(i)
                val qty = t.optInt("qty", 1)
                qc.addView(tv("• " + t.optString("name") + (if (qty > 1) " × " + qty else "") + " — طلب " + t.optString("orderNo"), 14f))
            }
        }
        body.addView(qc)

        val ac = card()
        ac.addView(tv("أوامر عامة", 16f, cDark, true))
        val r1 = row()
        r1.addView(btn("طلب تجريبي", "#2E7D32") { sendDemoOrder() }, cell())
        r1.addView(btn("تحديث القاعدة", "#1565C0") { act("/api/reload", null) }, cell())
        ac.addView(r1)
        val r2 = row()
        r2.addView(btn("فتح صفحة المراقبة", "#5A6B61") { openBrowser("/") }, cell())
        r2.addView(btn("تصفير النظام", "#C62828") {
            AlertDialog.Builder(this)
                .setTitle("تصفير النظام؟")
                .setMessage("سيُمسح الطابور وتُفرَّغ الشاشات الثلاث. السجلات لا تُحذف.")
                .setPositiveButton("تصفير") { _, _ -> act("/api/reset", JSONObject()) }
                .setNegativeButton("إلغاء", null)
                .show()
        }, cell())
        ac.addView(r2)
        body.addView(ac)
    }

    private fun screenCard(s: JSONObject, all: JSONArray): LinearLayout {
        val id = s.optInt("screen")
        val online = s.optBoolean("online")
        val disabled = s.optBoolean("disabled")
        val phase = s.optString("phase")
        val task = s.optJSONObject("task")
        val c = card()

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(tv("شاشة " + id, 18f, cDark, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        val chipText: String
        val chipColor: Int
        if (disabled) {
            chipText = "موقوفة"
            chipColor = cAmber
        } else if (online) {
            chipText = "متصلة"
            chipColor = cGreen
        } else {
            val sil = if (s.isNull("silentS")) -1 else s.optInt("silentS")
            chipText = if (sil >= 0) "غير متصلة (" + sil + " ث)" else "لم تتصل بعد"
            chipColor = cRed
        }
        head.addView(tv(chipText, 14f, chipColor, true))
        c.addView(head)

        if (task == null) {
            c.addView(tv("خاملة — بانتظار صنف", 15f, cGray))
        } else {
            val qty = task.optInt("qty", 1)
            c.addView(tv(task.optString("name") + (if (qty > 1) " × " + qty else "") + "  ·  طلب " + task.optString("orderNo"), 16f, cText, true))
            val from = task.optInt("transferredFrom", 0)
            if (from > 0) c.addView(tv("منقول من شاشة " + from, 13f, cBlue))
            val elapsed = s.optLong("elapsedMs") / 1000
            if (phase == "alert") {
                c.addView(tv("تنبيه بانتظار الضغط على «التالي» منذ " + mmss(elapsed), 14f, if (elapsed > 60) cRed else cAmber, true))
            } else if (phase == "step") {
                val steps = task.optJSONArray("steps")
                val idx = task.optInt("step")
                val total = task.optInt("total")
                val st = steps?.optJSONObject(idx)
                val title = st?.optString("title") ?: ""
                val planned = st?.optDouble("seconds", 0.0) ?: 0.0
                c.addView(tv("الخطوة " + (idx + 1) + " من " + total + (if (title.isNotEmpty()) " — " + title else ""), 14f))
                if (planned > 0) {
                    val rem = planned - s.optLong("elapsedMs") / 1000.0
                    if (rem >= 0) {
                        c.addView(tv("المتبقي " + mmss(rem.toLong()) + " من " + mmss(planned.toLong()), 14f, cGreen, true))
                    } else {
                        c.addView(tv("تجاوز الوقت بمقدار " + mmss((-rem).toLong()), 14f, cRed, true))
                    }
                } else {
                    c.addView(tv("بدون مؤقت", 13f, cGray))
                }
            } else {
                c.addView(tv("الصورة النهائية على الشاشة", 14f, cGreen, true))
            }
        }

        val r = row()
        val hasTask = task != null
        val move = btn("نقل", "#1565C0") { showMoveDialog(id, all) }
        val tap = btn("التالي عن بُعد", "#2E7D32") {
            if (task != null) {
                AlertDialog.Builder(this)
                    .setTitle("ضغط «التالي» عن بُعد؟")
                    .setMessage("سينتقل صنف شاشة " + id + " إلى المرحلة التالية.")
                    .setPositiveButton("نعم") { _, _ ->
                        act("/api/admin/next/" + id, JSONObject().put("taskId", task.optInt("id")).put("phase", phase).put("step", task.optInt("step")))
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        }
        val power = btn(if (disabled) "تشغيل" else "إيقاف", if (disabled) "#2E7D32" else "#C77700") {
            act("/api/screen-mode", JSONObject().put("screen", id).put("enabled", disabled))
        }
        move.alpha = if (hasTask && phase != "done") 1f else 0.35f
        tap.alpha = if (hasTask) 1f else 0.35f
        r.addView(move, cell())
        r.addView(tap, cell())
        r.addView(power, cell())
        c.addView(r)
        return c
    }

    private fun showMoveDialog(from: Int, all: JSONArray) {
        val labels = ArrayList<CharSequence>()
        val targets = ArrayList<Int>()
        labels.add("إلى أول شاشة خاملة")
        targets.add(0)
        for (i in 0 until all.length()) {
            val o = all.getJSONObject(i)
            val sid = o.optInt("screen")
            if (sid != from) {
                labels.add("إلى شاشة " + sid + (if (o.optJSONObject("task") == null) " (خاملة)" else " (مشغولة)"))
                targets.add(sid)
            }
        }
        AlertDialog.Builder(this)
            .setTitle("نقل صنف شاشة " + from)
            .setItems(labels.toTypedArray()) { _, which ->
                act("/api/transfer", JSONObject().put("from", from).put("to", targets[which]))
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun sendDemoOrder() {
        val items = JSONArray()
        items.put(JSONObject().put("name", "California Roll").put("qty", 1))
        items.put(JSONObject().put("name", "Spicy Tuna Roll").put("qty", 1))
        items.put(JSONObject().put("name", "Salmon Avocado Roll").put("qty", 1))
        act("/api/orders", JSONObject().put("orderNo", "T" + (100 + (System.currentTimeMillis() % 900))).put("items", items))
    }

    private fun openBrowser(path: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://" + host + path)))
        } catch (e: Exception) {
            toast("لا يوجد متصفح لفتح الرابط")
        }
    }

    private fun arabicMessage(m: String): String {
        return when {
            m.contains("no idle") -> "لا توجد شاشة خاملة الآن"
            m.contains("busy") -> "الشاشة المطلوبة مشغولة"
            m.contains("offline") -> "الشاشة المطلوبة غير متصلة"
            m.contains("switched off") -> "الشاشة المطلوبة موقوفة"
            m.contains("no item") -> "لا يوجد صنف على هذه الشاشة"
            m.contains("finished") -> "الصنف انتهى بالفعل"
            else -> m
        }
    }

    /** Sends a control command (POST with a body, or GET when body is null) and refreshes the screen. */
    private fun act(path: String, body: JSONObject?) {
        if (host.isEmpty()) return
        val h = HubClient(host, pin)
        io.execute {
            val r = if (body == null) h.get(path) else h.post(path, body)
            ui.post {
                if (r == null) {
                    toast("تعذّر الاتصال بالمركز")
                } else if (r.optInt("_http") == 401) {
                    toast("رمز PIN غير صحيح — غيّره من الإعدادات")
                } else if (r.has("ok") && !r.optBoolean("ok")) {
                    toast(arabicMessage(r.optString("msg", "لم يتم الأمر")))
                } else {
                    toast("تم")
                }
                refresh()
            }
        }
    }

    // ------------------------------------------------------------------ tab 2: log

    private fun renderLogs() {
        val filters = arrayOf("all", "delay", "transfer", "screen")
        val names = arrayOf("الكل", "التأخيرات", "النقل", "الشاشات")
        val r = row()
        for (i in filters.indices) {
            val selected = filters[i] == logFilter
            val b = btn(names[i], if (selected) "#1D3B2A" else "#9AA59E") {
                logFilter = filters[i]
                lastLogs = null
                refresh()
                render()
            }
            r.addView(b, cell())
        }
        body.addView(r)

        val events = lastLogs?.optJSONArray("events")
        if (events == null) {
            body.addView(tv("جارٍ التحميل...", 14f, cGray))
            return
        }
        if (events.length() == 0) {
            body.addView(tv("لا توجد سجلات لهذا الفلتر", 14f, cGray))
            return
        }
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val color = when (e.optString("level")) {
                "warn" -> cAmber
                "bad" -> cRed
                else -> cText
            }
            val c = card()
            c.setPadding(dp(12), dp(8), dp(12), dp(8))
            c.addView(tv(e.optString("local"), 11f, cGray))
            c.addView(tv(e.optString("text"), 14f, color))
            body.addView(c)
        }
    }

    // ------------------------------------------------------------------ tab 3: report

    private fun renderReport() {
        val keys = arrayOf("today", "7", "all")
        val names = arrayOf("اليوم", "آخر 7 أيام", "الكل")
        val r = row()
        for (i in keys.indices) {
            val b = btn(names[i], if (keys[i] == period) "#1D3B2A" else "#9AA59E") {
                period = keys[i]
                lastReport = null
                loadReport()
                render()
            }
            r.addView(b, cell())
        }
        body.addView(r)

        val d = lastReport
        if (d == null) {
            body.addView(tv("جارٍ التحميل...", 14f, cGray))
            return
        }
        val t = d.optJSONObject("totals") ?: JSONObject()
        val sum = card()
        sum.addView(tv("الملخص", 16f, cDark, true))
        val totalSteps = t.optInt("totalSteps")
        val late = t.optInt("lateSteps")
        val pct = if (totalSteps > 0) (100 * late) / totalSteps else 0
        val lines = arrayOf(
            "أصناف مكتملة: " + t.optInt("items"),
            "متوسط زمن التحضير: " + mmss(t.optDouble("avgActiveS").toLong()),
            "إجمالي التأخير: " + hms(t.optDouble("totalDelayS").toLong()),
            "خطوات متأخرة: " + late + " / " + totalSteps + " (" + pct + "%)",
            "متوسط الاستجابة للتنبيه: " + mmss(t.optDouble("avgAckS").toLong()),
            "متوسط الانتظار في الطابور: " + mmss(t.optDouble("avgWaitS").toLong()),
            "عمليات النقل الاستثنائي: " + t.optInt("transfers"),
            "أصناف لم تكتمل: " + d.optInt("unfinished")
        )
        for (l in lines) sum.addView(tv(l, 14f))
        body.addView(sum)

        body.addView(aggCard("حسب الشاشة", d.optJSONArray("byScreen")))
        body.addView(aggCard("حسب الصنف", d.optJSONArray("byItem")))

        val steps = d.optJSONArray("bySteps")
        val sc = card()
        sc.addView(tv("أكثر الخطوات تأخيرًا", 16f, cDark, true))
        if (steps == null || steps.length() == 0) {
            sc.addView(tv("لا توجد بيانات", 14f, cGray))
        } else {
            for (i in 0 until steps.length()) {
                val s = steps.getJSONObject(i)
                val n = s.optInt("count")
                val avg = if (n > 0) (s.optDouble("actualS") / n).toLong() else 0L
                sc.addView(tv(s.optString("item") + " · خطوة " + s.optInt("no") + " (" + s.optString("title") + ")", 14f, cText, true))
                sc.addView(tv("نُفذت " + n + " مرة · متأخرة " + s.optInt("late") + " · متوسط " + mmss(avg) + " · إجمالي التأخير " + hms(s.optDouble("delayS").toLong()), 12f, if (s.optDouble("delayS") > 0) cRed else cGray))
            }
        }
        body.addView(sc)

        val q = rangeQuery()
        val rr = row()
        rr.addView(btn("التقرير الكامل", "#1565C0") { openBrowser("/report" + q) }, cell())
        rr.addView(btn("CSV الأصناف", "#5A6B61") { openBrowser("/report/items.csv" + q) }, cell())
        rr.addView(btn("CSV الخطوات", "#5A6B61") { openBrowser("/report/steps.csv" + q) }, cell())
        body.addView(rr)
    }

    private fun aggCard(title: String, arr: JSONArray?): LinearLayout {
        val c = card()
        c.addView(tv(title, 16f, cDark, true))
        if (arr == null || arr.length() == 0) {
            c.addView(tv("لا توجد بيانات", 14f, cGray))
            return c
        }
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            val items = a.optInt("items")
            val avg = if (items > 0) (a.optDouble("activeMs") / items / 1000).toLong() else 0L
            c.addView(tv(a.optString("key"), 14f, cText, true))
            c.addView(tv(items.toString() + " صنف · متوسط " + mmss(avg) + " · تأخير " + hms(a.optDouble("delayS").toLong()) + " · نقل " + a.optInt("transfers"), 12f, if (a.optDouble("delayS") > 0) cRed else cGray))
        }
        return c
    }

    // ------------------------------------------------------------------ settings

    private fun showSettings(cancelable: Boolean) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(18), dp(12), dp(18), dp(6))

        val hostIn = EditText(this)
        hostIn.hint = "عنوان المركز مثل 192.168.1.119:3000"
        hostIn.setText(host)
        hostIn.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI

        val pinIn = EditText(this)
        pinIn.hint = "رمز PIN (اتركه فارغًا إن لم يُفعَّل)"
        pinIn.setText(pin)
        pinIn.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD

        box.addView(hostIn)
        box.addView(pinIn)

        AlertDialog.Builder(this)
            .setTitle("الإعدادات")
            .setView(box)
            .setCancelable(cancelable)
            .setPositiveButton("حفظ") { _, _ ->
                host = hostIn.text.toString().trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
                pin = pinIn.text.toString().trim()
                getSharedPreferences("cfg", Context.MODE_PRIVATE).edit()
                    .putString("host", host)
                    .putString("pin", pin)
                    .apply()
                lastStatus = null
                lastLogs = null
                lastReport = null
                updateConn()
                render()
                refresh()
            }
            .show()
    }
}
