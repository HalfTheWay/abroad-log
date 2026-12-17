#!/data/data/com.termux/files/usr/bin/bash
# Run ONCE inside the repo folder, after "gh repo create". Makes the signing key and stores it as GitHub secrets.
set -e
pkg install -y openjdk-17 openssl-tool
P=$(openssl rand -hex 16)
keytool -genkeypair -keystore ~/abroadlog.jks -alias abroadlog -keyalg RSA -keysize 2048 -validity 10000 -storepass "$P" -keypass "$P" -dname "CN=Abroad Log"
base64 -w0 ~/abroadlog.jks | gh secret set KS_B64
printf %s "$P" | gh secret set KS_PASS
printf abroadlog | gh secret set KS_ALIAS
echo "BACK UP ~/abroadlog.jks and this password somewhere safe: $P"
echo "If you lose them, the next APK will need an uninstall first."
