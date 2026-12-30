#!/usr/bin/env bash
set -euo pipefail

# Compare with the last successful push so a failed deployment is included next time.
base=
if [[ $GITHUB_EVENT_NAME == push ]]; then
  runs="repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs"
  base=$(gh api "$runs?branch=main&event=push&status=success&per_page=1" \
    --jq '.workflow_runs[0].head_sha // empty')
fi

web=true
server=true
if [[ -n $base ]] && git merge-base --is-ancestor "$base" HEAD; then
  changes=$(git diff --name-only --no-renames "$base" HEAD)
  if ! grep -Ev '^(papertrading-(web|server)/|.*\.md$)' <<< "$changes" > /dev/null; then
    grep -q '^papertrading-web/' <<< "$changes" || web=false
    grep -q '^papertrading-server/' <<< "$changes" || server=false
  fi
fi
echo "web=$web" >> "$GITHUB_OUTPUT"
echo "server=$server" >> "$GITHUB_OUTPUT"
