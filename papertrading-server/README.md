# papertrading-server

Paper Trading의 Kotlin Spring Boot 서버를 개발할 위치입니다.
현재 서버 프로젝트와 실행 코드는 아직 생성하지 않았습니다.

## 결정된 사항

- 언어와 프레임워크: Kotlin, Spring Boot
- 실시간 시세 전달: WebSocket
- 저장소: 클라이언트와 함께 상위 `PaperTrading` 저장소에서 관리

## 서버 개발을 시작할 때

1. JDK, Spring Boot 버전과 필요한 의존성을 정합니다.
2. 이 폴더에 서버 프로젝트와 Gradle Wrapper를 생성합니다.
3. 인증, 시세 구독·해제와 이벤트 형식, 주문·잔고 API 규격을 정합니다.
4. 클라이언트의 Mock 데이터 연결부를 실제 서버와 연동합니다.

실행·테스트 명령은 서버 초기화 후 이 문서에 기록합니다.
