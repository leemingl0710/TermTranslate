package Server.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;

public final class MemoDao {
    private static final String OWNED_DOCUMENT = """
            SELECT d.document_id FROM analysis_results r
            JOIN documents d ON d.document_id = r.document_id
            WHERE r.result_id = ? AND d.user_id = ?
            """;

    private MemoDao() {
    }

    public record Memo(String content, String createdAt, String updatedAt) {
    }

    public record Lookup(Memo memo) {
    }

    public static Optional<Lookup> find(Connection conn, int resultId, int userId) throws SQLException {
        String sql = """
                SELECT m.content, m.created_at, m.updated_at
                FROM (%s) owned
                LEFT JOIN document_memos m USING (document_id)
                """.formatted(OWNED_DOCUMENT);
        try (var stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, resultId);
            stmt.setInt(2, userId);
            try (var rows = stmt.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Lookup(rows.getString("content") == null ? null : read(rows)));
            }
        }
    }

    public static Optional<Memo> save(Connection conn, int resultId, int userId, String content)
            throws SQLException {
        String sql = """
                INSERT INTO document_memos (document_id, content)
                SELECT document_id, ? FROM (%s) owned
                ON CONFLICT (document_id) DO UPDATE
                SET content = EXCLUDED.content, updated_at = CURRENT_TIMESTAMP
                RETURNING content, created_at, updated_at
                """.formatted(OWNED_DOCUMENT);
        try (var stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, content);
            stmt.setInt(2, resultId);
            stmt.setInt(3, userId);
            try (var rows = stmt.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        }
    }

    public static boolean delete(Connection conn, int resultId, int userId) throws SQLException {
        String sql = """
                WITH owned AS (%s),
                deleted AS (
                    DELETE FROM document_memos m USING owned
                    WHERE m.document_id = owned.document_id
                )
                SELECT document_id FROM owned
                """.formatted(OWNED_DOCUMENT);
        try (var stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, resultId);
            stmt.setInt(2, userId);
            try (var rows = stmt.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static Memo read(ResultSet row) throws SQLException {
        return new Memo(row.getString("content"),
                row.getObject("created_at", OffsetDateTime.class).toString(),
                row.getObject("updated_at", OffsetDateTime.class).toString());
    }
}
