package com.fhu123.dealprompter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var searchListContainer: LinearLayout
    private lateinit var hitListContainer: LinearLayout
    private var selectedHitFilter: String = "alle"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val prefs = getSharedPreferences("dealprompter", Context.MODE_PRIVATE)
        val savedInterval = prefs.getLong("poll_interval_min", 15L)
        scheduleBackgroundWork(savedInterval, ExistingPeriodicWorkPolicy.KEEP)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        scroll.addView(root)

        statusView = TextView(this).apply {
            text = "Status: Bereit"
            setPadding(0, 0, 0, 16)
        }

        val intervalInput = EditText(this).apply {
            hint = "Prüfintervall in Minuten (min. 15)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(savedInterval.toString())
        }
        val ntfyInput = EditText(this).apply {
            hint = "ntfy-Kanal (optional, z.B. mein-kanal-123)"
            setText(prefs.getString("ntfy_topic", ""))
        }
        val saveSettingsBtn = Button(this).apply {
            text = "Einstellungen speichern"
            setOnClickListener {
                val rawMin = intervalInput.text.toString().trim().toLongOrNull() ?: 15L
                val cleanMin = maxOf(15L, rawMin)
                intervalInput.setText(cleanMin.toString())
                val topic = ntfyInput.text.toString().trim()

                prefs.edit()
                    .putLong("poll_interval_min", cleanMin)
                    .putString("ntfy_topic", topic)
                    .apply()

                scheduleBackgroundWork(cleanMin, ExistingPeriodicWorkPolicy.UPDATE)
                val msg = if (topic.isNotBlank()) "Gespeichert: alle $cleanMin Min. + ntfy" else "Gespeichert: alle $cleanMin Min."
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }

        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("kleinanzeigen", "ebay"))
        }
        val queryInput = EditText(this).apply { hint = "Suchbegriff (z.B. rx 6800 xt)" }
        val maxPriceInput = EditText(this).apply { hint = "Max. Preis in € (optional)" }
        val urlInput = EditText(this).apply { hint = "Oder fertige Filter-URL einfügen" }

        val addBtn = Button(this).apply {
            text = "Suche speichern"
            setOnClickListener {
                val platform = spinner.selectedItem.toString()
                val rawUrl = urlInput.text.toString().trim()
                val query = queryInput.text.toString().trim()
                val maxPrice = maxPriceInput.text.toString().trim()

                val finalUrl = when {
                    rawUrl.isNotBlank() -> rawUrl
                    query.isNotBlank() -> buildUrl(platform, query, maxPrice)
                    else -> return@setOnClickListener
                }
                val finalPlatform = when {
                    finalUrl.contains("ebay.de") -> "ebay"
                    finalUrl.contains("kleinanzeigen.de") -> "kleinanzeigen"
                    else -> platform
                }
                val name = query.ifBlank { "$finalPlatform-Suche" }

                saveSearch(name, finalPlatform, finalUrl)
                queryInput.text.clear()
                maxPriceInput.text.clear()
                urlInput.text.clear()
                renderLists()
                runCheckNow()
            }
        }

        val checkNowBtn = Button(this).apply {
            text = "Jetzt prüfen"
            setOnClickListener {
                statusView.text = "Status: Prüfe..."
                runCheckNow()
            }
        }

        val hitsHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 24, 0, 8)
        }
        val hitsTitle = TextView(this).apply {
            text = "Gefundene Treffer"
            textSize = 18f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearHitsBtn = Button(this).apply {
            text = "Treffer löschen"
            setOnClickListener {
                val searches = JSONArray(prefs.getString("searches", "[]"))
                for (i in 0 until searches.length()) {
                    searches.getJSONObject(i).put("initialized", false)
                }
                prefs.edit()
                    .putString("hits", "[]")
                    .putStringSet("seen_ids", emptySet())
                    .putString("searches", searches.toString())
                    .apply()
                renderLists()
                Toast.makeText(this@MainActivity, "Trefferliste geleert", Toast.LENGTH_SHORT).show()
            }
        }
        hitsHeaderRow.addView(hitsTitle)
        hitsHeaderRow.addView(clearHitsBtn)

        val filterOptions = listOf("alle", "kleinanzeigen", "ebay")
        val hitFilterSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, filterOptions)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedHitFilter = filterOptions[position]
                    renderLists()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        searchListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hitListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(statusView)
        root.addView(TextView(this).apply { text = "Einstellungen"; textSize = 18f })
        root.addView(intervalInput)
        root.addView(ntfyInput)
        root.addView(saveSettingsBtn)
        root.addView(TextView(this).apply { text = "\nNeue Suche"; textSize = 18f })
        root.addView(spinner)
        root.addView(queryInput)
        root.addView(maxPriceInput)
        root.addView(urlInput)
        root.addView(addBtn)
        root.addView(checkNowBtn)
        root.addView(TextView(this).apply { text = "\nAktive Suchen"; textSize = 18f })
        root.addView(searchListContainer)
        root.addView(hitsHeaderRow)
        root.addView(hitFilterSpinner)
        root.addView(hitListContainer)

        setContentView(scroll)
        renderLists()
    }

    override fun onResume() {
        super.onResume()
        renderLists()
    }

    private fun buildUrl(platform: String, query: String, maxPrice: String): String {
        return if (platform == "kleinanzeigen") {
            val slug = query.lowercase().replace(Regex("[^a-z0-9äöüß]+"), "-").trim('-')
            val pricePart = if (maxPrice.isNotBlank()) "preis:0:$maxPrice/" else ""
            "https://www.kleinanzeigen.de/s-${pricePart}${slug}/k0"
        } else {
            val enc = URLEncoder.encode(query, "UTF-8")
            val pricePart = if (maxPrice.isNotBlank()) "&_udhi=$maxPrice" else ""
            "https://www.ebay.de/sch/i.html?_nkw=$enc&_sop=10$pricePart"
        }
    }

    private fun saveSearch(name: String, platform: String, url: String) {
        val prefs = getSharedPreferences("dealprompter", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("searches", "[]"))
        arr.put(JSONObject().apply {
            put("name", name)
            put("platform", platform)
            put("url", url)
            put("initialized", false)
        })
        prefs.edit().putString("searches", arr.toString()).apply()
    }

    private fun deleteSearch(index: Int) {
        val prefs = getSharedPreferences("dealprompter", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("searches", "[]"))
        val next = JSONArray()
        for (i in 0 until arr.length()) if (i != index) next.put(arr.getJSONObject(i))
        prefs.edit().putString("searches", next.toString()).apply()
        renderLists()
    }

    private fun renderLists() {
        val prefs = getSharedPreferences("dealprompter", Context.MODE_PRIVATE)
        statusView.text = "Status: ${prefs.getString("last_status", "Bereit")}"

        val searches = JSONArray(prefs.getString("searches", "[]"))
        searchListContainer.removeAllViews()
        for (i in 0 until searches.length()) {
            val s = searches.getJSONObject(i)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val tv = TextView(this).apply {
                text = "[${s.getString("platform")}] ${s.getString("name")}"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val del = Button(this).apply {
                text = "X"
                setOnClickListener { deleteSearch(i) }
            }
            row.addView(tv)
            row.addView(del)
            searchListContainer.addView(row)
        }

        val hits = JSONArray(prefs.getString("hits", "[]"))
        hitListContainer.removeAllViews()
        var shown = 0
        for (i in hits.length() - 1 downTo 0) {
            val h = hits.getJSONObject(i)
            val platform = h.getString("platform")
            if (selectedHitFilter != "alle" && platform != selectedHitFilter) continue
            shown++
            val tv = TextView(this).apply {
                text = "[$platform] ${h.getString("title")} (${h.getString("price")})"
                setPadding(0, 16, 0, 16)
                setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(h.getString("url"))))
                }
            }
            hitListContainer.addView(tv)
        }
        if (shown == 0) {
            hitListContainer.addView(TextView(this).apply { text = "Keine Treffer für diesen Filter." })
        }
    }

    private fun scheduleBackgroundWork(intervalMinutes: Long, policy: ExistingPeriodicWorkPolicy) {
        val req = PeriodicWorkRequestBuilder<CheckWorker>(maxOf(15L, intervalMinutes), TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "dealprompter_check", policy, req
        )
    }

    private fun runCheckNow() {
        val req = OneTimeWorkRequestBuilder<CheckWorker>().build()
        val wm = WorkManager.getInstance(this)
        wm.enqueue(req)
        wm.getWorkInfoByIdLiveData(req.id).observe(this) { info ->
            if (info != null && info.state.isFinished) {
                renderLists()
            }
        }
    }
}
