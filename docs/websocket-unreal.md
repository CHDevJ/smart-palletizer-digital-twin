# 언리얼 ↔ 백엔드 WebSocket 메시지 (초안)

언리얼과 Spring 백엔드는 WebSocket 연결 하나로 통신한다. 백엔드는 적재안이 확정되는 즉시 작업 지시를 보내고, 언리얼은 같은 연결로 상자마다 결과를 보고한다. 로봇 제어(OPC UA)는 언리얼 내부의 일이다. 웹은 이 연결을 쓰지 않고 REST + SSE(`openapi.yaml`의 `/stream`)를 쓴다.

## 적재 흐름 (2026-12-18, Jira DT-34)
시작 전에 시뮬레이션으로 안을 고르고, 실제 적재는 그 좌표대로 서버가 상자 하나씩 지시한다.

```
[시작 전]  웹에서 도착지별 시뮬레이션 (등록된 출하 정보의 규격 크기)
  plan.preview        ─▶  CellA/B/C에 3안 미리보기 (안마다 팔레트 여러 개일 수 있음)
  (웹에서 안 선택)
  plan.preview.clear  ─▶  미리보기 닫기
  execution.assign    ─▶  파레트 1의 전체 배치
  ◀─ execution.started

[실제 적재]  상자가 하나씩 들어옴
  box.spawn           ─▶  측정된 상자 (지금과 같음)
  step.assign         ─▶  "이 상자를 지금 놓아라" (아래 상자가 다 놓인 것 중 seq가 가장 작은 것)
  ◀─ step.result         놓았거나 실패. 서버가 다음 step.assign을 보냄 (한 번에 하나)
  pallet.swap.request ─▶  파레트의 모든 상자가 끝남. 다음 파레트 ID 포함
  ◀─ pallet.swapped
  execution.assign    ─▶  다음 파레트 (step.assign부터 반복)
```

- 언리얼은 `step.assign`을 받은 상자만 집는다. 오는 순서대로 쌓지 않는다. 위 상자는 아래 상자가 놓일 때까지 서버가 보내지 않는다
- 파레트를 끝내는 것은 서버다. 마지막 `step.result`(또는 불량 처리)로 모든 상자가 끝나면 서버가 실행을 `COMPLETED`로 바꾸고 `pallet.swap.request`를 보낸다
- 불량(`REJECTED`)이나 로봇 실패(`FAILED`)로 빠진 상자 위의 상자는 서버가 남은 자리로 다시 계산한다. 옮겨진 상자는 `step.assign`에 새 좌표가 들어 있으므로, 언리얼은 `execution.assign`의 좌표 대신 **`step.assign`의 좌표를 쓴다**. 이 파레트에 자리가 없으면 상자는 뒤 파레트로 넘어간다(DT-75). `seq`는 그대로이고, 옮겨 간 파레트의 `execution.assign` `placements`에 들어 있다. 뒤 파레트에도 자리가 없으면 파레트가 하나 늘어난다: 마지막이던 파레트의 `pallet.swap.request`에 `nextPalletId`가 있고, 그 뒤 `execution.assign`의 `palletCount`가 `plan.preview` 때보다 크다. 추가된 파레트의 `palletId` 번호는 앞 파레트와 이어지지 않을 수 있다. 어느 파레트에도 못 놓는 상자만 `SKIPPED`(`NO_SUPPORT`)로 기록되고 지시가 가지 않는다
- 측정 `OK`가 난 상자는 실측 크기로 간다(DT-64). 1.0cm 이하로 다르면 같은 자리에 `step.assign`의 `sizeCm`만 실측값이고, 그 위 상자의 `positionCm.z`는 실측 높이에 맞춰진다. 1.0cm 넘게 다르면 위와 같이 다시 계산한다
- 위 상자의 `positionCm.z`는 아래에 걸친 상자들의 실제 윗면 중 가장 높은 곳이다(DT-66). PCT 적재안은 높이를 1cm 격자로 올려 계산하므로 `execution.assign`의 z보다 최대 1cm 낮을 수 있다

