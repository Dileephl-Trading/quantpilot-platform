#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "Usage: $0 signed.apk" >&2
    exit 2
fi

apk=$1
package_name=$(aapt dump badging "$apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
certificate=$(apksigner verify --print-certs "$apk" |
    sed -n 's/^Signer #1 certificate SHA-256 digest: //p')

if [[ "$package_name" != com.quantpilotplatform.trade && "$package_name" != com.quantpilotplatform.trade.preview ]]; then
    echo "Expected a QuantPilot APK." >&2
    exit 1
fi
if [[ ! "$certificate" =~ ^[0-9a-fA-F]{64}$ ]]; then
    echo "Could not read the APK signing certificate." >&2
    exit 1
fi

fingerprint=$(printf '%s\n' "${certificate^^}" | sed 's/../&:/g; s/:$//')
cat <<JSON
[
  {
    "relation": ["delegate_permission/common.handle_all_urls"],
    "target": {
      "namespace": "android_app",
      "package_name": "$package_name",
      "sha256_cert_fingerprints": ["$fingerprint"]
    }
  }
]
JSON
