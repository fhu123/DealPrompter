package com.fhu123.dealprompter

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class CheckWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("dealprompter", Context.MODE_PRIVATE)
        val searches = JSONArray(prefs.getString("searches", "[]"))
        val seen = prefs.getStringSet("seen_ids", mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        val hits = JSONArray(prefs.getString("hits", "[]"))

        val time = SimpleDateFormat("HH:mm:ss", Locale.GERMANY).format(Date())
        if (searches.length() == 0) {
            prefs.edit().putString("last_status", "$time – Keine aktiven Suchen").apply()
            return Result.success()
        }

        var changed = false
        val statusParts = mutableListOf<String>()

        for (i in 0 until searches.length()) {
            val s = searches.getJSONObject(i)
            val platform = s.getString("platform")
            val name = s.optString("name", platform)
            val url = s.getString("url")
            val initialized = s.optBoolean("initialized", false)

            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "de-DE,de;q=0.9")
                    .build()

                var httpCode = 0
                val html = client.newCall(req).execute().use { resp ->
                    httpCode = resp.code
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }

                if (html == null) {
                    statusParts.add("$name: HTTP $httpCode")
                    continue
                }

                val found = if (platform == "kleinanzeigen") parseKleinanzeigen(html) else parseEbay(html)
                statusParts.add("$name: ${found.size} gefunden")

                for (item in found) {
                    val id = item.getString("id")
                    if (seen.add(id)) {
                        changed = true
                        hits.put(item)
                        if (initialized) {
                            sendNotification(
                                platform,
                                item.getString("title"),
                                item.getString("price"),
                                item.getString("url"),
                                id.hashCode()
                            )
                        }
                    }
                }
                if (!initialized && found.isNotEmpty()) {
                    s.put("initialized", true)
                    changed = true
                }
            } catch (e: Exception) {
                statusParts.add("$name: Fehler (${e.javaClass.simpleName})")
            }
        }

        val editor = prefs.edit()
        editor.putString("last_status", "$time – ${statusParts.joinToString(" | ")}")

        if (changed) {
            val trimmedHits = JSONArray()
            val start = maxOf(0, hits.length() - 80)
            for (i in start until hits.length()) trimmedHits.put(hits.getJSONObject(i))

            editor
                .putString("searches", searches.toString())
                .putStringSet("seen_ids", seen)
                .putString("hits", trimmedHits.toString())
        }
        editor.apply()
        return Result.success()
    }

    private fun parseKleinanzeigen(html: String): List<JSONObject> {
        val doc = Jsoup.parse(html)
        val list = mutableListOf<JSONObject>()
        for (ad in doc.select("article.aditem")) {
            val adId = ad.attr("data-adid")
            val link = ad.selectFirst("a.ellipsis") ?: ad.selectFirst("h2 a") ?: continue
            if (adId.isBlank()) continue
            val href = link.attr("href")
            val fullUrl = if (href.startsWith("/")) "https://www.kleinanzeigen.de$href" else href
            val price = ad.selectFirst(".aditem-main--middle--price-shipping--price")?.text() ?: ""
            list.add(JSONObject().apply {
                put("id", "ka_$adId")
                put("platform", "kleinanzeigen")
                put("title", link.text())
                put("price", price)
                put("url", fullUrl)
            })
        }
        return list
    }

    private fun parseEbay(html: String): List<JSONObject> {
        val doc = Jsoup.parse(html)
        val list = mutableListOf<JSONObject>()
        for (li in doc.select("li.s-item")) {
            val link = li.selectFirst("a.s-item__link") ?: continue
            val title = li.selectFirst(".s-item__title")?.text() ?: continue
            if (title.isBlank() || title.lowercase().startsWith("shop on ebay")) continue
            val cleanUrl = link.attr("href").substringBefore("?")
            val price = li.selectFirst(".s-item__price")?.text() ?: ""
            list.add(JSONObject().apply {
                put("id", "eb_${cleanUrl.hashCode()}")
                put("platform", "ebay")
                put("title", title)
                put("price", price)
                put("url", cleanUrl)
            })
        }
        return list
    }

    private fun sendNotification(platform: String, title: String, price: String, url: String, notifId: Int) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "deals_channel"
        val channel = NotificationChannel(channelId, "Neue Deals", NotificationManager.IMPORTANCE_HIGH)
        nm.createNotificationChannel(channel)

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val pi = PendingIntent.getActivity(
            applicationContext, notifId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tag = if (platform == "kleinanzeigen") "Kleinanzeigen" else "eBay"
        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("[$tag] $title")
            .setContentText(price.ifBlank { "Neues Inserat gefunden" })
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        nm.notify(notifId, notif)
    }
}
