# 적재 알고리즘 서버 (FastAPI)

Spring만 부르는 내부 서버입니다. 명세: [`openapi-algorithm.yaml`](../../openapi-algorithm.yaml) (Jira DT-15)

지금은 **PCT 연결 전 휴리스틱 버전**입니다. 응답 형식과 좌표는 명세 그대로라서 Spring·언리얼이 먼저 붙여볼 수 있습니다. PCT 모델이 붙어도 API는 바뀌지 않습니다.

## 실행
```bash
cd src/algorithm
python -m venv .venv
.venv\Scripts\activate          # macOS/Linux: source .venv/bin/activate
pip install -r requirements-dev.txt

uvicorn app.main:app --port 8000 --reload   # http://localhost:8000/docs 에서 직접 호출 가능
pytest -q                                    # 테스트
```
Python 3.10에서 확인했습니다.

## API
| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/plan` | 모드(volume/balanced/stable)마다 적재안 1개 |
| GET | `/health` | `{status: "UP", model_loaded}` |

에러는 모두 `{"error": {"code", "message", "details"}}` 형식입니다.
- 400 `VALIDATION_ERROR`: 입력 형식 오류, `box_id` 중복 포함 (`details.errors`에 위치와 이유)
- 422 `PLAN_INFEASIBLE`: 어떤 모드에서도 상자를 하나도 놓지 못함
- 503 `MODEL_NOT_READY`: 모델 로딩 중 (휴리스틱 버전에서는 생기지 않음)

예시: `examples/algorithm_plan_request.json`

## 휴리스틱 동작 (`app/packer.py`)
상자를 정한 순서대로 하나씩, 이미 놓인 상자들의 모서리 위치 후보에 내려놓습니다(아래 상자 위로 떨어짐). 회전은 수평만(`rot` 0/1)입니다.

| 모드 | 상자 순서 | 최소 지지율 | 위치 고르는 기준 |
|---|---|---|---|
| volume (A) | 부피 큰 순 | 0.6 | 윗면이 낮은 곳 → 왼쪽 앞 |
| balanced (B) | √(무게×부피) 큰 순 | 0.8 | 윗면이 낮은 곳 → 팔레트 중심 가까운 곳 |
| stable (C) | 무게 무거운 순 → 바닥 넓은 순 | 0.95 | 바닥이 낮은 곳 → 중심 가까운 곳 |

공통 규칙
- `FRAGILE` 상자는 모든 모드에서 뒤로 미루고, 그보다 무거운 상자를 바로 위에 올리지 않습니다.
- `NO_TIP`은 수평 회전만 하므로 계산에 영향이 없습니다 (decisions.md #11).
- `weight_kg`가 없으면 부피로 무게를 대신합니다(1000cm³당 1kg).
- `max_height`가 null이면 **180cm**를 씁니다 (decisions.md #8이 정해지면 바꿈).
- 놓지 못한 상자는 `unplaced_box_ids`에 넣고, 하나라도 있으면 `pallet_full: true`입니다.

지표
- `fill` = 놓인 상자 부피 합 ÷ (팔레트 가로 × 세로 × 최고 높이)
- `support_min` = 상자별 바닥 지지율 중 최솟값 (바닥에 놓인 상자는 1)
- `com_offset` = 무게중심과 팔레트 중심의 수평 거리 ÷ 팔레트 대각선의 절반 (decisions.md #10 초안)
