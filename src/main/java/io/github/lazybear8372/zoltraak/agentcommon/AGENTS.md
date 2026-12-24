# Agent Common

Verifier와 Auditor가 공유하는 모델 요청과 읽기 전용 Java 조회 API를 제공한다. Identifier는 현재 시그니처만 사용하는 단일 분류 요청으로 실행한다. 실물 기기 도구는 Verifier와 Auditor에만 제공한다.

## agent tools

아래 다섯 함수 도구는 Java API를 직접 호출하고, 웹 검색은 모델 공급자 API를 사용한다. JSON 예시는 에이전트가 전달하는 도구 인자이며, 예시의 클래스명·메서드명·기기 ID는 실제 분석 대상에 맞게 바꾼다.

### get_java_method

분석 대상 APK에서 디컴파일된 Java 메서드 하나의 선언과 본문을 조회한다. 분기 조건, 입력값 검사, 호출 관계를 확인할 때 사용한다.

- `originalClassName`: 코드 슬라이스 또는 Identifier 후보의 `javaMethod.originalClassName`이나 `callers[].originalClassName`. APK의 DEX에 기록된 클래스명을 조회 키로 사용하고, JADX 매핑을 통해 대응하는 Java 코드를 읽는다.
- `signature`: 코드 슬라이스 또는 Identifier 후보의 `javaMethod.signature`나 `callers[].signature`. 메서드명과 DEX 디스크립터를 그대로 전달한다. 예를 들어 `onCreate(Landroid/os/Bundle;)V`는 `Bundle` 인자를 받고 반환값이 없는 메서드다.

```json
{"originalClassName":"com.example.MainActivity","signature":"onCreate(Landroid/os/Bundle;)V"}
```

성공하면 Java 코드 텍스트를 반환한다. 메서드를 찾지 못하거나 후보가 여러 개이거나 Java 코드가 없으면 `NOT_FOUND`, `AMBIGUOUS`, `NO_JAVA_CODE` 등의 사유와 함께 오류를 반환한다. 클래스 전체 조회나 문자열 검색 기능은 제공하지 않는다.

### get_android_manifest

분석 대상 APK의 `AndroidManifest.xml`을 XML 텍스트로 반환한다. SDK 버전, 권한, 컴포넌트의 `exported` 설정, 인텐트 필터 등을 확인할 때 사용한다. 기본 제공하며 인자는 없다.

현재 분석 중인 APK만 조회하므로 APK 경로나 컴포넌트 이름을 인자로 넣지 않는다. Manifest를 읽을 수 없으면 오류를 반환한다.

### get_android_flag_constants

선택한 `android.jar`의 클래스에 선언된 정수 상수를 조회하여 숫자 값의 의미를 확인한다. `android.jar`가 `JadxReviewTools`에 제공된 경우 사용할 수 있다.

- `className`: 상수를 선언한 클래스의 전체 이름. 중첩 클래스는 `android.view.WindowManager$LayoutParams`처럼 `$`로 구분한다.
- `value`: 10진수 또는 `0x` 접두사의 16진수 문자열. JSON 숫자가 아닌 문자열로 전달하며, 64비트 범위의 정수를 지원한다.

```json
{"className":"android.app.PendingIntent","value":"0x08000000"}
```

반환값은 `className`, `value`, `exactMatches`, `bitMatches`를 담은 JSON이다.

- `exactMatches`: 입력값과 정확히 같은 상수 목록.
- `bitMatches`: 정확히 일치하는 상수를 제외하고, 입력값에 포함된 단일 비트 상수 후보 목록.
- 각 후보는 `name`, `type`(`int` 또는 `long`), `hexValue`를 담는다.

지정 클래스에 직접 선언된 `public static final int/long` 중 클래스 파일에 상수 값이 기록된 필드만 조회한다. 상속된 필드는 선언 클래스를 지정해야 한다. 두 목록이 비어 있어도 조회 자체는 성공한 것이며, 클래스 누락·잘못된 인자·SDK 파일 읽기 실패는 오류로 반환한다. 결과는 분석에 선택한 SDK 기준이다.

### get_android_device_environment

연결된 실물 Android 기기의 버전과 실행 환경을 조회한다. `--dynamic`으로 실행한 경우에만 제공한다.

- `deviceId`: 도구 스키마의 `deviceId` 열거 목록에 있는 기기 별칭. ADB 시리얼 대신 `device-1` 같은 ID를 사용한다.

```json
{"deviceId":"device-1"}
```

`deviceId`, `androidVersion`, `apiLevel`, `supportedAbis`를 담은 JSON을 반환한다. 기기별 티켓을 획득해 조회하며, 알 수 없는 ID나 연결·환경 조회 실패는 오류로 반환한다.

### run_adb

지정한 실물 기기에서 ADB 하위 명령을 실행한다. 앱 동작과 기기 상태를 관찰하는 동적 검증에 사용하며, `--dynamic`으로 실행한 경우에만 제공한다.

- `deviceId`: 사용 가능한 기기 별칭.
- `arguments`: ADB 하위 명령을 구성하는 비어 있지 않은 문자열 배열. 각 항목을 인자 하나로 전달한다. `adb` 실행 파일명이나 기기 선택용 `-s <시리얼>`은 포함하지 않는다.

