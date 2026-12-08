package Server.service;

import Server.extract.ExtractionException;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * HTTP 요청이 부르는 서버 기능. 테스트에서는 가짜 구현으로 바꿔 끼운다.
 * 모든 기능은 로그인한 사용자(userId)의 자료만 다룬다.
 */
public interface AnalysisService {

    /**
     * 업로드된 파일을 분석해 저장한다.
     *
     * @param userId       올린 사용자 (documents.user_id)
     * @param originalName 사용자가 올린 파일 이름 (documents.file_name)
     * @param uploaded     서버가 임시로 받아 둔 파일. 이 메서드가 옮기거나 지운다.
     */
    UploadResult analyze(int userId, String originalName, Path uploaded) throws ExtractionException, SQLException;

    /**
     * language (en, ja, zh, ru) 로 번역·요약한다. null 이면 서버 기본 언어.
     * 언어를 고르지 못하는 구현(테스트용 가짜 등)은 언어를 무시한다.
     */
    default UploadResult analyze(int userId, String originalName, Path uploaded, String language)
            throws ExtractionException, SQLException {
        return analyze(userId, originalName, uploaded);
    }

    /**
     * language 로 번역·요약하고 category (documents.category) 로 저장한다.
     * category 가 null·빈 문자열이면 'Uncategorized'. 카테고리를 저장하지 못하는 구현(테스트용 가짜 등)은 무시한다.
     */
    default UploadResult analyze(int userId, String originalName, Path uploaded, String language, String category)
            throws ExtractionException, SQLException {
        return analyze(userId, originalName, uploaded, language);
    }

    /** 이 사용자의 결과. 없거나 다른 사용자의 결과면 비어 있음. */
    Optional<ResultDetail> getResult(int userId, int resultId) throws SQLException;

    /**
     * 이 사용자의 분석 결과 목록 (최근 것부터).
     *
     * @param fileQuery 파일 이름에 들어간 글자 (대소문자 무시). null·빈 문자열이면 전체
     */
    List<ResultSummary> listResults(int userId, String fileQuery) throws SQLException;

    /**
     * 분석 결과와 그 문서(업로드한 파일 포함)를 지운다. 용어 사전은 그대로 둔다.
     *
     * @return 지웠으면 true, 없는 결과(또는 다른 사용자의 결과)면 false
     */
    boolean deleteResult(int userId, int resultId) throws SQLException;
}
