# Zoltraak

## Project Overview

Zoltraak은 Android APK에서 취약점 후보를 찾고, 분석 근거를 검증해 보고하는 AI 에이전트 기반 도구이다.

## Tech Stack (Dependency)

언어 Java
JDK 25
Maven 3.10.2
FlowDroid 2.15.1
JADX 1.5.7
Android SDK Platform (`android.jar`, APK 분석 필수)
Android SDK Platform-Tools(adb, 동적분석용)

## Architecture

### Directory Architecture

```text
.
├── agents.yaml                                      # 에이전트별 모델과 인증 정보를 담는 설정 파일
├── apks/                                            # 기본 분석 대상 APK 디렉터리
├── src/main/java/io/github/lazybear8372/zoltraak/   # Java 소스의 기본 패키지
│   ├── Main.java                                    # CLI 진입점과 분석 흐름 조율
│   ├── agentcommon/                                 # verifier, auditor 공통 도구(에이전트 생성, 동적검증, JADX 원본 Java 검색, AndroidManifest.xml 조회, 상수 FLAG 조회)
│   ├── auditor/                                     # 검증 보고서 감사와 최종 보고서 작성
│   ├── dashboard/                                   # 로컬 웹 대시보드 서버와 실행 상태
│   ├── flowdroid/                                   # FlowDroid 정적 분석과 taint 경로 추출
│   ├── identifier/                                  # API 후보 추출과 시그니처 기반 source·sink 분류
│   ├── mapping/                                     # Jimple–Java 매핑
│   ├── openrouter/                                  # OpenRouter API 연동
│   └── verifier/                                    # 경로별 취약점 검증과 보고서 작성
└── target/source-sinks/                             # 실행별 분석 산출물과 보고서 저장 위치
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
    jadx -- 디컴파일 결과 --> lookup["공유 Java 조회 API"]
    verifier -- 검증 보고서 제공 --> auditor
    mapping -- Jimple 경로와 메서드 식별자 전달 --> verifier
    lookup -- 요청한 Java 메서드 본문 반환 --> verifier
    auditor -- 감사 완료 보고서 --> discord["Discord 웹훅"]
    auditor -- 보완이 필요하면 재검증 요청 --> verifier
    auditor -.필요 시 동적 검증 수행.-> devices
    verifier -.필요 시 동적 검증 수행.-> devices
```

## Flow

1. Source/Sink 판정: [Identifier 후보 추출 규칙](src/main/java/io/github/lazybear8372/zoltraak/identifier/AGENTS.md)에 따라 APK의 DEX에서 외부 API 호출과 콜백 구현을 추린다. 취약점 유형별 SourceSinkIdentifier LLM이 후보의 시그니처를 살펴보고 source, sink를 추려 FlowDroid용 XML 파일을 만든다. Identifier 설정 하나당 XML 파일 하나를 만든다. 설정 키 `sourceSinkIdentifier.llms`는 유지한다.
2. 정적 분석: Identifier가 생성한 Source/Sink XML 파일 하나당 FlowDroid를 한 번 실행한다. 기본 라이브러리 요약을 사용해 각 source에서 sink 방향으로 정방향 추적하고, 연결된 Jimple 경로를 복원한다.
3. Jimple–Java 매핑: JADX의 `mapping.json`에 있는 원래 클래스명과 DEX 메서드 시그니처로 Jimple 문장이 속한 Java 메서드를 찾는다. APK당 한 번 JADX로 디컴파일하고 매핑을 `identifier-<설정 순번>.java-slices.json`에 저장한다.
4. 유형별 검증: Verifier 세션 하나에 메서드 집합별 검토 그룹 하나를 배정한다. 메서드 순서와 반복을 무시해 동일 집합을 합치고 부분집합을 포함 그룹에 통합하며, 모든 source·sink 호출 쌍과 원본 경로 번호를 보존한다. 같은 APK를 보는 Verifier와 Auditor는 `JadxReviewTools` 하나를 공유하고, 각 메서드의 Java 본문을 필요할 때 Java 메서드 API로 직접 조회한다. Verifier Agent와 Audit Agent는 필요한 경우 실물 기기를 통해 위험하지 않은 동적검증을 수행할 수 있다. Verifier 에이전트는 판정과 근거를 검증해 경로별 JSON 보고서로 저장한다.
5. 감사 및 재검증: `auditor.agents`에 설정된 Auditor 에이전트가 코드 슬라이스와 Verifier 보고서를 받아 공유 Java 조회 API를 활용하여 정적 근거를 독립 검토한다. 보완 요청은 보고서를 만든 Verifier에게 전달하며 경로마다 최대 세 번 재검증한다. 승인하거나 한도에 도달하면 최종 Markdown 보고서를 저장하고, 남은 이견이 있으면 함께 기록한다.
6. 최종 보고서 전달: 감사가 완료된 최종 보고서를 Discord 웹훅으로 전송한다.
7. 다음 APK 진행: 한 APK에 대한 작업이 종료되면 다음 APK에 대해 같은 flow를 진행한다. 한 APK에 대한 모든 작업이 종료되어야 다음 APK를 진행한다.

## Options

