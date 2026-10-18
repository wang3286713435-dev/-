#!/bin/bash
set -euo pipefail

CONFIG="${1:-${FILE_DELIVERY_COS_CONFIG:-$HOME/.zhuoyu-delivery/file-delivery-cos.properties}}"

if [[ ! -f "$CONFIG" ]]; then
  printf 'FILE_DELIVERY_COS_CONFIG=MISSING\n'
  exit 2
fi
if [[ "$(stat -f '%Lp' "$CONFIG")" != "600" ]]; then
  printf 'FILE_DELIVERY_COS_CONFIG=INVALID_MODE\n'
  exit 2
fi

required=(
  delivery.file-delivery.public-base-url
  delivery.file-delivery.share-secret
  delivery.file-delivery.extract-code-encryption.active-key-version
  delivery.file-delivery.extract-code-encryption.keys.v1
  delivery.file-delivery.cos.region
  delivery.file-delivery.cos.bucket
  delivery.file-delivery.cos.prefix
  delivery.file-delivery.cos.secret-id
  delivery.file-delivery.cos.secret-key
)
for key in "${required[@]}"; do
  if ! awk -F= -v expected="$key" '
      $1 == expected && length(substr($0, index($0, "=") + 1)) > 0 { found = 1 }
      END { exit found ? 0 : 1 }
    ' "$CONFIG"; then
    printf 'FILE_DELIVERY_COS_CONFIG=MISSING_KEY key=%s\n' "$key"
    exit 2
  fi
done

if rg -q '^delivery\.file-delivery\.(enabled|worker-enabled|cos\.enabled)=true$' "$CONFIG"; then
  printf 'FILE_DELIVERY_COS_CONFIG=UNSAFE_SWITCH\n'
  exit 2
fi

printf 'FILE_DELIVERY_COS_CONFIG=READY mode=600 switches=OFF\n'
printf 'LAUNCHAGENT_REFERENCE=--spring.config.additional-location=optional:file:%s\n' "$CONFIG"
