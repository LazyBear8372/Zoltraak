# Zoltraak

## Project Overview

Zoltraak은 Android APK에서 취약점 후보를 찾고, 분석 근거를 검증해 보고하는 AI 에이전트 기반 도구이다.

## Tech Stack

언어 Java
JDK 25
Maven 3.10.2
FlowDroid 2.15.1
JADX 1.5.7

## Architecture

### Directory Architecture

```text
.
├── AGENTS.md
├── pom.xml
├── mvnw
├── mvnw.cmd
├── agents.example.yaml
├── agents.yaml
├── apks/
├── config/
│   └── checkstyle/
│       └── checkstyle.xml
├── src/main/java/io/github/lazybear8372/zoltraak/
│   ├── Main.java
│   ├── flowdroid/
│   │   └── FlowDroidAnalysis.java
│   ├── mapping/
│   │   ├── JavaMethodSlices.java
│   │   └── JadxMcpServer.java
│   └── identifier/
│       ├── AGENTS.md
│       ├── ApkCandidateExtractor.java
│       ├── ApkCandidates.java
│       ├── FlowDroidSourceSinkXml.java
│       ├── IdentifierClient.java
│       ├── IdentifierPrompt.java
│       ├── SourceSinkIdentifier.java
│       └── SourceSinkIdentifiers.java
└── target/
    └── source-sinks/
        └── run-<실행 ID>/
            └── <APK 파일명>/
                ├── identifier-<설정 순번>.xml
                ├── identifier-<설정 순번>.taint-paths.json
                ├── identifier-<설정 순번>.java-slices.json
                ├── identifier-<설정 순번>.verifier-<경로 순번>.json
                └── identifier-<설정 순번>.final-<경로 순번>.md
```

### System Architecture

```mermaid
flowchart TB
 subgraph orchestration["오케스트레이션 프로그램"]
        verifier["Verifier Agents"]
        auditor["Auditor Agents"]
        devices["실물 모바일 기기"]
  end
    apk["Android APK"] --> identifiers["SourceSinkIdentifier LLMs<br>"] & jadx["JADX"] & flowdroid["FlowDroid<br>"]
    identifiers -- 취약점 유형별 source, sink 목록 --> flowdroid
    flowdroid -- Jimple taint 경로 --> mapping["Jimple–Java 매핑"]
    jadx -- "mapping.json" --> mapping
    jadx -- 디컴파일 결과 --> mcp["공유 JADX MCP"]
    verifier -- 검증 보고서 제공 --> auditor
    mapping -- Jimple 경로와 메서드 식별자 전달 --> verifier
    mcp -- 요청한 Java 메서드 본문 반환 --> verifier
    auditor -- 감사 완료 보고서 --> discord["Discord 웹훅"]
    auditor -- 보완이 필요하면 재검증 요청 --> verifier
    auditor -.필요 시 동적 검증 수행.-> devices
    verifier -.필요 시 동적 검증 수행.-> devices
```

## Flow

1. Source/Sink 판정: APK의 모든 DEX에서 번들 라이브러리를 포함해 외부 API 호출과 외부 API가 선언한 콜백의 구현을 추린다. 취약점 유형별 SourceSinkIdentifier LLM이 이 후보의 인자와 반환값을 분류해 FlowDroid용 source, sink 목록을 만든다.
2. 정적 분석: Identifier가 생성한 Source/Sink XML마다 FlowDroid를 한 번 실행한다. 기본 라이브러리 요약을 사용해 각 source에서 sink 방향으로 정방향 추적하고, 연결된 Jimple 경로를 복원한다.
3. Jimple–Java 매핑: JADX의 `mapping.json`에 있는 원래 클래스명과 DEX 메서드 시그니처로 Jimple 문장이 속한 Java 메서드를 찾는다. APK당 한 번 디컴파일하고 매핑을 `identifier-<설정 순번>.java-slices.json`에 저장한다.
4. 유형별 검증: Verifier 세션 하나에 Jimple taint 경로 하나를 배정한다. 같은 APK를 보는 Verifier는 JADX MCP 서버 하나를 공유하고, 각 메서드의 Java 본문을 필요할 때 JADX MCP 서버에 요청하여 읽는다. Verifier Agent와 Audit Agent는 필요한 경우 실물 기기를 통해 위험하지 않은 동적검증을 수행할 수 있다. 검증 에이전트는 판정과 근거를 검증해 경로별 JSON 보고서로 저장한다. 보고서는 같은 디렉터리의 슬라이스 파일과 1부터 시작하는 경로 순번, Verifier ID를 기록한다. Verifier ID는 `verifier.agents` 목록 순서대로 `verifier-1`, `verifier-2`처럼 부여한다.
5. 감사 및 재검증: `auditor.agents`에 설정된 Auditor가 경로와 Verifier 보고서를 Java 객체로 받아 공유 JADX MCP에서 정적 근거를 독립 검토한다. 보완 요청은 보고서를 만든 Verifier에게 전달하며 경로마다 최대 세 번 재검증한다. 승인하거나 한도에 도달하면 최종 Markdown 보고서를 저장하고, 남은 이견이 있으면 함께 기록한다.
6. 최종 보고서 전달: 감사가 완료된 최종 보고서를 Discord 웹훅으로 전송한다.
7. 다음 APK 진행: 한 APK에 대한 작업이 종료되면 다음 APK에 대해 같은 flow를 진행한다. 한 APK에 대한 모든 작업이 종료되어야 다음 APK를 진행한다.

