import os
import re
import time
import hashlib
import smtplib
import sqlite3
import threading
import urllib.parse
from email.message import EmailMessage

from flask import Flask, render_template, request, redirect, url_for
from curl_cffi import requests as cffi_requests
from bs4 import BeautifulSoup

app = Flask(__name__)
DB_PATH = "/data/suchagent.db"
CHECK_INTERVAL = int(os.getenv("CHECK_INTERVAL", "300"))
HEADERS = {"Accept-Language": "de-DE,de;q=0.9,en;q=0.8"}


def get_db():
    os.makedirs(os.path.dirname(DB_PATH), exist_ok=True)
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    return conn


def init_db():
    with get_db() as conn:
        conn.executescript("""
            CREATE TABLE IF NOT EXISTS searches (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                platform TEXT NOT NULL,
                url TEXT NOT NULL,
                active INTEGER DEFAULT 1,
                initialized INTEGER DEFAULT 0,
                created_at TEXT DEFAULT CURRENT_TIMESTAMP
            );
            CREATE TABLE IF NOT EXISTS hits (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                search_id INTEGER,
                platform TEXT NOT NULL,
                external_id TEXT UNIQUE NOT NULL,
                title TEXT NOT NULL,
                price TEXT,
                location TEXT,
                url TEXT NOT NULL,
                hidden INTEGER DEFAULT 0,
                found_at TEXT DEFAULT CURRENT_TIMESTAMP
            );
        """)


def build_search_url(platform, query, min_price, max_price, plz):
    q = query.strip()
    if platform == "kleinanzeigen":
        slug = re.sub(r"[^a-zA-Z0-9äöüÄÖÜß]+", "-", q).strip("-").lower()
        price_part = ""
        if min_price or max_price:
            price_part = f"preis:{min_price or ''}:{max_price or ''}/"
        return f"https://www.kleinanzeigen.de/s-{price_part}{slug}/k0"
    else:
        params = {"_nkw": q, "_sop": "10"}
        if min_price:
            params["_udlo"] = min_price
        if max_price:
            params["_udhi"] = max_price
        if plz:
            params["_stpos"] = plz
            params["_sadis"] = "50"
        return "https://www.ebay.de/sch/i.html?" + urllib.parse.urlencode(params)


def send_notification(platform, title, price, location, url):
    ntype = os.getenv("NOTIFY_TYPE", "none").lower()
    if ntype == "none":
        return

    tag = "Kleinanzeigen" if platform == "kleinanzeigen" else "eBay"
    header = f"[{tag}] {title}"
    body = f"{price or 'k.A.'} | {location or ''}\n{url}".strip()

    try:
        if ntype == "ntfy":
            topic = os.getenv("NTFY_TOPIC", "").strip()
            if topic:
                cffi_requests.post(
                    f"https://ntfy.sh/{topic}",
                    data=body.encode("utf-8"),
                    headers={"Title": header.encode("utf-8"), "Click": url},
                    timeout=10,
                )
        elif ntype == "telegram":
            token = os.getenv("TG_TOKEN", "")
            chat_id = os.getenv("TG_CHAT_ID", "")
            if token and chat_id:
                cffi_requests.post(
                    f"https://api.telegram.org/bot{token}/sendMessage",
                    json={"chat_id": chat_id, "text": f"{header}\n{body}"},
                    timeout=10,
                )
        elif ntype == "email":
            msg = EmailMessage()
            msg["Subject"] = header
            msg["From"] = os.getenv("SMTP_USER")
            msg["To"] = os.getenv("SMTP_TO")
            msg.set_content(body)
            port = int(os.getenv("SMTP_PORT", "587"))
            with smtplib.SMTP(os.getenv("SMTP_HOST"), port, timeout=15) as s:
                s.starttls()
                s.login(os.getenv("SMTP_USER"), os.getenv("SMTP_PASS"))
                s.send_message(msg)
        elif ntype == "whatsapp":
            phone = urllib.parse.quote(os.getenv("WA_PHONE", ""))
            apikey = urllib.parse.quote(os.getenv("WA_APIKEY", ""))
            text = urllib.parse.quote(f"{header}\n{body}")
            if phone and apikey:
                cffi_requests.get(
                    f"https://api.callmebot.com/whatsapp.php?phone={phone}&text={text}&apikey={apikey}",
                    timeout=15,
                )
    except Exception as e:
        print(f"[Notify-Fehler] {ntype}: {e}", flush=True)


def parse_kleinanzeigen(html):
    soup = BeautifulSoup(html, "html.parser")
    items = []
    for ad in soup.select("article.aditem"):
        ad_id = ad.get("data-adid")
        link_el = ad.select_one("a.ellipsis") or ad.select_one("h2 a")
        if not ad_id or not link_el:
            continue
        href = link_el.get("href", "")
        full_url = f"https://www.kleinanzeigen.de{href}" if href.startswith("/") else href
        title = link_el.get_text(strip=True)
        price_el = ad.select_one(".aditem-main--middle--price-shipping--price")
        loc_el = ad.select_one(".aditem-main--top--left")
        items.append({
            "external_id": f"ka_{ad_id}",
            "title": title,
            "price": price_el.get_text(" ", strip=True) if price_el else "",
            "location": loc_el.get_text(" ", strip=True) if loc_el else "",
            "url": full_url,
        })
    return items


