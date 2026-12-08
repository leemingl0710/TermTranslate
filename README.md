# TermTranslate
유학생을 위한 전공 용어 변환 프로그램

## 구성
```
[LearningSupportUI (Swing)] ──HTTP──▶ [FermServer] ──▶ [extractor (Python)]
                                          │
                                          ├──▶ [LLM 서버 (OpenAI 호환)]  번역·요약 (term-translator)
                                          │
                                          └──▶ [Neon PostgreSQL]
```
| 폴더 | 역할 |
|---|---|
| `LearningSupportUI/` | 클라이언트 (Swing). 파일 선택 → 서버로 업로드 → 결과 표시 |
| `FermServer/` | 서버 (HTTP, `localhost:8080`). 저장 → 텍스트 추출 → 번역·요약 → DB 저장 |
| `FermServer/src/main/java/com/termtranslator/` | 번역·요약 파이프라인. 번역 담당 모듈(term-translator)을 복사해 온 것으로, `Server.translate.LlmTranslator` 가 호출. 고칠 때는 원본도 같이 고침 |
| `extractor/` | PDF 텍스트 추출 (Python). 자세한 내용은 `extractor/README.md` |
| `db/` | DB 스키마, 마이그레이션 |

## 처음 한 번 준비
먼저 **Java(JDK) 17 이상**이 필요하다 (터미널에서 `java -version` 으로 확인).

1. `extractor/setup.sh` (윈도우: `setup.bat`) 실행 → 마지막에 `준비 완료`
2. `FermServer/.env.example` 을 복사해 `FermServer/.env` 를 만들고 값 채우기 (값은 팀장에게 받는다. git 에 올리지 않는다)
   - DB: `DB_URL`, `DB_USER`, `DB_PASSWORD` (없으면 로그인이 안 됨)
   - LLM: `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` (없으면 번역 · 요약 · 실시간 강의가 안 됨)
3. 실시간 강의를 쓰려면 `FermServer/setup-speech.sh` (윈도우: `setup-speech.bat`) 실행 → 음성 인식 모델 약 160MB 를 한 번 받음
   (M칩 맥 · 64비트 윈도우만 지원. 인텔 맥은 실시간 강의만 안 되고 나머지는 된다)
4. 이클립스: 두 프로젝트를 **Existing Maven Projects** 로 가져오기
   (이미 가져왔다면 우클릭 → Maven → Update Project. `LearningSupportUI` 는 우클릭 → Configure → Convert to Maven Project)

> **Windows 스마트 앱 컨트롤이 켜진 PC**: 분석할 때 "애플리케이션 제어 정책에서 이 파일을 차단했습니다" 가 나오면
> (uv 가 받은 서명 없는 파이썬 파일이 막힌 것) `FermServer/.env` 에 `EXTRACTOR_ENGINE=java` 를 넣고 서버를 다시 켠다.
> 파이썬 extractor 대신 자바 추출기(`Server.extract.JavaExtractor`: PDF 글자 층은 pdftotext, 글자 없는 페이지는 Windows 내장 OCR)를 쓴다.
> pdftotext 는 Git for Windows 에 들어 있다. PPT 는 PPTX 나 PDF 로 저장해서 올린다.

## 실행 (순서대로)
윈도우 명령 프롬프트에서는 `./mvnw` 대신 `mvnw.cmd` 를 쓴다 (`&&` 앞뒤는 그대로).

1. **서버**: `FermServer` 의 `Server.http.ApiServer` 를 Java Application 으로 실행
   - 터미널: `cd FermServer && ./mvnw -q compile exec:java`
   - `서버 시작: http://localhost:8080` 이 나오면 준비 완료
2. **클라이언트**: `LearningSupportUI` 의 `ui.platform.MainFrame` 실행
   - 터미널: `cd LearningSupportUI && ./mvnw -q compile exec:java`
3. 로그인 (계정이 없으면 로그인 화면의 **Create one** 으로 가입) → File Upload → Select Files → Analyze → 결과 화면
   - 실시간 강의: Live Lecture → 제목 입력 → Start → Stop & Summarize