## Options

옵션 없이 실행하면 `apks/`의 APK를 파일명 순서대로 하나씩 처리한다.

- `--apk <APK 경로>`로 APK 하나를 지정한다. `apks/` 밖의 APK를 처리할 때 사용한다.
- `--taint-paths <taint path json>`로 기존 FlowDroid의 `*.taint-paths.json`을 다시 매핑해 같은 디렉터리에 `*.java-slices.json`을 생성한다.
- `--dynamic`으로 Verifier와 Auditor의 읽기 전용 실물 기기 환경 조회를 켠다. 기본값은 정적 검증이다. 실행 시 ADB에 연결되고 인증된 실물 기기를 자동으로 찾는다. 에이전트는 `device-1`, `device-2` 같은 실행별 별칭으로 Android 버전, API 레벨, ABI를 조회할 수 있다. 기기 환경은 적용 범위를 판단할 때 참고하며 판정은 정적 근거로 작성한다.

## Orchestrator Program

- FlowDroid가 만들어준 taint 경로를 알맞는 Verifier Agent에게 제공한다.
- 검증 에이전트와 감사 에이전트 사이의 보고서 전달 및 재검증 요청을 프로그램 코드가 중계한다.
- 여러 검증 에이전트가 연결된 실물 기기를 공유한다. 한 기기는 한 번에 하나의 환경 조회를 처리한다.

## Git Convention

### 작업 흐름

GitHub Flow: 마일스톤 선정 → Issue 생성 → 브랜치 분리 → 작업/검증/커밋 → PR → 검토 후 main 병합 -> branch 삭제

- 이슈 하나당 브랜치 하나와 PR 하나를 기본으로 한다.
- PR 본문에 `Closes #이슈번호`를 적어 병합 시 관련 이슈를 자동으로 닫는다.
- 관련 이슈와 PR은 같은 마일스톤에 배정한다.
- 마일스톤은 포함된 작업이 모두 완료되고 관련 PR이 병합된 후 닫는다.
- PR 병합 후 로컬 main을 동기화하고, 병합된 작업 브랜치를 원격·로컬에서 삭제한다.
- 독립적인 소규모 문서·개발 규칙 정비는 마일스톤 없이 진행할 수 있다.

### 이슈·PR 제목 및 커밋

이슈 제목, PR 제목, 커밋 메시지는 `<타입>: <한국어 작업 내용>` 형식으로 작성한다.
파일명이나 구현 기술만 적기보다 무엇을 추가하거나 변경하는지 구체적으로 적는다.

- feat: 새 기능 추가
- fix: 버그 수정
- docs: 문서 변경
- refactor: 기능 변화 없는 구조 개선
- chore: 빌드·설정·패키지 등 잡무
- test: 테스트 추가·수정

예: `docs: AGENTS.md 전환 및 개발 규칙 정비`

### 브랜치 이름

`<타입>/<이슈번호>-<짧은-영문-설명>` 형식을 사용한다.
예: `docs/23-agents-guide`, `chore/24-server-readiness`

### 마일스톤

- 기능이나 개발 단계의 목표를 나타내는 한국어 이름을 사용한다.
- 새 작업을 시작할 때 적절한 진행 중 마일스톤에 배정하고, 없으면 새로 만든다.
- 이슈와 구현 PR을 함께 묶어 진행 상황과 완료 여부를 추적한다.
- 목표와 포함 범위는 마일스톤 설명에 적고, 기한은 합의된 경우에만 설정한다.
