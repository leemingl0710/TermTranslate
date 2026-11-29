import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

public class Client {

    public static void main(String[] args) {
        ClientInput input = new ClientInput();
        System.out.println("===== 전공용어 학습 시스템 =====");

        try {
            while (true) {
                System.out.print("아이디 입력: ");
                String username = input.readLine();
                System.out.print("비밀번호 입력: ");
                String password = input.readPassword();

                String response;
                try {
                    response = sendRequest("LOGIN", username, password);
                } catch (RequestException e) {
                    System.out.println(e.getMessage());
                    continue;
                }
                if ("LOGIN_FAILED".equals(response)) {
                    System.out.println("아이디 또는 비밀번호가 틀렸습니다.");
                    continue;
                }
                if (!response.startsWith("LOGIN_SUCCESS:")) {
                    System.out.println("로그인 실패 또는 서버 오류: " + response);
                    continue;
                }

                String[] loginParts = response.substring("LOGIN_SUCCESS:".length()).split(":", 2);
                if (loginParts.length != 2 || loginParts[0].isBlank() || loginParts[1].isBlank()) {
                    System.out.println("로그인 응답 형식 오류");
                    continue;
                }

                System.out.println("로그인 성공!");
                System.out.println("사용자 번호: " + loginParts[0]);
                try {
                    runMenu(input, loginParts[1]);
                    return;
                } catch (SessionExpired e) {
                    System.out.println("인증이 만료되었거나 유효하지 않습니다. 다시 로그인해 주세요.");
                }
            }
        } catch (EOFException e) {
            System.out.println();
            System.out.println("입력이 종료되어 프로그램을 종료합니다.");
        } catch (IOException e) {
            System.out.println("입력을 읽을 수 없습니다: " + e.getMessage());
        }
    }

