<div align="center">

# EnrollGate

**정원만큼만, 공정하게.**<br>
신청이 한꺼번에 몰려도 정원을 넘기지 않고, 마감 뒤에는 순서대로 기회를 주는 수강신청 백엔드

[![CI](https://github.com/rspstat/EnrollGate/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/rspstat/EnrollGate/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-437291?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/login-dark.png">
  <img src="docs/images/login-light.png" alt="EnrollGate 로그인 화면" width="900">
</picture>

[핵심 성과](#핵심-성과) · [아키텍처](#아키텍처) · [문제 해결](#문제-해결) · [성능 비교](#동시성-제어-전략) · [실행 방법](#실행-방법)

</div>

---

## 프로젝트 소개

수강신청은 짧은 순간에 요청이 몰립니다. 단순 CRUD로 만들면 정원 카운터에 Race Condition이 생겨 **정원보다 많은 학생이 등록**되고, 마감 뒤에는 새로고침을 반복하는 사람이나 매크로가 유리해집니다. EnrollGate는 이 문제를 **동시성 제어 · 대기열 · 비동기 이상 탐지**로 풀고, 그 결과를 테스트와 측정으로 확인하는 개인 프로젝트입니다.

- **기간** · 2026.07 ~ 2026.11
- **형태** · 개인 프로젝트 (백엔드 중심, 시연용 웹 화면 포함)
- **범위** · API 설계, 도메인 모델링, 동시성 제어, 대기열·WebSocket, 봇 탐지 파이프라인, 테스트, CI

## 핵심 성과

| 정합성 | 성능 | 검증 | 구조 |
|:---:|:---:|:---:|:---:|
| **초과 판매 제거** | **평균 응답 34%↓** | **테스트 138개** | **모듈 6개** |
| 5석에 9명이 등록되던<br>경합 버그를 재현해 수정 | 고경합에서 비관적 락 대비<br>Redis 원자 연산 ([조건](#동시성-제어-전략)) | CI에서 실제 PostgreSQL·Redis로<br>전부 실행, 건너뜀 0 | 서비스 경계를<br>컴파일 타임에 강제 |

- **좌석 불변식**: 어떤 순서로 요청이 겹쳐도 `정원 카운터 = 신청 수 + 확정 대기 수 ≤ 정원`이 유지되는지 경합 테스트로 검증합니다.
- **측정으로 판단**: Redis가 항상 빠르지 않았습니다. 경합이 적을 때는 비관적 락이 더 빨랐고, 그 이유를 분석해 두 전략을 설정으로 전환할 수 있게 했습니다.
- **장애 격리**: 부가 기능(봇 탐지)의 Redis·Python 장애가 신청 요청을 지연시키지 않도록 분리했습니다.

## 아키텍처

현재 구현은 **Gradle 멀티모듈로 서비스 경계를 나눈 단일 Spring Boot 애플리케이션**입니다.

```mermaid
flowchart TB
    B["브라우저 · 학생 / 관리자"]
    B <-->|"REST (JWT) · WebSocket"| APP

    subgraph APP["Spring Boot 애플리케이션 (단일 프로세스)"]
        direction LR
        U["user-service<br/>가입 · 로그인"]
        E["enrollment-service<br/>신청 · 대기열"]
        C["course-service<br/>과목 · 정원"]
        A["ai-service<br/>봇 탐지"]
        U ~~~ E
        E <-->|"포트 인터페이스"| C
        C ~~~ A
    end

    APP --> DB[("PostgreSQL")]
    APP <-->|"신청 이벤트 Streams<br/>정원 원자 연산(선택)"| R[("Redis")]
    APP -.->|"이상 점수(선택)"| PY["Python FastAPI<br/>Isolation Forest"]
```

| 설계 결정 | 이유 |
|---|---|
| `course-service`와 `enrollment-service`를 포트 인터페이스로만 연결 | 순환 의존 없이 경계를 컴파일 타임에 강제하고, 이후 분리할 때 포트만 원격 호출로 교체 |
| 상태를 바꾸는 모든 경로는 **과목 잠금 → 조회 → 확인** 순서 | 잠금 순서가 하나라 교착을 피하고, 좌석 이중 반납을 차단 |
| WebSocket push는 **커밋 후** 전송 | 롤백된 일을 알리거나, 알림을 받은 사용자가 이전 상태를 보는 일을 방지 |
| 동시성 전략을 설정으로 전환 (`pessimistic-lock` · `redis-atomic`) | 같은 조건에서 A/B 측정 |
| 봇 탐지는 Redis Streams로 비동기 처리, 실패 시 휴리스틱 대체 | 부가 기능이 신청을 막지 않도록 |

### 신청에서 확정까지

```mermaid
sequenceDiagram
    participant A as 학생 A
    participant B as 학생 B
    participant S as 서버
    participant D as PostgreSQL
    A->>S: 신청 (마지막 한 자리)
    S->>D: 과목 행 잠금, 정원 확인, 등록
    S-->>A: 201 ENROLLED
    B->>S: 신청 (정원 마감)
    S->>D: 대기열 등록
    S-->>B: 202 QUEUED (1번째)
    B-)S: WebSocket 연결
    A->>S: 신청 취소
    S->>D: 과목 행 잠금, 취소, B 승격
    S-)B: 커밋 후 YOUR_TURN push
    B->>S: 제한 시간(60초) 안에 확정
    S-->>B: 201 ENROLLED
```

## 문제 해결

### 1. 정원 5석에 9명이 등록된다
- **상황**: 동시 신청 테스트는 통과했지만, 같은 신청을 **동시에 취소**하자 좌석이 여러 번 반납됐습니다. 대기열 포기도 같았습니다.
- **원인**: 과목 잠금을 잡기 **전에** 읽은 상태로 판단해, 모든 요청이 "아직 유효함"을 봤습니다.
- **해결**: 과목 잠금 → 항목 조회 → 상태 확인 순서로 통일했습니다. 잠금 전에는 엔티티를 올리지 않고 과목 ID만 읽습니다.
- **검증**: 수정 전 코드에서 실패하는 [경합 시나리오 테스트](code/backend/app/src/test/java/com/enrollgate/enrollment/service/EnrollmentRaceScenarios.java)를 만들고, H2·PostgreSQL·Redis 전략에서 반복 실행합니다.

### 2. 비관적 락을 걸었는데 15명이 전부 성공한다
- **상황**: 모듈을 분리하며 정원 3석에 15건을 보내자 모두 성공했습니다.
- **원인**: 같은 트랜잭션에서 잠금 없이 먼저 읽은 엔티티가 **Hibernate 1차 캐시**에 남아, 뒤이은 잠금 조회가 최신 상태를 반영하지 못했습니다.
- **해결**: 스냅샷 확인과 예약을 `attemptReservation()` 하나로 합쳐 처음부터 잠금과 함께 읽습니다.

### 3. curl은 성공하는데 Java에서만 422
- **상황**: 같은 JSON을 FastAPI에 보내면 Java에서만 `Field required: body`가 났습니다.
- **원인**: 기본 선택된 JDK HttpClient가 평문 HTTP에서 **HTTP/2(h2c) 업그레이드**를 시도했고, uvicorn이 이를 이해하지 못했습니다.
- **해결**: HTTP/1.1만 쓰는 요청 팩토리를 명시하고 연결·읽기 타임아웃을 설정했습니다.

### 4. Redis가 멈추면 신청도 60초 멈춘다
- **상황**: Redis가 응답하지 않자 이벤트 발행이 60초 동안 요청 스레드를 붙잡았습니다.
- **원인**: 부가 기능 호출이 요청 스레드에서 실행됐고, 타임아웃이 기본값이었습니다.
- **해결**: 전용 스레드와 한도 있는 대기열로 발행하고, 타임아웃을 설정했습니다.

### 정합성 점검에서 발견해 고친 문제 (2026-11-30)

완료로 표시한 뒤 전체를 다시 점검해 기존 테스트가 놓친 문제를 수정했습니다.

<details>
<summary>전체 목록 보기 (9건)</summary>

<br>

| 문제 | 원인 | 수정 |
|---|---|---|
| **정원 초과 판매** — 같은 신청을 동시에 취소(또는 대기열 포기)하면 좌석이 여러 번 반납됨 | 잠금 전에 읽은 상태로 판단 | 과목 잠금 → 항목 조회 → 상태 확인 순서로 통일 |
| 만료 후 확정 요청 시 DB는 롤백되는데 "만료"·"당신 차례" 알림은 전송됨 | 거절 예외가 트랜잭션 전체를 롤백 | 해당 예외는 롤백 제외, 알림은 커밋 후 전송 |
| 정원을 늘려도 대기자가 남고 신규 신청자가 먼저 등록됨 | 승격 계기가 취소·만료뿐 | 정원 증가 트랜잭션 안에서 대기자 승격 |
| Redis가 응답하지 않으면 이벤트 발행이 60초 멈춤 | 요청 스레드에서 호출, 타임아웃 미설정 | 전용 스레드 발행 + 타임아웃 |
| WebSocket 재연결 후 알림이 끊김 | 이전 연결의 종료가 새 연결까지 등록 해제 | 세션 ID가 같을 때만 해제 |
| 깨진 JSON·없는 경로 등이 500 | `Exception` 핸들러가 모두 처리 | 400/404/405/415로 응답 |
| 봇 탐지가 늦게 뜬 Redis에 다시 붙지 못함, Python 무응답이 만료 스윕까지 멈춤 | 그룹 생성 1회, 타임아웃 없음, 스케줄러 스레드 1개 | 그룹 생성 재시도, 타임아웃, 스레드 2개 |
| 같은 이메일·학번으로 동시에 가입하면 409가 아닌 500 | 유니크 제약 위반을 처리하지 않음 | 저장 실패 시 중복을 다시 확인해 409 |
| Redis 전략에서 취소된 자리를 신규 신청자가 못 잡음 | Redis 카운터 미반납 | 커밋 후 반납 + DB 조건부 `UPDATE` |

마지막 `redis-atomic` 항목은 코드 검토로 확인했고 나머지는 수정 전 코드에서 재현했습니다. 수정 후 CI에서 실제 PostgreSQL·Redis를 포함한 테스트 138개가 모두 통과했습니다.

</details>

<details>
<summary>그 밖에 개발 중 해결한 문제</summary>

<br>

- **IsolationForest가 모든 첫 신청을 이상치로 판정** — "이전 요청 없음"을 뜻하는 값 `-1`이 학습 데이터에 없었습니다. 정상적인 첫 신청 샘플을 학습 데이터에 추가했습니다.
- **CI에서만 테스트 실패** — JUnit 5는 `@BeforeEach`의 가정이 실패해도 `@AfterEach`를 실행합니다. 정리 코드에도 같은 조건을 걸고, CI에서는 건너뛴 테스트가 있으면 실패하게 했습니다.
- **대기 순번이 틀어짐** — 타임스탬프 저장 정밀도 차이를 발견해, 순번 계산 기준을 삽입 순서(ID)로 바꿨습니다.

</details>

## 동시성 제어 전략

정원 카운터(`courses.current_enrolled_count`) 갱신 방식을 두 가지로 구현해 비교했습니다. `enrollment.concurrency-strategy` 설정으로 전환합니다.

| 전략 | 방식 |
|---|---|
| `pessimistic-lock` (기본) | JPA `PESSIMISTIC_WRITE` → `SELECT ... FOR UPDATE`로 직렬화 |
| `redis-atomic` | Redis Lua 스크립트로 정원 확인·증가를 원자 처리한 뒤, DB에는 정원 조건을 건 `UPDATE` |

### 성능 비교 결과 (k6, 2026-07-24, 로컬 환경)

**고경합** — 정원 5석에 동시 150명, HikariCP pool 50

| 지표 | 비관적 락 | Redis 원자 연산 | 개선 |
|---|---:|---:|---:|
| 평균 응답시간 | 482.4ms | 318.3ms | **34.0%↓** |
| p90 | 689.1ms | 565.3ms | 18.0%↓ |
| p95 | 716.2ms | 574.4ms | 19.8%↓ |

**저경합** — 정원 20석에 동시 100명, HikariCP pool 10

| 지표 | 비관적 락 | Redis 원자 연산 |
|---|---:|---:|
| 평균 응답시간 | **182.1ms** | 260.7ms |
| p95 | **242.6ms** | 751.8ms |

**해석**: Redis 원자 연산은 정원보다 요청이 훨씬 많을 때만 확실히 빨랐습니다. 경합이 적으면 DB 행 잠금 대기가 짧아, "잠금을 안 거는 이득"보다 "Redis 왕복이 하나 늘어나는 비용"이 더 컸습니다.

> 로컬 한 대에서 PostgreSQL 17.10, Redis 5.0.14.1(Windows)로 측정한 값이라 절대 수치보다 **경합 정도에 따라 유불리가 갈리는 패턴**을 봐 주세요.
> 2026-11-30의 정합성 수정 이후에는 **다시 측정하지 않았습니다.** 신청 경로의 DB 쿼리 수는 같지만, 이벤트 발행이 요청 스레드에서 빠졌고 Redis 전략의 `UPDATE`에 정원 조건이 추가됐습니다. 측정 스크립트: [enroll-load-test.js](code/backend/k6/enroll-load-test.js)

## 기술 스택

| 영역 | 사용 기술 |
|---|---|
| 언어 · 프레임워크 | Java 21, Spring Boot 3.5, Spring Security(JWT), Spring Data JPA, Gradle 멀티모듈 |
| 데이터 | PostgreSQL, Flyway, Redis(Lua, Streams) |
| 실시간 | Spring WebSocket |
| 이상 탐지 | 규칙 기반 스코어러(기본), Python FastAPI + scikit-learn Isolation Forest(선택) |
| 테스트 | JUnit 5, Mockito, H2, k6 |
| 인프라 | Docker, Docker Compose, GitHub Actions |
| 화면 | HTML, CSS, JavaScript (라이트·다크 테마, 빌드 도구 없음) |

<details>
<summary>주요 API</summary>

<br>

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/v1/auth/signup`, `/api/v1/auth/login` | 가입, JWT 발급 |
| GET | `/api/v1/courses`, `/api/v1/courses/{id}` | 과목 조회 (잔여석, 대기 인원) |
| POST | `/api/v1/courses/{id}/enroll` | 신청: `201` 완료 / `202` 대기열 진입 |
| DELETE | `/api/v1/enrollments/{id}` | 취소 → 다음 대기자 승격 |
| GET | `/api/v1/enrollments/me` | 내 신청 내역 |
| POST | `/api/v1/courses/{id}/queue/confirm` | 차례가 온 신청 확정 |
| GET · DELETE | `/api/v1/courses/{id}/queue/status`, `/api/v1/courses/{id}/queue` | 순번 조회, 대기 포기 |
| WS | `/ws/queue/{id}?token=` | `POSITION_UPDATE`, `YOUR_TURN`, `EXPIRED` |
| POST · PATCH | `/api/v1/admin/courses` | 과목 등록·수정 (관리자) |
| GET | `/api/v1/admin/bot-detection/logs` | 봇 탐지 로그 (관리자) |

전체 명세와 에러 코드는 [ERD & API 명세](docs/EnrollGate-ERD-API-Spec.md)를 참고하세요.

</details>

## 실행 방법

필요한 것: JDK 21, Docker, Python 3(화면용 정적 서버)

```bash
# 1) 백엔드: PostgreSQL·Redis는 Docker로, 앱은 로컬에서
cd code/backend
docker compose up -d postgres redis
./gradlew :app:bootRun                 # http://localhost:8080

# 2) 화면: 다른 터미널에서 (file://로 열면 CORS에 막히므로 서버로 띄운다)
cd code/frontend
python -m http.server 5500             # http://localhost:5500
```

앱까지 전부 컨테이너로 띄우려면 1)의 `docker compose`와 `bootRun` 대신 `docker compose up -d --build`를 실행합니다.

관리자 계정은 가입 후 DB에서 권한을 올리고 다시 로그인합니다.

```bash
docker compose exec postgres psql -U enrollgate -d enrollgate -c "UPDATE users SET role='ADMIN' WHERE email='가입한 이메일';"
```

### 테스트

```bash
cd code/backend
./gradlew test    # H2 사용, 외부 인프라 불필요 (PostgreSQL·Redis가 필요한 테스트는 건너뜀)

# CI와 동일하게 실제 PostgreSQL·Redis까지 (DB는 비어 있는 테스트 전용 DB를 지정)
ENROLLGATE_TEST_POSTGRES_URL=jdbc:postgresql://localhost:5432/enrollgate_test \
ENROLLGATE_TEST_REDIS=true ./gradlew test --rerun-tasks
```

CI([ci.yml](.github/workflows/ci.yml))는 PostgreSQL·Redis 서비스 컨테이너로 전체 테스트를 실행하고(건너뛴 테스트가 있으면 실패), 이어서 애플리케이션과 AI 모델의 Docker 이미지를 빌드합니다.

<details>
<summary>Docker 없이 로컬에서 띄우기 (Windows 포터블 바이너리)</summary>

<br>

```bash
# Redis (설치 없이 실행)
<redis 압축 해제 폴더>/redis-server.exe redis.windows.conf --port 6379

# PostgreSQL (initdb는 최초 1회)
<pgsql 압축 해제 폴더>/bin/initdb.exe -D data -U enrollgate --pwfile=pwfile
<pgsql 압축 해제 폴더>/bin/pg_ctl.exe -D data -l pg.log -o "-p 5432" start
<pgsql 압축 해제 폴더>/bin/createdb.exe -h localhost -p 5432 -U enrollgate enrollgate

# k6
winget install GrafanaLabs.k6
```

계정을 `docker-compose.yml`과 같은 `enrollgate / enrollgate`로 맞추면 `application.yml` 수정 없이 연결됩니다.

</details>

## 프로젝트 구조

```
EnrollGate/
├─ code/
│  ├─ backend/                  Spring Boot (Gradle 멀티모듈)
│  │  ├─ common/                JWT, 예외 처리, 모듈 간 포트
│  │  ├─ user-service/          가입, 로그인
│  │  ├─ course-service/        과목, 정원 동시성 전략 2종
│  │  ├─ enrollment-service/    신청, 대기열, WebSocket
│  │  ├─ ai-service/            봇 탐지
│  │  ├─ app/                   조립 지점, Flyway, 통합·경합 테스트
│  │  └─ k6/                    부하 테스트
│  ├─ ai-model/                 FastAPI + Isolation Forest
│  └─ frontend/                 시연용 웹 화면
└─ docs/                        설계 문서
```

## 진행 상황

- [x] 1단계: 비관적 락 기반 정원 제어, 대기열
- [x] 2단계: k6 부하테스트, Redis 원자 연산 A/B 비교, WebSocket 대기열
- [x] 3단계: User · Course · Enrollment · AI 경계의 논리적 분리 (Gradle 멀티모듈)
- [x] 4단계: 봇 탐지 (Redis Streams, 휴리스틱 + Isolation Forest)
- [x] 5단계: Docker, GitHub Actions
- [x] 정합성 점검과 화면 개편

단계별 과정과 판단은 [개발 로드맵](docs/EnrollGate-Roadmap.md)에 기록했습니다.

## 한계와 다음 단계

- 실제 서버 배포는 하지 않았습니다. 성능 수치는 로컬 환경의 측정값이며 수정 후 재측정이 필요합니다.
- 서비스 분리는 논리적 분리입니다. 단일 프로세스·단일 DB이며 API Gateway와 서비스별 DB는 범위 밖입니다.
- WebSocket 순번 알림은 단일 인스턴스 기준입니다. 확장하려면 인스턴스 간 이벤트 동기화(Redis Pub/Sub 등)가 필요합니다.
- 봇 탐지는 점수를 기록할 뿐 요청을 차단하지 않으며, 라벨 데이터가 없어 정확도는 측정하지 못했습니다.
- `redis-atomic` 전략에는 알려진 대기열 한계가 있습니다 ([Architecture 10절](docs/EnrollGate-Architecture.md)).

## 문서

| 문서 | 내용 |
|---|---|
| [PRD](docs/EnrollGate-PRD.md) | 문제 정의, 기능·비기능 요구사항 |
| [ERD & API 명세](docs/EnrollGate-ERD-API-Spec.md) | 데이터 모델, API, 에러 코드 |
| [아키텍처 설계](docs/EnrollGate-Architecture.md) | 서비스 분리 기준, 동시성 전략, 좌석 정합성 |
| [저장소 구조 & 브랜치 전략](docs/EnrollGate-Repo-Strategy.md) | 모듈 구성, 브랜치·커밋 규칙 |
| [개발 로드맵](docs/EnrollGate-Roadmap.md) | 단계별 계획과 겪은 문제 |
| [디자인 조사와 적용](docs/EnrollGate-Design-Research.md) | 수상작·심사 기준·사용자 연구와 화면 설계 근거 |
