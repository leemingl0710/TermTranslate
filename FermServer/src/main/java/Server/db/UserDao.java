package Server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.OptionalInt;

/** users 테이블. */
public final class UserDao {

    private UserDao() {
    }

    /** 아이디(대소문자 구분 없음)로 user_id 를 찾는다. */
    public static OptionalInt findIdByUsername(Connection conn, String username) throws SQLException {
        String sql = "SELECT user_id FROM users WHERE lower(username) = lower(?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? OptionalInt.of(rs.getInt(1)) : OptionalInt.empty();
            }
        }
    }

    /** 로그인 확인용: 아이디(대소문자 구분 없음)로 사용자와 저장된 비밀번호 해시, 권한(USER / ADMIN)을 찾는다. */
    public record Account(int userId, String username, String passwordHash, String role) {
    }

    public static Optional<Account> findAccount(Connection conn, String username) throws SQLException {
        String sql = "SELECT user_id, username, password_hash, role FROM users WHERE lower(username) = lower(?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new Account(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                        : Optional.empty();
            }
        }
    }

    /**
     * 사용자의 지금 권한 (users.role, "USER" 또는 "ADMIN"). 없는 사용자면 비어 있음.
     * 관리자 요청마다 불러, 운영자가 DB 에서 권한을 바꾸면 다시 로그인하지 않아도 바로 적용된다.
     */
    public static Optional<String> findRole(Connection conn, int userId) throws SQLException {
        String sql = "SELECT role FROM users WHERE user_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    /**
     * 사용자를 만든다. 비밀번호는 해시해서 저장하고, 권한은 DB 기본값(USER)이 된다.
     * 같은 아이디가 이미 있으면 아무것도 하지 않고 false.
     */
    public static boolean create(Connection conn, String username, String password) throws SQLException {
        String sql = "INSERT INTO users (username, password_hash) VALUES (?, ?) "
                + "ON CONFLICT ((lower(username))) DO NOTHING";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, PasswordHasher.hash(password));
            return ps.executeUpdate() == 1;
        }
    }
}
