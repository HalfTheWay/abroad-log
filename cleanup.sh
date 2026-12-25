#!/data/data/com.termux/files/usr/bin/bash
# Simulasi secara default. Tambahkan --apply untuk benar-benar menghapus.
set -u
APPLY=0; [ "${1:-}" = "--apply" ] && APPLY=1
KEEP_REL=2     # release terbaru yang disisakan
KEEP_RUNS=3    # run sukses terbaru yang disisakan
cd ~/abroad-log || exit 1
run() { if [ "$APPLY" = 1 ]; then "$@"; else echo "[simulasi] $*"; fi; }
LATEST=$(gh run list --limit 1 --json databaseId -q '.[0].databaseId')

echo "== 1. Release dan tag lama (sisakan $KEEP_REL terbaru) =="
for t in $(gh release list --limit 200 --json tagName,createdAt -q "sort_by(.createdAt) | reverse | .[$KEEP_REL:] | .[].tagName"); do
  run gh release delete "$t" -y --cleanup-tag
done

echo "== 2. Run yang macet =="
for id in $(gh run list --limit 100 --json databaseId,status -q '.[] | select(.status=="queued" or .status=="in_progress") | .databaseId'); do
  [ "$id" = "$LATEST" ] && continue
  run gh run cancel "$id"
done

echo "== 3. Run gagal dan batal =="
for id in $(gh run list --limit 200 --json databaseId,status,conclusion -q '.[] | select(.status=="completed" and .conclusion!="success") | .databaseId'); do
  [ "$id" = "$LATEST" ] && continue
  run gh run delete "$id"
done

echo "== 4. Run sukses lama (sisakan $KEEP_RUNS terbaru) =="
for id in $(gh run list --limit 200 --json databaseId,conclusion -q "[.[] | select(.conclusion==\"success\")] | sort_by(.databaseId) | reverse | .[$KEEP_RUNS:] | .[].databaseId"); do
  [ "$id" = "$LATEST" ] && continue
  run gh run delete "$id"
done

echo "== 5. Sisa era Capacitor =="
run git rm -r -q -f --ignore-unmatch www capacitor.config.json package.json package-lock.json scripts/patch-android.sh
run rm -rf www capacitor.config.json package.json package-lock.json scripts/patch-android.sh node_modules android

if [ "$APPLY" = 1 ] && ! git diff --cached --quiet; then
  git commit -m "remove Capacitor leftovers" && git push
fi
echo "Selesai. $( [ "$APPLY" = 1 ] && echo 'Perubahan diterapkan.' || echo 'Ini hanya simulasi; jalankan: bash cleanup.sh --apply' )"
