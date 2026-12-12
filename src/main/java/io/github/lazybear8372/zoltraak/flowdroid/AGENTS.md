# FlowDroid

## 분석 입력

- APK마다 Identifier의 소스·싱크 정의를 메모리의 `ISourceSinkDefinitionProvider`로 전달해 분석한다. 후보 추출에 사용한 Android SDK의 `android.jar`를 FlowDroid에도 전달한다.
- 추적 시작점과 끝점, 추적할 인자와 반환값은 같은 정의를 바탕으로 Source/Sink XML에도 저장한다.

## Taint 분석

- `DataFlowDirection.Forwards`를 사용해 각 source에서 sink 방향으로 정방향 추적한다.
- FlowDroid의 기본 라이브러리 요약을 `SummaryTaintWrapper`로 적용한다. 예를 들어 Intent를 통한 데이터 전달을 분석할 때 `putExtra()`는 값이 `Intent` 내부로 이동하는 중간 단계이며, `sendBroadcast()`의 `Intent` 인자가 전송 sink 후보다.

## 경로 복원과 출력

- `PathReconstructionMode.Precise`로 복원한 Jimple 경로를 `TaintPaths` 객체로 매핑에 넘긴다. 실행 진입점은 같은 결과를 XML 옆의 `identifier-<설정 순번>.taint-paths.json`에 저장한다. `path`는 데이터가 흐르는 `source → sink` 순서이며, 각 항목에는 Jimple 문장과 소속 메서드 시그니처를 기록한다.
- `pathAgnosticResults=false`로 동일한 source–sink 쌍의 경로 변형을 보존한다. 같은 Jimple 문장이 다른 taint 상태에서 반복 기록될 수 있으므로 한 쌍에서 여러 복원 경로가 나올 수 있다.