## 구현 상태 (2026-12-18, Jira DT-31·DT-34)
- 구현: `box.spawn`, `plan.preview`, `plan.preview.clear`, `execution.assign`, `execution.cancel`, `step.assign`, `pallet.swap.request`, `control` 보내기. `hello`, `execution.started`, `step.result`, `execution.completed`, `pallet.swapped` 처리. 받은 메시지마다 `ack`
- `ack`만 하고 처리 안 함: `state.snapshot`, `pallet.shot`(사진 촬영 신호. 사진 파일은 HTTP `PUT /api/v1/plans/{planId}/pallets/{palletSeq}/image`로 올림, DT-42)
- 아직 없음: 서버의 5초 재전송과 15초 ping, 언리얼 연결 여러 개(마지막 연결 하나만 씀)
- 언리얼이 연결돼 있지 않을 때 생긴 메시지는 버린다. 다시 연결하면 `hello`로 확정을 기다리는 적재 작업의 `plan.preview`(못 찍은 적재안 사진을 찍도록, DT-45), 도착지마다 진행 중인 파레트의 `execution.assign`, 결과를 아직 안 받은 `step.assign`을 다시 받는다
- `robotId`는 `hello`의 `robots`에서 도착지별로 기억한다. 없으면 `null`
- `palletId`는 백엔드가 확정할 때 파레트마다 만들어 `execution.assign`으로 보낸다. `execution.started`의 값으로 덮어쓰지 않는다
- `meshCode`는 아직 정하는 곳이 없어서 `null`
- 같은 `boxId`로 `box.spawn`이 두 번 올 수 있다(`REMEASURE` 뒤 `OK`로 다시 재면 같은 상자를 덮어씀). 두 번째는 갱신으로 처리한다
- 다시 연결할 때 `hello`의 `runningExecutionId`, `lastReportedSeq`는 아직 쓰지 않는다. 이미 보고한 `seq`를 다시 보내면 `ok: false`, `STEP_ALREADY_REPORTED`가 오므로 언리얼은 이를 성공으로 본다. `execution.started`를 다시 보내면 `ok: true`
- `step.result`의 `SKIPPED` 상자는 `FAILED`와 같이 상자 상태를 `FAILED`로 바꾼다(팔레트에 올라가지 않았으므로)
- `ack` 오류 코드: `BAD_MESSAGE`, `UNKNOWN_TYPE`, `EXECUTION_NOT_FOUND`, `EXECUTION_NOT_READY`, `EXECUTION_NOT_RUNNING`, `EXECUTION_NOT_FINISHED`, `STEP_ALREADY_REPORTED`, `STEP_NOT_ASSIGNED`, `STEP_NOT_IN_PLAN`, `BOX_MISMATCH`, `INTERNAL_ERROR`. `message`는 영어

## 연결 규칙
| 항목 | 규칙 |
|---|---|
| 주소 | `ws://<서버>/ws/unreal` |
| 형식 | 텍스트 프레임 하나에 JSON 메시지 하나 |
| 연결 직후 | 언리얼이 `hello`를 먼저 보냄. 서버는 확정을 기다리는 적재 작업의 `plan.preview`와 도착지마다 진행 중인 파레트의 `execution.assign`과 결과를 아직 안 받은 `step.assign`을 다시 보냄 |
| 수신 확인 | 상대가 보낸 메시지는 모두 `ack`로 답함. `ack`가 5초 안에 없으면 같은 `msgId`로 다시 보냄 |
| 살아 있음 확인 | 서버가 15초마다 WebSocket ping. 연결이 끊기면 언리얼이 3초 뒤 다시 연결 |
| 단위·좌표 | cm, 팔레트 기준. `positionCm`은 상자 바닥 중심. 회전은 `yawDeg` 0 또는 90 |
| 문자열 | 언리얼로 가는 문자열 값은 영문, 숫자, `_`, `-`만 씀(언리얼 수신부가 한글을 자름). 이름 대신 `C`, `CANCELLED_BY_WEB` 같은 코드를 보냄 |

