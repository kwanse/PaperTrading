# Paper Trading 운영 배포

GitHub Actions는 PR과 main에서 검사한다. AWS 설정 전에는 배포 단계가 건너뛰어진다.
운영 비밀번호는 EC2의 `/etc/papertrading.env`에만 기록한다.
GitHub에 SSH 키, AWS 액세스 키, 환경 파일을 등록하지 않는다.

## 1. GitHub의 운영 환경

Settings → Environments에서 `production`을 생성한다.
Deployment branches and tags를 Selected branches and tags로 설정하고 Branch 유형의 `main`만 추가한다.
태그와 PR ref는 허용하지 않는다. **이 제한을 먼저 적용한다.**
AWS가 확인하는 [OIDC subject](https://docs.github.com/en/actions/reference/security/oidc)는
환경을 지정하면 브랜치 대신 환경 이름을 포함한다. main에 쓸 수 있는 사람은 운영 코드를 변경할 수 있다.
쓰기 권한을 제한하고 계정 2FA, 서명된 커밋, 강제 푸시와 브랜치 삭제 금지를 권장한다.

## 2. AWS CloudShell에서 한 번 실행

관리자가 검토한 동일 커밋을 CloudShell과 EC2에서 사용한다. 아래 SHA와 인스턴스 ID를 채운다.

```bash
git clone https://github.com/kwanse/PaperTrading.git
cd PaperTrading
git switch --detach <검토한-전체-커밋-SHA>
bash deploy/aws/bootstrap.sh <인스턴스-ID>
```

서울 리전에서 전용 비공개 S3 버킷, IAM 역할 두 개, 인스턴스 프로파일과
`PaperTrading-Deploy` SSM 문서를 만든다. 기존 GitHub OIDC 공급자가 있으면 재사용한다.
대상 EC2에 프로파일을 연결하고 IMDSv2를 필수로 전환하므로 기존 도구의 호환성을 확인한다.
기존 프로파일이 있는 서버는 자동 교체하지 않는다. 기존 권한을 검토하고 통합한다.
S3는 비용이 발생할 수 있다. 파일은 30일 후 만료되고 이전 버전은 7일 후 정리된다. 스택 삭제 시 버킷은 유지된다.

기본 subject는 소유자와 저장소 ID를 포함한다. GitHub OIDC 설정에서 기존 형식을 쓰는 경우에만
`OIDC_SUBJECT=repo:kwanse/PaperTrading:environment:production`을 지정해 실행한다.
와일드카드나 다른 저장소를 허용하지 않는다.

## 3. EC2 관리자 작업

Amazon Linux 2023, Java 21, PostgreSQL 16, Nginx, AWS CLI v2, Python 3.9 이상이 필요하다.
SSM Agent는 ENV_VAR 보간을 지원하는 버전을 사용한다. AWS 콘솔에서 인스턴스가 Online인지 확인한다.
SSM 접속을 검증한 후 SSH 인바운드를 닫는다. 공개 서비스 포트는 80과 443만 사용한다.

```bash
sudo dnf upgrade -y amazon-ssm-agent
sudo systemctl enable --now amazon-ssm-agent postgresql nginx
sudo systemctl restart amazon-ssm-agent
git clone https://github.com/kwanse/PaperTrading.git
cd PaperTrading
git switch --detach <검토한-전체-커밋-SHA>
sudo bash deploy/ec2/install.sh
sudoedit /etc/papertrading.env
sudo chown root:root /etc/papertrading.env
sudo chmod 600 /etc/papertrading.env
```

설치 스크립트는 기존 환경 파일을 덮어쓰지 않는다. 신규 설치는 DB와 로그인 역할을 먼저 만들고
로컬 TCP 인증을 설정한다. 환경 파일에는 아래 형식으로 실제 값을 작성한다.
기존 DB 비밀번호를 유지하고 따옴표나 공백 없이 한 줄에 한 항목을 쓴다.

```dotenv
DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/papertrading
DATABASE_USER=papertrading
DATABASE_PASSWORD=
SERVER_FORWARD_HEADERS_STRATEGY=native
SERVER_SERVLET_SESSION_COOKIE_SECURE=true
MARKET_ALLOWED_ORIGINS=https://trade.example.com
MARKET_SYMBOLS=BTCUSDT,ETHUSDT
MARKET_DAILY_ARCHIVE=false
```

`MARKET_DAILY_ARCHIVE=false`는 최대 5년치 초봉을 인스턴스에 저장한다.
`/var/lib/papertrading/var/` 아래 캔들과 저널을 보존하고 남은 디스크 공간을 모니터링한다.
이전 상대 경로에서 옮기는 경우 기존 서버를 정지하고 데이터와 소유권을 확인한다.
Flyway V14 적용 시 기존 모의 계좌·주문 데이터가 초기화된다. 기존 DB는 적용 전 백업한다.

Nginx의 기존 HTTPS 설정이 있다면 인증서 설정을 보존하고 root만
`/var/www/papertrading/current`로 바꾼다. 신규 설치는 아래 예시를 사용한다.

```bash
sudo install -m 644 deploy/ec2/papertrading.conf /etc/nginx/conf.d/papertrading.conf
sudoedit /etc/nginx/conf.d/papertrading.conf
# 공개 서비스는 listen 80 및 실제 server_name으로 변경
sudo nginx -t && sudo systemctl reload nginx
sudo dnf install -y certbot python3-certbot-nginx
sudo certbot --nginx --redirect -d trade.example.com
sudo certbot renew --dry-run
```

개인 테스트만 한다면 예시의 루프백 설정을 유지하고 인증서 단계를 생략한다.
환경 파일의 출처는 `http://localhost:8088`, 쿠키 secure는 `false`로 설정하고 SSH 터널을 사용한다.
외부 HTTP로 로그인하지 않는다.

## 4. CI/CD 활성화

CloudShell 출력의 다음 세 항목을 **production 환경의 Variables**에 등록한다.

- `AWS_ROLE_ARN`
- `EC2_INSTANCE_ID`
- `DEPLOY_BUCKET`

그 뒤 Settings → Secrets and variables → Actions → Variables에서
**저장소 변수** `DEPLOY_ENABLED`를 `true`로 등록한다. 첫 배포는 Actions → Paper Trading →
Run workflow → main에서 실행한다. 수동 실행은 양쪽을 다시 빌드한다.

main 푸시는 직전 성공한 main 푸시와 비교한다. 공통 파일이 바뀌면 양쪽을 빌드하고 Markdown만 변경하면 건너뛴다.
검사와 빌드에는 AWS 권한이 없다. 배포 작업은 검증된 빌드 파일을 S3에 생성하고 지정된 인스턴스에
배포 전용 명령만 요청한다. GitHub는 전용 상태 파일에서 성공 또는 실패만 읽는다.
서버는 SHA-256을 대조하고 root 소유의 설치본만 관리자 권한으로 실행한다.
첫 백엔드 배포에서 systemd를 등록하고 이후에도 설치된 서비스 정의를 적용한다.
관리자 스크립트나 유닛 변경은 검토 후 EC2에서 install.sh를 다시 실행해야 한다.
스택 변경은 CloudShell에서 검토 후 bootstrap.sh를 다시 실행한다.

## 5. 확인 및 복구

```bash
sudo systemctl status papertrading --no-pager
curl -fsS http://127.0.0.1:8080/actuator/health
curl -fsS http://127.0.0.1:8080/api/markets/symbols
sudo journalctl -u papertrading -n 80 --no-pager
readlink /opt/papertrading/current
readlink /var/www/papertrading/current
df -h /var/lib/papertrading
```

백엔드 교체 중 짧은 중단이 있다. 시작 또는 헬스 체크에 실패하면 이전 링크를 복구하고 재기동한다.
웹은 index.html과 파일 경로를 검사하고 링크를 교체한다. 첫 배포에 실패하면 새 서비스를 정지한다.
성공 시 각 구성 요소에 현재 버전과 직전 두 버전을 보관한다. DB와 시세는 자동 복구하지 않는다.
수동 복구는 문제가 된 변경을 되돌리는 새 커밋을 main에 푸시한다. 마이그레이션 호환성을 먼저 확인한다.
상태 파일 대기 시간이 초과되면 SSM Run Command에서 실제 결과를 확인한다.
배포를 중지하려면 저장소 변수 DEPLOY_ENABLED를 false로 바꾼다. 실행 중인 명령은 별도로 확인한다.

## 보안 검사

npm audit, Trivy 비밀정보 검사와 JAR의 HIGH·CRITICAL 검사를 수행한다.
Spring MVC 6.2.19에서 [XSLT 화면](https://spring.io/security/cve-2026-47884/)과
[SSE 화면 조각](https://spring.io/security/cve-2026-47890/) 경고는 현재 API에서 해당 기능을 쓰지 않아
2027-03-01 전까지 경고로 표시한다. 버전 변경, 화면 렌더링 코드 감지 또는 기한 경과 시 다시 차단한다.
검사기와 의존성 업데이트 시 체크섬과 예외를 검토한다.
백업, EBS 스냅샷, Nginx 인증서 갱신 상태와 GitHub 저장소 보호 설정은 운영자가 별도로 관리한다.
