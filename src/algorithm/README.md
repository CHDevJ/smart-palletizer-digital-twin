# 적재 알고리즘 서버 (FastAPI)

Spring만 부르는 내부 서버입니다. 명세: [`openapi-algorithm.yaml`](../../openapi-algorithm.yaml) (Jira DT-15, DT-16)

적재안은 **PCT 사전학습 모델 + 상자 순서 탐색**으로 만들고, 휴리스틱 결과와 함께 비교해 모드별로 가장 좋은 것을 고릅니다. PCT를 못 불러오면 휴리스틱만으로 응답합니다. 어느 쪽이든 API 형식은 같습니다.

## 실행
```bash
# 저장소 루트에서, PCT 모델이 들어 있는 서브모듈 받기 (약 1.2GB, 처음 한 번)
git -c core.longpaths=true submodule update --init third_party/RoboBPP

cd src/algorithm
python -m venv .venv
.venv\Scripts\activate          # macOS/Linux: source .venv/bin/activate
pip install torch --index-url https://download.pytorch.org/whl/cpu   # CPU용 PyTorch (GPU 필요 없음)
pip install -r requirements-dev.txt

uvicorn app.main:app --port 8000   # http://localhost:8000/docs 에서 직접 호출 가능
pytest -q                          # 테스트 (서브모듈·torch가 없으면 PCT 테스트는 건너뜀)
```
Python 3.10, PyTorch 2.14(CPU)에서 확인했습니다. 서버가 뜨면 PCT 모델을 백그라운드에서 불러오고(1초 안팎), 그동안 `/plan`은 503입니다.

