package com.fhu123.dealprompter

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CheckWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("dealprompter", Context.MODE_PRIVATE)
        val searches = JSONArray(prefs.getString("searches", "[]"))
        val seen = prefs.getStringSet("seen_ids", mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        val hits = JSONArray(prefs.getString("hits", "[]"))
        val ntfyTopic = prefs.getString("ntfy_topic", "")?.trim() ?: ""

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
                // Desktop-UA nur für Kleinanzeigen; eBay bekommt den echten nativen Android-UA
                val useDesktopUa = (platform == "kleinanzeigen")
                val html = fetchWithWebView(url, useDesktopUa)
                if (html.isNullOrBlank()) {
                    statusParts.add("$name: Timeout/Leer")
                    continue
                }

                val found = if (platform == "kleinanzeigen") parseKleinanzeigen(html) else parseEbay(html)
                if (found.isEmpty()) {
                    val pageTitle = Jsoup.parse(html).title().take(35)
                    statusParts.add("$name: 0 ($pageTitle)")
                } else {
                    statusParts.add("$name: ${found.size} gefunden")
                }

                for (item in found) {
                    val id = item.getString("id")
                    if (seen.add(id)) {
                        changed = true
                        hits.put(item)
                        if (initialized) {
                            val title = item.getString("title")
                            val price = item.getString("price")
                            val itemUrl = item.getString("url")
                            sendNotification(platform, title, price, itemUrl, id.hashCode())
                            if (ntfyTopic.isNotBlank()) {
                                sendNtfy(ntfyTopic, platform, title, price, itemUrl)
                            }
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
            val perPlatform = mutableMapOf<String, MutableList<JSONObject>>()
            for (i in 0 until hits.length()) {
                val obj = hits.getJSONObject(i)
                val p = obj.optString("platform", "other")
                perPlatform.getOrPut(p) { mutableListOf() }.add(obj)
            }
            val trimmedHits = JSONArray()
            for ((_, list) in perPlatform) {
                val start = maxOf(0, list.size - 50)
                for (i in start until list.size) trimmedHits.put(list[i])
            }

            editor
                .putString("searches", searches.toString())
                .putStringSet("seen_ids", seen)
                .putString("hits", trimmedHits.toString())
        }
        editor.apply()
        return Result.success()
    }

    private fun fetchWithWebView(url: String, useDesktopUa: Boolean): String? {
        val latch = CountDownLatch(1)
        var resultHtml: String? = null
        val handler = Handler(Looper.getMainLooper())
        var webView: WebView? = null

        handler.post {
            try {
                CookieManager.getInstance().setAcceptCookie(true)
                webView = WebView(applicationContext).apply {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    if (useDesktopUa) {
                        settings.loadsImagesAutomatically = false
                        settings.blockNetworkImage = true
                        settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    }
                    webViewClient = object : WebViewClient() {
                        private var extracted = false
                        override fun onPageFinished(view: WebView, loadedUrl: String) {
                            if (extracted) return
                            extracted = true
                            handler.postDelayed({
                                view.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                                    try {
                                        if (raw != null && raw != "null") {
                                            resultHtml = JSONArray("[$raw]").getString(0)
                                        }
                                    } catch (_: Exception) {
                                    }
                                    view.destroy()
                                    latch.countDown()
                                }
                            }, 3000)
                        }
                    }
                    loadUrl(url)
                }
            } catch (_: Exception) {
                latch.countDown()
            }
        }

        latch.await(22, TimeUnit.SECONDS)
        handler.post {
            try {
                webView?.destroy()
            } catch (_: Exception) {
            }
        }
        return resultHtml
    }

    private fun parseKleinanzeigen(html: String): List<JSONObject> {
        val doc = Jsoup.parse(html)
        val list = mutableListOf<JSONObject>()
        val seenLocal = mutableSetOf<String>()

        for (ad in doc.select("article.aditem, li.ad-listitem article")) {
            val adId = ad.attr("data-adid").ifBlank {
                ad.selectFirst("a[href*=/s-anzeige/]")?.attr("href")?.substringAfterLast("/")?.substringBefore("-") ?: ""
            }
            val link = ad.selectFirst("a.ellipsis") ?: ad.selectFirst("h2 a") ?: ad.selectFirst("a[href*=/s-anzeige/]") ?: continue
            val title = link.text().trim().ifBlank { link.attr("title").trim() }
            if (adId.isBlank() || title.length < 2 || !seenLocal.add(adId)) continue
            val href = link.attr("href")
            val fullUrl = if (href.startsWith("/")) "https://www.kleinanzeigen.de$href" else href
            val price = ad.selectFirst(".aditem-main--middle--price-shipping--price, [class*=price]")?.text() ?: ""
            list.add(JSONObject().apply {
                put("id", "ka_$adId")
                put("platform", "kleinanzeigen")
                put("title", title)
                put("price", price)
                put("url", fullUrl)
            })
        }

        if (list.isEmpty()) {
            for (link in doc.select("a[href*=/s-anzeige/]")) {
                val href = link.attr("href")
                val idMatch = Regex("/(\\d{6,})-").find(href) ?: continue
                val adId = idMatch.groupValues[1]
                val title = link.text().trim().ifBlank { link.attr("title").trim() }
                if (title.length < 3) continue
                if (!seenLocal.add(adId)) continue
                val fullUrl = if (href.startsWith("/")) "https://www.kleinanzeigen.de$href" else href
                val parentText = link.parent()?.parent()?.text() ?: ""
                val price = Regex("\\d+[\\d.]*\\s*€(\\s*VB)?|VB|Zu verschenken").find(parentText)?.value ?: ""
                list.add(JSONObject().apply {
                    put("id", "ka_$adId")
                    put("platform", "kleinanzeigen")
                    put("title", title)
                    put("price", price)
                    put("url", fullUrl)
                })
            }
        }
        return list
    }

    private fun parseEbay(html: String): List<JSONObject> {
        val doc = Jsoup.parse(html)
        val list = mutableListOf<JSONObject>()
        for (li in doc.select("li.s-item, li.s-card")) {
            val link = li.selectFirst("a.s-item__link, a[href*=/itm/]") ?: continue
            val title = li.selectFirst(".s-item__title, .s-card__title, h3")?.text() ?: continue
            if (title.isBlank() || title.lowercase().startsWith("shop on ebay")) continue
            val cleanUrl = link.attr("href").substringBefore("?")
            val price = li.selectFirst(".s-item__price, .s-card__price")?.text() ?: ""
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

    private fun sendNtfy(topic: String, platform: String, title: String, price: String, url: String) {
        try {
            val tag = if (platform == "kleinanzeigen") "Kleinanzeigen" else "eBay"
            val bodyText = "$title\n${price.ifBlank { "Preis k.A." }}\n$url"
            val req = Request.Builder()
                .url("https://ntfy.sh/$topic")
                .header("Title", "DealPrompter [$tag]")
                .header("Click", url)
                .post(bodyText.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(req).execute().close()
        } catch (_: Exception) {
        }
    }
}
