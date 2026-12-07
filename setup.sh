#!/usr/bin/env bash
set -e

echo "=== Suchagent Setup (Tanix TX3) ==="
echo "Wie möchtest du benachrichtigt werden?"
echo "  1) Nur WebUI (kein Push)"
echo "  2) ntfy (kostenlose Handy-App, kein Account nötig)"
echo "  3) E-Mail (SMTP)"
echo "  4) Telegram"
echo "  5) WhatsApp (über CallMeBot)"
read -rp "Auswahl [1-5]: " CHOICE

read -rp "Prüfintervall in Sekunden [Standard: 300 = 5 Min]: " INTERVAL
INTERVAL=${INTERVAL:-300}

cat <<ENV > .env
CHECK_INTERVAL=${INTERVAL}
ENV

case "$CHOICE" in
  2)
    read -rp "Dein geheimer ntfy-Kanalname (z.B. tanix-deals-9821): " NTFY_TOPIC
    echo "NOTIFY_TYPE=ntfy" >> .env
    echo "NTFY_TOPIC=${NTFY_TOPIC}" >> .env
    ;;
  3)
    read -rp "SMTP-Server (z.B. smtp.gmail.com oder smtp.gmx.net): " SMTP_HOST
    read -rp "SMTP-Port [587]: " SMTP_PORT
    SMTP_PORT=${SMTP_PORT:-587}
    read -rp "E-Mail Absender / Login: " SMTP_USER
    read -rsp "E-Mail Passwort / App-Passwort: " SMTP_PASS
    echo ""
    read -rp "Empfänger-E-Mail [${SMTP_USER}]: " SMTP_TO
    SMTP_TO=${SMTP_TO:-$SMTP_USER}
    cat <<ENV >> .env
NOTIFY_TYPE=email
SMTP_HOST=${SMTP_HOST}
SMTP_PORT=${SMTP_PORT}
SMTP_USER=${SMTP_USER}
SMTP_PASS=${SMTP_PASS}
SMTP_TO=${SMTP_TO}
ENV
    ;;
  4)
    read -rp "Telegram Bot-Token: " TG_TOKEN
    read -rp "Telegram Chat-ID: " TG_CHAT_ID
    cat <<ENV >> .env
NOTIFY_TYPE=telegram
TG_TOKEN=${TG_TOKEN}
TG_CHAT_ID=${TG_CHAT_ID}
ENV
    ;;
  5)
    echo "Hinweis: Für CallMeBot einmalig 'I allow callmebot to send me messages' an +34 644 71 81 99 senden."
    read -rp "Deine Handynummer (Format: +491701234567): " WA_PHONE
    read -rp "CallMeBot API-Key: " WA_APIKEY
    cat <<ENV >> .env
NOTIFY_TYPE=whatsapp
WA_PHONE=${WA_PHONE}
WA_APIKEY=${WA_APIKEY}
ENV
    ;;
  *)
    echo "NOTIFY_TYPE=none" >> .env
    ;;
esac

echo "Konfiguration in .env gespeichert. Baue und starte Container..."
docker compose up -d --build
echo "Fertig! WebUI erreichbar unter: http://192.168.178.144:8090"