## 공통 모양
```json
{
  "type": "step.result",
  "msgId": "ue-000123",
  "sentAt": "2026-12-15T09:32:21+09:00",
  "data": { }
}
```
`msgId`는 보내는 쪽이 만드는 고유값이다(언리얼 `ue-`, 백엔드 `be-`). 같은 `msgId`가 두 번 오면 처음 처리 결과로 `ack`만 다시 보낸다(서버는 `ws_message_log`로 거름).

## 메시지 목록
| type | 방향 | 보내는 시점 |
|---|---|---|
| `hello` | 언리얼 → 백엔드 | 연결 직후 (재연결 포함) |
| `state.snapshot` | 언리얼 → 백엔드 | `hello` 바로 다음. 버퍼별 상자 수, 로봇·팔레트 상태, 일시정지·배속 |
| `box.spawn` | 백엔드 → 언리얼 | 상자 측정이 등록된 직후. 비전 라인에 상자를 띄움 |
| `plan.preview` | 백엔드 → 언리얼 | 시뮬레이션으로 적재안 3개 계산이 끝났을 때. 비교 칸 CellA·CellB·CellC에 표시 |
| `plan.preview.clear` | 백엔드 → 언리얼 | 확정이나 취소로 비교 화면을 닫을 때 |
| `execution.assign` | 백엔드 → 언리얼 | 웹에서 적재안을 확정했을 때(파레트 1), `pallet.swapped`를 받았을 때(다음 파레트, 또는 같은 도착지에서 기다리던 다음 적재 작업의 파레트 1) |
| `execution.cancel` | 백엔드 → 언리얼 | 시작 전 작업이 취소됐을 때 |
| `execution.started` | 언리얼 → 백엔드 | 로봇이 첫 상자를 집기 직전 |
| `step.assign` | 백엔드 → 언리얼 | 지금 놓을 상자 하나. 상자가 들어오거나 앞 상자의 `step.result`를 받았을 때 |
| `step.result` | 언리얼 → 백엔드 | `step.assign`으로 받은 상자를 놓거나 실패했을 때 |
| `execution.completed` | 언리얼 → 백엔드 | (선택) 파레트가 끝난 것을 확인할 때. 끝내는 것은 서버 |
| `pallet.swap.request` | 백엔드 → 언리얼 | 파레트의 모든 상자가 끝났을 때 |
| `pallet.swapped` | 언리얼 → 백엔드 | 지게차가 팔레트를 교체했을 때 |
| `control` | 백엔드 → 언리얼 | 웹에서 리셋, 일시정지, 재개, 배속을 눌렀을 때 |
| `ack` | 양쪽 | 상대 메시지를 받을 때마다 (`ack`에는 답하지 않음) |

## 메시지 예시

### hello (언리얼 → 백엔드)
```json
{
  "type": "hello",
  "msgId": "ue-000001",
  "sentAt": "2026-12-15T09:00:00+09:00",
  "data": {
    "clientId": "unreal-sim-01",
    "robots": [ { "robotId": "robot-03", "destinationId": 3 } ],
    "runningExecutionId": null,
    "lastReportedSeq": null
  }
}
```
재연결이면 하던 `runningExecutionId`와 마지막으로 보고한 `seq`를 넣는다. 서버는 그다음 상자부터 이어서 받는다.

### state.snapshot (언리얼 → 백엔드)
```json
{
  "type": "state.snapshot",
  "msgId": "ue-000002",
  "sentAt": "2026-12-15T09:00:01+09:00",
  "data": {
    "buffers": [ { "destinationId": 3, "count": 4, "capacity": 10, "full": false } ],
    "robots": [ { "robotId": "robot-03", "state": "IDLE" } ],
    "pallets": [ { "destinationId": 3, "palletId": "PLT-20261215-C-01", "boxCount": 0 } ],
    "paused": false,
    "speed": 1.0
  }
}
```
백엔드는 이 값을 DB와 비교해서, 언리얼에 없는 상자는 `box.spawn`으로 다시 보낸다.

