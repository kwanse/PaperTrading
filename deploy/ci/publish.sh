#!/usr/bin/env bash
set -euo pipefail
: "${BUCKET:?Missing DEPLOY_BUCKET}" "${INSTANCE:?Missing EC2_INSTANCE_ID}"
: "${SERVER:?Missing server selection}" "${WEB:?Missing web selection}"
[[ $INSTANCE =~ ^i-[0-9a-f]{17}$ ]]
release="$GITHUB_SHA-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"

publish() {
  local file=$1 digest
  digest=$(sha256sum "artifacts/$file" | cut -d ' ' -f1) || return 1
  aws s3api put-object --bucket "$BUCKET" --key "releases/$release/$file" \
    --body "artifacts/$file" --if-none-match '*' --checksum-algorithm SHA256 >/dev/null || return 1
  echo "$digest"
}

web=skip
server=skip
if [[ $WEB == true ]]; then
  web=$(publish web.tar)
fi
if [[ $SERVER == true ]]; then
  server=$(publish app.jar)
fi

aws ssm send-command --document-name PaperTrading-Deploy \
  --instance-ids "$INSTANCE" --timeout-seconds 120 \
  --parameters "Release=$release,Web=$web,Server=$server" \
  --query Command.CommandId --output text >/dev/null

# The publisher can read only receipts, never command output from other instances.
for _ in {1..115}; do
  sleep 5
  if result=$(aws s3 cp "s3://$BUCKET/status/$release" - --only-show-errors 2>/dev/null); then
    if [[ $result == success ]]; then
      exit 0
    fi
    echo '::error::Deployment failed. Check Run Command on the target instance.'
    exit 1
  fi
done
echo '::error::No deployment receipt. Check instance status before retrying.'
exit 1
