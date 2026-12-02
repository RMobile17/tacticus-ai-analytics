#!/usr/bin/env bash
set -euo pipefail

APP_DIR="/opt/tacticus-bot"
DATA_DIR="${APP_DIR}/data"
SERVICE_USER="tacticusbot"
SERVICE_FILE="/etc/systemd/system/tacticus-bot.service"
JAR_NAME="notebooklm-exporter-1.0-SNAPSHOT-bot.jar"

if ! command -v java >/dev/null 2>&1; then
  echo "Installing OpenJDK 17..."
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  apt-get install -y -qq openjdk-17-jre-headless
fi

if ! id -u "${SERVICE_USER}" >/dev/null 2>&1; then
  useradd --system --no-create-home --shell /usr/sbin/nologin "${SERVICE_USER}"
fi

mkdir -p "${DATA_DIR}"
chown -R "${SERVICE_USER}:${SERVICE_USER}" "${APP_DIR}"

cat > "${SERVICE_FILE}" <<EOF
[Unit]
Description=Tacticus NotebookLM Telegram Bot
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=${SERVICE_USER}
Group=${SERVICE_USER}
WorkingDirectory=${APP_DIR}
ExecStart=/usr/bin/java -Dfile.encoding=UTF-8 -jar ${APP_DIR}/${JAR_NAME}
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable tacticus-bot.service
echo "Server directories and systemd service configured."