    private static void runMenu(ClientInput input, String token)
            throws IOException, SessionExpired {
        while (true) {

            System.out.println();
            System.out.println("===== 메인 메뉴 =====");
            System.out.println("1. 전공용어 검색");
            System.out.println("2. 문서 정보 등록");
            System.out.println("3. 내 문서 목록 조회");
            System.out.println("4. 내 AI 분석 결과 조회");
            System.out.println("5. 내 AI 분석 결과 삭제");
            System.out.println("6. 문서 AI 분석");
            System.out.println("7. 전공용어 목록 조회");
            System.out.println("8. 전공용어 관리 (관리자)");
            System.out.println("0. 종료");
            System.out.print("메뉴 선택: ");

            String choice = input.readLine().trim();

            if ("0".equals(choice)) {

                String response;
                try {
                    response = sendRequest("LOGOUT", token);
                } catch (RequestException e) {
                    System.out.println(e.getMessage());
                    return;
                }

                if ("LOGOUT_SUCCESS".equals(response)) {
                    System.out.println("로그아웃 성공!");
                } else if ("UNAUTHORIZED".equals(response)) {
                    System.out.println("이미 인증이 만료되었거나 유효하지 않습니다.");
                } else {
                    System.out.println("서버 로그아웃 요청 실패");
                }

                System.out.println("프로그램을 종료합니다.");
                return;
            }

            try {
                // 전공용어 검색
                if ("1".equals(choice)) {

                    System.out.print("검색할 전공용어: ");
                    String keyword = input.readLine().trim();

                    if (keyword.isEmpty()) {
                        System.out.println("검색어를 입력해 주세요.");
                        continue;
                    }

                    String response = sendAuthenticatedRequest(
                        "SEARCH", token, keyword
                    );

                    if (response.startsWith("SEARCH_RESULT:")) {

                        String result = response.substring(
                            "SEARCH_RESULT:".length()
                        );

                        System.out.println("===== 검색 결과 =====");
                        System.out.println(
                            result.replace(" | ", "\n")
                        );

                    } else {
                        System.out.println(
                            "검색 실패 또는 서버 오류: " + response
                        );
                    }

                // 문서 정보 등록
                } else if ("2".equals(choice)) {

                    System.out.print("UTF-8 .txt 파일 경로 입력: ");
                    String filePath = input.readLine().trim();

                    String fileName;
                    byte[] content;
                    String documentText;
                    try {
                        Path path = Path.of(filePath);
                        fileName = path.getFileName() == null
                            ? "" : path.getFileName().toString();
                        if (!TextDocument.isValidFileName(fileName)
                                || !Files.isRegularFile(path)) {
                            System.out.println("읽을 수 있는 .txt 파일을 선택해 주세요.");
                            continue;
                        }
                        try (InputStream file = Files.newInputStream(path)) {
                            content = file.readNBytes(TextDocument.MAX_BYTES + 1);
                        }
                        if (content.length == 0 || content.length > TextDocument.MAX_BYTES) {
                            System.out.println("파일은 비어 있지 않아야 하며 최대 1 MiB입니다.");
                            continue;
                        }
                        documentText = TextDocument.decodeUtf8(content);
                    } catch (IOException | InvalidPathException e) {
                        System.out.println("파일을 읽을 수 없습니다. 경로와 UTF-8 인코딩을 확인해 주세요.");
                        continue;
                    }

                    String response = sendAuthenticatedRequest(
                        "ADD_TEXT_DOCUMENT", token, fileName,
                        Base64.getEncoder().encodeToString(content)
                    );

                    if (response.startsWith("DOCUMENT_ADDED:")) {

                        String documentId = response.substring(
                            "DOCUMENT_ADDED:".length()
                        );

                        System.out.println("문서 본문 저장 성공!");
                        System.out.println("문서 번호: " + documentId);
                        showAnalysisAvailability(documentText);


                    } else {

                        System.out.println(
                            "문서 등록 실패 또는 서버 오류: " + response
                        );
                    }

                // 내 문서 목록 조회
                } else if ("3".equals(choice)) {

                    String response = sendAuthenticatedRequest(
                        "GET_DOCUMENTS", token
                    );

                    if (response.startsWith("DOCUMENT_LIST:")) {

                        String result = response.substring(
                            "DOCUMENT_LIST:".length()
                        );

                        System.out.println("===== 내 문서 목록 =====");
                        System.out.println(
                            result.replace(" | ", "\n")
                        );


                    } else {

                        System.out.println(
                            "문서 조회 실패 또는 서버 오류: " + response
                        );
                    }

                // 내 AI 분석 결과 조회
                } else if ("4".equals(choice)) {

                    String response = sendAuthenticatedRequest(
                        "GET_ANALYSIS_RESULTS", token
                    );

                    if (response.startsWith("ANALYSIS_RESULT:")) {

                        String encodedResult = response.substring(
                            "ANALYSIS_RESULT:".length()
                        );

                        try {

                            byte[] decodedBytes =
                                    Base64.getDecoder().decode(
                                        encodedResult
                                    );

                            String result = new String(
                                decodedBytes,
                                StandardCharsets.UTF_8
                            );

                            System.out.println(
                                "===== 내 AI 분석 결과 ====="
                            );

                            System.out.println(result);

                        } catch (IllegalArgumentException e) {

                            System.out.println(
                                "분석 결과 데이터 형식 오류"
                            );
                        }


                    } else {

                        System.out.println(
                            "분석 결과 조회 실패 또는 서버 오류: " +
                            response
                        );
                    }

                // 내 AI 분석 결과 삭제
                } else if ("5".equals(choice)) {

                    System.out.print("삭제할 분석 번호 입력: ");
                    String resultIdText = input.readLine().trim();

                    int resultId;

                    try {

                        resultId = Integer.parseInt(resultIdText);

                        if (resultId <= 0) {
                            System.out.println(
                                "올바른 분석 번호를 입력해 주세요."
                            );
                            continue;
                        }

                    } catch (NumberFormatException e) {

                        System.out.println(
                            "분석 번호는 양의 정수로 입력해 주세요."
                        );
                        continue;
                    }

                    // 삭제 여부 재확인
                    System.out.print(
                        "분석 번호 " + resultId +
                        "번을 정말 삭제하시겠습니까? (Y/N): "
                    );

                    String confirm = input.readLine().trim();

                    if (!"Y".equalsIgnoreCase(confirm)) {

                        System.out.println("삭제를 취소했습니다.");
                        continue;
                    }

                    // 서버에 삭제 요청
                    String response = sendAuthenticatedRequest(
                        "DELETE_ANALYSIS_RESULT",
                        token,
                        String.valueOf(resultId)
                    );

                    if ("DELETE_SUCCESS".equals(response)) {

                        System.out.println(
                            "AI 분석 결과 삭제 성공!"
                        );

                    } else if ("DELETE_FAILED".equals(response)) {

                        System.out.println(
                            "삭제할 기록이 없거나 삭제 권한이 없습니다."
                        );

                    } else if ("INVALID_RESULT_ID".equals(response)) {

                        System.out.println(
                            "올바르지 않은 분석 번호입니다."
                        );


                    } else {

                        System.out.println(
                            "삭제 실패 또는 서버 오류: " + response
                        );
                    }

                } else if ("6".equals(choice)) {
                    requestDocumentAnalysis(input, token);
                } else if ("7".equals(choice)) {
                    String response = sendAuthenticatedRequest("GET_TERMS", token);
                    if (response.startsWith("TERM_LIST:")) {
                        try {
                            byte[] content = Base64.getDecoder().decode(response.substring("TERM_LIST:".length()));
                            System.out.println(new String(content, StandardCharsets.UTF_8));
                        } catch (IllegalArgumentException e) {
                            System.out.println("전공용어 목록 데이터 형식 오류");
                        }
                    } else {
                        System.out.println("전공용어 목록 조회 실패 (" + response + ")");
                    }
                } else if ("8".equals(choice)) {
                    manageTerms(input, token);
                } else {
                    System.out.println("올바른 메뉴를 선택해 주세요.");
                }
            } catch (RequestException e) {
                System.out.println(e.getMessage());
            }
        }
    }

