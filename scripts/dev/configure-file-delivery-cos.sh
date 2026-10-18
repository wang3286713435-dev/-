#!/bin/bash
set -euo pipefail

umask 077

TARGET="${FILE_DELIVERY_COS_CONFIG:-$HOME/.zhuoyu-delivery/file-delivery-cos.properties}"
TARGET_DIR="$(dirname "$TARGET")"
mkdir -p "$TARGET_DIR"
chmod 700 "$TARGET_DIR"

MODE="${1:-interactive}"
if [[ "$MODE" == "--ensure-extract-code-key" ]]; then
  KEY_VERSION="${2:-v1}"
  if [[ ! "$KEY_VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9_-]{0,30}$ ]]; then
    printf 'EXTRACT_CODE_ENCRYPTION=INVALID_KEY_VERSION\n' >&2
    exit 2
  fi
  if [[ ! -f "$TARGET" ]]; then
    printf 'EXTRACT_CODE_ENCRYPTION=MISSING_CONFIG\n' >&2
    exit 2
  fi
  if [[ "$(stat -f '%Lp' "$TARGET")" != "600" ]]; then
    printf 'EXTRACT_CODE_ENCRYPTION=INVALID_MODE\n' >&2
    exit 2
  fi

  ACTIVE_COUNT="$(awk -F= '
    $1 == "delivery.file-delivery.extract-code-encryption.active-key-version" { count++ }
    END { print count + 0 }
  ' "$TARGET")"
  ACTIVE_VERSION="$(awk -F= '
    $1 == "delivery.file-delivery.extract-code-encryption.active-key-version" { print $2 }
  ' "$TARGET")"
  KEY_COUNT="$(awk -F= '
    $1 ~ /^delivery\.file-delivery\.extract-code-encryption\.keys\.[A-Za-z0-9_-]+$/ { count++ }
    END { print count + 0 }
  ' "$TARGET")"
  SELECTED_KEY_COUNT="$(awk -F= -v expected="delivery.file-delivery.extract-code-encryption.keys.${KEY_VERSION}" '
    $1 == expected && length(substr($0, index($0, "=") + 1)) > 0 { count++ }
    END { print count + 0 }
  ' "$TARGET")"

  if [[ "$ACTIVE_COUNT" == 1 && "$ACTIVE_VERSION" == "$KEY_VERSION" \
    && "$KEY_COUNT" == 1 && "$SELECTED_KEY_COUNT" == 1 ]]; then
    printf 'EXTRACT_CODE_ENCRYPTION=READY mode=600 key_version=%s changed=false\n' "$KEY_VERSION"
    exit 0
  fi
  if [[ "$ACTIVE_COUNT" != 0 || "$KEY_COUNT" != 0 ]]; then
    printf 'EXTRACT_CODE_ENCRYPTION=INCONSISTENT_EXISTING_CONFIG\n' >&2
    exit 2
  fi

  TMP="$(mktemp "$TARGET_DIR/.file-delivery-cos.XXXXXX")"
  trap 'rm -f "$TMP"' EXIT
  chmod 600 "$TMP"
  cat "$TARGET" > "$TMP"
  printf '\n' >> "$TMP"
  printf 'delivery.file-delivery.extract-code-encryption.active-key-version=%s\n' \
    "$KEY_VERSION" >> "$TMP"
  printf 'delivery.file-delivery.extract-code-encryption.keys.%s=%s\n' \
    "$KEY_VERSION" "$(openssl rand -hex 32)" >> "$TMP"
  mv "$TMP" "$TARGET"
  chmod 600 "$TARGET"
  trap - EXIT
  unset ACTIVE_VERSION
  printf 'EXTRACT_CODE_ENCRYPTION=READY mode=600 key_version=%s changed=true\n' "$KEY_VERSION"
  exit 0
fi
if [[ "$MODE" != "interactive" ]]; then
  printf 'Unknown mode.\n' >&2
  exit 2
fi

read -r -p "Tencent COS region (example: ap-guangzhou): " REGION
read -r -p "Private test bucket name (must include AppID suffix): " BUCKET
read -r -p "Dedicated cache prefix [datahub-file-delivery]: " PREFIX
PREFIX="${PREFIX:-datahub-file-delivery}"
read -r -s -p "Least-privilege CAM SecretId: " SECRET_ID
printf '\n'
read -r -s -p "Least-privilege CAM SecretKey: " SECRET_KEY
printf '\n'

if [[ ! "$REGION" =~ ^[a-z]{2,3}-[a-z0-9-]{2,40}$ ]]; then
  printf 'Invalid COS region.\n' >&2
  exit 2
fi
if [[ ! "$BUCKET" =~ ^[a-z0-9][a-z0-9-]{1,57}-[0-9]{5,}$ ]]; then
  printf 'Invalid bucket name: the AppID suffix is required.\n' >&2
  exit 2
fi
if [[ ! "$PREFIX" =~ ^[A-Za-z0-9][A-Za-z0-9/_-]{0,190}$ ]] || [[ "$PREFIX" == *".."* ]]; then
  printf 'Invalid cache prefix.\n' >&2
  exit 2
fi
if [[ -z "$SECRET_ID" || -z "$SECRET_KEY" ]]; then
  printf 'SecretId and SecretKey are required.\n' >&2
  exit 2
fi

TMP="$(mktemp "$TARGET_DIR/.file-delivery-cos.XXXXXX")"
trap 'rm -f "$TMP"' EXIT
chmod 600 "$TMP"

{
  printf '%s\n' 'delivery.file-delivery.enabled=false'
  printf '%s\n' 'delivery.file-delivery.worker-enabled=false'
  printf '%s\n' 'delivery.file-delivery.cos.enabled=false'
  printf '%s\n' 'delivery.file-delivery.public-base-url=https://download.zhuoyusmart.top'
  printf 'delivery.file-delivery.share-secret=%s\n' "$(openssl rand -hex 32)"
  printf '%s\n' 'delivery.file-delivery.extract-code-encryption.active-key-version=v1'
  printf 'delivery.file-delivery.extract-code-encryption.keys.v1=%s\n' "$(openssl rand -hex 32)"
  printf 'delivery.file-delivery.cos.region=%s\n' "$REGION"
  printf 'delivery.file-delivery.cos.bucket=%s\n' "$BUCKET"
  printf 'delivery.file-delivery.cos.prefix=%s\n' "$PREFIX"
  printf 'delivery.file-delivery.cos.secret-id=%s\n' "$SECRET_ID"
  printf 'delivery.file-delivery.cos.secret-key=%s\n' "$SECRET_KEY"
  printf '%s\n' 'delivery.file-delivery.signed-url-ttl=PT5M'
  printf '%s\n' 'delivery.file-delivery.share-access-session-ttl=PT10M'
  printf '%s\n' 'delivery.file-delivery.part-size-bytes=16777216'
  printf '%s\n' 'delivery.file-delivery.max-concurrent-files=1'
  printf '%s\n' 'delivery.file-delivery.max-concurrent-parts=2'
  printf '%s\n' 'delivery.file-delivery.max-in-flight-bytes=67108864'
  printf '%s\n' 'delivery.file-delivery.max-bytes-per-second=0'
  printf '%s\n' 'delivery.file-delivery.quota.hard-limit-bytes=214748364800'
  printf '%s\n' 'delivery.file-delivery.quota.cleanup-trigger-bytes=193273528320'
  printf '%s\n' 'delivery.file-delivery.quota.cleanup-target-bytes=171798691840'
} > "$TMP"

mv "$TMP" "$TARGET"
chmod 600 "$TARGET"
trap - EXIT
unset SECRET_ID SECRET_KEY

printf 'Private COS candidate configuration saved with mode 0600:\n  %s\n' "$TARGET"
printf 'All feature switches remain false. An isolated test-bucket gate is still required.\n'