### box.spawn (백엔드 → 언리얼)
```json
{
  "type": "box.spawn",
  "msgId": "be-000030",
  "sentAt": "2026-12-15T09:30:02+09:00",
  "data": {
    "boxId": 1018,
    "trackingNo": "202612150007",
    "destinationId": 3,
    "destinationCode": "C",
    "meshCode": "BOX_L_02",
    "sizeCm": { "x": 60.3, "y": 40.1, "z": 29.8 },
    "nominalCm": { "x": 60.0, "y": 40.0, "z": 30.0 },
    "status": "BUFFERED",
    "reason": null
  }
}
```
`boxId`는 비전 라인의 상자와 적재안의 상자를 같은 상자로 맞추는 번호다. `REMEASURE_WAITING` 상자도 보내고, 언리얼은 `reason`(`MEASURE_FAILED`, `SIZE_MISMATCH`)을 보고 재측정 라인으로 보내거나 경고로 표시한다. 불량(`REJECTED`) 상자도 보낸다. `reason`은 `QR_UNREADABLE`, `MEASURE_FAILED`, `SIZE_MISMATCH` 중 하나다. QR을 못 읽은 상자는 `trackingNo`, `destinationId`, `destinationCode`가 null이고, 크기를 못 쟀으면 `sizeCm`도 null이다(2026-12-17, DT-32).

`nominalCm`은 QR에 적힌 크기다(DT-87). 상태와 상관없이 늘 보내고, QR을 못 읽은 상자는 null이다. 긴 변이 `sizeCm`과 같은 축에 오도록 가로·세로를 맞춰 보낸다. 실물 상자(`9000…`)는 `sizeCm`처럼 2배 크기다.

### plan.preview (백엔드 → 언리얼)
```json
{
  "type": "plan.preview",
  "msgId": "be-000040",
  "sentAt": "2026-12-15T09:31:10+09:00",
  "data": {
    "loadJobId": 42,
    "destinationId": 3,
    "cells": [
      { "cell": "CellA", "planId": 127, "strategy": "A", "palletCount": 2, "placements": [ ] },
      { "cell": "CellB", "planId": 128, "strategy": "B", "palletCount": 2, "placements": [ ] },
      { "cell": "CellC", "planId": 129, "strategy": "C", "palletCount": 3, "placements": [ ] }
    ]
  }
}
```
`placements`는 `execution.assign`과 같은 형식이고, 그 안의 모든 파레트 상자가 들어 있다. 상자가 몇 번째 파레트인지는 `palletSeq`(1부터)로 구분한다. 미리보기만 하고 로봇은 움직이지 않는다. 파레트가 여러 개인 안을 칸에 어떻게 보여 줄지(첫 파레트만, 넘겨 보기 등)는 언리얼에서 정한다. `plan.preview.clear`는 `data`에 `loadJobId`만 넣는다.

### execution.assign (백엔드 → 언리얼)
```json
{
  "type": "execution.assign",
  "msgId": "be-000045",
  "sentAt": "2026-12-15T09:31:41+09:00",
  "data": {
    "executionId": 301,
    "loadJobId": 42,
    "planId": 128,
    "strategy": "B",
    "destinationId": 3,
    "robotId": "robot-03",
    "palletId": "PLT-20261215-C-01",
    "palletSeq": 1,
    "palletCount": 2,
    "pallet": { "lengthCm": 110.0, "widthCm": 110.0 },
    "placements": [
      {
        "seq": 1,
        "palletSeq": 1,
        "boxId": 1018,
        "meshCode": "BOX_L_02",
        "sizeCm": { "x": 40.0, "y": 60.0, "z": 30.0 },
        "positionCm": { "x": 20.0, "y": 30.0, "z": 0.0 },
        "yawDeg": 90,
        "layer": 1
      },
      {
        "seq": 2,
        "palletSeq": 1,
        "boxId": 1015,
        "meshCode": "BOX_M_04",
        "sizeCm": { "x": 40.0, "y": 30.0, "z": 25.0 },
        "positionCm": { "x": 60.0, "y": 15.0, "z": 0.0 },
        "yawDeg": 0,
        "layer": 1
      }
    ]
  }
}
```
`placements`는 `GET /plans/{planId}`와 같은 형식이다. 좌표는 팔레트 기준 cm라서 언리얼에서 변환 없이 쓴다.

