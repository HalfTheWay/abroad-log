# Abroad Log (Android APK)

Capacitor app. GitHub Actions builds and signs the APK. Termux only pushes code.

## One time setup (Termux)

    pkg install git gh -y
    gh auth login
    cd ~/abroad-log          # unzip here
    git init -b main && git add -A && git commit -m "first"
    gh repo create abroad-log --public --source=. --push
    ./scripts/setup-signing.sh
    gh workflow run "Build APK"

Back up ~/abroadlog.jks and the printed password. The same key signs every build, so updates install over the old app.

## Install and update

First time: open the repo on GitHub, go to Releases, download abroad-log.apk on the phone and tablet, install it.
Every update: edit, then `./release.sh "what changed"`. Download the new APK and install it over the old one. No uninstall.

## Xiaomi settings for alerts

Settings > Apps > Abroad Log: set Autostart on, Battery saver to No restrictions, Notifications on, and allow Alarms and reminders.
Xiaomi: lock the app in Recents (long press its card, tap Lock) so HyperOS does not clear alarms.