옛 화면 `ui.Main` 은 로그인이 없어 서버의 업로드 · 이력 · 용어 요청이 401 로 막힌다. 새 화면을 쓴다.

## 서버 API
| 요청 | 설명 | 성공 응답 |
|---|---|---|
| `GET /health` | 서버 확인 (로그인 필요 없음) | `200 {"status":"ok"}` |
| `POST /auth/signup` (본문: `{"username", "password"}`) | 회원가입 후 바로 로그인 (아이디 3~30자 영문 · 숫자 · `_ . -`, 비밀번호 8자 이상) | `201 {"token", "username", "role":"USER"}` |
| `POST /auth/login` (본문 같음) | 로그인 | `200 {"token", "username", "role"}` (`role`: `USER` / `ADMIN`) |
| `POST /auth/logout` | 로그아웃 (토큰을 지움) | `200 {"logged_out":true}` |
| `POST /documents?filename=a.pdf&lang=ja&category=자바` (본문: 파일) | 업로드 · 추출 · 저장 (`lang`: 번역 언어 en · ja · zh · ru, 생략하면 서버 기본 / `category`: 100자 이하, 생략하면 `Uncategorized`) | `201 {"result_id", "document_id", "file_name", "item_count"}` |
| `POST /live?title=제목` | 실시간 강의 시작 | `201 {"id"}` |
| `POST /live/{id}/audio?since=번호` (본문: 16kHz · 16bit · 모노 PCM) | 소리를 보내고 바뀐 문장 받기 | `200 {"version", "lines"}` |
| `POST /live/{id}/stop?title=제목` | 끝내고 요약 · 저장 | `201 {"result_id", ...}` |
| `GET /results/{id}` | 결과 조회 | `200 {"file_name", "items", "summary", ...}` |
| `GET /results?q=강의` | 이력 목록 (최근 것부터, `q`: 파일 이름 검색, 생략하면 전체) | `200 [{"result_id", "file_name", "analyzed_at", "item_count", "translated", "term_count", "language", "category"}]` |
| `DELETE /results/{id}` | 이력 삭제 (문서 · 업로드 파일 · 용어 연결 포함, 용어 사전은 그대로) | `200 {"deleted":true}` |
| `GET /terms?q=응력&unverified=true` | 용어 사전 검색 (`q`: 한국어 · 영어, 생략하면 전체 / `unverified=true`: 확인 전 용어만) | `200 [{"term_id", "korean", "english", "explanation", "verified"}]` |
| `POST /terms` (본문: `{"korean", "english", "explanation"}`) | 용어 추가 (**관리자만**) | `201 {"term_id", ...}` |
| `PUT /terms/{id}` (본문 같음) | 용어 수정 (**관리자만**) | `200 {"term_id", ...}` |
| `POST /terms/{id}/approve` | 자동으로 들어간 용어 승인 (**관리자만**) | `200 {"term_id", ..., "verified":true}` |
| `DELETE /terms/{id}` | 용어 삭제 (**관리자만**) | `200 {"deleted":true}` |

**로그인**: `/health` 와 `/auth/*` 말고는 모두 요청 머리에 `Authorization: Bearer 토큰` 이 필요하다
(없거나 만료되면 `401 LOGIN_REQUIRED`). 업로드 · 이력 · 결과는 **로그인한 사용자의 것만** 다룬다
(다른 사람 결과 번호를 넣으면 404). 용어 사전은 모두가 함께 쓴다.
토큰은 서버 메모리에 12시간 (`AUTH_TOKEN_HOURS`) 보관되고 서버를 다시 켜면 사라진다.
비밀번호는 PBKDF2 해시로만 저장하고, 로그인 실패는 아이디가 없든 비밀번호가 틀리든 같은 문장으로 알린다.

실패하면 `{"error": "종류", "message": "사용자에게 보여 줄 문장"}`
(400 잘못된 요청 · 401 로그인 필요/틀림 · 403 관리자만 가능 · 404 없음 · 405 잘못된 요청 방식 · 409 이미 있는 용어/아이디 · 413 너무 큼 · 500 서버 오류)

