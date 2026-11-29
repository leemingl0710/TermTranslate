# 전공용어 학습 시스템

Windows PowerShell, Java 21, MySQL 8을 기준으로 실행합니다. 아래 명령은 프로젝트 폴더에서 실행합니다.

`lib`에는 MySQL 8.0과 호환되는 Connector/J 9.6.0을 사용합니다. 이전 작업 폴더에 `mysql-connector-j-9.1.0.jar`가 있다면 클래스 경로에서 제거합니다.

## 1. 데이터베이스 준비

MySQL Workbench에서 `sql/database.sql`을 실행합니다. 기존 DB를 사용한다면 먼저 아래 쿼리로 테이블 구조를 확인합니다.

```sql
USE student_learning_db;
SHOW COLUMNS FROM documents;
SHOW COLUMNS FROM api_logs;
SHOW COLUMNS FROM users LIKE 'role';
```

- `documents.content`가 없으면 `sql/add_document_content.sql`을 한 번 실행합니다.
- `api_logs`에 API 사용량 열이 전부 없다면 `sql/add_api_usage_columns.sql`을 한 번 실행합니다. 일부 열만 빠져 있다면 SQL 파일에서 누락된 열에 해당하는 `ADD COLUMN` 문만 적용합니다.
- 기존 DB에 `users.role`이 없다면 서버 배포 전에 `sql/add_user_role.sql`을 한 번 실행합니다. 기존 계정과 신규 가입 계정의 기본 역할은 `USER`입니다. 신규 설치에는 `sql/database.sql`만 적용하면 됩니다.

관리자 지정은 DB 운영자가 수행합니다. 아래 예의 사용자 번호 `123`을 지정할 계정의 실제 번호로 바꾸고, 조회 결과의 계정을 확인한 뒤 `UPDATE`를 실행합니다.

```sql
USE student_learning_db;
SELECT user_id, username, role FROM users WHERE user_id = 123;
UPDATE users SET role = 'ADMIN' WHERE user_id = 123;
```

권한을 회수하려면 같은 계정의 `role`을 `USER`로 바꿉니다. 서버는 관리 요청마다 DB에서 역할을 확인합니다. 회원가입과 클라이언트에는 역할 변경 기능이 없습니다.

## 2. 빌드와 회원가입

```powershell
New-Item -ItemType Directory -Force bin | Out-Null
javac -encoding UTF-8 -cp 'lib/*' -d bin (Get-ChildItem src/*.java).FullName
java -cp 'bin;lib/*' Main
```

MySQL 비밀번호를 입력한 뒤 `1. 회원가입`으로 시연용 계정을 만듭니다. 기존 계정이 있다면 이 단계에서 `Main` 실행을 생략할 수 있습니다.

비밀번호 입력을 숨기려면 대화형 터미널에서 `Main`과 `Client`를 실행합니다. `src`의 `*Test` 실행 클래스 중 일부는 DB에 테스트 데이터를 쓰므로 격리된 테스트 DB에서만 실행합니다. 특히 `AnalysisResultCreateTest`는 테스트 분석 결과를 커밋합니다.

## 3. 서버와 클라이언트 실행

서버용 PowerShell에서 MySQL 비밀번호와 OpenAI API 키를 입력합니다. 입력값은 화면에 표시되지 않습니다.

```powershell
$env:DB_PASSWORD = (New-Object System.Net.NetworkCredential('', (Read-Host 'MySQL 비밀번호' -AsSecureString))).Password
$env:AI_API_KEY = (New-Object System.Net.NetworkCredential('', (Read-Host 'OpenAI API 키' -AsSecureString))).Password
java -cp 'bin;lib/*' Server
```

`AI_MODEL`의 기본값은 `gpt-4.1-mini`입니다. 서버는 루프백 주소의 5000번 포트에서 실행됩니다. Client와 Server 사이 TCP 연결에는 TLS가 없으므로 로컬 실행을 전제로 합니다. 서버를 종료한 뒤 같은 PowerShell에서 `Remove-Item Env:DB_PASSWORD, Env:AI_API_KEY`로 환경 변수를 지울 수 있습니다.

다른 PowerShell 창에서 클라이언트를 실행합니다.

```powershell
java -cp 'bin;lib/*' Client
```

