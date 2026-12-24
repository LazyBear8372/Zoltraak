# Auditor

Verifier의 보고서를 검토하는 AI agent

## Verifier 보고서 분석

Verifier가 taint path에 대해 취약점이 맞느지 검증한 보고서를 Auditor가 분석하여 Verifier의 보고서 내용이 합리적이면 통과시키고 그렇지 못할 경우 Verifier에게 피드백과 함께 재검토 요청을 보낸다.

## tool

`get_java_method`: JADX를 이용해서 Java로 디컴파일된 관련 메서드, 분기 조건, 입력값 검증 로직 등을 확인한다. `JadxReviewTools`가 Java 메서드 API를 직접 호출한다.

`get_android_manifest`: 분석 대상 APK의 AndroidManifest.xml 조회.

`get_android_flag_constants`: 선택한 `android.jar`에 선언된 정수 상수 조회.

`get_android_device_environment`:  `--dynamic` 옵션이 주어진 경우 사용 가능. 실물 기기의 Android 버전, API 레벨, 지원 ABI 조회.

`run_adb`: `--dynamic` 옵션이 주어진 경우 사용 가능. 지정된 실물 기기에서 ADB 명령을 실행하여 동적 검증 수행.

## 보고서 검토 결과

Auditor는 세 가지 판정을 내린다.
- APPROVE: Verifier의 보고서가 통과됨
- REQUEST_REVISION: Verifier의 보고서가 통과되지 않음. Verifier에게 피드백을 전달해야 한다.

AUditor는 Verifier의 보고서르 검토한 결과 문제가 없고 합리적이라고 판단되면 보고서를 승인하고 최종 Markdown 보고서를 작성한다.

Auditor는 보고서를 검토한 결과 부족한 부분이 있다고 판단되면 Verifier에게 피드백을 보내고 Verifier는 피드백의 내용을 참고하여 보고서를 다시 작성한다. Auditor와 Verifier의 피드백 루프는 최대 3회 가능하다.

## 메서드 집합별 검토

입력은 순서와 반복 및 부분집합을 합친 메서드 그룹이다. `sourceSinkPairs`의 모든 호출 쌍에 대한 검토 범위와 미해결 사항을 감사한다. slice 순번을 실행 순서로 해석하거나 다른 쌍의 source와 sink를 조합하지 않는다. 원본 경로 번호는 각 쌍의 `originalFlowNumbers`에 있다.
