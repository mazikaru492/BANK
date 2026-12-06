import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class BankStartupTest {
    public static void main(String[] args) throws Exception {
        var file = Files.createTempFile("zengin-recipient-", ".db");
        var url = "jdbc:sqlite:" + file.toAbsolutePath();
        try {
            try (var connection = DriverManager.getConnection(url); var sql = connection.createStatement()) {
                sql.executeUpdate("CREATE TABLE Account_info (account_id TEXT PRIMARY KEY, branch_no TEXT, account_no TEXT)");
                sql.executeUpdate("CREATE TABLE Account_balance (account_id TEXT PRIMARY KEY, account_balance INTEGER)");
                sql.executeUpdate("INSERT INTO Account_info VALUES ('0020012345','001','0012345')");
                sql.executeUpdate("INSERT INTO Account_balance VALUES ('0020012345',1000)");
            }
            verify(new ZenginRecipientStore(file), url);
        } finally {
            Files.deleteIfExists(file);
        }
        System.out.println("Zengin transfer reply and SQLite checks passed");
    }

    private static void verify(ZenginRecipientStore store, String url) throws Exception {
        byte[] reply = sendRequest(store, "21", "0012345");
        check(reply != null && reply.length == 800, "expected four 200-byte reply records");
        check(ascii(reply, 0, 4).equals("1210"), "the reply header must report transfer code 21");
        check(ascii(reply, 22, 4).equals("0001"), "reply bank");
        check(ascii(reply, 41, 3).equals("001"), "reply branch");
        check(ascii(reply, 60, 7).equals("0012345"), "reply account with leading zeros");
        check(ascii(reply, 219, 10).equals("0000000123"), "reply amount");
        check(ascii(reply, 400, 19).equals("8000001000000000123"), "reply totals");
        check(sendRequest(store, "21", "0012345").length == 800, "retry returns the original acknowledgement");
        check(ascii(sendRequest(store, "21", "0099999"), 0, 5).equals("NG404"), "reject unknown recipient");
        check(sendRequest(store, "04", "0012345") == null, "a balance inquiry must not receive a transfer acknowledgement");
        try (var connection = DriverManager.getConnection(url);
             var statement = connection.createStatement();
             var balance = statement.executeQuery("SELECT account_balance FROM Account_balance")) {
            check(balance.next() && balance.getLong(1) == 1123, "credit SQLite exactly once");
        }
    }

    private static byte[] sendRequest(ZenginRecipientStore store, String operation, String account) throws Exception {
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        byte[] header = Message.createHeaderData(operation, "ﾃｽﾄ", 158, "ﾏﾅﾋﾞ", "001", "", "0000123");
        String id = account.equals("0012345") ? "0123456789abcdef" : "0123456789abcdeX";
        System.arraycopy(id.getBytes(StandardCharsets.US_ASCII), 0, header, 103, 16);
        packet.writeBytes(header);
        packet.writeBytes(Message.createBodyData(123L, "ﾃｽﾄ", 1, "ﾐｽﾞﾎ", "001", "", account, "0000"));
        packet.writeBytes(Message.createTrailerData(1, 123L));
        packet.writeBytes(Message.createEndData());
        InetAddress localhost = InetAddress.getLoopbackAddress();
        ExecutorService receiver = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0, 1, localhost);
             Socket sender = new Socket(localhost, listener.getLocalPort())) {
            Future<Boolean> received = receiver.submit(() -> {
                try (Socket socket = listener.accept()) {
                    BankStartup.receive(socket, "0001", "ﾐｽﾞﾎ", store);
                    return true;
                } catch (IOException e) {
                    return false;
                }
            });
            sender.setSoTimeout(3_000);
            ZenginSystemServer.writeRecord(sender.getOutputStream(), packet.toByteArray());
            byte[] reply = ZenginSystemServer.readRecord(sender.getInputStream());
            check(received.get(3, TimeUnit.SECONDS) == (reply != null), "receiver outcome");
            return reply;
        } finally {
            receiver.shutdownNow();
        }
    }

    private static String ascii(byte[] bytes, int offset, int size) {
        return new String(bytes, offset, size, StandardCharsets.US_ASCII);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
