# 팔레트 적재 DT - 백엔드

럭키블록 팀 / 담당: 백엔드·DB·적재 알고리즘 (최혁)
역할: 비전이 보낸 상자 측정값과 QR 정보를 저장하고, 적재 알고리즘으로 적재안 3개를 만들어 웹(비교·확정)과 언리얼(실행)에 전달한다.

## 서버 구성
| 서버 | 기술 | 맡는 일 | 명세 |
|---|---|---|---|
| 백엔드 | Spring | REST API 20개, 웹 SSE, 언리얼 WebSocket, DB | `openapi.yaml`, `docs/websocket-unreal.md` |
| 알고리즘 | Python FastAPI | 적재안 계산만 (`POST /plan`, `GET /health`). DB 접근 없음, 상태 없음 | `openapi-algorithm.yaml` |

비전·웹·언리얼은 Spring만 부른다. 알고리즘 서버는 Spring만 부른다.

## 폴더 구조
| 경로 | 내용 |
|---|---|
| `openapi.yaml` | Spring 공개 API 명세 (OpenAPI 3.0, REST + SSE). 팀 공유용 정본 |
| `openapi-algorithm.yaml` | 알고리즘 서버 내부 API 명세 (Spring → FastAPI) |
| `docs/websocket-unreal.md` | 언리얼 ↔ 백엔드 WebSocket 메시지 형식 |
| `docs/decisions.md` | 팀과 정해야 할 것, 정해진 것 기록 |
| `docs/worklog.md` | 날짜별 작업 기록 |
| `schemas/` | JSON 스키마 (작성 예정. 지금은 두 OpenAPI 파일의 components가 정본) |
| `examples/` | 요청/응답 예시 JSON |
| `src/` | 서버 코드 (Spring 예정) |
| `src/algorithm/` | 알고리즘 서버 (FastAPI). PCT 사전학습 모델 + 순서 탐색, 휴리스틱 대체. 실행 방법은 그 폴더 README |
| `third_party/` | 외부 알고리즘 저장소 (git 서브모듈, 아래 참고) |

## 외부 알고리즘 (third_party)
코드를 복사하지 않고 git 서브모듈로 원본 저장소의 특정 커밋을 가리킨다.

| 경로 | 원본 | 라이선스 | 용도 |
|---|---|---|---|
| `third_party/Online-3D-BPP-PCT` | [alexfrom0815/Online-3D-BPP-PCT](https://github.com/alexfrom0815/Online-3D-BPP-PCT) | MIT | PCT 공식 구현 |
| `third_party/RoboBPP` | [zhoufeng9/RoboBPP](https://github.com/zhoufeng9/RoboBPP) | 라이선스 파일 없음 (팀 과제·시연 용도로만 사용) | PCT/PCT-full + 산업 데이터 사전학습 모델 (`test/model/pct/`) |

서브모듈은 일반 `git clone`으로는 내용이 받아지지 않는다. 알고리즘이 필요한 사람만 따로 받는다 (RoboBPP는 약 1.2GB).
```bash
# Windows는 RoboBPP 경로가 길어서 먼저 한 번 설정
git config --global core.longpaths true

# 저장소 루트에서
git submodule update --init third_party/Online-3D-BPP-PCT   # 공식 PCT만
git submodule update --init third_party/RoboBPP             # RoboBPP까지
```
두 저장소 모두 Python 3.7 + PyTorch 1.10 + gym 0.13을 권장한다.

## 데이터 흐름
1. 백엔드 담당이 QR 정보(운송장번호, 도착지 A~D, 규격 크기, 무게, 취급 주의, 내용물)를 `POST /shipments`로 미리 등록
2. 비전이 QR에서 운송장번호를 읽고 크기를 재서(위 카메라 가로·세로, 옆 카메라 높이) `POST /boxes/measurements`로 측정값 등록 (판정 OK·REMEASURE는 비전이 함)
3. Spring이 `OK` 상자를 도착지 버퍼에 넣고, 10개가 차면 적재 작업을 만들고 알고리즘 서버 `POST /plan` 호출
4. 적재안 3개(A 적재량 최대, B 균형, C 안정성 최대)를 저장하고 웹에 SSE `plan.generated`, 언리얼에 WebSocket `plan.preview`
5. 웹이 `POST /load-jobs/{id}/confirm`으로 하나를 확정하면 언리얼에 WebSocket `execution.assign`
6. 언리얼이 상자마다 `step.result`로 보고하고, Spring이 저장한 뒤 SSE로 웹에 알림

## 약속 (초안)
- 길이 단위는 cm(소수 첫째 자리), 무게는 kg. 무게 센서는 없고 QR 정보의 무게를 쓴다.
- 공개 API는 camelCase, 알고리즘 서버 내부 API와 DB 컬럼은 snake_case.
- 좌표는 팔레트 왼쪽 앞 아래 모서리가 원점 (x: 가로, y: 세로, z: 높이). 공개 API의 `positionCm`은 상자 바닥 중심, 알고리즘 서버의 `x, y, z`는 상자 왼쪽 앞 아래 모서리다. 변환은 Spring이 한다.
- 회전은 수평만 (`yawDeg` 0·90, 알고리즘 `rot` 0·1).
- 도착지는 `A`~`D` 4곳 (인천 기준). 테이블로 관리한다.
- 팔레트는 110×110×150cm(높이는 팔레트 포함). 팔레트 자체 높이 15cm를 빼면 적재 높이 한계는 135cm(decisions.md #8). 박스 5종 크기는 미정.
- 모든 시각은 ISO 8601, KST.

## 다음 할 일
1. 측정 등록 형식(`openapi.yaml`의 `MeasurementCreate`)을 비전 담당에게 전달
2. WebSocket 메시지(`docs/websocket-unreal.md`)를 언리얼 담당과 확인
3. `docs/decisions.md`의 미정 항목 결정
4. Spring 뼈대 + 알고리즘 서버 더미 응답 (언리얼 담당이 먼저 붙여볼 수 있게)
