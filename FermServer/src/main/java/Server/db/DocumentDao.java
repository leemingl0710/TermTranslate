package Server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** documents 테이블 */
public final class DocumentDao {

    private DocumentDao() {
    }

    // 기존 코드와의 호환성 유지
    public static int insert(Connection conn, int userId,
                             String fileName, String filePath)
            throws SQLException {

        return insert(conn, userId, fileName,
                      filePath, "Uncategorized");
    }

    // 카테고리를 포함하여 문서 저장
    public static int insert(Connection conn, int userId,
                             String fileName, String filePath,
                             String category) throws SQLException {

        String sql = "INSERT INTO documents "
                + "(user_id, file_name, file_path, category) "
                + "VALUES (?, ?, ?, ?) RETURNING document_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setString(2, fileName);
            ps.setString(3, filePath);
            ps.setString(4, category == null || category.isBlank()
                    ? "Uncategorized" : category.strip());

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    // 문서 삭제
    public static boolean delete(Connection conn, int documentId)
            throws SQLException {

        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM documents WHERE document_id = ?")) {

            ps.setInt(1, documentId);
            return ps.executeUpdate() == 1;
        }
    }
}