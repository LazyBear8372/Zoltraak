# Identifier

## source, sink 후보 추출

APK의 DEX에서 APK 외부 메서드 호출과, `android.jar`에 선언된 프레임워크 콜백을 앱이 구현한 메서드를 source·sink 후보로 추출한다. APK 내부 선언이 확인된 호출은 제외하고, `android.jar`에서 선언을 찾으면 그 시그니처를 사용하고 `declarationResolved: true`로 표시한다. 선언을 못 찾으면 DEX 시그니처를 유지하고 `declarationResolved: false`로 표시한다.

source, sink 후보 추출은 APK별로 한 번만 수행된다.

Identifier와 FlowDroid는 APK별로 선택한 `android.jar`를 함께 사용한다.

- APK 매니페스트에 `android:compileSdkVersion`이 있으면 설치된 SDK에서 같은 API 레벨의 `android.jar`를 사용한다. 해당 버전이 없으면 필요한 SDK 플랫폼을 안내하고 오류로 종료한다.
- `compileSdkVersion`이 없으면 설정된 SDK의 `platforms/`에서 설치된 최고 API 레벨의 `android.jar`를 사용하고 선택한 버전을 로그에 남긴다.
- `--android-jar <경로>`로 JAR 파일을 직접 지정할 수 있다. APK에 `compileSdkVersion`이 있으면 JAR 옆 `source.properties`의 `AndroidVersion.ApiLevel`과 일치해야 한다. 버전이 다르거나 확인할 수 없으면 오류로 종료한다.

## Identifier LLM 요청

Identifier LLM은 `agents.yaml`의 `sourceSinkIdentifier.llms`에 적힌 대로 구성된다.

`sourceSinkIdentifier.llms`의 `provider`에는 `openai`, `anthropic`(Claude), `google`(Gemini), `openrouter`를 지정한다. 각 항목의 `apiKey`에는 해당 제공자의 API 키를 직접 입력한다. `model`에는 `openai/gpt-oss-120b`와 같은 모델 ID를, `reasoningEffort`는 모델의 추론 강도를 설정한다. `vulnerabilityType`은 Identifier의 프롬프트에 그대로 전달되는 분석 설명이다. Identifier는 APK별 후보 목록을 요청당 최대 20개씩 나누어 분류한다. `additionalPrompt`는 선택 항목이며, 값이 있으면 프롬프트에서 `vulnerabilityType` 뒤에 분류 지침으로 추가된다.

## FlowDroid XML 생성 및 전달

분류된 source, sink 후보가 하나라도 있으면, 검증된 정의를 Java 객체로 FlowDroid에 전달하고 해당 설정 항목의 XML 파일로 저장한다.
