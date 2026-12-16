# 범용 ADB 기기 도구 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `--dynamic`의 Verifier와 Auditor가 선택한 실물 기기에서 임의의 ADB 하위 명령을 실행한다.

**Architecture:** `AndroidDevices`가 기존 기기 별칭과 티켓으로 ADB 프로세스를 실행한다. `ReviewTools`가 `run_adb`를 두 역할의 공급자 공통 함수 도구로 노출하고, `ReviewPrompt`가 사용법을 설명한다.

**Tech Stack:** Java 25, Maven, Android SDK Platform-Tools, Jackson, MCP 도구 스키마

**Spec:** `docs/superpowers/specs/2026-12-16-adb-device-tool-design.md`

## Global Constraints

- ADB 하위 명령 허용 목록 없음. 호스트 셸 없이 `adb -s <serial> <arguments...>` 실행.
- `--dynamic`에서만 도구 노출. 기기별 티켓으로 설치·환경 조회·범용 실행 직렬화.
- 실행 60초, 합쳐진 출력 32 KiB. 대화형 명령과 바이너리 도구 응답은 지원하지 않음.
- 기기별 별칭 `deviceId`를 사용하며 다른 공급자와 정적 흐름의 동작을 유지.

## Review Focus

- 알 수 없는 `deviceId`: ADB를 실행하지 않고 오류를 반환한다 (Task 1).
- 빈 인자 또는 비문자열 인자: ADB를 실행하지 않고 오류를 반환한다 (Task 2).
- 종료 코드가 0이 아닌 명령: 출력과 종료 코드를 보존하고 도구 오류로 표시한다 (Task 1, 2).
- 시간 초과·출력 초과·바이너리 출력: 프로세스를 정리하고 명확한 오류를 반환한다 (Task 1).
- 같은 기기의 동시 명령: 기존 설치·환경 조회와 같은 티켓에서 순서대로 처리한다 (Task 1).

---

### Task 1: 기기별 범용 ADB 실행

**Files:**
- Modify: `src/main/java/io/github/lazybear8372/zoltraak/agentcommon/AndroidDevices.java`
- Test: `src/test/java/io/github/lazybear8372/zoltraak/agentcommon/AndroidDevicesCommandTest.java`
- Test fixture: `src/test/resources/adb-fixture/adb` (executable shell script)

**Interfaces:**
- Produces: `CommandResult run(String deviceId, List<String> arguments) throws IOException`; package-private `CommandResult(int exitCode, String output)`.
- Existing `discover`, `install`, `readEnvironment` remain available.

- [ ] **Step 1: Write the failing test.** A fake `adb` executable records argv and simulates success, nonzero, timeout, 32 KiB overflow, invalid UTF-8, and concurrent calls. `AndroidDevicesCommandTest.main` asserts serial selection, exact argument boundaries, output/exit code, cleanup, and ticket ordering.
- [ ] **Step 2: Run the test and confirm it fails.** `mvn -o -q test-compile` then `PATH="$PWD/src/test/resources/adb-fixture:$PATH" java -cp target/classes:target/test-classes io.github.lazybear8372.zoltraak.agentcommon.AndroidDevicesCommandTest`; expect missing `run`/`CommandResult`.
- [ ] **Step 3: Implement the interface.** Reuse `Device.withTicket` and `executeAdb`; close process stdin, capture combined output with the 32 KiB bound, enforce 60 seconds, reject malformed UTF-8, and retain the exit code. Validate a nonempty argument list and nonempty strings.
- [ ] **Step 4: Run the test and confirm it passes.** Use the same compile and Java command; expect zero exit status.
- [ ] **Step 5: Commit.** `feat: 실물 기기 범용 ADB 실행 추가`.

### Task 2: 두 검토 역할에 도구 노출

**Files:**
- Modify: `src/main/java/io/github/lazybear8372/zoltraak/agentcommon/ReviewTools.java`
- Modify: `src/main/java/io/github/lazybear8372/zoltraak/agentcommon/JadxReviewTools.java`
- Modify: `src/main/java/io/github/lazybear8372/zoltraak/agentcommon/ReviewPrompt.java`
- Modify: `src/main/java/io/github/lazybear8372/zoltraak/agentcommon/AGENTS.md`
- Test: `src/test/java/io/github/lazybear8372/zoltraak/agentcommon/ReviewAdbToolTest.java`

**Interfaces:**
- Consumes: `AndroidDevices.run(String, List<String>)` and its `CommandResult`.
- Produces: `run_adb` schema `{deviceId: string, arguments: string[]}` and result JSON `{exitCode: number, output: string}`.
- `JadxReviewTools.MethodLookup` implements a package-private lookup interface so the dispatcher can be tested without starting MCP.

- [ ] **Step 1: Write the failing test.** Assert `run_adb` appears only for enabled devices, exact schema and argument validation, successful JSON result, nonzero tool error, unknown-device error, and unchanged JADX dispatch. Assert dynamic guidance mentions the tool and text-output limit.
- [ ] **Step 2: Run the test and confirm it fails.** `mvn -o -q test-compile` and `mvn -o -q dependency:build-classpath -Dmdep.outputFile=target/test-classpath`; run `PATH="$PWD/src/test/resources/adb-fixture:$PATH" java -cp "target/classes:target/test-classes:$(cat target/test-classpath)" io.github.lazybear8372.zoltraak.agentcommon.ReviewAdbToolTest`; expect missing tool behavior.
- [ ] **Step 3: Implement tool registration and dispatch.** Parse `arguments` as an array of strings, call `AndroidDevices.run`, serialize the result, propagate errors, and update guidance and module documentation.
- [ ] **Step 4: Run the test and `mvn -o -q verify`.** Expect both to pass and no static-mode tool declaration.
- [ ] **Step 5: Commit.** `feat: 검토 에이전트에 범용 ADB 도구 제공`.
