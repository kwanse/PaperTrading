#!/usr/bin/env bash
# Run in AWS CloudShell with administrator-managed credentials, never with the CI role.
set -euo pipefail
cd "$(dirname "$0")"
export AWS_DEFAULT_REGION=ap-northeast-2
instance=${1:?Provide the EC2 instance ID}
[[ $instance =~ ^i-[0-9a-f]{17}$ ]] || { echo 'Invalid instance ID'; exit 1; }
stack=papertrading-deploy
attached=$(aws ec2 describe-instances --instance-ids "$instance" --output text \
  --query 'Reservations[0].Instances[0].IamInstanceProfile.Arn')
provider=$(aws iam list-open-id-connect-providers --output text \
  --query "OpenIDConnectProviderList[?ends_with(Arn, '/token.actions.githubusercontent.com')].Arn | [0]")

parameters=("Instance=$instance")
if [[ $provider == arn:* ]]; then
  parameters+=("ExistingProvider=$provider")
fi
if [[ -n ${OIDC_SUBJECT:-} ]]; then
  parameters+=("Subject=$OIDC_SUBJECT")
fi

# On subsequent runs let the stack continue to own any provider it created.
stacks=$(aws cloudformation list-stacks --output text \
  --query "StackSummaries[?StackName=='$stack' && StackStatus!='DELETE_COMPLETE'].StackName")
if [[ -n $stacks ]]; then
  target=$(aws cloudformation describe-stacks --stack-name "$stack" --output text \
    --query "Stacks[0].Parameters[?ParameterKey=='Instance'].ParameterValue | [0]")
  [[ $target == "$instance" ]] || { echo 'The stack targets a different instance'; exit 1; }
  parameters=("Instance=$instance")
  if [[ -n ${OIDC_SUBJECT:-} ]]; then
    parameters+=("Subject=$OIDC_SUBJECT")
  fi
elif [[ $attached == arn:* ]]; then
  echo 'Existing instance profile detected. Review its permissions before attaching any new profile.'
  exit 1
fi

aws cloudformation deploy --stack-name "$stack" --template-file stack.yml \
  --capabilities CAPABILITY_IAM --no-fail-on-empty-changeset --parameter-overrides "${parameters[@]}"

output() {
  aws cloudformation describe-stacks --stack-name "$stack" --output text \
    --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue | [0]"
}

profile=$(output InstanceProfile)
if [[ $attached == None ]]; then
  aws ec2 associate-iam-instance-profile --instance-id "$instance" --iam-instance-profile "Name=$profile"
elif [[ $attached != */"$profile" ]]; then
  echo 'Existing instance profile has been left unchanged'
  exit 1
fi
aws ec2 modify-instance-metadata-options --instance-id "$instance" --http-tokens required
echo "EC2_INSTANCE_ID=$instance"
echo "AWS_ROLE_ARN=$(output PublisherArn)"
echo "DEPLOY_BUCKET=$(output Bucket)"
aws ssm describe-instance-information --filters "Key=InstanceIds,Values=$instance" \
  --query 'InstanceInformationList[].[PingStatus,AgentVersion]' --output table