def parse_ebay(html):
    soup = BeautifulSoup(html, "html.parser")
    items = []
    for li in soup.select("li.s-item"):
        link_el = li.select_one("a.s-item__link")
        title_el = li.select_one(".s-item__title")
        if not link_el or not title_el:
            continue
        title = title_el.get_text(strip=True)
        if not title or title.lower().startswith("shop on ebay"):
            continue
        raw_url = link_el.get("href", "").split("?")[0]
        item_id = hashlib.md5(raw_url.encode()).hexdigest()[:12]
        price_el = li.select_one(".s-item__price")
        loc_el = li.select_one(".s-item__location")
        items.append({
            "external_id": f"eb_{item_id}",
            "title": title,
            "price": price_el.get_text(" ", strip=True) if price_el else "",
            "location": loc_el.get_text(" ", strip=True) if loc_el else "",
            "url": raw_url,
        })
    return items


def check_all_searches():
    with get_db() as conn:
        searches = conn.execute("SELECT * FROM searches WHERE active = 1").fetchall()

    for s in searches:
        try:
            resp = cffi_requests.get(
                s["url"], impersonate="chrome124", headers=HEADERS, timeout=20
            )
            if resp.status_code != 200:
                print(f"[HTTP {resp.status_code}] {s['name']}", flush=True)
                continue

            items = (
                parse_kleinanzeigen(resp.text)
                if s["platform"] == "kleinanzeigen"
                else parse_ebay(resp.text)
            )

            with get_db() as conn:
                for it in items:
                    cur = conn.execute(
                        """INSERT OR IGNORE INTO hits
                           (search_id, platform, external_id, title, price, location, url)
                           VALUES (?, ?, ?, ?, ?, ?, ?)""",
                        (s["id"], s["platform"], it["external_id"], it["title"],
                         it["price"], it["location"], it["url"]),
                    )
                    if cur.rowcount > 0 and s["initialized"] == 1:
                        send_notification(
                            s["platform"], it["title"], it["price"], it["location"], it["url"]
                        )

                if s["initialized"] == 0:
                    conn.execute("UPDATE searches SET initialized = 1 WHERE id = ?", (s["id"],))
        except Exception as e:
            print(f"[Scrape-Fehler] {s['name']}: {e}", flush=True)


def background_worker():
    while True:
        check_all_searches()
        time.sleep(CHECK_INTERVAL)


@app.route("/")
def index():
    tab = request.args.get("tab", "all")
    with get_db() as conn:
        searches = conn.execute("SELECT * FROM searches ORDER BY id DESC").fetchall()
        if tab in ("kleinanzeigen", "ebay"):
            hits = conn.execute(
                "SELECT * FROM hits WHERE hidden = 0 AND platform = ? ORDER BY id DESC LIMIT 100",
                (tab,),
            ).fetchall()
        else:
            hits = conn.execute(
                "SELECT * FROM hits WHERE hidden = 0 ORDER BY id DESC LIMIT 100"
            ).fetchall()
    return render_template(
        "index.html",
        searches=searches,
        hits=hits,
        tab=tab,
        notify_type=os.getenv("NOTIFY_TYPE", "none"),
        interval=CHECK_INTERVAL,
    )


@app.route("/add", methods=["POST"])
def add_search():
    name = request.form.get("name", "").strip()
    platform = request.form.get("platform", "kleinanzeigen")
    custom_url = request.form.get("custom_url", "").strip()
    query = request.form.get("query", "").strip()
    min_price = request.form.get("min_price", "").strip()
    max_price = request.form.get("max_price", "").strip()
    plz = request.form.get("plz", "").strip()

    if custom_url:
        url = custom_url
        if "ebay.de" in custom_url:
            platform = "ebay"
        elif "kleinanzeigen.de" in custom_url:
            platform = "kleinanzeigen"
        if not name:
            name = f"{platform.capitalize()}-Suche"
    elif query:
        url = build_search_url(platform, query, min_price, max_price, plz)
        if not name:
            name = query
    else:
        return redirect(url_for("index"))

    with get_db() as conn:
        conn.execute(
            "INSERT INTO searches (name, platform, url) VALUES (?, ?, ?)",
            (name, platform, url),
        )
    threading.Thread(target=check_all_searches, daemon=True).start()
    return redirect(url_for("index"))


@app.route("/delete/<int:sid>", methods=["POST"])
def delete_search(sid):
    with get_db() as conn:
        conn.execute("DELETE FROM searches WHERE id = ?", (sid,))
    return redirect(url_for("index"))


@app.route("/hide/<int:hid>", methods=["POST"])
def hide_hit(hid):
    with get_db() as conn:
        conn.execute("UPDATE hits SET hidden = 1 WHERE id = ?", (hid,))
    return redirect(request.referrer or url_for("index"))


@app.route("/check-now", methods=["POST"])
def check_now():
    threading.Thread(target=check_all_searches, daemon=True).start()
    return redirect(url_for("index"))


if __name__ == "__main__":
    init_db()
    threading.Thread(target=background_worker, daemon=True).start()
    app.run(host="0.0.0.0", port=8090)
