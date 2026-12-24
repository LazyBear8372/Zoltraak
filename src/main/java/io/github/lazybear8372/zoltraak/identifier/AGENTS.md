# Identifier

## source, sink 후보 추출

APK의 모든 DEX 클래스를 메서드 선언 해석에 사용한다. `android.support.*`와 `android.arch.*` 코드에서 발생한 호출과 두 패키지에서 구현한 콜백은 후보 수집에서 제외한다.

나머지 앱과 라이브러리 코드에서 호출한 APK 외부 메서드와 두 패키지의 API는 외부 API 후보로 추출한다. 선언을 찾으면 선언 시그니처와 `declarationResolved: true`를 사용한다. 선언을 못 찾으면 DEX 시그니처와 `declarationResolved: false`를 사용한다. 프레임워크 콜백 후보는 `android.jar`의 선언에 대응하는 APK 구현 메서드다.

source, sink 후보 추출은 APK별로 한 번만 수행된다.

Identifier와 FlowDroid는 APK별로 선택한 `android.jar`를 함께 사용한다.

- APK 매니페스트에 `android:compileSdkVersion`이 있으면 설치된 SDK에서 같은 API 레벨의 `android.jar`를 사용한다. 해당 버전이 없으면 필요한 SDK 플랫폼을 안내하고 오류로 종료한다.
- `compileSdkVersion`이 없으면 설정된 SDK의 `platforms/`에서 설치된 최고 API 레벨의 `android.jar`를 사용하고 선택한 버전을 로그에 남긴다.
- `--android-jar <경로>`로 JAR 파일을 직접 지정할 수 있다. APK에 `compileSdkVersion`이 있으면 JAR 옆 `source.properties`의 `AndroidVersion.ApiLevel`과 일치해야 한다. 버전이 다르거나 확인할 수 없으면 오류로 종료한다.

## Identifier 시그니처 분류 요청

Identifier는 `agents.yaml`의 `sourceSinkIdentifier.llms`에 적힌 대로 구성된다.

`sourceSinkIdentifier.llms`의 `provider`에는 `openai`, `anthropic`(Claude), `google`(Gemini), `openrouter`를 지정한다. 각 항목의 `apiKey`에는 해당 제공자의 API 키를 직접 입력한다. `model`에는 `openai/gpt-oss-120b`와 같은 모델 ID를, `reasoningEffort`는 모델의 추론 강도를 설정한다. `vulnerabilityType`은 Identifier의 프롬프트에 그대로 전달되는 분석 설명이다. Identifier는 APK별 후보 목록을 배치당 최대 20개씩 나누어 분류한다. 각 배치는 기존 공급자별 분류 요청을 사용하며 도구를 등록하지 않는다. 응답 직후 XML 생성기와 동일한 기준으로 JSON 문법, 후보 ID의 누락·중복, 역할과 인자 위치를 검증한다. `additionalPrompt`는 선택 항목이며, 값이 있으면 프롬프트에서 `vulnerabilityType` 뒤에 분류 지침으로 추가된다.

## FlowDroid XML 생성 및 전달

분류된 source, sink 후보가 하나라도 있으면, 검증된 정의를 Java 객체로 FlowDroid에 전달하고 해당 설정 항목의 XML 파일로 저장한다.

## 오류 로그

LLM 분류 또는 XML 생성·입력 처리에 실패하면 APK 산출물 디렉터리에 `identifier-<설정 순번>.error.json`을 저장한다. 모델, 발생 시각, 배치 번호, API 오류 정보, 잘못된 원본 응답과 예외 스택 트레이스를 기록하며 대시보드 Artifacts에 등록한다. 로그 저장에 실패해도 원래 오류를 유지한다.

## 현재 실행 모드

Identifier의 JADX 본문 조회를 일시적으로 비활성화했다. 시그니처, 메서드 디스크립터, 콜백의 외부 선언과 선언 해석 여부만 모델 입력에 전달한다. 호출자 목록과 javaMethod 조회 키는 전달하지 않고 조회 관련 프롬프트도 포함하지 않는다. API 후보 추출에서 수집한 호출자 메타데이터는 내부에 남아 있지만 분류 요청에는 사용하지 않는다.

Verifier·Auditor는 기존 Java 본문 조회 도구를 계속 사용하며 메서드 집합별 경로 그룹화도 유지한다. 현재 모드에서는 JADX 결과를 매핑 시 처음 생성하고 이후 검토 단계가 공유한다.

## 배치별 JADX 조회 로그

APK 산출물 디렉터리의 `identifier-<설정 순번>.batch-<배치 번호>.lookups.jsonl`에 조회 이력을 한 줄씩 즉시 저장하고 대시보드 Artifacts에 등록한다. 배치 시작과 완료·실패, 실제 `get_java_method` 호출의 시작·결과, 클래스명, DEX 메서드 시그니처, 반환 본문 문자 수, 조회 횟수와 실패 횟수를 기록한다. `returnedCharacters`는 토큰 수가 아닌 Java 문자열 길이다. 조회를 하지 않은 배치도 0회 기록을 남긴다.

본문과 전체 모델 대화 및 인증 정보는 기록하지 않는다. API 오류로 배치가 중단되어도 이전 조회 기록은 유지한다. 로그 쓰기 실패는 경고로 알리고 원래 분류 결과나 요청 오류를 바꾸지 않는다. 터미널에도 메서드별 결과와 배치별 조회 횟수를 출력한다. 배치 완료와 후보 완료 수는 응답의 JSON 및 후보·위치 검증을 통과한 시점에 갱신한다. 이후 XML 파일 생성·저장 오류는 기존 오류 로그를 따른다.


현재 모드의 배치 로그에는 시작·완료·실패와 조회 0회가 기록된다. 로그는 과거 실행의 조회 이력과 구분하여 해석한다.

## JSON 형식 재요청

유효하지 않은 응답은 해당 배치만 최대 3회 재요청한다(최초 요청 포함 최대 4회). 같은 후보 목록, 직전 원문과 검증 오류를 보내 수정하도록 요청한다. 이미 성공한 배치를 다시 실행하지 않으며 재요청 도중에는 완료 후보 수를 올리지 않는다. 배치 로그의 `format_retry` 이벤트와 터미널에 재요청 번호 및 검증 오류를 남긴다. 한도를 소진하면 마지막 원문과 검증 오류를 `BatchFailure`로 전달해 기존 오류 JSON에 보존한다. HTTP·연결·타임아웃 등의 요청 실패는 이 JSON 재요청 대상으로 취급하지 않는다. 기존 HTTP 429 재시도 정책은 유지한다.
