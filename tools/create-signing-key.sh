#!/usr/bin/env bash
set -euo pipefail
umask 077
mkdir -p signing-local
if [ -e signing-local/faipco-release.jks ]; then echo "Signing key already exists. Refusing to overwrite." >&2; exit 1; fi
printf 'Enter a strong password for the new signing key: ' >&2
read -rs PASS
echo >&2
if [ "${#PASS}" -lt 12 ]; then echo 'Use at least 12 characters.' >&2; exit 1; fi
keytool -genkeypair -keystore signing-local/faipco-release.jks -storetype PKCS12 -alias faipco -keyalg RSA -keysize 3072 -validity 10000 -storepass "$PASS" -keypass "$PASS" -dname "CN=FAIPCO Portal, O=FAIPCO, C=IR"
base64 -w 0 signing-local/faipco-release.jks > signing-local/KEYSTORE_BASE64.txt
printf '\nKEY_ALIAS = faipco\nKEYSTORE_PASSWORD / KEY_PASSWORD = the password you entered\nKEYSTORE_BASE64 = contents of signing-local/KEYSTORE_BASE64.txt\n\nSHA-256 certificate fingerprint:\n'
keytool -list -v -keystore signing-local/faipco-release.jks -alias faipco -storepass "$PASS" | grep 'SHA256:' | head -1
printf '\nBack up the JKS and password offline. Never commit signing-local/.\n'
