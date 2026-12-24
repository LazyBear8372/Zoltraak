# Jimple–Java 매핑

## 매핑 기준

JADX로 APK를 디컴파일 했을 때 나오는 Java 코드의 메서드 단위로 Jimple 코드 묶어 하나의 슬라이스를 구성한다. 같은 메서드의 연속 노드는 `steps[]`에 묶고, `A → B → A`처럼 다시 방문하면 각각의 방문을 별도 슬라이스로 남긴다. `steps[]`에는 원래 Jimple 문장과 반복 노드를 그대로 보존한다.

매핑하지 못한 슬라이스는 `javaMethod: null`과 함께 `steps`를 보존한다. `status`는 `MISSING_SIGNATURE`, `INVALID_SIGNATURE`, `NOT_FOUND`, `AMBIGUOUS`, `NO_JAVA_CODE` 중 해당 사유를 기록한다. 빈 경로의 `slices`는 빈 배열이다.

## 작동 방식

FlowDroid는 분석 결과를 `TaintPaths` 객체로 만들고, Main.main()은 이 객체를 매핑 단계에 넘긴다. `flows[]`는 FlowDroid가 찾은 source → sink 흐름 목록이며, 각 흐름의 `path[]`는 데이터가 거친 Jimple 단계 목록이다.

`flows[].path[]`의 각 항목은 jimple 문장과 이를 포함하는 `methodSignature`를 담는다. `source.statement.methodSignature`와 `sink.statement.methodSignature`도 문장을 포함하는 메서드이며, `source.methodSignature`와 `sink.methodSignature`는 FlowDroid가 식별한 시작점과 끝점 메서드다.

`JadxOutput`은 Maven이 준비한 버전의 JADX를 실행한다. APK 파이프라인에서는 매핑 시 지연 생성하고 Verifier·Auditor가 공유한다. 메서드 인라이닝과 내부 클래스 이동을 끄고 JSON으로 내보내 메서드 경계를 보존한다. 디컴파일 결과는 임시 디렉터리에 두고 사용이 끝나면 정리한다.

`JadxMethodIndex`가 `mapping.json`을 읽어 메서드 인덱스를 만든다.

FlowDroid가 만든 TaintPath 객체 안에 있는 각 단계의 methodSignature가 Soot 시그니처로 표현되어 있기 때문에 `JadxMethodIndex`는 이를 JADX가 사용하는 DEX 시그니처로 변환한다. 이후 `mapping.json`을 읽어 만든 메서드 인덱스에서 일치하는 항목을 찾는다.

매핑 기준에 따라 매핑을 진행하며 슬라이스 보고서를 작성한다.

## 슬라이스 보고서

보고서에는 `apk`, `jadxVersion`, `vulnerabilityType`, `taintPaths`, `flows`가 들어간다.

`MAPPED` 슬라이스의 `javaMethod`에는 JADX 표시 이름인 `className`, 원래 클래스명인 `originalClassName`, 메서드명과 DEX 디스크립터를 합친 `signature`가 들어간다.

## 저장 및 전달

매핑은 `TaintPaths`를 받아 슬라이스 보고서 `JavaMethodSlices.Report` 객체를 반환하고 `identifier-<설정 순번>.java-slices.json` 이름으로 로컬에 저장한다. Main.main()은 `JavaMethodSlices.Report` 객체에서 flow를 하나씩 꺼내 Verifier에게 전달한다.

매핑에서 만든 `JadxOutput`는 `agentcommon`과 공유하여 `JadxReviewTools`가 Java 메서드 API를 직접 호출하는 데 사용된다.