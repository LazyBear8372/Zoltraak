# Identifier

`identifier/`에는 DEX로부터 source, sink 후보 추출, Identifier LLM 요청, 응답 검증, FlowDroid XML 생성 코드가 있다.

`--apk`를 생략하면 `Main.java`가 `apks/`에 있는 APK를 분석한다.

Identifier는 `agents.yaml`의 `sourceSinkIdentifier.llms`에 적힌 순서대로 구성된다.

`sourceSinkIdentifier.llms`의 `provider`에는 `openai`, `anthropic`(Claude), `google`(Gemini), `openrouter`를 지정한다. 각 항목의 `apiKey`에는 해당 제공자의 키를 직접 입력한다.

OpenRouter의 `model`에는 `openai/gpt-oss-120b`와 같은 모델 ID를 입력한다. `reasoningEffort: default`는 모델의 기본 설정을 사용한다. 다른 추론 강도를 지정할 경우 해당 모델이 지원하는 값을 사용한다.

`vulnerabilityType`은 분류 프롬프트에 그대로 전달하는 분석 설명이다. Identifier는 APK별로 후보를 최대 20개씩 받아 분류한다.

XML은 APK별로 디렉토리를 가지고 XML 파일은 LLM 단위로 저장한다.

Android SDK 경로는 `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `~/Android/Sdk` 순서로 확인한다. 콜백 선언과 메서드 계층은 설치된 플랫폼 중 가장 높은 API 레벨의 `android.jar`에서 읽는다.