    private static void manageTerms(ClientInput input, String token) throws IOException, SessionExpired {
        String role = sendAuthenticatedRequest("GET_TERM_ROLE", token);
        if (!"TERM_ROLE:ADMIN".equals(role)) {
            System.out.println("TERM_ROLE:USER".equals(role)
                ? "관리자만 전공용어를 관리할 수 있습니다."
                : "관리자 권한 확인 실패 (" + role + ")");
            return;
        }

        System.out.println("1. 등록  2. 수정  3. 삭제  0. 돌아가기");
        System.out.print("메뉴 선택: ");
        String command = switch (input.readLine().trim()) {
            case "1" -> "ADD_TERM";
            case "2" -> "UPDATE_TERM";
            case "3" -> "DELETE_TERM";
            default -> null;
        };
        if (command == null) {
            return;
        }

        String termId = null;
        if (!"ADD_TERM".equals(command)) {
            System.out.print("용어 번호: ");
            termId = input.readLine().trim();
            try {
                if (Integer.parseInt(termId) <= 0) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                System.out.println("용어 번호는 양의 정수로 입력해 주세요.");
                return;
            }
        }

        String response;
        if ("DELETE_TERM".equals(command)) {
            System.out.print("용어 " + termId + "번을 삭제할까요? (y/N): ");
            if (!"y".equalsIgnoreCase(input.readLine().trim())) {
                return;
            }
            response = sendAuthenticatedRequest(command, token, termId);
        } else {
            System.out.print("한국어 용어: ");
            String korean = input.readLine().strip();
            System.out.print("영어 용어: ");
            String english = input.readLine().strip();
            System.out.print("설명: ");
            String explanation = input.readLine();
            response = "ADD_TERM".equals(command)
                ? sendAuthenticatedRequest(command, token, korean, english, explanation)
                : sendAuthenticatedRequest(command, token, termId, korean, english, explanation);
        }
        if (response.startsWith("TERM_ADDED:")) {
            System.out.println("용어를 등록했습니다. 용어 번호 " + response.substring("TERM_ADDED:".length()));
            return;
        }
        System.out.println(switch (response) {
            case "TERM_UPDATED" -> "용어를 수정했습니다.";
            case "TERM_DELETED" -> "용어를 삭제했습니다.";
            case "TERM_NOT_FOUND" -> "해당 용어를 찾을 수 없습니다.";
            case "INVALID_TERM_ID" -> "용어 번호를 확인해 주세요.";
            case "INVALID_TERM_DATA" -> "한국어 용어는 필수입니다. 용어와 설명의 길이를 확인해 주세요.";
            case "FORBIDDEN" -> "관리자만 전공용어를 관리할 수 있습니다.";
            default -> "전공용어 관리 요청 실패 (" + response + ")";
        });
    }

