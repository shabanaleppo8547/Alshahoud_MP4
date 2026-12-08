#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if git ls-files | grep -Ei '(^|/)(\.env(\.|$)|\.private/|local\.properties$|id_(rsa|ed25519)($|\.)|.*\.(p12|pfx|pem|jks|keystore|apk|aab)$)'; then
  printf '%s\n' "Remove signing material or machine-specific files from Git" >&2
  exit 1
fi
if git grep -IlE --cached '(BEGIN ([A-Z]+ )?PRIVATE KEY|gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,}|AKIA[A-Z0-9]{16})' -- ':!scripts/check-public-source.sh'; then
  printf '%s\n' "Potential credentials were found in tracked files" >&2
  exit 1
fi
git diff --cached --check
