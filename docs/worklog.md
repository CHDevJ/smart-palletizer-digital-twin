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
- Spring 적재 전 시뮬레이션과 서버 주도 실제 적재 (Jira DT-34, DT-33 포함)
  - `POST /shipments`가 상자(`EXPECTED`)도 만듦. 측정값은 같은 상자를 채움. 실물(`9000…`)은 2배로 저장
  - `POST /load-jobs` = 도착지 시뮬레이션: 등록됐고 아직 안 묶인 상자 전체. 버퍼 10개 자동 적재 작업 제거
  - 알고리즘을 못 놓은 상자로 반복 호출해 파레트 여러 개(`palletCount`, 배치마다 `palletSeq`). 남은 상자가 어디에도 안 들어가면(422 `PLAN_INFEASIBLE`) 미적재
  - 확정하면 파레트마다 실행, 팔레트 ID `PLT-yyyyMMdd-{도착지}-{순번}`. 파레트 1만 `execution.assign`
  - `LoadingDispatcher`: 상자 도착·`step.result`·`execution.started` 때 아래가 다 놓인 상자를 `step.assign`(좌표 포함)으로 하나씩. 파레트가 끝나면 실행 완료 + `pallet.swap.request`, `pallet.swapped`를 받으면 다음 파레트 `execution.assign`
  - 불량·실패 상자 위 상자는 알고리즘 `fixed`로 재계산(휴리스틱만). 실패하면 `SKIPPED`(`NO_SUPPORT`)
  - QR을 못 읽은 불량: 관제 담당자가 `POST /boxes/{boxId}/exclude`로 계획 상자를 배제 → `REJECTED`(`QR_UNREADABLE`) → 재계산·파레트 완료. 아직 안 들어온(`EXPECTED`) 상자만
  - `execution.completed`는 확인용(서버가 끝냄). 새 오류 코드 `STEP_NOT_ASSIGNED`, `EXECUTION_NOT_FINISHED`, `PLAN_EMPTY`, `NO_BOXES`, `BOX_NOT_AVAILABLE`
  - 아직 안 한 것: 재계산을 잠금 안에서 부름(약 1초), 재계산된 상자의 `layer`는 null, (가상 박스 생성기 `/dev/virtual-boxes`는 DT-35 스크립트로 통일해서 지움)
  - 기존 PostgreSQL DB는 스키마가 바뀌어서(`execution.load_job_id` unique 해제, `box.measured_at` NULL 허용, 새 컬럼, 상태 값) 초기화해야 함
- Spring 관제 화면 실시간 알림 SSE `GET /stream` (Jira DT-38, DT-34 위)
  - 이벤트: `box.updated`, `buffer.updated`, `load-job.created`/`cancelled`, `plan.generated`/`failed`/`confirmed`, `execution.started`/`step`, `pallet.completed`/`swapped` (`openapi.yaml` 표)
  - DB 커밋 뒤에만 보냄(`WebNotifier`, 언리얼과 같은 방식). `destinationId`로 걸러 받기, `Last-Event-ID`로 최근 5분 다시 받기, 15초 ping
  - 아직 안 한 것: 이벤트는 서버 메모리에만 있어서 서버를 다시 켜면 id가 1부터. 웹이 처음 열 때는 REST로 현재 상태를 받아야 함
- Spring 관제 화면 언리얼 제어 `POST/GET /control` (Jira DT-39, DT-38 위)
  - `RESET`·`PAUSE`·`RESUME`·`SET_SPEED`(0.1~10)를 언리얼 `control`로 전달, SSE `control` 이벤트
  - `RESET`(12-18 결정): 끝나지 않은 적재 작업 `CANCELLED`, 진행 중 실행 `FAILED`, 안 놓인 상자는 다음 시뮬레이션에 다시 쓰게 풀어 줌. 기록은 남김
  - 아직 안 한 것: 일시정지·배속은 서버 메모리(재시작하면 재생·1배속). 일시정지 중에도 서버는 `step.assign`을 보냄(언리얼이 멈춰 있으면 쌓였다가 재개 후 처리)
