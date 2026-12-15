# 팔레트 적재 DT - 알고리즘 백엔드

럭키블록 팀 / 담당: 알고리즘 백엔드 서버
역할: 비전 PC가 보낸 박스 크기를 받아 PCT+ToP로 적재 계획을 만들고, 언리얼과 웹 화면에 전달한다.

## 폴더 구조
| 경로 | 내용 |
|---|---|
| `openapi.yaml` | API 명세서 초안 (OpenAPI 3.0). 팀 공유용 정본 |
| `docs/api-spec.md` | 사람이 읽는 API 설명 (발표/공유용, 작성 예정) |
| `docs/decisions.md` | 팀과 정해야 할 것, 정해진 것 기록 |
| `docs/worklog.md` | 날짜별 작업 기록 |
| `schemas/` | JSON 스키마 (box, plan, 작성 예정. 지금은 `openapi.yaml`의 components가 정본) |
| `examples/` | 요청/응답 예시 JSON |
| `src/` | 서버 코드 (FastAPI 예정) |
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

## 데이터 흐름 (구성도 기준)
비전 PC → `POST /boxes` → 백엔드(대기열, `POST /plans`로 계획 생성) → 웹(`GET /plans/{plan_id}`로 비교 후 `POST /pallets/{dest}/select`로 선택) → 언리얼(`GET /pallets/{dest}`로 확정 배치 조회, WebSocket 알림은 미정)

## 약속 (초안)
- 길이 단위는 mm, 무게는 kg. 언리얼은 cm이므로 언리얼 쪽에서 변환한다.
- 좌표는 팔레트 왼쪽 앞 아래 모서리가 원점 (x: 가로, y: 세로, z: 높이).
- 도착지는 `A`~`D` 4곳 (시연 기준, 바뀔 수 있음).
- 모든 시각은 ISO 8601.

## 다음 할 일
1. `openapi.yaml` 초안을 팀과 검토 (비전·언리얼 담당과 필드 확인)
2. `docs/decisions.md`의 미정 항목 결정
3. FastAPI 뼈대 + 더미 응답 서버 (언리얼 담당이 먼저 붙여볼 수 있게)