**관리자 (용어 사전 권한)**: 사용자마다 `users.role` 이 `USER`(기본) 또는 `ADMIN` 이다.
로그인한 누구나 용어를 검색 · 조회할 수 있지만, 추가 · 수정 · 삭제 · 승인은 `ADMIN` 만 할 수 있다
(아니면 `403 {"error":"FORBIDDEN","message":"용어 사전 추가·수정·삭제·승인은 관리자만 할 수 있습니다."}`).
서버는 관리자 요청마다 DB 에서 권한을 다시 읽으므로, 권한을 바꾸면 다시 로그인하지 않아도 다음 요청부터 적용된다.
앱에서 용어 사전(Term Dictionary) 메뉴는 관리자에게만 보인다. 일반 계정에는 메뉴가 없고 화면에도 들어갈 수 없다.
분석 중 LLM 이 찾은 용어를 자동으로 넣는 것은 HTTP API 를 거치지 않으므로 권한과 상관없이 그대로 동작한다.
- 가입한 계정은 모두 `USER`. 앱에는 권한을 바꾸는 기능이 없고, DB 운영자가 Neon SQL Editor 에서 직접 바꾼다:
  ```sql
  UPDATE users SET role = 'ADMIN' WHERE lower(username) = lower('아이디');   -- 관리자로
  UPDATE users SET role = 'USER'  WHERE lower(username) = lower('아이디');   -- 다시 일반 사용자로
  ```
- DB 에 `role` 칸이 필요하다 → `db/migrations/003_user_role.sql` 을 Neon 에 소유자 계정으로 한 번 적용해야 한다
  (적용 전에는 로그인 · 관리자 확인이 DB 오류로 실패한다).

용어 규칙: 한국어는 꼭 있어야 하고 100자 이하, 영어도 100자 이하, 같은 한국어 용어는 하나만.
여기서 넣은 용어는 다음 분석부터 번역기의 사전으로 쓰인다.

## 번역 · 요약 (term-translator 연동)
업로드 처리 3단계(`DefaultAnalysisService`)에서 `Server.translate.LlmTranslator` 가 추출된 글자로
번역 · 요약 · 개념 설명 · 퀴즈 · 용어를 만들어 결과 화면의 카드 4개를 채운다.

| 결과 카드 (DB 칸) | 내용 |
|---|---|
| Lecture Summary (`summary`) | 단원 요약 + 페이지별 3줄 요약 |
| Translation (`translated_text` + `analysis_terms`) | 페이지별 쉬운 영어 번역 + 자료에 나온 사전 용어 + LLM 이 새로 찾은 전공용어 |
| Key Concepts (`explanation`) | 핵심 개념, 개념 설명, 페이지 사이의 연결 |
| Exam Preparation (`exam_questions`) | 복습 퀴즈 → 시험 대비 체크리스트 → 정답 |

새 화면(`ui.platform.ResultPage`)은 `exam_questions` 글을 `ExamContent` 로 나눠 아래 탭 두 개로 보여 준다.
- **Quiz**: 한 문제씩 풀고 Check 를 눌러야 맞음/틀림과 해설이 보인다. 다 풀면 점수와 Try again.
- **Checklist**: 자료에 맞게 만든 자기 점검 항목 (체크 개수 표시, 저장하지 않음).
- 글 모양이 달라 나누지 못하면 Quiz 탭에 원래 글을 그대로 보여 준다.

- **켜는 법**: `FermServer/.env` 에 `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` 을 채운다 (`.env.example` 의 "번역·요약" 부분 참고).
  비워 두면 지금까지처럼 추출 결과만 저장하고 카드는 "Not available yet." 으로 나온다.
- **용어 사전**: DB 의 `terms` 테이블을 사전으로 쓴다. `TERM_DICT_PATH` 에 CSV/TSV 파일(`ko,en,description`)을 주면 함께 쓰고,
  자료에 나온 용어 중 `terms` 에 없는 것은 새로 넣은 뒤 `analysis_terms` 로 연결한다.
