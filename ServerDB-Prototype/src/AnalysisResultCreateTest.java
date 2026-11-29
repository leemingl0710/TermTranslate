import java.sql.Connection;

public class AnalysisResultCreateTest {

    public static void main(String[] args) {

        String dbPassword = System.getenv("DB_PASSWORD");

        if (dbPassword == null || dbPassword.isBlank()) {
            System.out.println("DB_PASSWORD 환경변수가 없습니다.");
            return;
        }

        try (Connection conn =
                DBConnection.getConnection(dbPassword)) {

            conn.setAutoCommit(true);

            AnalysisResultDAO dao = new AnalysisResultDAO();

            int documentId = 1;
            int ownerId = 1;

            int resultId = dao.addAnalysisResult(
                conn,
                documentId,
                ownerId,
                "DELETE_INTEGRATION_TEST",
                "서버 삭제 기능 테스트용 설명",
                "서버 삭제 기능 테스트용 요약"
            );

            System.out.println("테스트 데이터 생성 성공!");
            System.out.println("분석 번호: " + resultId);
            System.out.println("소유자 번호: " + ownerId);

        } catch (Exception e) {

            System.out.println("테스트 데이터 생성 오류: "
                    + e.getMessage());
        }
    }
}