public class ApiConfigTest {

    public static void main(String[] args) {

        try {
            ApiConfig.getApiKey();
            System.out.println("API 키 불러오기 성공!");

        } catch (IllegalStateException e) {
            System.out.println(e.getMessage());
        }
    }
}