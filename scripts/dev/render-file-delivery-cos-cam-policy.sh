#!/bin/bash
set -euo pipefail

if [[ $# -ne 3 ]]; then
  printf 'Usage: %s <region> <bucket-with-appid> <exact-prefix>\n' "$0" >&2
  exit 2
fi

REGION="$1"
BUCKET="$2"
PREFIX="${3%/}"
APP_ID="${BUCKET##*-}"

if [[ ! "$REGION" =~ ^[a-z]{2,3}-[a-z0-9-]{2,40}$ ]]; then
  printf 'Invalid region.\n' >&2
  exit 2
fi
if [[ ! "$BUCKET" =~ ^[a-z0-9][a-z0-9-]{1,57}-[0-9]{5,}$ ]] || [[ ! "$APP_ID" =~ ^[0-9]+$ ]]; then
  printf 'Invalid bucket/AppID suffix.\n' >&2
  exit 2
fi
if [[ ! "$PREFIX" =~ ^[A-Za-z0-9][A-Za-z0-9/_-]{0,190}$ ]] || [[ "$PREFIX" == *".."* ]]; then
  printf 'Invalid exact prefix.\n' >&2
  exit 2
fi

cat <<JSON
{
  "version": "2.0",
  "statement": [
    {
      "effect": "allow",
      "action": [
        "name/cos:HeadBucket"
      ],
      "resource": [
        "qcs::cos:${REGION}:uid/${APP_ID}:${BUCKET}"
      ]
    },
    {
      "effect": "allow",
      "action": [
        "name/cos:GetBucket"
      ],
      "resource": [
        "qcs::cos:${REGION}:uid/${APP_ID}:${BUCKET}"
      ],
      "condition": {
        "string_like": {
          "cos:prefix": [
            "${PREFIX}",
            "${PREFIX}/*"
          ]
        }
      }
    },
    {
      "effect": "allow",
      "action": [
        "name/cos:GetObject",
        "name/cos:HeadObject",
        "name/cos:DeleteObject",
        "name/cos:InitiateMultipartUpload",
        "name/cos:ListParts",
        "name/cos:UploadPart",
        "name/cos:CompleteMultipartUpload",
        "name/cos:AbortMultipartUpload"
      ],
      "resource": [
        "qcs::cos:${REGION}:uid/${APP_ID}:${BUCKET}/${PREFIX}/*"
      ]
    }
  ]
}
JSON