- **전공용어 자동 인식**: LLM 이 묶음마다 사전에 없는 전공용어 후보(`newTerms`)를 찾고, `TermFilter` 가 다시 거른다
  (원문에 실제로 있는지, 일반 단어·코드 이름·문장이 아닌지, 길이). 남은 용어는 `terms` 에 `verified = false`(확인 전)로 들어가고
  다음 분석부터 바로 사전으로 쓰인다. 관리자가 용어 사전 화면에서 Approve(승인) · Edit(수정하면 확인됨) · Delete 로 다듬는다.
  DB 에 `verified` 칸이 필요하다 → `db/migrations/002_terms_verified.sql` (Neon 에 적용 완료).
- **실패해도 업로드는 성공**: LLM 서버가 꺼져 있거나 응답이 깨지면 그 칸만 비워 두고 추출 결과는 저장한다.
- **요청 한도**: API 키에 분당 요청 한도가 있으면 `LLM_RATE_LIMIT_PER_MIN` (예: 30) 에 적는다. 요청 사이를 띄우고, 한도 초과(429)면 기다렸다가 다시 시도한다.
- **시간**: 묶음(기본 4페이지)마다 LLM 을 한 번씩 부르므로 몇 분 걸릴 수 있다. 클라이언트는 업로드 응답을 최대 30분 기다린다.
- 결과 카드에는 앞부분만 보이고, 카드 오른쪽 위 **View all** 로 전체 내용을 본다.
- 서버 콘솔에 묶음별 진행 상황과 용어 일치율이 찍힌다 (`[번역 파일이름] ...`).

### 저장 실패 후 다시 시도 (LLM 다시 부르지 않기)
번역까지 끝났는데 DB 저장(4단계)에서 실패하면 서버는 `500 SERVER_ERROR` 를 돌려주고
(클라이언트의 **Retry Failed** 대상), 추출 결과와 번역 결과를 서버 메모리(`PendingAnalysisCache`)에 잠깐 보관한다.
같은 사용자가 같은 파일(내용의 SHA-256 이 같으면 이름이 달라도 같은 파일)을 다시 올리면 추출 · 번역을 건너뛰고 보관한 결과로 저장만 다시 한다.
- 보관: 사용자 · 파일마다 최대 **10분**, 전체 최대 **64건** (넘으면 가장 먼저 넣은 것부터 지움). 저장에 성공하면 지운다.
- 번역 결과가 없을 때(LLM 설정 없음 · 번역 실패)와 추출 · 번역 단계의 실패는 보관하지 않는다.
- 실패한 시도는 DB 에 아무것도 남기지 않는다 (`documents` 도 같은 트랜잭션이라 함께 되돌려지고, 저장한 파일도 지움).
- 처음 번역 때 남긴 LLM 사용량 기록(`api_logs`)은 다시 저장에 성공하면 그 문서에 이어진다.
- 한계: 10분이 지났거나 밀려났거나 서버를 다시 켰으면 처음부터 다시 분석한다 (LLM 다시 호출). 서버 여러 대끼리 나눠 쓰지 않는다.

## 실시간 강의 (Live Lecture)
마이크로 들은 한국어를 문장마다 번역해 보여 주고, **Stop & Summarize** 를 누르면 한 번에 요약해 이력에 일반 문서처럼 저장한다.
```
[앱] 마이크 스레드 → 큐 → 전송 스레드 ──HTTP──▶ [서버] 인식 스레드 → 문장 목록 → 번역 스레드 → (끝나면) 요약 · 저장
```
- **음성 인식**: 서버 PC 에서 한다 (`Server.live.SherpaRecognizer`, sherpa-onnx + SenseVoice). 소리는 밖으로 보내지 않고 글자만 LLM 서버로 간다.
  라이브러리는 Maven 중앙 저장소에 없어 공식 릴리스 jar 를 `FermServer/lib` 에 두었다 (맥 M칩 · 윈도우 64비트).
