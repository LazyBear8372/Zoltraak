# Jimple–Java 매핑

## 매핑 기준

Jimple 경로에 등장한 메서드 시그니처를 집합으로 묶는다. 순서와 반복이 다른 같은 집합은 하나의 검토 그룹으로 합치고, 다른 집합의 진부분집합은 이를 포함하는 최대 집합에 합친다. 여러 최대 집합이 포함하면 메서드 수가 가장 적은 그룹, 동률이면 원본에서 먼저 등장한 그룹 하나에 배정한다.

메서드 시그니처가 누락되거나 경로가 비어 있으면 집합 비교에서 제외하고 독립 그룹으로 보존한다. 그룹 내 메서드는 시그니처 순으로 한 번씩 매핑하며 `steps`는 빈 배열이다. 이는 실행 순서나 데이터 흐름의 동등성을 의미하지 않는다. Verifier와 Auditor는 Java 메서드 API로 본문 전체를 조회한다.

각 그룹의 `sourceSinkPairs`는 원래 source·sink 호출 쌍과 1부터 시작하는 `originalFlowNumbers`를 보존한다. 원래 문장 순서와 반복은 수정하지 않은 `taint-paths.json`에서 해당 번호로 추적한다. 누락 시그니처가 있는 독립 그룹은 기존 Jimple steps를 보존한다.

## 작동 방식

FlowDroid는 분석 결과를 `TaintPaths` 객체로 만들고, Main.main()은 이 객체를 매핑 단계에 넘긴다. `flows[]`는 FlowDroid가 찾은 source → sink 흐름 목록이며, 각 흐름의 `path[]`는 데이터가 거친 Jimple 단계 목록이다.

`flows[].path[]`의 각 항목은 jimple 문장과 이를 포함하는 `methodSignature`를 담는다. `source.statement.methodSignature`와 `sink.statement.methodSignature`도 문장을 포함하는 메서드이며, `source.methodSignature`와 `sink.methodSignature`는 FlowDroid가 식별한 시작점과 끝점 메서드다.

`JadxOutput`은 Maven이 준비한 버전의 JADX를 실행한다. APK 파이프라인에서는 매핑 시 지연 생성하고 Verifier·Auditor가 공유한다. 메서드 인라이닝과 내부 클래스 이동을 끄고 JSON으로 내보내 메서드 경계를 보존한다. 디컴파일 결과는 임시 디렉터리에 두고 사용이 끝나면 정리한다.

`JadxMethodIndex`가 `mapping.json`을 읽어 메서드 인덱스를 만든다.

FlowDroid가 만든 TaintPath 객체 안에 있는 각 단계의 methodSignature가 Soot 시그니처로 표현되어 있기 때문에 `JadxMethodIndex`는 이를 JADX가 사용하는 DEX 시그니처로 변환한다. 이후 `mapping.json`을 읽어 만든 메서드 인덱스에서 일치하는 항목을 찾는다.

매핑 기준에 따라 매핑을 진행하며 슬라이스 보고서를 작성한다.

## 슬라이스 보고서

보고서에는 `apk`, `jadxVersion`, `vulnerabilityType`, `taintPaths`, `flows`가 들어간다. `flows`의 각 항목은 원본 경로가 아니라 메서드 집합별 검토 그룹이다.

`MAPPED` 슬라이스의 `javaMethod`에는 JADX 표시 이름인 `className`, 원래 클래스명인 `originalClassName`, 메서드명과 DEX 디스크립터를 합친 `signature`가 들어간다.

## 저장 및 전달

매핑은 `TaintPaths`를 받아 슬라이스 보고서 `JavaMethodSlices.Report` 객체를 반환하고 `identifier-<설정 순번>.java-slices.json` 이름으로 로컬에 저장한다. Main.main()은 `JavaMethodSlices.Report` 객체에서 검토 그룹을 하나씩 꺼내 Verifier에게 전달한다. 보고서의 flow 번호는 이 그룹의 순번이며 원본 taint 경로 번호와 다르다.

매핑에서 만든 `JadxOutput`는 `agentcommon`과 공유하여 `JadxReviewTools`가 Java 메서드 API를 직접 호출하는 데 사용된다.