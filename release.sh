#!/data/data/com.termux/files/usr/bin/bash
# Commit and push. GitHub Actions builds, signs and publishes the APK.
set -e
git add -A
git diff --cached --quiet || git commit -m "${1:-update}"
git push
echo "Pushed. The APK appears under Releases in a few minutes."
