# DealPrompter

Ein ultraleichter, selbstgehosteter Suchagent für **Kleinanzeigen.de** und **eBay.de** mit schlankem Dark-Mode-WebUI und kostenlosen Push-Benachrichtigungen – optimiert für Einplatinencomputer (Armbian, Raspberry Pi, TV-Boxen) und Docker.

## Features
- **Extrem ressourcenschonend:** Läuft ohne Headless-Browser (kein Chromium/Playwright) mit ~50 MB RAM auf ARM64 und x86_64.
- **Kleinanzeigen & eBay in einem Dashboard:** Treffer werden automatisch nach Plattform getrennt und mit Direktlink zum Inserat gespeichert.
- **Flexibles Anlegen von Suchen:** Entweder über einfache Formularfelder (Suchbegriff, Preisspanne, PLZ) oder direkt per kopierter Filter-URL (inkl. Versand-, Kategorie- oder Zustandsfilter).
- **Kostenlose Benachrichtigungen nach Wahl:** Interaktives Setup-Skript (`setup.sh`) für **ntfy**, **E-Mail (SMTP)**, **Telegram**, **WhatsApp (CallMeBot)** oder **Nur WebUI**.
- **Kein Erst-Spam:** Beim ersten Durchlauf werden vorhandene Inserate still erfasst; Push-Nachrichten kommen erst bei echten neuen Treffern.
- **Kein Port-Forwarding nötig:** Push-Nachrichten funktionieren unterwegs über Mobilfunk (4G/5G), ohne Ports am Router zu öffnen.

---

## Voraussetzungen
- Linux-System (z. B. Armbian, Debian, Ubuntu, Raspberry Pi OS)
- Installiertes **Docker** & **Docker Compose**

---

## Schnellstart (Installation)

### 1. Repository klonen
```bash
git clone https://github.com/fhu123/DealPrompter.git
cd DealPrompter
```

### 2. Interaktives Setup starten
```bash
chmod +x setup.sh
./setup.sh
```

Das Skript fragt dich nach:
1. **Benachrichtigungskanal:** `ntfy`, `E-Mail (SMTP)`, `Telegram`, `WhatsApp (CallMeBot)` oder `Nur WebUI`
2. **Prüfintervall in Sekunden:** Standard ist `300` (5 Minuten)
3. **Zugangsdaten / Kanalname** für den gewählten Dienst

Danach baut und startet Docker den Container automatisch.

---

## Einrichtung von `ntfy` (Empfohlen für Handy-Push)
1. Installiere die kostenlose **ntfy**-App aus dem Google Play Store oder Apple App Store.
2. Denk dir beim Ausführen von `./setup.sh` einen eigenen, schwer zu erratenden Kanalnamen aus (z. B. `mein-dealprompter-8472x`).
3. Tippe in der App auf **+** (*Abonnieren*) und gib exakt denselben Kanalnamen ein.
4. **Test senden (optional):**
```bash
curl -d "DealPrompter läuft!" ntfy.sh/DEIN_KANALNAME
```

---

## Benutzung des WebUI
Öffne im Browser `http://<IP-DEINES-SERVERS>:8090`.

- **Einfache Suche:** Plattform wählen, Suchbegriff und optional Preisspanne eingeben → **Speichern**.
- **Präzise Filter-Suche (Tipp):** Stelle auf Kleinanzeigen.de oder eBay.de einmalig alle gewünschten Filter ein (z. B. *Versand möglich*, *Neueste zuerst*), kopiere die URL und füge sie im WebUI in das URL-Feld ein.
- **Sofort prüfen:** Über **Jetzt prüfen** oben rechts startest du einen manuellen Lauf (danach kurz `F5` drücken).

---

## Wartung & Logs
- **Logs ansehen:** `docker logs -f suchagent`
- **Einstellungen ändern:** `./setup.sh` erneut ausführen
- **Stoppen:** `docker compose down`

---

## Credits
- **Idee & Konzept:** [fhu123](https://github.com/fhu123)
- **Umsetzung & Code:** Gemini (Co-Author)
