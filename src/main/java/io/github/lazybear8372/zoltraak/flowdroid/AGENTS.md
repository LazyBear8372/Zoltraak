# FlowDroid

## 분석 입력

`Main`은 APK마다 후보 추출과 FlowDroid 분석에 같은 `android.jar`를 사용한다. Identifier별 분류 결과에 source·sink 정의가 있으면, 메모리에서 생성한 `XMLSourceSinkParser`를 `ISourceSinkDefinitionProvider`로 전달해 FlowDroid를 한 번 실행한다. 이때 사용한 정의는 XML 파일로도 저장한다.

## Taint 분석

`DataFlowDirection.Forwards`를 사용해 각 source에서 sink 방향으로 정방향 추적한다.

FlowDroid의 기본 라이브러리 요약을 `SummaryTaintWrapper`로 적용한다. 예를 들어 Intent를 통한 데이터 전달을 분석할 때 `putExtra()`는 값이 `Intent` 내부로 이동하는 중간 단계이며, `sendBroadcast()`의 `Intent` 인자가 전송 sink 후보이다.

`PathReconstructionMode.Precise`로 FlowDroid가 찾은 데이터 흐름의 중간 Jimple 문장을 단순화 없이 복원한다.

`pathAgnosticResults=false` 옵션을 통해 FlowDroid가 동일한 source–sink 쌍의 경로 변형을 보존한다. 같은 Jimple 문장이 다른 taint 상태에서 반복 기록될 수 있으므로 한 쌍에서 여러 복원 경로가 나올 수 있다.

## 저장 및 전달

`Main`은 XML과 같은 디렉터리에 있는 `identifier-<설정 순번>.taint-paths.json`의 경로를 `FlowDroidAnalysis`에 넘긴다. `FlowDroidAnalysis`는 결과를 이 경로에 저장한 뒤 `TaintPaths` 객체를 반환하고, `Main`은 이 객체를 매핑 단계에 넘긴다.

`path`는 데이터가 흐르는 `source → sink` 순서다. 각 항목에는 Jimple 문장과 확인할 수 있는 경우 소속 메서드 시그니처를 기록한다.
