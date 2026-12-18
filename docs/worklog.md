# 작업 기록

## 2026-12-14
- 작업 폴더 생성, API 명세서 초안(`openapi.yaml`) 작성 시작
- 도메인 정리: 도착지별 출고 허브, 도착지 4곳, QR에는 도착지 코드 중심 (크기는 카메라 실측)
- 알고리즘 메모: 놓을 자리 없음 → 팔레트 마감, 안정성은 지지율 + 무게중심 검사, 적재율 = 박스 부피 합 / 팔레트 부피
- API 명세 검토 후 0.1.1-draft로 수정
  - 오류 응답 형식(`Error`, FastAPI 검증 오류) 추가, 각 API에 404/409/422 정리
  - `Placement`에 회전 반영 크기(w, l, h)와 좌표 기준(박스 왼쪽 앞 아래 모서리) 추가
  - `Pallet`에 확정 배치 목록(`placements`), `Plan`에 `pallet_no` 추가, 필수 필드 지정
  - 확정(`select`)과 마감(`close`)의 동작 설명, 마감 응답을 `{closed, opened}`로 변경
  - 운송장 중복 등록 409, `handling` 기본값 normal, 계획 모드를 `PlanMode`로 공통화
  - README 데이터 흐름의 없는 경로(`GET /plans`) 수정

## 2026-12-15
- 적재 알고리즘 오픈소스 조사
  - ToP 공식 코드 없음 → PCT + 순서 탐색으로 대체 (`decisions.md` 참고)
  - RoboBPP 리더보드(평가 3단계 × 데이터 3종 = 9칸)에서 PCT가 5칸 1위
- `third_party/`에 서브모듈 추가: 공식 PCT(`5e7b423`), RoboBPP(`84eda5c`)
- 팀 저장소(DT-Project) `` 폴더로 이동 (Jira DT-14)
- API 명세 통합 (0.2.0-draft)
  - Spring + 알고리즘 서버(FastAPI) 두 서버 구조로 정리. `openapi.yaml`은 Spring 공개 API(REST 20개 + SSE), `openapi-algorithm.yaml`은 알고리즘 서버 내부 API
  - 단위를 mm에서 cm로, 공개 API 필드를 camelCase로 변경. 알고리즘 서버는 기존 Plan 형식(snake_case) 유지
  - QR 정보(`/shipments`)와 비전 측정(`/boxes/measurements`)을 나눔. 회의 결정(QR 내용, 도착지 A~D, 팔레트 110×110cm) 반영
  - 언리얼 WebSocket 메시지 형식을 `docs/websocket-unreal.md`로 분리
- 알고리즘 서버 휴리스틱 버전 구현 (Jira DT-15, `src/algorithm/`)
  - `POST /plan`, `GET /health`, 에러 형식(400/422/503)을 `openapi-algorithm.yaml` 그대로 구현
  - PCT 연결 전까지 모서리 후보 + 중력 낙하 휴리스틱으로 실제 좌표와 지표 계산. 모드별로 상자 순서·최소 지지율·위치 기준을 다르게 함
  - 임시 값: `max_height` null이면 180cm, `com_offset` 분모는 팔레트 대각선의 절반
- PCT 사전학습 모델 연결 (Jira DT-16)
  - RoboBPP `PCT-occupancy.pt`를 Python 3.10 + PyTorch 2(CPU)에서 실행. 공식 PCT 신경망 코드(MIT)는 `app/pct/`로 복사하고 Python 3.8+ 호환 한 줄 수정, RoboBPP 공간 계산 코드는 서브모듈에서 불러옴
  - 실험: 상자 10개 조건에서 PCT 한 번은 휴리스틱보다 나쁨(fill 0.49 vs 0.61), 순서 50개 탐색하면 0.63
  - 휴리스틱 3개 + PCT 순서 32개를 후보로 놓고 모드별 점수로 선택. 평균 1.3초/작업
  - 휴리스틱이 공간이 남아도 상자를 못 놓는 문제 일부 수정(가장자리 맞춘 후보 위치, 지지율 단계적 완화)

