#!/usr/bin/env bash
set -euo pipefail

PROJECT_ID="${1:-${PROJECT_ID:-}}"
POLICY_NAME="${2:-${POLICY_NAME:-python-app-armor-policy}}"
APPLY_IMPORTS="${APPLY_IMPORTS:-false}"

gcloud compute security-policies describe "$POLICY_NAME" --project="$PROJECT_ID" --format=json \
  | jq -r '.rules[]? | [.priority, .action, (.preview // false)] | @tsv' | sort -n

POLICY_ADDR="google_compute_security_policy.python_app"
POLICY_ID="projects/${PROJECT_ID}/global/securityPolicies/${POLICY_NAME}"
declare -A MAP=(
  ["1000"]="google_compute_security_policy_rule.block_cidrs"
  ["1050"]="google_compute_security_policy_rule.xss_waf_preview"
  ["1500"]="google_compute_security_policy_rule.callback_ip_allow"
  ["2000"]="google_compute_security_policy_rule.rate_limit"
)

STATE_LIST=$(terraform state list 2>/dev/null || true)
run_imp() {
  local addr="$1" id="$2"
  grep -qxF "$addr" <<<"$STATE_LIST" && { echo "[SKIP] $addr"; return; }
  if [[ "$APPLY_IMPORTS" == "true" ]]; then terraform import "$addr" "$id"; else echo "terraform import '$addr' '$id'"; fi
}

run_imp "$POLICY_ADDR" "$POLICY_ID"
while IFS= read -r prio; do
  [[ "$prio" == "2147483647" || -z "${MAP[$prio]:-}" ]] && continue
  run_imp "${MAP[$prio]}" "${POLICY_ID}/priority/${prio}"
done < <(gcloud compute security-policies describe "$POLICY_NAME" --project="$PROJECT_ID" --format=json | jq -r '.rules[]?.priority' | sort -n -u)