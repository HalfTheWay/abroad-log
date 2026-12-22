# Abroad Log (native Android, Kotlin + Jetpack Compose)

GitHub Actions builds and signs the APK. Termux only pushes code.

## Update

Edit, then `./release.sh "what changed"`. Download the new APK from Releases and install it over the old one. No uninstall.

## Xiaomi settings for alerts

Settings > Apps > Abroad Log: Autostart on, Battery saver set to No restrictions, Notifications on, Alarms and reminders allowed.
Also lock the app in Recents (long press its card, tap Lock) so HyperOS does not clear alarms.

## Layout

- `app/src/main/java/app/abroadlog/Torn.kt`: API client, parsing, time formatting
- `Alerts.kt`: exact alarms, notification channel, boot restore
- `Vm.kt`: state and refresh logic
- `Ui.kt`: Compose screens