- **번역**: 문장 목록에서 아직 번역하지 않은 문장을 모아 한 요청으로 보낸다. 띄어쓰기와 잘못 들은 단어도 이때 바로잡는다.
- 앱이 갑자기 꺼지면 서버가 2~3분 뒤 그때까지의 내용을 요약해 저장한다.
- macOS 에서 음량 막대가 움직이지 않으면 시스템 설정 → 개인정보 보호 및 보안 → 마이크에서 앱을 실행한 프로그램(터미널, 이클립스)을 허용한다.

## LLM 사용량 기록 (api_logs)
번역할 때 **실제로 LLM 서버에 보낸 HTTP 요청마다** `api_logs` 에 한 행을 남긴다 (`Server.usage.UsageSession`).
요청 직전에 `STARTED` 로 넣고, 끝나면 같은 행을 응답 모델 이름 · 토큰 수 · 예상 비용 · 상태로 바꾼다.
**DB 에 `db/migrations/004_api_logs.sql` 을 먼저 적용해야 한다** (Neon SQL Editor, 소유자 계정으로 한 번).
적용 전에는 기록만 실패하고(서버 콘솔에 `[사용량] ...` 이 찍힘) 분석은 그대로 된다.

| 칸 | 내용 |
|---|---|
| `user_id` | 업로드한 사용자 (사용자를 지우면 NULL) |
| `document_id` | 분석한 문서. 분석 결과를 저장한 뒤 채운다. 저장에 실패했거나 이력을 지우면(`DELETE /results/{id}`) NULL, 사용량 행은 남는다 |
| `request_type` | `TRANSLATE_BUNDLE`(묶음 번역) · `UNIT_SUMMARY`(단원 요약 · 퀴즈) · `LIVE_TRANSLATE`(실시간 강의 번역). JSON 형식 오류로 다시 물으면 뒤에 `_JSON_RETRY` |
| `status` | `STARTED`(진행 중이거나 서버가 도중에 꺼짐) · `SUCCESS` · `TIMEOUT` · `CONNECT_ERROR` · `HTTP_429` 같은 `HTTP_코드` · `INVALID_RESPONSE` · `INTERRUPTED` · `ERROR` |
| `model` | 응답에 적힌 모델 이름 (없으면 요청한 모델) |
| `input_tokens` · `cached_input_tokens` · `output_tokens` | 응답 `usage` 의 `prompt_tokens` · `prompt_tokens_details.cached_tokens` · `completion_tokens`. 서버가 주지 않으면 NULL |
| `estimated_cost_usd` | 예상 비용 = (입력 − 캐시 입력) × 입력 단가 + 캐시 입력 × 캐시 단가 + 출력 × 출력 단가 (100만 토큰당) |

- 429 · 5xx · 시간 초과로 다시 시도한 요청도 각각 한 행이다. 모델 목록 확인(`GET /models`)은 남기지 않는다. `TRANSLATE_DEMO=true` 는 요청을 보내지 않으므로 기록도 없다.
- **단가**: 내부 LLM 서버라 정해진 가격이 없어 `.env` 의 `LLM_PRICE_INPUT_PER_M` · `LLM_PRICE_CACHED_INPUT_PER_M` · `LLM_PRICE_OUTPUT_PER_M` (USD, 100만 토큰당) 로 받는다.
  입력 · 출력 단가가 비어 있거나 입력 · 출력 토큰 수를 모르면 비용은 NULL. 캐시 토큰 수를 주지 않는 서버(vLLM 등)는 캐시 0 으로, 캐시 단가가 비어 있으면 일반 입력 단가로 계산한다.
  실제 청구액이 아니라 토큰으로 계산한 추정치다.
- 기록은 요청마다 DB 에 짧게 연결해서 하고, 실패해도 콘솔에만 찍고 번역은 계속한다.

