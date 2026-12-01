package Server.db;

import com.termtranslator.llm.LlmClient.Usage;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;

/** api_logs 테이블 (LLM HTTP 요청 한 번에 한 행, db/migrations/004_api_logs.sql). */
public final class ApiLogDao {

    /** 요청을 보내기 직전의 상태. 끝나면 SUCCESS, TIMEOUT, HTTP_429 같은 값으로 바뀐다. */
    public static final String STARTED = "STARTED";

    /** api_logs.request_type / status / model 칸 길이 */
    static final int TYPE_LENGTH = 100;
    static final int STATUS_LENGTH = 30;
    static final int MODEL_LENGTH = 255;

    private ApiLogDao() {
    }

    /** STARTED 행을 넣고 log_id 를 돌려준다. */
    public static long start(Connection conn, Integer userId, String requestType, String model) throws SQLException {
        String sql = "INSERT INTO api_logs (user_id, request_type, status, model) VALUES (?, ?, ?, ?) RETURNING log_id";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, userId, Types.INTEGER);
            ps.setString(2, cut(requestType, TYPE_LENGTH));
            ps.setString(3, STARTED);
            ps.setString(4, cut(model, MODEL_LENGTH));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** 같은 행에 결과(상태 · 응답 모델 · 토큰 수 · 예상 비용)를 남긴다. 모르는 값은 NULL. */
    public static void finish(Connection conn, long logId, String status, String model, Usage usage,
                              BigDecimal costUsd) throws SQLException {
        String sql = "UPDATE api_logs SET status = ?, model = ?, input_tokens = ?, cached_input_tokens = ?, "
                + "output_tokens = ?, estimated_cost_usd = ? WHERE log_id = ?";
        Usage u = usage == null ? Usage.UNKNOWN : usage;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, cut(status, STATUS_LENGTH));
            ps.setString(2, cut(model, MODEL_LENGTH));
            ps.setObject(3, u.promptTokens(), Types.BIGINT);
            ps.setObject(4, u.cachedPromptTokens(), Types.BIGINT);
            ps.setObject(5, u.completionTokens(), Types.BIGINT);
            ps.setBigDecimal(6, costUsd);
            ps.setLong(7, logId);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("api_logs 행 " + logId + " 을(를) 찾지 못했습니다");
            }
        }
    }

    /** 분석 결과를 저장한 뒤 그 분석의 행들에 document_id 를 채운다. */
    public static void attachDocument(Connection conn, List<Long> logIds, int documentId) throws SQLException {
        if (logIds.isEmpty()) {
            return;
        }
        Array ids = conn.createArrayOf("bigint", logIds.toArray());
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE api_logs SET document_id = ? WHERE log_id = ANY (?)")) {
            ps.setInt(1, documentId);
            ps.setArray(2, ids);
            ps.executeUpdate();
        } finally {
            ids.free();
        }
    }

    static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