- Spring 관제 지표 `GET /metrics` (Jira DT-40, DT-39 위)
  - 불량률·재측정률·사유별 불량, 실측-규격 차이(긴 변끼리 비교, 실물은 2로 나눔, 평균·최대·허용오차 초과 수), 파레트 적재 시간·상자당 시간, 확정 안 평균 적재율·파레트 수
  - 상자에 `remeasure_count` 추가(REMEASURE를 받을 때마다 +1) → 기존 DB 초기화 필요(#28과 같이)
  - 아직 안 한 것: 부를 때마다 전체 행을 읽어 계산(시연 규모용), as-is/to-be 비교
- Spring as-is/to-be 비교 `GET /load-jobs/{id}/comparison` (Jira DT-41, DT-40 위, 기준 "가. 실측 없이")
  - as-is: 확정 안(신고 크기) 자리에 실측 상자를 놓았을 때 겹침·파레트 이탈·높이 초과 상자 수. to-be: 실측 크기로 같은 모드 재계산(파레트 수·놓은 수·적재율)
  - 아직 안 한 것: 부를 때마다 알고리즘을 다시 부름(저장 안 함). 회전은 계획의 긴 변 방향으로만 맞춤
- Spring 적재안 파레트 사진 `PUT/GET /plans/{planId}/pallets/{palletSeq}/image` (Jira DT-42, DT-36 요청)
  - 본문은 PNG 그대로, 20MB 이하, PNG 시그니처 검사. 백엔드 PC 폴더(`IMAGES_DIR`, 기본 `storage/images`, git 제외)에 `plan-{planId}-p{palletSeq}.png`. SSE `plan.image`
  - 언리얼 WebSocket `pallet.shot`은 `ack`만
  - 아직 안 한 것: 사진은 서버 PC 폴더에만 있어서 서버 PC를 바꾸면 따라가지 않음. 적재안을 다시 계산하면 planId가 바뀌어 옛 사진은 쓰이지 않고 남음
- Spring 적재 완료 파레트·불량·재측정 상자 사진 (Jira DT-45, 언리얼 언리얼 담당 님 명세)
  - `PUT/GET /executions/{executionId}/image`, `PUT/GET /boxes/{boxId}/images/{reject|remeasure}`. 실행·상자 상태와 상관없이 받음(사진이 늦게 옴). SSE `execution.image`, `box.image`
  - PNG 검사·저장을 `PngStore`로 모으고 DT-42와 같은 폴더를 씀. 설정 이름을 `storage.images-dir`(`IMAGES_DIR`, 기본 `storage/images`)로 바꿈
  - 언리얼이 다시 연결(`hello`)하면 확정을 기다리는(PLANNED) 적재 작업의 `plan.preview`도 다시 보냄. 언리얼이 꺼져 있던 동안 나온 적재안 사진이 끝내 안 오는 것을 막기 위해
  - 아직 안 정함: QR을 못 읽은 상자를 프론트가 어느 라인에 표시할지 (프론트 담당 님과)

## 2026-12-21
- 팔레트 규격 문서 정리 (Jira DT-19)
  - 팔레트 110 × 110 × 150cm(팔레트 포함), 팔레트 자체 높이 15cm 확정 → 적재 높이 135cm. decisions.md #8을 "정해진 것"으로 옮기고, 명세·주석의 "가정", "확정 전" 문구 정리
  - `README.md`의 "높이 미정" 수정
  - 알고리즘 측정을 135cm로 다시 잼. 180cm보다 PCT 이득이 작음(PCT가 뽑힌 비율 volume 16 → 4/20). 원인은 아직 모름

## 2026-12-23
- Spring 적재안 쌓는 장면 `PUT/GET /plans/{planId}/pallets/{palletSeq}/steps/{step}/image` (Jira DT-63, DT-51. 프론트 프론트 담당 PR #59)
  - 언리얼은 `plan.preview` 때 상자를 하나 올릴 때마다 장면 JPG(`JOB_PLAN_P_S.jpg`, main 기준 720×720)를 찍는데, 확정 전이라 실행이 없어 DT-63 초안의 `executions/{id}/steps/{seq}` 로는 못 올림 → 적재안 파레트 사진과 같은 모양의 주소로 만듦
  - `step` = 그 장면에서 파레트에 올라간 상자 수(1 ~ 그 파레트의 상자 수). 벗어나면 400 `STEP_NOT_IN_PALLET`. 본문은 JPG 그대로, 20MB 이하, JPG 시그니처 검사. 파일 `plan-{planId}-p{palletSeq}-s{step}.jpg`(같은 `IMAGES_DIR`)
  - `PngStore` 에 `saveJpeg` 추가, `get` 은 확장자로 PNG/JPG 를 정함
  - SSE 알림은 안 보냄(장면이 많고, 웹은 파레트 사진이 온 뒤 상자 수로 주소를 만들어 받음)
  - 남은 것: 언리얼 `ClipStep` 의 `FinishClip` `UploadUrl` 에 이 주소 넣기(언리얼 담당 님). 용량은 장면 한 장 20~40KB, 상자 300개 × 3안이면 한 번에 약 30MB. 지우는 기능 없음(다른 사진과 같음)

## 2026-12-24
- Spring 계획값과 실제로 쌓은 값 `GET /load-jobs/{id}/result` (Jira DT-85, 결과 화면용)
  - 실제값은 놓은 상자의 잰 크기와 마지막 배치 자리로 계산하고, 계산식은 계획값(알고리즘 `metrics`, `PlanMapper`)과 같음. 적재율 분모는 135cm가 아니라 그 파레트의 쌓은 높이
  - 받침은 적재 중 판정과 같이 1cm 이하 틈을 닿은 것으로 봄. 위치는 언리얼 보고값이 아니라 서버가 지시한 자리
  - 결과 화면이 마지막 파레트의 상자 수만 보여 주던 문제도 고침
- Spring `GET /metrics`에 `averageActualFillRatePct` 추가 (Jira DT-86, 관제 화면용): 적재를 마친 파레트의 실제 평균 적재율. 쌓는 중인 파레트는 넣지 않음. 기존 `averageFillRatePct`(계획값)는 그대로
- Spring `box.spawn`에 QR 크기 `nominalCm` 추가 (Jira DT-87, 언리얼 언리얼 담당 님 요청): 크기가 달라 불량이 된 상자 사진에 두 크기를 겹쳐 그리는 용도. 긴 변을 `sizeCm`과 같은 축에 맞춤