`execution.assign`은 파레트 하나의 배치다. 실행 하나가 팔레트 하나이고, 적재안의 파레트가 N개면 실행도 N개다. `placements`에는 이 파레트의 상자만 들어 있다. `seq`는 적재안 전체에서 이어지는 번호다(파레트 2는 11번부터 시작할 수 있음). 배치를 받아도 바로 쌓지 않고 `step.assign`을 기다린다.

`palletId`는 백엔드가 적재안을 확정할 때 파레트마다 만든다(DT-33, DT-34). 형식은 `PLT-yyyyMMdd-{도착지 코드}-{그 도착지의 그날 파레트 번호 2자리}`이고 날짜는 확정한 날이다(예: `PLT-20261218-A-01`). 같은 날 같은 도착지의 두 번째 적재 작업은 앞 작업 다음 번호부터 받는다(DT-61). 그래서 번호가 `palletSeq`와 다를 수 있다. 언리얼은 이 값을 `execution.started`와 `pallet.swapped`에 그대로 돌려준다.

### step.assign (백엔드 → 언리얼)
```json
{
  "type": "step.assign",
  "msgId": "be-000047",
  "sentAt": "2026-12-15T09:32:02+09:00",
  "data": {
    "executionId": 301,
    "seq": 2,
    "boxId": 1015,
    "sizeCm": { "x": 40.0, "y": 30.0, "z": 25.0 },
    "positionCm": { "x": 60.0, "y": 15.0, "z": 0.0 },
    "yawDeg": 0
  }
}
```
버퍼에 들어온 상자 중 아래 상자가 모두 놓인 것을 서버가 골라 하나씩 보낸다. `step.result`를 받기 전에는 다음 지시를 보내지 않는다. 좌표는 이 메시지의 값을 쓴다(불량으로 다시 계산하면 `execution.assign`과 달라질 수 있음).

### execution.cancel (백엔드 → 언리얼)
```json
{ "type": "execution.cancel", "msgId": "be-000046", "sentAt": "2026-12-15T09:31:50+09:00", "data": { "executionId": 301, "reasonCode": "CANCELLED_BY_WEB" } }
```

### execution.started (언리얼 → 백엔드)
```json
{
  "type": "execution.started",
  "msgId": "ue-000120",
  "sentAt": "2026-12-15T09:32:00+09:00",
  "data": { "executionId": 301, "robotId": "robot-03", "palletId": "PLT-20261215-C-01" }
}
```
`palletId`는 `execution.assign`에서 받은 값을 그대로 넣는다. 백엔드는 이 값으로 덮어쓰지 않는다. 이걸 받아야 서버가 `step.assign`을 보내기 시작한다.

### step.result (언리얼 → 백엔드)
```json
{
  "type": "step.result",
  "msgId": "ue-000123",
  "sentAt": "2026-12-15T09:32:21+09:00",
  "data": {
    "executionId": 301,
    "seq": 1,
    "boxId": 1018,
    "result": "PLACED",
    "actualPositionCm": { "x": 20.2, "y": 29.8, "z": 0.0 },
    "actualYawDeg": 90,
    "pickedAt": "2026-12-15T09:32:05+09:00",
    "placedAt": "2026-12-15T09:32:21+09:00",
    "errorCode": null
  }
}
```
`result`는 `PLACED`, `FAILED`, `SKIPPED` 중 하나다. 실패면 `errorCode`에 `GRIP_FAILED`, `COLLISION`, `OUT_OF_REACH` 같은 값을 넣는다. 서버는 계획 좌표와 실제 좌표의 차이를 계산해 함께 저장한다. `step.assign`으로 받지 않은 `seq`를 보내면 `STEP_NOT_ASSIGNED`. 실패한 상자 위에 올라갈 상자는 서버가 다시 계산한다.