    private static void showAnalysisAvailability(String content) {
        if (content.isBlank()) {
            System.out.println("본문이 공백으로만 되어 있어 AI 분석을 할 수 없습니다.");
            return;
        }
        int characters = content.codePointCount(0, content.length());
        if (characters > TextDocument.MAX_ANALYSIS_CHARACTERS) {
            System.out.printf("본문 %,d자가 AI 분석 한도 %,d자를 초과합니다.%n",
                characters, TextDocument.MAX_ANALYSIS_CHARACTERS);
            return;
        }
        System.out.println("메뉴 6에서 이 문서의 AI 분석을 요청할 수 있습니다.");
    }

    private static void requestDocumentAnalysis(ClientInput input, String token) throws IOException, SessionExpired {
        System.out.print("분석할 문서 번호 입력: ");
        int documentId;
        try {
            documentId = Integer.parseInt(input.readLine().trim());
            if (documentId <= 0) {
                System.out.println("문서 번호는 양의 정수로 입력해 주세요.");
                return;
            }
        } catch (NumberFormatException e) {
            System.out.println("문서 번호는 양의 정수로 입력해 주세요.");
            return;
        }
        System.out.print("문서 본문이 OpenAI로 전송됩니다. 분석을 시작할까요? (y/N): ");
        if (!"y".equalsIgnoreCase(input.readLine().trim())) {
            return;
        }
        String response = sendAuthenticatedRequest("ANALYZE_DOCUMENT", token, Integer.toString(documentId));
        if (response.startsWith("ANALYSIS_SAVED:")) {
            String resultId = response.substring("ANALYSIS_SAVED:".length());
            System.out.println("분석을 저장했습니다. 분석 번호 " + resultId + "를 메뉴 4에서 확인하세요.");
            return;
        }
        if (response.startsWith("ANALYSIS_EXISTS:")) {
            String resultId = response.substring("ANALYSIS_EXISTS:".length());
            System.out.println("이미 분석한 문서입니다. 분석 번호 " + resultId + "를 메뉴 4에서 확인하세요.");
            return;
        }
        if (response.startsWith("ANALYSIS_FAILED:")) {
            String status = response.substring("ANALYSIS_FAILED:".length());
            String detail = switch (status) {
                case "HTTP_401", "HTTP_403" -> "서버의 OpenAI API 인증 또는 접근 권한을 확인해 주세요.";
                case "HTTP_429" -> "OpenAI API 요청 한도 또는 할당량을 확인해 주세요.";
                case "HTTP_400", "HTTP_404" -> "서버의 AI 모델 설정과 API 요청을 확인해 주세요.";
                case "API_TIMEOUT" -> "OpenAI API 응답 대기 시간이 초과되었습니다.";
                case "TRANSPORT_ERROR" -> "서버와 OpenAI API 사이에 통신 오류가 발생했습니다.";
                case "INCOMPLETE_RESPONSE" -> "OpenAI가 분석 결과 생성을 끝내지 못했습니다.";
                case "INVALID_RESPONSE" -> "서버가 OpenAI 분석 결과를 읽지 못했습니다.";
                default -> "서버 콘솔에서 AI 분석 실패 기록을 확인해 주세요.";
            };
            System.out.println("분석 실패 (" + status + "). " + detail);
            return;
        }
        String message = switch (response) {
            case "INVALID_DOCUMENT_ID" -> "문서 번호를 확인해 주세요.";
            case "DOCUMENT_NOT_AVAILABLE" -> "내 문서 목록에서 문서 번호를 확인해 주세요.";
            case "DOCUMENT_NO_CONTENT" -> "본문이 없습니다. 내용이 있는 텍스트 파일을 등록해 주세요.";
            case "DOCUMENT_TOO_LONG" -> String.format(
                "분석할 본문은 최대 %,d자입니다.", TextDocument.MAX_ANALYSIS_CHARACTERS
            );
            case "ANALYSIS_NOT_CONFIGURED" -> "서버에 AI_API_KEY를 설정해 주세요.";
            case "ANALYSIS_BUSY", "SERVER_BUSY" -> "서버가 처리 중입니다. 잠시 후 다시 시도해 주세요.";
            case "ANALYSIS_IN_PROGRESS" -> "이 문서의 분석이 이미 진행 중입니다.";
            case "SERVER_ERROR" -> "분석 중 DB 오류가 발생했습니다. 서버 콘솔의 SQLState를 확인해 주세요.";
            default -> "분석을 완료하지 못했습니다. 서버 상태를 확인해 주세요.";
        };
        System.out.println(message);
        System.out.println("서버 응답 코드: " + response);
    }