환경 변수 (모두 선택)
| 이름 | 기본값 | 설명 |
|---|---|---|
| `ALGO_PLANNER` | `pct` | `heuristic`이면 PCT를 아예 불러오지 않음 (torch 없는 PC용) |
| `BOX_GAP_CM` | `1` | 옆 상자와 띄울 수평 간격(cm). 0이면 딱 붙임 (decisions.md #14) |
| `PLAN_DISTINCT_TOLERANCE` | `0.05` | 세 안을 서로 다르게 만들려고 각 모드가 포기할 수 있는 점수. 0이면 손해 없는 경우만 다르게 (decisions.md #20) |
| `PCT_ORDERS` | `32` | 적재 작업 하나에서 시험할 상자 순서 개수. 늘리면 느려지고 조금 좋아짐 |
| `PCT_MODEL_PATH` | `third_party/RoboBPP/test/model/pct/PCT-occupancy.pt` | 모델 파일 |
| `PCT_SPACE_DIR` | `third_party/RoboBPP/code/learning_based/PCT/pct_envs/PctDiscrete0` | PCT 공간 계산 코드 |

## API
| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/plan` | 모드(volume/balanced/stable)마다 적재안 1개 |
| GET | `/health` | `{status: "UP", model_loaded}`. PCT를 불러왔으면 `model_loaded: true` |

에러는 모두 `{"error": {"code", "message", "details"}}` 형식입니다.
- 400 `VALIDATION_ERROR`: 입력 형식 오류, `box_id` 중복 포함 (`details.errors`에 위치와 이유)
- 422 `PLAN_INFEASIBLE`: 어떤 모드에서도 상자를 하나도 놓지 못함
- 503 `MODEL_NOT_READY`: 서버 시작 직후 PCT 모델을 불러오는 중

예시: `examples/algorithm_plan_request.json`

## 적재안 만드는 방법
```
요청 상자들 ─┬─ 휴리스틱 3개 (모드별 규칙, app/packer.py)
             └─ PCT 32개 (상자 순서를 바꿔 가며 PCT로 쌓기, app/pct_planner.py)
                     ↓  후보 35개
             모드마다 점수가 가장 높은 후보 1개 선택 (app/planner.py)
```

### PCT (`app/pct_planner.py`)
- 모델: RoboBPP의 `PCT-occupancy.pt`. 다양한 택배 크기의 실제 데이터로 학습, **1칸 = 1cm 격자**, 수평 회전 2방향, 안정성 검사 조건(PCT setting 1).
- cm 크기는 1cm 단위로 **올림**해서 격자에 넣습니다. 그래서 상자 사이에 1cm 미만 틈이 생길 수 있습니다. 응답의 `w, l, h`는 실제 크기입니다.
- PCT는 상자를 들어온 순서대로 하나씩 놓는 모델입니다. 적재 작업의 상자는 미리 다 알고 있으므로, 순서를 여러 개(주어진 순서, 부피·바닥 면적·무게·높이 큰 순, 나머지는 무작위) 시험합니다. 무작위 순서는 `load_job_id`로 고정되어 같은 요청에는 같은 결과가 나옵니다.
- PCT 자체 안정성 검사는 모서리만 걸치거나 떠 있는 자리도 통과시킵니다(실험에서 약 6%). 그래서 **실제 크기 기준 지지율이 0.6 미만인 자리는 모델에 넘기기 전에 뺍니다** (`MIN_SUPPORT`).
- 한 팔레트에 상자 80개까지 (모델 입력 한계). 넘으면 휴리스틱만 씁니다.
- 코드 출처: 신경망은 공식 PCT(MIT)를 `app/pct/`에 복사(라이선스 `app/pct/LICENSE_PCT`). 공간 계산과 모델 파일은 라이선스가 없는 RoboBPP라 복사하지 않고 서브모듈에서 실행 시 불러옵니다.

### 모드별 선택 기준 (`app/planner.py`, 임시값: decisions.md #17)
모든 모드 공통으로 ① `FRAGILE` 규칙을 어긴 후보는 제외 ② 상자를 더 많이 놓은 후보 우선 ③ 아래 점수가 높은 후보.

| 모드 | 점수 |
|---|---|
| volume (A) | fill − 0.001 × height |
| balanced (B) | fill + 0.5 × support_min − 0.5 × com_offset |
| stable (C) | support_min − com_offset + 0.2 × fill |

**세 안이 같게 나오지 않게**: 세 모드가 같은 후보에서 고르므로, 한 후보가 모든 모드에서 1등이면 A·B·C가 똑같아집니다(상자 10개에서 20세트 중 12세트가 두 안 이상 같았음). 그래서 모드마다 놓은 상자 수와 FRAGILE 결과가 1등과 같고 점수가 1등보다 `PLAN_DISTINCT_TOLERANCE`(0.05) 이하로 낮은 후보를 최대 6개 고르고, 그중 **서로 다른 안이 가장 많은 조합 → 점수 손해 합이 가장 작은 조합**을 씁니다. 같은 배치를 만든 후보는 하나로 칩니다. 그래도 세 안이 같을 수 있습니다(상자 10개에서 20세트 중 4세트).

| δ | 세 안이 모두 다름 (상자 10개, 20세트) | volume fill | balanced score | stable fill / score |
|---|---|---|---|---|
| 0 (이전) | 8 | 0.612 | 82.4 | 0.512 / 86.5 |
| **0.05 (기본)** | **16** | 0.607 | 82.6 | 0.486 / 86.5 |
| 0.10 | 19 | 0.603 | 81.8 | 0.474 / 86.1 |

### 휴리스틱 (`app/packer.py`)
상자를 정한 순서대로 하나씩, 놓인 상자들의 모서리와 가장자리를 맞춘 위치 후보에 내려놓습니다(아래 상자 위로 떨어짐).

| 모드 | 상자 순서 | 최소 지지율 | 위치 고르는 기준 |
|---|---|---|---|
| volume (A) | 부피 큰 순 | 0.6 | 윗면이 낮은 곳 → 왼쪽 앞 |
| balanced (B) | √(무게×부피) 큰 순 | 0.8 | 윗면이 낮은 곳 → 팔레트 중심 가까운 곳 |
| stable (C) | 무게 무거운 순 → 바닥 넓은 순 | 0.95 | 바닥이 낮은 곳 → 중심 가까운 곳 |

최소 지지율을 만족하는 자리가 없으면 0.8, 0.6으로 낮춰 다시 찾습니다. 한계: 윗면이 잘게 나뉘면 나중에 오는 큰 상자를 받칠 자리를 못 찾아 공간이 남아도 못 놓는 경우가 있습니다(아래 측정에서 20세트 중 1세트). PCT 후보가 함께 있으면 대부분 해결됩니다.

### 공통 규칙
- **상자 간격**: 옆 상자와 수평으로 `BOX_GAP_CM`(기본 1cm) 이상 띄웁니다. 계산할 때 상자 가로·세로와 팔레트 가로·세로에 간격을 더해서 쌓으므로, 팔레트 가장자리에는 붙을 수 있습니다. 위아래로는 띄우지 않습니다. 응답의 `w, l, h`는 실제 크기입니다 (decisions.md #14 초안).
- `FRAGILE`: 그보다 무거운 상자를 바로 위에 올리지 않습니다(바로 아래 상자만 검사). 휴리스틱은 FRAGILE 상자를 뒤로 미룹니다.
- `NO_TIP`은 수평 회전만 하므로 계산에 영향이 없습니다 (decisions.md #11).
- `weight_kg`가 없으면 부피로 무게를 대신합니다(1000cm³당 1kg).
- `max_height`가 null이면 **135cm**를 씁니다. 전체 150cm(팔레트 포함) − 팔레트 15cm(표준 T11 가정, decisions.md #8). 아래 측정 결과는 180cm 기준으로 잰 것입니다.
- 놓지 못한 상자는 `unplaced_box_ids`에 넣고, 하나라도 있으면 `pallet_full: true`입니다.

### 지표
- `fill` = 놓인 상자 부피 합 ÷ (팔레트 가로 × 세로 × 최고 높이)
- `support_min` = 상자별 바닥 지지율 중 최솟값 (바닥에 놓인 상자는 1). 간격·격자 올림을 뺀 **실제 크기**로 계산
- `com_offset` = 무게중심과 팔레트 중심의 수평 거리 ÷ 팔레트 대각선의 절반 (decisions.md #10 초안)
- `stability_score` (0~100) = round(100 × (0.6 × support_min + 0.4 × max(0, 1 − 2 × com_offset))). 지지율 60점 + 무게중심 40점. com_offset 0.5(110×110 팔레트에서 중심에서 약 39cm) 이상이면 무게중심 점수 0. 웹의 `stabilityScore`로 그대로 나감 (decisions.md #10 초안)

## 측정 결과 (2026-12-15)
110×110cm 팔레트, 높이 180cm, 상자 10개(변 20~60cm, 높이 15~45cm, 1~15kg 무작위) × 20세트 평균.

| 모드 | 방식 | 놓은 상자 | fill | support_min | com_offset |
|---|---|---|---|---|---|
| volume | 휴리스틱만 | 9.95 | 0.591 | 0.727 | 0.127 |
| volume | **PCT + 휴리스틱** | **10.00** | **0.647** | 0.588 | 0.134 |
| balanced | 휴리스틱만 | 9.95 | 0.583 | 0.748 | 0.121 |
| balanced | **PCT + 휴리스틱** | **10.00** | **0.610** | **0.821** | **0.113** |
| stable | 휴리스틱만 | 9.95 | 0.483 | 0.806 | 0.107 |
| stable | **PCT + 휴리스틱** | **10.00** | **0.505** | **0.888** | **0.096** |

- 모드별로 PCT 후보가 뽑힌 비율: volume 12/20, balanced 13/20, stable 14/20.
- 처리 시간: 적재 작업 하나에 평균 1.3초, 최대 1.6초 (CPU, 순서 32개). Spring 제한 30초 안.
- 참고: PCT를 순서 탐색 없이 한 번만 돌리면 fill 0.49로 휴리스틱보다 낮았습니다. PCT는 큰 컨테이너를 끝까지 채우도록 학습해서, 상자가 적을 때는 높이 쌓는 경향이 있기 때문입니다. 순서 탐색이 꼭 필요합니다.

## 측정 결과 (2026-12-16, 간격 1cm + PCT 지지율 필터 + 안정성 점수)
같은 조건(110×110cm, 높이 180cm, 상자 10개 × 20세트)이지만 무작위 세트가 위와 다릅니다. PCT + 휴리스틱 기준.

| 모드 | 놓은 상자 | fill | support_min | com_offset | stability_score 평균 (범위) |
|---|---|---|---|---|---|
| volume | 10.00 | 0.612 | 0.743 | 0.129 | 74.2 (56~93) |
| balanced | 10.00 | 0.585 | 0.867 | 0.119 | 82.4 (71~95) |
| stable | 10.00 | 0.512 | 0.915 | 0.105 | 86.5 (77~99) |

- PCT 지지율 필터 전에는 volume의 support_min이 0.0까지 내려갔습니다(떠 있는 상자). 필터 뒤 volume은 fill 0.599 → 0.612, support_min 0.511 → 0.743으로 둘 다 좋아졌습니다.
- 간격 0cm와 비교해도 fill 차이는 0.01 안팎입니다(volume 0.618 → 0.612).
- 처리 시간: 평균 1.0초, 최대 1.1초 (CPU, 순서 32개).
