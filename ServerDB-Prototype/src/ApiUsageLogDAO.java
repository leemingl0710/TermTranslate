import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

final class ApiUsageLogDAO {
    private static final BigDecimal INPUT_PRICE = new BigDecimal("0.40");
    private static final BigDecimal CACHED_PRICE = new BigDecimal("0.10");
    private static final BigDecimal OUTPUT_PRICE = new BigDecimal("1.60");

    long start(Connection conn, int userId, int documentId, String model) throws SQLException {
        String sql = "INSERT INTO api_logs (user_id, document_id, request_type, status, model) "
            + "VALUES (?, ?, 'DOCUMENT_ANALYSIS', 'STARTED', ?)";
        try (PreparedStatement statement = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setInt(1, userId);
            statement.setInt(2, documentId);
            statement.setString(3, model);
            if (statement.executeUpdate() == 1) {
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    if (keys.next()) {
                        return keys.getLong(1);
                    }
                }
            }
            throw new SQLException("API log ID was not generated");
        }
    }

    void finish(Connection conn, long logId, DocumentAnalysisService.Attempt attempt)
            throws SQLException {
        String sql = "UPDATE api_logs SET status = ?, model = ?, input_tokens = ?, "
            + "cached_input_tokens = ?, output_tokens = ?, estimated_cost_usd = ? WHERE log_id = ?";
        DocumentAnalysisService.Usage usage = attempt.usage();
        try (PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, attempt.status());
            statement.setString(2, attempt.model());
            statement.setObject(3, usage == null ? null : usage.inputTokens(), java.sql.Types.BIGINT);
            statement.setObject(4, usage == null ? null : usage.cachedInputTokens(), java.sql.Types.BIGINT);
            statement.setObject(5, usage == null ? null : usage.outputTokens(), java.sql.Types.BIGINT);
            statement.setBigDecimal(6, estimateUsd(attempt.model(), usage));
            statement.setLong(7, logId);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("API log could not be updated");
            }
        }
    }

    static BigDecimal estimateUsd(String model, DocumentAnalysisService.Usage usage) {
        if (usage == null || usage.inputTokens() == null || usage.cachedInputTokens() == null
                || usage.outputTokens() == null
                || !("gpt-4.1-mini".equals(model) || "gpt-4.1-mini-2025-04-14".equals(model))) {
            return null;
        }
        long cached = usage.cachedInputTokens();
        return INPUT_PRICE.multiply(BigDecimal.valueOf(usage.inputTokens() - cached))
            .add(CACHED_PRICE.multiply(BigDecimal.valueOf(cached)))
            .add(OUTPUT_PRICE.multiply(BigDecimal.valueOf(usage.outputTokens())))
            .movePointLeft(6);
    }
}
