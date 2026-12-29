#!/usr/bin/env bash
# Creates your own signing key for release builds, once. Keep release.jks and keystore.properties
# safe and backed up, and never commit them: without the same key Android will refuse to install
# an update over the existing app.
source "$(dirname "$0")/common.sh"
need_jdk
[ -f keystore.properties ] && die "keystore.properties already exists. Delete it only if you really want a new key."
PASS=$(head -c 64 /dev/urandom | base64 | LC_ALL=C tr -dc 'A-Za-z0-9')
PASS=${PASS:0:32}
[ ${#PASS} -eq 32 ] || die "Could not generate a password."
keytool -genkeypair -keystore release.jks -storepass "$PASS" -keypass "$PASS" -alias deepranjan-ai \
    -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Deepranjan AI, O=Personal" >/dev/null
umask 077
cat > keystore.properties <<PROPS
storeFile=release.jks
storePassword=$PASS
keyAlias=deepranjan-ai
keyPassword=$PASS
PROPS
echo "Created release.jks and keystore.properties (both are ignored by git). Back them up somewhere safe."