## 2026-12-16
- 알고리즘 서버 보완 (Jira DT-16)
  - 상자 사이 수평 간격 1cm 적용 (`BOX_GAP_CM`, decisions.md #14 초안). fill 손해는 0.01 안팎
  - 안정성 점수 `stability_score`(0~100) 초안 추가. 지지율 60점 + 무게중심 40점 (decisions.md #10). Spring `stabilityScore`로 그대로 전달
  - PCT가 떠 있거나 모서리만 걸친 자리를 고르는 문제 발견(배치의 약 6%) → 실제 지지율 0.6 미만 자리를 모델 후보에서 제외. volume support_min 평균 0.51 → 0.74
  - `support_min`을 실제 상자 크기로 계산하도록 변경
  - A·B·C안이 똑같이 나오는 문제 확인(상자 10개, 20세트 중 12세트가 두 안 이상 같음) → 점수 손해 0.05 안에서 서로 다른 안을 고르도록 변경. 세 안이 모두 다른 경우 8 → 16세트 (decisions.md #20)
  - 쌓는 순서는 알고리즘 `order` 그대로 쓰는 것으로 정리 (decisions.md #16에서 제외)
- 비전 결정과 팔레트 높이 반영 (Jira DT-19)
  - 팔레트 110 × 110 × 150cm(팔레트 포함). 팔레트 두께 15cm 가정 → 알고리즘 기본 적재 높이 180 → 135cm
  - 비전 판정은 OK·REMEASURE만: `REJECT`, `REJECTED`, `defect` 제거, `RejectReason` → `RemeasureReason`
  - 측정 방식(위 카메라 가로·세로, 옆 카메라 높이), 반올림 규칙 명세에 추가
  - Jira DT-11의 언리얼 현재 구현과 명세가 다른 점을 decisions.md #22로 정리. 쌓는 순서를 `seq`로 정했다고 적었던 줄은 DT-11의 기존 합의(중심 높이 순)와 달라서 지우고 #22로 옮김

- Spring Entity·DB 스키마 구성 (Jira DT-20)
  - Entity: `PalletType`, `Destination`, `Shipment`(QR 정보, PK 운송장번호), `Box`(측정값), `LoadJob`, `Plan`, `Placement`, `Execution`, `ExecutionStep`. `openapi.yaml` components 기준
  - 크기·좌표는 `DECIMAL(5,1)`(cm 소수 첫째 자리), 무게 `DECIMAL(6,2)`, 적재율 `DECIMAL(5,2)`
  - 측정 판정 OK → `BUFFERED`, REMEASURE → `REMEASURE_WAITING`. QR을 못 읽은 상자는 운송장번호 없이 저장
  - 빈 DB면 초기 데이터 입력: 팔레트 110 × 110cm(두께 15, 적재 높이 135), 도착지 A~D(버퍼 10). 도착지 이름은 국가 확정 전까지 `도착지 A` 형식
  - 테스트는 H2(PostgreSQL 모드)로 돌려 로컬 DB 없이 실행. 예정 목록·계획 단계 기본 방안 저장은 계획/실제 단계 합의 후 별도 이슈
- Spring 알고리즘 서버 연동과 적재 작업·적재안 API (Jira DT-22)
  - 알고리즘 서버 `POST /plan` 클라이언트(타임아웃 30초). 모서리 좌표 → 바닥 중심, `rot` → `yawDeg`, `fill` → `fillRatePct`, mode ↔ A/B/C 변환. 층(`layer`)은 z 높이 순서, 무게중심은 상자 무게 가중 평균(무게 없으면 1000cm³당 1kg)
  - API: `GET/POST /load-jobs`, `GET /load-jobs/{id}`, `POST/GET /load-jobs/{id}/plans`, `GET /plans/{id}` (`/api/v1` 아래)
  - 버퍼가 차면(10개) 적재 작업을 자동으로 만들고 계산 시작. 수동 생성도 만들자마자 계산 시작(명세는 수동이면 `POST /plans`를 따로 부르는 흐름이지만, 상태가 PLANNING인데 계산이 안 도는 경우를 없애려고 바꿈)
  - 계산은 트랜잭션 커밋 뒤 백그라운드에서 실행. 다시 요청하면 예전 계산 결과는 버림(`plan_request_no`). 실패하면 `PLAN_FAILED`와 `planErrorCode`(`PLAN_INFEASIBLE`, `MODEL_NOT_READY`, `ALGORITHM_TIMEOUT`, `ALGORITHM_UNAVAILABLE` 등)
  - `GET /load-jobs/{id}/plans` 응답에 명세에 없는 `status`, `planErrorCode`를 추가(SSE 전까지 웹이 상태를 확인하는 용도)
  - 가상 박스 생성 `POST /api/v1/dev/virtual-boxes` {destinationCode, count, seed, mismatchRate}: QR 정보와 측정값을 만들어 버퍼에 넣음. 크기는 우체국 택배 상자 1~6호(박스 5종 확정 전 임시), 측정 오차 ±0.3cm, mismatchRate(기본 0.1) 비율로 한 변이 3~6cm 다름, FRAGILE 10%. 같은 시드면 같은 상자. `dt.dev-tools.enabled=false`로 끌 수 있음
  - 로컬 확인: 알고리즘 서버(휴리스틱) + PostgreSQL에서 가상 박스 10개 → 적재 작업 자동 생성 → A·B·C안 저장, 모든 상자가 110×110 안에 있음. 알고리즘 서버를 끄면 `ALGORITHM_UNAVAILABLE`로 실패 처리

## 2026-12-17
- Spring QR 정보·상자 측정 API (Jira DT-27)
  - API: `POST/GET /shipments`, `GET /shipments/{trackingNo}`, `POST /boxes/measurements`, `GET /boxes`, `GET /boxes/{boxId}` (`/api/v1` 아래)
  - `POST /shipments`는 한 건이라도 오류면 전체를 저장하지 않음. 같은 요청 안의 중복 운송장번호도 `DUPLICATE_TRACKING_NO`
  - 측정: `REMEASURE` 뒤 같은 운송장번호가 오면 같은 상자(boxId)를 덮어씀. 이미 `OK`면 저장하지 않고 200. `OK`인데 `trackingNo`나 `measuredCm`이 없으면 `VALIDATION_ERROR`
  - `INVALID_DIMENSIONS`: 0 이하이거나 팔레트 가로·세로(수평 회전 허용)나 적재 높이(135cm)를 넘을 때
  - QR 정보가 없는 운송장번호는 측정값의 도착지·규격 크기로 QR 정보를 자동 등록(상자와 운송장번호를 잇는 곳이 QR 정보뿐이라서). 이후 같은 번호로 `POST /shipments`하면 409
  - 비전이 보낸 도착지가 QR 정보와 다르면 QR 정보를 따르고 경고 로그
  - 재측정 사유에 `MEASURE_FAILED`(크기를 잴 수 없음) 추가, QR 문자열 형식 확정 (Jira DT-23, decisions.md)
  - 명세와 다른 점: `409 BUFFER_FULL` 없음(버퍼가 차면 항상 새 적재 작업 생성). 다시 보낸 요청(200)의 `loadJobId`는 null
- Spring 적재안 확정·적재 작업 취소 API (Jira DT-28)
  - `POST /load-jobs/{id}/confirm` {planId}: `PLANNED`일 때만 확정, 실행(`READY`)을 만들고 `confirmedAt` 저장. 다른 작업의 적재안이면 400 `PLAN_NOT_IN_JOB`, 이미 확정·취소면 409 `PLAN_ALREADY_CONFIRMED`, 계산 중·계산 실패면 409 `PLANS_NOT_READY`
  - `POST /load-jobs/{id}/cancel`: 실행 시작 전(`PLANNING`~`CONFIRMED`, 실행 `READY`)이면 상자를 버퍼로 되돌리고 `CANCELLED`, 만들어 둔 실행은 지움. 시작 후면 409 `EXECUTION_IN_PROGRESS`. 두 번 취소해도 200
  - 계산 중에 취소하면 알고리즘 결과를 저장하지 않음(`PlanningWorker`가 `PLANNING` 상태일 때만 저장)
  - 확정·취소가 동시에 와도 하나씩 처리되도록 적재 작업 행을 잠금
  - 아직 안 한 것: `confirmedBy`·`memo` 저장, 언리얼 WebSocket `execution.assign`·`execution.cancel` 전송(WebSocket 서버 작업에서). 취소로 버퍼가 다시 차도 다음 상자가 들어올 때 적재 작업이 생김
- Spring 기준 정보 API (Jira DT-29)
  - `GET/POST /destinations`, `PATCH /destinations/{id}`, `GET /pallet-types` (`/api/v1` 아래)
  - `POST`: `bufferCapacity`를 빼면 10. 같은 코드면 409 `DUPLICATE_CODE`, 없는 팔레트 규격이면 404 `PALLET_TYPE_NOT_FOUND`
  - `PATCH`: 보낸 필드만 바꿈(이름·버퍼 용량·팔레트 규격·사용 여부)
  - 아직 안 한 것: `active: false`여도 측정값·가상 박스를 그대로 받음. 버퍼 용량을 줄여도 다음 상자가 들어올 때 적재 작업이 생김
- Spring 실행 조회 API (Jira DT-30)
  - `GET /executions?status=&destinationId=&page=&size=`, `GET /executions/{id}` (`/api/v1` 아래). 최신 실행부터
  - 진행률: `done` = PLACED 단계 수, `failed` = FAILED·SKIPPED 단계 수, `total` = 적재안 배치 수. 실행이 끝나면 done + failed = total
  - 상세는 적재안 배치 목록(`GET /plans/{id}`의 placements와 같은 형식)과 단계별 결과를 함께 줌
  - 단계 기록(`ExecutionStep`)은 언리얼 WebSocket 작업에서 채움. 그전까지는 확정 후 `READY` 실행만 보임
- Spring 언리얼 WebSocket 서버 `/ws/unreal` (Jira DT-31)
  - 상자 측정 → `box.spawn`, 적재안 계산 완료 → `plan.preview`, 확정 → `plan.preview.clear` + `execution.assign`, 취소 → `plan.preview.clear` + `execution.cancel`
  - 메시지는 DB 커밋 뒤에만 보냄(`@TransactionalEventListener`). 롤백된 확정이 언리얼에 가지 않게
  - 언리얼 보고 `execution.started`/`step.result`/`execution.completed`를 실행·단계 기록에 저장 → 실행 조회 API 진행률이 실제 값으로 나옴. 계획 좌표와 실제 좌표의 거리를 `positionErrorCm`로 저장
  - `execution.started`도 적재 작업 행을 잠가서 웹 취소와 동시에 와도 하나씩 처리
  - 구현 범위와 아직 안 한 것은 `docs/websocket-unreal.md` "구현 상태"
- Spring 측정 판정 `REJECT` 추가 (Jira DT-32, 12-17 회의)
  - 판정·재측정 횟수는 비전 규칙(`Vision/docs/judgement-rules.md`, PR #23)을 따름. 서버는 다시 판정하지 않음
  - QR을 못 읽은 `REJECT`: 운송장번호·도착지·규격 크기 없이 `REJECTED`(불량)로 따로 저장, 사유 `QR_UNREADABLE`
  - QR을 읽은 `REJECT`(`MEASURE_FAILED`, `SIZE_MISMATCH`): 앞선 재측정 기록을 같은 상자로 덮어써서 `REJECTED`
  - `REMEASURE` + `QR_UNREADABLE`은 400. QR을 읽었으면 `destinationCode`·`nominalCm` 필수(검증을 코드로 옮김)
  - 언리얼 `box.spawn`은 QR을 못 읽은 `REJECTED` 상자를 도착지 null로 보냄
  - 기존 PostgreSQL DB는 `ddl-auto=update`가 NOT NULL·enum 검사 제약을 풀지 않아서 직접 고쳐야 함:
    `ALTER TABLE box ALTER COLUMN destination_id DROP NOT NULL, ALTER COLUMN nominal_w DROP NOT NULL, ALTER COLUMN nominal_d DROP NOT NULL, ALTER COLUMN nominal_h DROP NOT NULL; ALTER TABLE box DROP CONSTRAINT IF EXISTS box_status_check;`
- Spring 파레트 ID 생성과 `execution.assign` 전달 (Jira DT-33, DT-17 질문)
  - 적재안을 확정해 실행을 만들 때 `PLT-yyyyMMdd-0000`(확정한 날 + `executionId` 4자리)을 만듦. 실행 하나가 팔레트 하나
  - `execution.assign`의 `data.palletId`로 보냄. 실행 조회 API에도 같은 값
  - 언리얼이 `execution.started`로 보낸 `palletId`로 덮어쓰지 않음
  - `pallet.swapped`는 아직 `ack`만 함. 문서에 `newPalletId` = 다음 실행의 `palletId`(아직 없으면 null)로 적음
