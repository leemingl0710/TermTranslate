package Server.service;

import Server.db.MemoDao;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

public final class MemoService {
    @FunctionalInterface
    public interface ConnectionSupplier {
        Connection open() throws SQLException;
    }

    private final ConnectionSupplier db;

    public MemoService(ConnectionSupplier db) {
        this.db = db;
    }

    public Optional<MemoDao.Lookup> find(int userId, int resultId) throws SQLException {
        try (Connection conn = db.open()) {
            return MemoDao.find(conn, resultId, userId);
        }
    }

    public Optional<MemoDao.Memo> save(int userId, int resultId, String content) throws SQLException {
        if (content == null || content.isBlank() || content.indexOf(0) >= 0
                || content.codePointCount(0, content.length()) > 10_000) {
            throw new IllegalArgumentException("메모는 공백이 아닌 내용을 포함해야 하며 최대 10,000자입니다.");
        }
        try (Connection conn = db.open()) {
            return MemoDao.save(conn, resultId, userId, content);
        }
    }

    public boolean delete(int userId, int resultId) throws SQLException {
        try (Connection conn = db.open()) {
            return MemoDao.delete(conn, resultId, userId);
        }
    }
}
