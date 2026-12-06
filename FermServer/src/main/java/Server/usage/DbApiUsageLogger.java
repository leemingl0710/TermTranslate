package Server.usage;

import Server.db.ApiLogDao;
import Server.service.DefaultAnalysisService.ConnectionFactory;
import com.termtranslator.llm.LlmClient.Usage;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * api_logs 테이블에 남긴다. 기록마다 짧게 연결을 열고 닫는다
 * (LLM 응답을 기다리는 몇 분 동안 DB 연결을 잡고 있지 않도록). 자동 커밋.
 */
public final class DbApiUsageLogger implements ApiUsageLogger {

    private final ConnectionFactory db;

    public DbApiUsageLogger(ConnectionFactory db) {
        this.db = db;
    }

    @Override
    public long start(Integer userId, String requestType, String requestedModel) throws SQLException {
        try (Connection conn = db.open()) {
            return ApiLogDao.start(conn, userId, requestType, requestedModel);
        }
    }

    @Override
    public void finish(long logId, String status, String model, Usage usage, BigDecimal costUsd) throws SQLException {
        try (Connection conn = db.open()) {
            ApiLogDao.finish(conn, logId, status, model, usage, costUsd);
        }
    }

    @Override
    public void attachDocument(List<Long> logIds, int documentId) throws SQLException {
        try (Connection conn = db.open()) {
            ApiLogDao.attachDocument(conn, logIds, documentId);
        }
    }
}