### execution.completed (언리얼 → 백엔드)
```json
{
  "type": "execution.completed",
  "msgId": "ue-000140",
  "sentAt": "2026-12-15T09:37:10+09:00",
  "data": { "executionId": 301, "result": "COMPLETED", "finalStackHeightCm": 100.2 }
}
```
보내지 않아도 된다. 파레트를 끝내는 것은 서버이고(마지막 상자가 끝나면 `pallet.swap.request`), 이 메시지는 확인용이다. 서버가 이미 끝낸 실행이면 `ok: true`, 아직 남은 상자가 있으면 `EXECUTION_NOT_FINISHED`.

### pallet.swap.request (백엔드 → 언리얼)
```json
{
  "type": "pallet.swap.request",
  "msgId": "be-000050",
  "sentAt": "2026-12-15T09:37:12+09:00",
  "data": { "destinationId": 3, "executionId": 301, "palletId": "PLT-20261215-C-01", "nextPalletId": "PLT-20261215-C-02" }
}
```
파레트의 모든 상자가 놓였거나 빠졌을 때 서버가 보낸다. `nextPalletId`는 같은 적재안의 다음 파레트이고, 마지막 파레트면 `null`이다(그 적재 작업은 `COMPLETED`).

### pallet.swapped (언리얼 → 백엔드)
```json
{
  "type": "pallet.swapped",
  "msgId": "ue-000141",
  "sentAt": "2026-12-15T09:38:30+09:00",
  "data": { "destinationId": 3, "removedPalletId": "PLT-20261215-C-01", "newPalletId": "PLT-20261215-C-02", "executionId": 301, "forkliftId": "forklift-01" }
}
```
`executionId`는 끝난 파레트의 실행이다. `removedPalletId`, `newPalletId`는 `pallet.swap.request`의 `palletId`, `nextPalletId`를 그대로 넣는다. 서버는 이걸 받으면 다음 파레트의 `execution.assign`을 보낸다. 끝난 적재 작업의 마지막 파레트였다면, 같은 도착지에서 확정을 받고 기다리던 다음 적재 작업의 파레트 1을 보낸다(로봇이 바빠 확정 때 `ROBOT_BUSY`로 거절한 것, DT-60).

### control (백엔드 → 언리얼)
```json
{
  "type": "control",
  "msgId": "be-000060",
  "sentAt": "2026-12-15T09:40:00+09:00",
  "data": { "action": "SET_SPEED", "speed": 2.0 }
}
```
`action`은 `RESET`(전부 비우기), `PAUSE`, `RESUME`, `SET_SPEED` 중 하나. `speed`는 `SET_SPEED`일 때만 넣는다(0.1~10). 웹의 `POST /control`을 그대로 전달한다(DT-39). `RESET`이면 서버도 진행 중이던 적재 작업을 취소하므로, 언리얼은 화면의 상자·파레트를 모두 비우고 받은 실행 지시를 버린다.

### ack (양쪽)
```json
{
  "type": "ack",
  "msgId": "be-000047",
  "sentAt": "2026-12-15T09:32:21+09:00",
  "data": {
    "replyTo": "ue-000123",
    "ok": true,
    "progress": { "done": 1, "failed": 0, "total": 10 },
    "error": null
  }
}
```
처리하지 못하면 `ok: false`와 함께 `error`에 공통 에러 형식(`code`, `message`)을 넣는다. 예: `EXECUTION_NOT_FOUND`, `STEP_ALREADY_REPORTED`. 언리얼도 백엔드 명령을 받으면 `ack`로 답한다. 로봇이 움직이는 중이라 팔레트를 교체할 수 없으면 `ok: false`와 `ROBOT_BUSY`를 돌려주고, 백엔드는 로봇이 멈춘 뒤 다시 요청한다.
