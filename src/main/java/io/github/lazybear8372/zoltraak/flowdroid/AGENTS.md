# FlowDroid

## 분석 입력

`Main`은 APK마다 후보 추출과 FlowDroid 분석에 같은 `android.jar`를 사용한다. Identifier별 분류 결과에 source·sink 정의가 있으면, 메모리에서 생성한 `XMLSourceSinkParser`를 `ISourceSinkDefinitionProvider`로 전달해 FlowDroid를 한 번 실행한다. 이때 사용한 정의는 XML 파일로도 저장한다.

## Taint 분석

`DataFlowDirection.Forwards`를 사용해 각 source에서 sink 방향으로 정방향 추적한다.

데이터 흐름 solver는 `FineGrainedGC`를 사용해 분석 중 더 이상 필요한 경로 간선을 정리한다.

FlowDroid 작업 스레드는 최대 2개로 제한하고, 경로 복원은 순차 처리해 메모리 사용량을 줄인다.

JVM 속성 `zoltraak.flowdroid.lowMemory=true`는 예외 흐름 추적을 끄고, 정적 필드 추적을 효율적인 모드로 바꾸며, 최대 접근 경로 길이와 합류점 추상화 수를 각각 1로 제한한다. 또한 동일한 source–sink 쌍의 경로 변형을 하나로 합친다. 메모리 사용량이 줄 수 있지만 경로와 흐름을 놓치거나 부정확하게 보고할 수 있으므로 실행별로 선택한다.

FlowDroid의 기본 라이브러리 요약을 `SummaryTaintWrapper`로 적용한다. 예를 들어 Intent를 통한 데이터 전달을 분석할 때 `putExtra()`는 값이 `Intent` 내부로 이동하는 중간 단계이며, `sendBroadcast()`의 `Intent` 인자가 전송 sink 후보이다.

`PathReconstructionMode.Fast`로 FlowDroid가 찾은 데이터 흐름의 중간 Jimple 경로를 단순화를 허용해 복원한다.

경로 복원 제한은 JVM 시스템 속성 `zoltraak.flowdroid.maxPathLength`, `zoltraak.flowdroid.maxPathsPerAbstraction`, `zoltraak.flowdroid.pathBatchSize`로 양의 정수를 지정해 실행별로 조정한다. 기본값은 추상화당 최대 경로 수 3개, 배치 크기 1개이며, 최대 경로 길이는 FlowDroid 기본값을 사용한다. 최대 경로 수나 길이 제한을 낮추면 일부 경로가 누락될 수 있다.

`pathAgnosticResults=false` 옵션을 통해 FlowDroid가 동일한 source–sink 쌍의 경로 변형을 보존한다. 같은 Jimple 문장이 다른 taint 상태에서 반복 기록될 수 있으므로 한 쌍에서 여러 복원 경로가 나올 수 있다.

## 저장 및 전달

`Main`은 XML과 같은 디렉터리에 있는 `identifier-<설정 순번>.taint-paths.json`의 경로를 `FlowDroidAnalysis`에 넘긴다. `FlowDroidAnalysis`는 결과를 이 경로에 저장한 뒤 `TaintPaths` 객체를 반환하고, `Main`은 이 객체를 매핑 단계에 넘긴다.

`path`는 데이터가 흐르는 `source → sink` 순서다. 각 항목에는 Jimple 문장과 확인할 수 있는 경우 소속 메서드 시그니처를 기록한다.

분석 또는 결과 저장에 실패하면 `ApkPipeline`은 XML 옆에 `identifier-<설정 순번>.flowdroid.error.json`을 저장하고 대시보드 Artifacts에 등록한다. 발생 시각, APK·XML 경로, 예외 유형·메시지·원인과 스택 트레이스를 기록한다. FlowDroid가 결과 객체에 보고한 오류와 비정상 종료도 포함하며, 로그 저장 실패는 원래 오류의 suppressed 예외로 남긴다.

생성한 내부 infoflow 엔진에는 `setThrowExceptions(true)`를 적용한다. FlowDroid가 예외를 내부에서 처리한 뒤 빈 집계 결과를 반환하더라도 분석 성공으로 오인하지 않도록, 내부 예외를 외부의 오류 JSON 저장 로직까지 전달한다.

`NullSafeSourceSinkManager`는 호출별 실제 Jimple 인자가 `NullConstant`인 위치의 source·sink 정의를 접근 경로 생성 전에 제외한다. 해당 위치만 제거한 정의 사본을 사용하므로 같은 시그니처의 다른 호출이나 다른 인자·base·반환값 정의는 유지한다. 모든 위치가 제외되면 그 호출의 해당 정의를 제거하여 FlowDroid의 빈 정의 fallback이 적용되지 않게 한다. 실제 값이 불명확한 지역 변수를 null이라고 추정하지 않으며, sink 후보 조회의 `sourceAccessPath == null`은 인자의 null 여부와 구분한다. XML과 원본 FlowDroid JAR은 변경하지 않는다.
