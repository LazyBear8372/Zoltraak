# Jimple–Java 매핑

## 매핑 기준

- `flows[].path[]`의 각 항목은 `jimple` 문장과 이를 포함하는 `methodSignature`를 담는다. `source.statement.methodSignature`와 `sink.statement.methodSignature`도 문장을 포함하는 메서드이며, `source.methodSignature`와 `sink.methodSignature`는 FlowDroid가 식별한 시작점과 끝점 메서드다.
- `JadxMethodIndex`는 Soot 시그니처를 원래 클래스명과 DEX 시그니처로 변환하고, JADX `sources/mapping.json`에서 정확히 일치하는 항목을 찾는다. DEX 시그니처에는 메서드명, 매개변수 타입, 반환 타입이 들어간다. 예를 들어 `<example.Label: java.lang.String read(int[])>`는 `example.Label`과 `read([I)Ljava/lang/String;`으로 조회한다.
- `JadxOutput`은 Maven이 준비한 버전의 JADX를 실행한다. 메서드 인라이닝과 내부 클래스 이동을 끄고 JSON으로 내보내 메서드 경계를 보존한다. 디컴파일 결과는 임시 디렉터리에 두고 사용이 끝나면 정리한다.

## 슬라이스 보고서

- 매핑은 `TaintPaths`를 받아 `JavaMethodSlices.Report` 객체를 반환한다. `JadxMcpServer.mapSlices`는 서버의 메서드 인덱스로 매핑한다. 실행 진입점은 각 `identifier-<설정 순번>.taint-paths.json` 옆에 `identifier-<설정 순번>.java-slices.json`을 쓴다. 보고서에는 `apk`, `jadxVersion`, `vulnerabilityType`, `taintPaths`, `flows`가 들어간다.
- `flows[i]` 하나는 taint 경로 하나이며, Verifier 세션 배정 단위다. `slices[]`는 source → sink 순서를 따른다. 같은 메서드의 연속 노드는 `steps[]`에 묶고, `A → B → A`처럼 다시 방문하면 각각의 방문을 별도 슬라이스로 남긴다. `steps[]`에는 원래 Jimple 문장과 반복 노드를 그대로 보존한다.
- `MAPPED` 슬라이스의 `javaMethod`에는 JADX 표시 이름인 `className`, 원래 클래스명인 `originalClassName`, 메서드명과 DEX 디스크립터를 합친 `signature`가 들어간다. Java 본문은 MCP로 조회한다.
- 매핑하지 못한 슬라이스는 `javaMethod: null`과 함께 `steps`를 보존한다. `status`는 `MISSING_SIGNATURE`, `INVALID_SIGNATURE`, `NOT_FOUND`, `AMBIGUOUS`, `NO_JAVA_CODE` 중 해당 사유를 기록한다. 빈 경로의 `slices`는 빈 배열이다.

## 공유 JADX MCP

- `JadxMcpServer`는 시작할 때 APK 하나를 디컴파일하고 종료할 때까지 그 결과를 사용한다. 같은 APK의 Verifier 세션들은 하나의 `127.0.0.1:<포트>/mcp` Streamable HTTP 주소를 공유한다. 세션 하나가 닫혀도 다른 세션은 계속 조회할 수 있다.
- 읽기 전용 `get_java_method`는 슬라이스의 `javaMethod.originalClassName`과 `javaMethod.signature`를 받아 Java 메서드 선언과 본문 하나를 텍스트로 반환한다. 정확히 찾을 수 없으면 MCP 도구 오류를 반환한다.
- 기존 보고서는 `--taint-paths <보고서 경로>`로 재매핑한다.

## 검증 기준

- 매핑 전후에 source와 sink가 동일하고, `slices[].steps[]`를 이어 붙이면 원래 `path[]`와 같아야 한다.
- 기존 `apks/intent-sql-demo.apk`의 저장된 Intent 분석 결과에서 경로 3건이 메서드 슬라이스 6개로 매핑됐다. 독립 MCP 세션 두 개가 같은 메서드 본문을 조회하고, 한 세션이 종료된 뒤에도 다른 세션의 조회가 동작하는 것을 확인했다.