```json
{"deviceId":"device-1","arguments":["shell","getprop","ro.build.version.sdk"]}
```

반환값은 `exitCode`와 표준 출력·표준 오류를 합친 `output`을 담은 JSON이다. 종료 코드가 0이 아니면 결과를 오류로 표시한다.

- 명령 허용 목록은 없으며, 같은 기기의 작업은 Verifier와 Auditor가 공유하는 티켓으로 순차 실행한다.
- 실행 시간은 60초, 출력은 32 KiB로 제한한다. 시간이나 출력 한도를 넘으면 오류를 반환한다.
- 대화형 입력과 바이너리 출력은 지원하지 않는다. 출력은 유효한 UTF-8 텍스트여야 한다.

### 웹 검색

분석에 필요한 API 동작, 공식 문서, 버전별 변경 사항 등을 검색한다. `--dynamic`과 무관하게 공급자별 도구를 모델 요청에 등록한다.

| 공급자 | 등록되는 검색 도구 | 코드상 등록 조건 |
| --- | --- | --- |
| OpenAI | Responses API 웹 검색 | 항상 등록 |
| Claude | 웹 검색 도구(`WebSearchTool20250305`) | 항상 등록 |
| OpenRouter | `openrouter:web_search` | 항상 등록 |
| Gemini | Google Search | 모델명이 `gemini-3`·`gemini-4` 계열로 판별될 때만 등록(`models/` 접두사 허용) |

공통 Java 함수 이름이나 JSON 인자 스키마는 없다. 모델이 공급자 형식에 맞춰 검색을 요청하고, 검색 결과도 공급자 응답을 통해 받는다. 예를 들어 Android API 동작을 확인할 때 API 이름과 Android 버전을 검색어에 포함한다. 실제 사용 가능 여부는 선택한 모델과 공급자의 지원 여부에 따른다.

## 에이전트 설정과 실행

`ReviewAgent`는 `agents.yaml`의 `verifier.agents`와 `auditor.agents`에서 역할별 설정을 읽고, LLM 요청과 도구 호출을 공통으로 처리한다. 역할별 프롬프트는 `VerifierPrompt`와 `AuditorPrompt`에서 구성한다.

Java 메서드, AndroidManifest, SDK 상수 조회 안내는 `ReviewPrompt`에 공통으로 정의한다. `ReviewAgent`는 각 요청에 `withLookupGuidance()`를 적용하고, 동적 검증이 활성화되면 기기 안내를 추가한다. 웹 검색 안내는 지원되는 공급자 요청을 만들 때 추가한다.

같은 경로의 초기 검토와 후속 검토는 역할별 대화 이력을 공유한다. 다른 경로를 처리할 때는 새 대화 이력을 사용한다.

## 동적 검증 지원

`--dynamic`이 활성화되면 `AndroidDevices`가 ADB를 통해 연결·인증된 실물 Android 기기를 찾고, 각 기기에 분석 대상 APK를 설치한다. `ReviewPrompt`는 시스템 프롬프트에 동적 검증 안내를 덧붙인다.

`ReviewProviders`는 시스템 프롬프트와 함께 사용 가능한 도구의 이름, 설명, 인자 형식을 LLM API에 보낸다. LLM이 도구 호출을 요청하면 Zoltraak이 실행하고 결과를 다음 요청에 담아 돌려준다.

`ReviewTools`는 `get_android_device_environment`를 LLM API의 함수 도구로 제공한다. LLM이 `deviceId`로 조회를 요청하면 `ReviewTools`가 `AndroidDevices`를 직접 호출하여 Android 버전, API 레벨, 지원 ABI를 반환한다.

`ReviewTools`는 동적 검증 중 `run_adb`도 제공한다. Verifier와 Auditor는 `deviceId`와 ADB 하위 명령의 인자 배열을 전달하며, 별도 명령 허용 목록은 없다. 종료 코드와 합쳐진 텍스트 출력을 돌려준다. 대화형 명령은 지원하지 않고 실행 시간은 60초, 출력은 32 KiB로 제한한다.

기기마다 티켓이 하나씩 있다. APK 설치, 환경 조회, 범용 명령은 해당 기기의 티켓을 획득해 처리하고 끝나면 반납한다.

## 그룹 입력

`method_slice`는 메서드 집합의 각 메서드를 제공하며 순번은 인용용이다. `end_of_flow`에는 `sliceCount`와 전체 `sourceSinkPairs`가 들어간다. 각 쌍은 source, sink, 원본 taint 보고서의 `originalFlowNumbers`를 보존한다. 원본 경로 번호와 검토 그룹 번호는 다르다.

Identifier의 `ReviewAgent.classify()` 도구 루프 경로는 현재 비활성 상태이며, `IdentifierClient.classify()`로 배치당 단일 분류 요청을 보낸다. `JadxReviewTools`는 지연 생성한 APK별 JADX 결과를 공유한다. 외부 API의 호출자 정보는 DEX 후보 추출 시 수집한다.

Identifier의 조회 관찰 기능은 현재 실행 경로에서 사용하지 않는다. 원래 도구 인스턴스나 다른 Identifier·Verifier·Auditor의 관찰 설정은 변경하지 않는다. 조회 로그에는 본문을 저장하지 않는다.