로그인 후 일반 사용자와 관리자는 메뉴 1에서 용어를 검색하고 메뉴 7에서 전체 목록을 조회할 수 있습니다. 메뉴 8의 등록·수정·삭제는 관리자만 수행할 수 있습니다. 기존 클라이언트를 사용 중이라면 서버와 함께 다시 빌드하세요. 용어 검색 요청에는 로그인 토큰이 필요합니다.

## 4. 시연 확인

1. 가입한 계정으로 로그인합니다.
2. 메뉴 2에서 짧은 UTF-8 `.txt` 파일을 등록하고 메뉴 3에서 문서 번호를 확인합니다.
3. 메뉴 6에서 문서 번호를 입력하고 분석을 승인합니다. 이 단계에서 문서 본문이 OpenAI API로 전송됩니다.
4. 메뉴 4에서 번역, 용어 설명, 요약이 조회되는지 확인합니다.
5. 메뉴 5에서 시연용 분석 결과를 삭제하고, 메뉴 4에서 조회 목록을 확인한 뒤 메뉴 0으로 로그아웃합니다.

분석 실패 시 서버 콘솔의 `AI 분석 실패` 상태 코드 또는 `AI 분석 DB 오류`의 SQLState와 오류 번호를 확인합니다. DB에서 최신 시도를 살펴볼 수도 있습니다.

```sql
SELECT document_id, status, model, created_at
FROM student_learning_db.api_logs
WHERE request_type = 'DOCUMENT_ANALYSIS'
ORDER BY log_id DESC
LIMIT 5;
```

## API 사용량과 예상 비용

서버는 실제 분석 호출을 시도할 때 사용자 ID, 문서 ID, 요청 모델로 `STARTED` 로그를 생성합니다. 응답 모델명이 있으면 그 이름으로 갱신하고, 응답에서 확인할 수 있는 토큰 수와 상태를 같은 행에 기록합니다. `estimated_cost_usd`는 토큰 수와 단가를 모두 확인할 수 있을 때 계산하며, 정보가 빠졌거나 단가를 등록하지 않은 모델은 `NULL`로 기록합니다.

2026-11-30 확인한 [OpenAI 모델 가격표](https://developers.openai.com/api/docs/models/gpt-4.1-mini) 기준으로 `gpt-4.1-mini`와 `gpt-4.1-mini-2025-04-14`의 표준 텍스트 단가는 100만 토큰당 일반 입력 $0.40, 캐시 입력 $0.10, 출력 $1.60입니다. 전체 입력에서 캐시 입력을 뺀 토큰에만 일반 입력 단가를 적용합니다.

예상 비용은 요청별 텍스트 토큰 추정치입니다. 실제 청구액은 공급자의 청구 내역에서 확인합니다. 단가 변경, 서비스 등급, 할인·크레딧, 세금에 따라 차이가 날 수 있습니다. 토큰 정보가 없는 오류나 타임아웃의 `NULL`은 비용을 확인할 수 없다는 뜻입니다.

## 분석 결과 저장 재시도

API 사용 로그의 `SUCCESS`는 AI 응답이 성공했다는 뜻입니다. 서버는 DB에 분석 결과를 저장한 뒤 클라이언트에 `ANALYSIS_SAVED:<결과 ID>`를 반환합니다.

AI 응답 성공 후 DB 오류가 발생하면, 같은 사용자로 같은 문서의 분석을 다시 요청할 수 있습니다. 임시 응답이 남아 있으면 서버는 그 응답으로 DB 저장을 재시도합니다. 사용 로그 갱신에 실패했다면 같은 로그 행을 갱신합니다. 저장된 결과가 이미 있으면 기존 결과 ID를 반환합니다.

임시 응답은 단일 Java 서버의 메모리에 사용자 ID와 문서 ID별로 최대 10분간 보관합니다. 최대 64건을 유지하며, 한도를 넘으면 가장 먼저 보관한 응답을 제거합니다. 저장에 성공하면 임시 응답을 제거합니다. 응답이 만료 또는 제거됐거나 서버가 재시작된 경우, DB에 저장된 결과가 없으면 새 API 호출이 발생할 수 있습니다. 다중 서버 간 임시 응답 공유와 서버 재시작 이후 복구는 지원 범위에서 제외됩니다.