옵션 없이 실행하면 `apks/`의 APK를 파일명 순서대로 하나씩 처리한다.
APK 분석을 시작하면 CLI에 `http://localhost:<포트>/`가 출력된다. 분석 중 이 주소를 열면 에이전트별 상태와 실제 작업 전달을 노드 그래프로 확인할 수 있다.
동적 분석에서 처음 감지한 실물 기기의 연결 상태와 현재 사용 중인 에이전트도 Pipeline에 표시된다.
Pipeline 아래 Artifacts에 저장된 파일이 APK별로 표시된다. 대화형 터미널에서 산출물이 생성되면 Enter를 누를 때까지 분석 완료 후에도 대시보드가 열린다.

- `--source-sink-xml <XML 경로>`를 지정하면 Identifier 분류를 건너뛰고 해당 FlowDroid XML을 사용한다. 취약점 유형은 첫 번째 Identifier 설정을 따르며, XML은 실행 산출물에 복사한다. `--taint-paths`와 함께 사용할 수 없다.
- `--apk <APK 경로>`로 APK 하나를 지정한다. `apks/` 밖의 APK를 처리할 때 사용한다.
- `--taint-paths <taint path json>`로 기존 FlowDroid의 `*.taint-paths.json`을 다시 매핑해 같은 디렉터리에 `*.java-slices.json`을 생성한다.
- `--dynamic`으로 실물 기기 동적 검증을 켠다. 기본값은 정적 검증이다. 실행 시 ADB에 연결되고 인증된 실물 기기를 자동으로 찾고, Zoltraak이 분석 대상 APK를 각 기기의 현재 사용자에게 설치한다. 동일 패키지가 이미 설치돼 있으면 설치를 건너뛰며 설치된 버전은 확인하지 않는다. 설치 실패가 있으면 모든 대상 기기에 설치를 시도한 뒤 실패 내역을 출력하고 종료한다. Verifier와 Auditor는 `run_adb` 도구로 지정된 기기에서 ADB 하위 명령을 실행할 수 있다. 명령 허용 목록은 없으며 실행은 60초, 텍스트 출력은 32 KiB로 제한한다.

## API 요청 속도

`agents.yaml`의 최상위 `apiRequestsPerMinute`는 모든 Identifier, Verifier, Auditor가 프로세스 안에서 공유하는 분당 최대 API 요청 수다. 생략 시 20이며 1~60000의 정수를 사용한다. 도구 호출 후속 요청과 형식 재요청 및 HTTP 429 재시도도 포함한다. HTTP 429는 `Retry-After`가 있으면 그 시간을 따르고 없으면 지수 대기 후 최대 3회 재시도한다. 이 제한은 별도의 Zoltraak 프로세스나 외부 프로그램과 공유되지 않는다.

## Orchestrator Program

- 한 APK의 Identifier들을 병렬 실행한다. 각 Identifier의 결과를 완료 순서대로 FlowDroid에 넘기며, FlowDroid는 한 번에 정의 한 세트를 분석한다.
- 매핑을 마친 경로를 검토 대기열에 추가하고, 가용 Verifier에 차례로 배정한다. Verifier가 모두 바빠도 FlowDroid와 매핑은 계속 진행한다. 검증 보고서는 가용 Auditor에게 전달하며, 역할별 동시 작업 수는 설정된 에이전트 수로 제한한다.
- 배정된 Verifier와 Auditor는 감사 종료까지 경로별 대화 세션을 유지한다. 다음 경로에는 새 세션을 사용한다.
- Verifier와 Auditor는 같은 실물 기기 목록을 공유한다. 각 기기의 설치, 환경 조회, 범용 ADB 명령은 그 기기의 티켓을 획득한 뒤 실행하고 작업이 끝나면 반납한다.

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

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and cross-file relationships.

When the user types `/graphify`, use the installed graphify skill or instructions before doing anything else.

Rules:
- When graphify-out/graph.json exists, use the graph before your first grep, search or source-file read for a codebase question, and put this rule in every subagent prompt that explores code. For a precise structural lookup, run a terse `file:line` command — `graphify def NAME`, `graphify callers NAME` / `graphify callees NAME` (add `--depth 3` for callers of callers), `graphify chain FROM TO`, `graphify importers FILE`, `graphify tests NAME`, or `graphify outline FILE`; `callers` already cross-checks with rg, so do not grep again to confirm. Use `graphify query "<question>"` for a broad question about how a feature spans files. Read raw files only for the lines these commands point to. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts. When the answer is under a Markdown heading, `graphify section "<heading>"` prints that section's text, so the .md need not be opened. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw grep output.
- Dirty graphify-out/ files are expected after hooks or incremental updates; dirty graph files are not a reason to skip graphify. Only skip graphify if the task is about stale or incorrect graph output, or the user explicitly says not to use it.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).
- A committed graphify-out/graph.json is rewritten whole on every build, so a large diff to it in a pull request is expected. Do not flag it as churn or suggest skipping the graph rebuild or its hooks.

## 대시보드 완료 수

각 에이전트 노드와 상세 화면에 APK별 완료 수를 표시한다. Identifier는 콜백을 포함한 전체 후보 수 대비 배치 응답의 JSON 및 후보·위치 검증을 통과한 후보 수를 표시한다. XML 파일 저장 완료 수와는 다르다. Verifier는 감사·재검토 및 보고서 저장까지 마친 검토 그룹 수를, Auditor는 감사 루프가 끝난 그룹 수를 표시한다. 재검토 횟수는 그룹 완료 수에 더하지 않고 실패한 그룹은 별도 집계한다. 다음 APK를 시작하면 완료 수를 초기화한다. 현재 검토 단위는 원본 taint 경로가 아닌 메서드 집합별 그룹이다.