최근 사용량 보기 (Neon SQL Editor):
```sql
SELECT l.created_at, u.username, d.file_name, l.request_type, l.status, l.model,
       l.input_tokens, l.cached_input_tokens, l.output_tokens, l.estimated_cost_usd
FROM api_logs l
LEFT JOIN users u ON u.user_id = l.user_id
LEFT JOIN documents d ON d.document_id = l.document_id
ORDER BY l.log_id DESC
LIMIT 50;

-- 최근 7일 사용자별 합계
SELECT u.username, count(*) AS requests, sum(l.input_tokens) AS input_tokens,
       sum(l.output_tokens) AS output_tokens, sum(l.estimated_cost_usd) AS cost_usd
FROM api_logs l LEFT JOIN users u ON u.user_id = l.user_id
WHERE l.created_at > now() - interval '7 days'
GROUP BY u.username ORDER BY requests DESC;
```

## 현재 상태
- 로그인: 앱에서 가입 · 로그인 · 로그아웃. 사용자마다 자기 업로드 · 이력 · 결과만 보인다.
  로그인 전에 올린 자료는 모두 `admin` 계정 것이다 (개발자는 `Server.tools.CreateUser` 로도 사용자를 만들 수 있음)
- 지원 형식: PDF, PPTX, PPT, 사진(PNG, JPG). PPT·PPTX 는 LibreOffice 로 PDF 로 바꿔서 처리하고,
  사진은 한 페이지 PDF 로 바꿔 페이지 전체를 OCR 한다 (`extractor/README.md` 참고).
  자바 추출기(`EXTRACTOR_ENGINE=java`)는 PDF, PPTX 와 사진(Windows OCR)만
- 번역 · 요약 · 개념 · 시험 문제 · 용어: LLM 서버를 `.env` 에 설정하면 동작 (위 "번역 · 요약" 참고).
  실제 LLM(gemma-4-26b)과 팀 DB 로 업로드부터 저장까지 확인함 (3페이지 약 1분, 47페이지 약 10분)
- 공용 용어 사전(`terms`)은 분석할 때마다 LLM 이 찾은 전공용어로 채워짐 (확인 전 상태). 자동 인식은 LLM 판단이라 가끔 일반 단어가 섞이니 용어 사전 화면에서 확인 필요
- 새 UI(`ui/platform`, 실행: `ui.platform.MainFrame`): 업로드(여러 파일 순서대로) · 결과(페이지별 원문 ↔ 번역) ·
  이력(목록 · 검색 · 보기 · 삭제) · 용어 사전(검색 · 추가 · 수정 · 삭제 · 자동 추가 용어 승인, 바꾸는 것은 관리자만)이 서버와 연결됨.
  로그인 화면도 서버와 연결됨 (가입 · 로그인 · 로그아웃, 토큰 만료 시 로그인 화면으로).
  평가 화면은 아직 데모. 기존 화면 `ui.Main` 은 로그인이 없어 서버 기능이 막힘
- 업로드 실패: 목록에 이유와 할 일을 보여 주고, **Retry Failed** 로 다시 시도할 수 있는 실패만 다시 올린다
  (성공한 파일은 다시 분석하지 않음). 손상 · 암호 · 형식 · 크기 문제는 파일을 바꿔야 하므로 건너뛴다 (`FailureAdvice`).
  서버가 꺼져 있었으면 서버를 켠 뒤 Retry Failed 로 이어서 분석
- 동시 분석: 서버는 요청을 스레드 4개로 나눠 받아 업로드 4개까지 동시에 분석하고, 넘는 요청은 기다렸다 처리한다
  (`ConcurrentUploadTest`). 동시에 저장할 때 용어 사전에 같은 순서(가나다순)로 넣어 DB 교착 상태를 막는다.
  분석 4개가 모두 돌고 있으면 이력·용어 조회도 기다려야 하는 한계가 있다 (시연처럼 한 사람이 쓰면 문제없음)

## 테스트
```bash
cd FermServer && ./mvnw test           # 서버 (DB/uv 없으면 해당 테스트는 건너뜀)
cd LearningSupportUI && ./mvnw test    # 클라이언트
cd extractor && uv run pytest          # 추출
```
