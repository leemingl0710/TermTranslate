import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

public class AnalysisResultDeleteTest {

    public static void main(String[] args) {

        String dbPassword = System.getenv("DB_PASSWORD");

        if (dbPassword == null || dbPassword.isBlank()) {
            System.out.println("DB_PASSWORD 환경변수가 없습니다.");
            return;
        }

        try (Connection conn =
                DBConnection.getConnection(dbPassword)) {

            AnalysisResultDAO dao = new AnalysisResultDAO();

            conn.setAutoCommit(false);

            try {
                int documentId = 1;
                int ownerId = 1;
                int otherUserId = 2;

                // 1. 테스트용 분석 결과 생성
                int resultId = dao.addAnalysisResult(
                    conn,
                    documentId,
                    ownerId,
                    "Test translation",
                    "삭제 테스트용 설명",
                    "삭제 테스트용 요약"
                );

                System.out.println("테스트 데이터 생성 성공");
                System.out.println("분석 번호: " + resultId);

                // 2. 타인 기록 삭제 차단 테스트
                boolean otherDelete = dao.deleteAnalysisResult(
                    conn, resultId, otherUserId
                );

                if (otherDelete) {
                    throw new IllegalStateException(
                        "실패: 타인의 기록이 삭제되었습니다."
                    );
                }

                System.out.println("타인 기록 삭제 차단 성공!");

                // 3. 본인 기록 삭제 테스트
                boolean ownerDelete = dao.deleteAnalysisResult(
                    conn, resultId, ownerId
                );

                if (!ownerDelete) {
                    throw new IllegalStateException(
                        "실패: 본인 기록 삭제 실패"
                    );
                }

                System.out.println("본인 기록 삭제 성공!");

                // 4. 삭제된 기록 존재 여부 확인
                String sql =
                    "SELECT result_id FROM analysis_results " +
                    "WHERE result_id = ?";

                try (PreparedStatement pstmt =
                        conn.prepareStatement(sql)) {

                    pstmt.setInt(1, resultId);

                    try (ResultSet rs = pstmt.executeQuery()) {

                        if (rs.next()) {
                            throw new IllegalStateException(
                                "실패: 삭제된 기록이 남아 있습니다."
                            );
                        }
                    }
                }

                System.out.println("삭제된 기록 미존재 확인 성공!");

                // 5. 존재하지 않는 기록 삭제 테스트
                boolean missingDelete = dao.deleteAnalysisResult(
                    conn, resultId, ownerId
                );

                if (missingDelete) {
                    throw new IllegalStateException(
                        "실패: 존재하지 않는 기록 삭제 처리 오류"
                    );
                }

                System.out.println("존재하지 않는 기록 삭제 차단 성공!");

                System.out.println("\n모든 삭제 테스트 성공!");

            } finally {
                conn.rollback();
                System.out.println("테스트 데이터 롤백 완료");
            }

        } catch (Exception e) {
            System.out.println("테스트 오류: " + e.getMessage());
        }
    }
}