import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** The receipt and the recipient credit commit in the same SQLite transaction. */
final class ZenginRecipientStore {
    private final String url;

    ZenginRecipientStore(Path file) throws SQLException {
        url = "jdbc:sqlite:" + file.toAbsolutePath().toUri() + "?mode=rw";
        try (Connection connection = DriverManager.getConnection(url);
             var statement = connection.createStatement()) {
            statement.executeQuery("""
                SELECT i.account_id, i.branch_no, i.account_no, b.account_balance
                FROM Account_info i JOIN Account_balance b USING (account_id) LIMIT 0
                """).close();
            statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS Zengin_receipts (
                    transfer_id TEXT PRIMARY KEY, source TEXT NOT NULL,
                    destination TEXT NOT NULL, amount INTEGER NOT NULL
                )
                """);
        }
    }

    int credit(String id, String source, String branch, String account, long amount) throws SQLException {
        String coordinates = branch + account;
        try (Connection connection = DriverManager.getConnection(url)) {
            connection.setAutoCommit(false);
            try {
                int inserted;
                try (var receipt = connection.prepareStatement("""
                    INSERT INTO Zengin_receipts VALUES (?, ?, ?, ?) ON CONFLICT(transfer_id) DO NOTHING
                    """)) {
                    receipt.setString(1, id);
                    receipt.setString(2, source);
                    receipt.setString(3, coordinates);
                    receipt.setLong(4, amount);
                    inserted = receipt.executeUpdate();
                }
                if (inserted == 0) {
                    try (var previous = connection.prepareStatement("""
                        SELECT 1 FROM Zengin_receipts
                        WHERE transfer_id = ? AND source = ? AND destination = ? AND amount = ?
                        """)) {
                        previous.setString(1, id);
                        previous.setString(2, source);
                        previous.setString(3, coordinates);
                        previous.setLong(4, amount);
                        try (var result = previous.executeQuery()) {
                            if (!result.next()) throw new SQLException("Transfer ID already used with different data");
                        }
                    }
                    connection.commit();
                    return 200;
                }

                String accountId;
                try (var destination = connection.prepareStatement("""
                    SELECT b.account_id, b.account_balance FROM Account_info i JOIN Account_balance b USING (account_id)
                    WHERE i.branch_no = ? AND i.account_no = ?
                    """)) {
                    destination.setString(1, branch);
                    destination.setString(2, account);
                    try (var result = destination.executeQuery()) {
                        if (!result.next()) {
                            connection.rollback();
                            return 404;
                        }
                        accountId = result.getString(1);
                        long balance = result.getLong(2);
                        if (result.next()) throw new SQLException("More than one account matches the recipient");
                        if (balance < 0 || balance > Long.MAX_VALUE - amount) {
                            connection.rollback();
                            return 409;
                        }
                    }
                }
                try (var update = connection.prepareStatement("""
                    UPDATE Account_balance SET account_balance = account_balance + ? WHERE account_id = ?
                    """)) {
                    update.setLong(1, amount);
                    update.setString(2, accountId);
                    if (update.executeUpdate() != 1) throw new SQLException("Recipient balance update failed");
                }
                connection.commit();
                return 200;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        }
    }
}
