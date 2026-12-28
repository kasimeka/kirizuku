#!/usr/bin/env bash
# Prints the line that goes into the notes of a release with another package id, so that installed apps offer to move
# to it: move-marker.sh <package id> <version> <apk>. Reads signing.properties, as the build does.
set -euo pipefail

cd "$(dirname "$0")/.."

readonly package=${1:?package id} version=${2:?version, such as 4.0.0} apk=${3:?APK of the release}

property() {
  sed -n "s/^$1=//p" signing.properties
}

store=$(property KEYSTORE_FILE)
KEYSTORE_PASSWORD=$(property KEYSTORE_PASSWORD)
export KEYSTORE_PASSWORD

sha=$(sha256sum "$apk" | cut -d' ' -f1)
name=$(basename "$apk")
text="kirizuku-move 1 $package $version $name $sha"
key=$(openssl pkcs12 -in "$store" -nocerts -nodes -passin env:KEYSTORE_PASSWORD)
signature=$(printf '%s' "$text" | openssl dgst -sha256 -sign <(printf '%s' "$key") | base64 | tr -d '\n')
printf '<!-- %s %s -->\n' "$text" "$signature"