    private static String sendAuthenticatedRequest(String requestType, String... data)
            throws RequestException, SessionExpired {
        String response = sendRequest(requestType, data);
        if ("UNAUTHORIZED".equals(response)) {
            throw new SessionExpired();
        }
        return response;
    }

    private static String sendRequest(String requestType, String... data) throws RequestException {
        boolean connected = false;
        boolean sending = false;
        String response;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("localhost", 5000), 5_000);
            connected = true;
            socket.setSoTimeout(60_000);
            BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)
            );
            BufferedWriter out = new BufferedWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)
            );

            sending = true;
            out.write(requestType);
            out.write('\n');
            for (String value : data) {
                out.write(value);
                out.write('\n');
            }
            out.flush();
            response = in.readLine();
        } catch (SocketTimeoutException e) {
            String message = connected ? "서버 응답 대기 시간이 초과되었습니다."
                : "서버 연결 시간이 초과되었습니다.";
            throw requestFailure(requestType, message, sending, e);
        } catch (IOException e) {
            String message = connected ? "서버와 통신하는 중 오류가 발생했습니다."
                : "서버에 연결할 수 없습니다.";
            throw requestFailure(requestType, message, sending, e);
        }
        if (response == null) {
            throw requestFailure(requestType, "서버가 응답 없이 연결을 종료했습니다.", true, null);
        }
        return response;
    }

    private static RequestException requestFailure(
            String requestType, String message, boolean sending, IOException cause) {
        if (sending && "ANALYZE_DOCUMENT".equals(requestType)) {
            message += " 분석이 저장되었는지는 메뉴 4에서 확인해 주세요.";
        }
        return new RequestException(message, cause);
    }

    private static final class ClientInput {
        private final Console console = System.console();
        private final BufferedReader input = console == null ? new BufferedReader(
            new InputStreamReader(System.in, Charset.defaultCharset())
        ) : null;

        String readLine() throws IOException {
            System.out.flush();
            String line = console == null ? input.readLine() : console.readLine();
            if (line == null) {
                throw new EOFException();
            }
            return line;
        }

        String readPassword() throws IOException {
            if (console == null) {
                return readLine();
            }
            System.out.flush();
            char[] password = console.readPassword();
            if (password == null) {
                throw new EOFException();
            }
            try {
                return new String(password);
            } finally {
                Arrays.fill(password, '\0');
            }
        }
    }

    private static final class RequestException extends IOException {
        private static final long serialVersionUID = 1L;

        RequestException(String message, IOException cause) {
            super(message, cause);
        }
    }

    private static final class SessionExpired extends Exception {
        private static final long serialVersionUID = 1L;
    }
}
