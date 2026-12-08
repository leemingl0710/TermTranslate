package Server.live;

/** 실시간 강의 요청을 처리하지 못한 이유. status 는 HTTP 응답 코드, 메시지는 사용자에게 보여 줄 문장. */
public final class LiveException extends Exception {

    private final int status;
    private final String errorType;

    public LiveException(int status, String errorType, String message) {
        super(message);
        this.status = status;
        this.errorType = errorType;
    }

    public int getStatus() {
        return status;
    }

    public String getErrorType() {
        return errorType;
    }
}
