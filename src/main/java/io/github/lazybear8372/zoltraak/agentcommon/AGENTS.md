# Agent Common

Verifier와 Auditor가 공유하는 LLM 요청, JADX MCP 서버, 실물 기기 지원을 제공한다.

## JADX MCP

`Main`은 `mapping`에서 만든 `JadxOutput`을 `JadxMcpServer`에 전달한다. 서버는 Zoltraak과 같은 JVM에서 실행되며, `get_java_method` 요청을 받으면 원래 클래스명과 DEX 메서드 시그니처로 디컴파일된 Java 메서드의 선언과 본문을 조회해 반환한다.

`JadxReviewTools`는 검토 요청마다 MCP 클라이언트 세션을 열어 이 도구를 호출한다.

## 에이전트 설정과 실행

`ReviewAgent`는 `agents.yaml`의 `verifier.agents`와 `auditor.agents`에서 역할별 설정을 읽고, LLM 요청과 도구 호출을 공통으로 처리한다. 역할별 프롬프트는 `VerifierPrompt`와 `AuditorPrompt`에서 구성한다.

같은 경로의 초기 검토와 후속 검토는 역할별 대화 이력을 공유한다. 다른 경로를 처리할 때는 새 대화 이력을 사용한다.

## 동적 검증 지원

`--dynamic`이 활성화되면 `AndroidDevices`가 ADB를 통해 연결·인증된 실물 Android 기기를 찾고, 각 기기에 분석 대상 APK를 설치한다. `ReviewPrompt`는 시스템 프롬프트에 동적 검증 안내를 덧붙인다.

`ReviewProviders`는 시스템 프롬프트와 함께 사용 가능한 도구의 이름, 설명, 인자 형식을 LLM API에 보낸다. LLM이 도구 호출을 요청하면 Zoltraak이 실행하고 결과를 다음 요청에 담아 돌려준다.

`ReviewTools`는 `get_android_device_environment`를 LLM API의 함수 도구로 제공한다. LLM이 `deviceId`로 조회를 요청하면 `ReviewTools`가 `AndroidDevices`를 직접 호출하여 Android 버전, API 레벨, 지원 ABI를 반환한다.

`ReviewTools`는 동적 검증 중 `run_adb`도 제공한다. Verifier와 Auditor는 `deviceId`와 ADB 하위 명령의 인자 배열을 전달하며, 별도 명령 허용 목록은 없다. 종료 코드와 합쳐진 텍스트 출력을 돌려준다. 대화형 명령은 지원하지 않고 실행 시간은 60초, 출력은 32 KiB로 제한한다.

기기마다 티켓이 하나씩 있다. APK 설치, 환경 조회, 범용 명령은 해당 기기의 티켓을 획득해 처리하고 끝나면 반납한다.
