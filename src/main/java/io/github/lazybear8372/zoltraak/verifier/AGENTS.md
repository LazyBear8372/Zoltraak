# Verifier

taint 경로가 취약한지 판단하는 AI agent

## code slice 분석

Mapping이 메서드 집합으로 통합한 검토 그룹을 분석한다. 메서드 순서와 반복 및 부분집합을 합쳤으므로 slice 순번은 실행 순서가 아니다. 각 매핑된 메서드의 본문을 조회하고 `sourceSinkPairs`의 모든 호출 쌍을 검토한다. 하나라도 근거가 있으면 SUPPORTED, 모든 쌍을 배제할 수 있으면 NOT_SUPPORTED, 그 외는 INSUFFICIENT_EVIDENCE이다. 미해결 쌍은 limitations에 기록한다. 원본 경로는 `originalFlowNumbers`로 추적한다.

## tool

`get_java_method`: JADX를 이용해서 Java로 디컴파일된 관련 메서드, 분기 조건, 입력값 검증 로직 등을 확인한다. `JadxReviewTools`가 Java 메서드 API를 직접 호출한다.

`get_android_manifest`: 분석 대상 APK의 AndroidManifest.xml 조회.

`get_android_flag_constants`: 선택한 `android.jar`에 선언된 정수 상수 조회.

`get_android_device_environment`:  `--dynamic` 옵션이 주어진 경우 사용 가능. 실물 기기의 Android 버전, API 레벨, 지원 ABI 조회.

`run_adb`: `--dynamic` 옵션이 주어진 경우 사용 가능. 지정된 실물 기기에서 ADB 명령을 실행하여 동적 검증 수행.

## 보고서 제작 및 전달

주어진 검토 그룹별로 `identifier-<번호>.verifier-<그룹 번호>.json`이라는 이름의 보고서를 작성한다. 이 보고서는 Verifier가 작성한 보고서를 검토하는 역할을 하는 Auditor 에이전트에게 객체로 제공된다.

Verifier는 세 가지 판정을 내린다.
- SUPPORTED: 취약점 가설을 뒷받침하는 근거가 존재함.
- NOT_SUPPORTED: 해당 경로에서 취약점 가설이 성립하지 않음.
- INSUFFICIENT_EVIDENCE: 근거가 부족하여 판단할 수 없음.

Auditor는 보고서를 검토한 결과 부족한 부분이 있다고 판단되면 Verifier에게 피드백을 보내고 Verifier는 피드백의 내용을 참고하여 보고서를 다시 작성한다. Auditor와 Verifier의 피드백 루프는 최대 3회 가능하다.

Verifier는 Auditor의 검토가 끝날 때까지 새로운 code slice 분석 요청을 받지 않고 Auditor의 피드백을 기다린다. 피드백 루프 한계에 도달하거나 Auditor가 문제가 없다고 판단할 시 보고서를 로컬에 저장시키고 해당 세션을 닫고 새로운 세션에서 code slice를 받는다.
