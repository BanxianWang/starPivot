#!/usr/bin/env bash
set -euo pipefail
sqlplus -s ROOT/"${ORACLE_APP_PASSWORD:?Set ORACLE_APP_PASSWORD}"@//localhost/XEPDB1 @/tmp/schema.sql
