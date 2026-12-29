#!/usr/bin/env bash
# Makes the checks of build.yml required on main and forbids pushing past them. Needs admin rights, and
# a GitHub plan that has rulesets for private repositories. Run it once: scripts/require-checks.sh owner/name
set -euo pipefail
gh api -X POST "repos/${1:?owner/name}/rulesets" --input - <<'JSON'
{
  "name": "main", "target": "branch", "enforcement": "active",
  "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
  "rules": [
    {"type": "deletion"},
    {"type": "non_fast_forward"},
    {"type": "pull_request", "parameters": {"required_approving_review_count": 1, "dismiss_stale_reviews_on_push": true,
      "require_code_owner_review": false, "require_last_push_approval": true, "required_review_thread_resolution": true}},
    {"type": "required_status_checks", "parameters": {"strict_required_status_checks_policy": true,
      "required_status_checks": [{"context": "unit"}, {"context": "integration"}, {"context": "vulnerabilities"}]}}
  ]
}
JSON
