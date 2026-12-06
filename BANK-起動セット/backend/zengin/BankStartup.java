import com.example.bank.BankServer;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Starts the practice banks and relay inside the API process. */
public final class BankStartup implements BankServer.ExternalTransfer, AutoCloseable {
    private static final Charset SHIFT_JIS = Charset.forName("Shift_JIS");
    private static final int TIMEOUT = 3_500;
    private static final String TRANSFER_CODE = "21";
    private static final String TRANSFER_HEADER = "1" + TRANSFER_CODE + "0";
    private record Bank(String name, String kana, ZenginRecipientStore store) {}
    private final Map<String, Bank> banks = new LinkedHashMap<>();
    private final List<ServerSocket> listeners = new ArrayList<>();
    private final ExecutorService workers = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "practice-zengin");
        thread.setDaemon(true);
        return thread;
    });
    private InetSocketAddress relay;

    public static void main(String[] args) throws IOException {
        BankStartup network = new BankStartup();
        try {
            network.start();
            BankServer.start(network);
            Runtime.getRuntime().addShutdownHook(new Thread(network::close));
        } catch (IOException | RuntimeException e) {
            network.close();
            throw e;
        }
    }

    private void start() throws IOException {
        Path directory = Path.of(System.getenv().getOrDefault("BANK_DATA_DIR", "data")).resolve("zengin");
        if (!Files.isDirectory(directory)) return;
        Path info = directory.resolve("bankinfo.txt");
        String configuredInfo = System.getenv("BANK_ZENGIN_BANK_INFO");
        if (configuredInfo != null && !configuredInfo.isBlank()) info = Path.of(configuredInfo);
        else if (!Files.isRegularFile(info)) info = Path.of("..", "..", "新しいフォルダー", "bankinfo.txt");
        loadBanks(info, directory);
        if (banks.isEmpty()) return;

        Map<String,InetSocketAddress> routes = new LinkedHashMap<>();
        for (var entry : banks.entrySet()) {
            String code = entry.getKey();
            Bank bank = entry.getValue();
            routes.put(code, listen(socket -> receive(socket, code, bank.kana(), bank.store())));
        }
        relay = listen(socket -> ZenginSystemServer.handleOriginServer(socket, routes));
        System.out.println("全銀練習用ネットワークを起動しました（" + String.join("、", banks.keySet()) + "）");
    }

    private void loadBanks(Path info, Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            if (files.noneMatch(file -> file.getFileName().toString().matches("[0-9]{4}\\.db"))) return;
        }
        for (String line : Files.readAllLines(info, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            String[] row = line.replaceFirst("^\uFEFF", "").split(",", -1);
            if (row.length != 5 || !row[0].strip().matches("[0-9]{1,4}")) {
                throw new IOException("bankinfo.txt の金融機関データが不正です。");
            }
            String code = String.format(Locale.ROOT, "%04d", Integer.parseInt(row[0].strip()));
            Path file = directory.resolve(code + ".db");
            if (!Files.isRegularFile(file)) continue;
            String host = row[2].strip();
            if (!(host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost") || host.equals("::1"))) {
                throw new IOException("練習用銀行 " + code + " の接続先は同じPCに設定してください。");
            }
            if (banks.containsKey(code) || row[1].isBlank() || row[4].isBlank()) {
                throw new IOException("練習用銀行 " + code + " の銀行名またはコードが不正です。");
            }
            try {
                banks.put(code, new Bank(row[1].strip(), row[4].strip(), new ZenginRecipientStore(file)));
            } catch (SQLException e) {
                throw new IOException("練習用銀行 " + code + " の SQLite を使用できません。", e);
            }
        }
    }

    @FunctionalInterface
    private interface Receiver { void receive(Socket socket) throws IOException; }

    private InetSocketAddress listen(Receiver receiver) throws IOException {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        ServerSocket listener = new ServerSocket(0, 16, local);
        listeners.add(listener);
        workers.execute(() -> {
            while (!listener.isClosed()) {
                try (Socket socket = listener.accept()) {
                    socket.setSoTimeout(TIMEOUT);
                    receiver.receive(socket);
                } catch (IOException | IllegalArgumentException e) {
                    if (!listener.isClosed()) System.err.println("練習用の全銀通信を終了しました。");
                }
            }
        });
        return new InetSocketAddress(local, listener.getLocalPort());
    }

    @Override
    public Map<String,String> banks() {
        Map<String,String> names = new LinkedHashMap<>();
        banks.forEach((code, bank) -> names.put(code, bank.name()));
        return names;
    }

    @Override
    public void send(String transferId, String sourceBank, String sourceBranch, String sourceAccount, String sourceName,
                     String bank, String branch, String account, String recipient, long amount) throws IOException {
        Bank target = banks.get(bank);
        if (target == null) throw new IOException("振込先の練習用銀行を現在利用できません。");
        ByteArrayOutputStream packet = new ByteArrayOutputStream(480);
        byte[] header = Message.createHeaderData(TRANSFER_CODE, sourceName, Integer.parseInt(sourceBank),
            "ﾏﾅﾋﾞｷﾞﾝｺｳ", sourceBranch, "", sourceAccount);
        // Use the local practice header's reserved field to identify a retry.
        System.arraycopy(transferId.getBytes(StandardCharsets.US_ASCII), 0, header, 103, 16);
        packet.writeBytes(header);
        packet.writeBytes(Message.createBodyData(amount, recipient, Integer.parseInt(bank),
            target.kana(), branch, "", account, "0000"));
        packet.writeBytes(Message.createTrailerData(1, amount));
        packet.writeBytes(Message.createEndData());
        try (Socket client = new Socket()) {
            client.connect(relay, 1_000);
            client.setSoTimeout(TIMEOUT);
            ZenginSystemServer.writeRecord(client.getOutputStream(), packet.toByteArray());
            byte[] reply = ZenginSystemServer.readRecord(client.getInputStream());
            if (reply != null && reply.length == 5) {
                String rejection = ascii(reply, 0, 5);
                if (rejection.equals("NG404")) throw new BankServer.TransferRejected(404, "振込先の支店・口座番号が見つかりません。");
                if (rejection.equals("NG409")) throw new BankServer.TransferRejected(409, "振込先の口座残高が取扱上限を超えます。");
            }
            if (reply == null || reply.length != 800
                    || !ascii(reply, 0, 4).equals(TRANSFER_HEADER) || !ascii(reply, 22, 4).equals(bank)
                    || !ascii(reply, 41, 3).equals(branch) || !ascii(reply, 60, 7).equals(account)
                    || reply[200] != '2' || reply[600] != '9'
                    || !ascii(reply, 219, 10).equals(String.format(java.util.Locale.ROOT, "%010d", amount))
                    || !ascii(reply, 400, 19).equals(String.format(java.util.Locale.ROOT, "8000001%012d", amount))) {
                throw new EOFException("練習用銀行から有効な受信確認がありません。");
            }
        }
    }

    static void receive(Socket socket, String bank, String bankKana, ZenginRecipientStore store) throws IOException {
        byte[] request = ZenginSystemServer.readRecord(socket.getInputStream());
        if (request == null || request.length != 480 || !ascii(request, 0, 4).equals(TRANSFER_HEADER)
                || !bank.equals(ZenginSystemServer.destinationBankCode(request))) {
            throw new IOException("宛先または電文形式が不正です。");
        }
        String branch = ascii(request, 140, 3);
        String account = ascii(request, 163, 7);
        String amount = ascii(request, 200, 10);
        String id = ascii(request, 103, 16);
        String source = ascii(request, 58, 4) + ascii(request, 77, 3) + ascii(request, 96, 7);
        if (!branch.matches("[0-9]{3}") || !account.matches("[0-9]{7}") || !amount.matches("[0-9]{10}")
                || !id.matches("[A-Za-z0-9_-]{16}") || !source.matches("[0-9]{14}")) {
            throw new IOException("振込明細が不正です。");
        }
        long yen = Long.parseLong(amount);
        if (yen == 0 || !ascii(request, 240, 19).equals(String.format(Locale.ROOT, "8000001%012d", yen))) {
            throw new IOException("振込金額が不正です。");
        }
        String recipient = new String(request, 170, 30, SHIFT_JIS).strip();
        ByteArrayOutputStream reply = new ByteArrayOutputStream(800);
        reply.writeBytes(Message.createRcvHeaderData(TRANSFER_CODE, Integer.parseInt(bank), bankKana,
            Integer.parseInt(branch), "", Integer.parseInt(account), recipient));
        reply.writeBytes(Message.createRcvBodyData(yen, "", "ﾏﾅﾋﾞｷﾞﾝｺｳ", ""));
        reply.writeBytes(Message.createRcvTrailerData(1, yen));
        reply.writeBytes(Message.createRcvEndData());
        int status;
        try {
            status = store.credit(id, source, branch, account, yen);
        } catch (SQLException e) {
            throw new IOException("振込先の SQLite 更新結果を確定できません。", e);
        }
        byte[] response = status == 200 ? reply.toByteArray() : ("NG" + status).getBytes(StandardCharsets.US_ASCII);
        ZenginSystemServer.writeRecord(socket.getOutputStream(), response);
    }

    private static String ascii(byte[] data, int offset, int length) {
        return new String(data, offset, length, StandardCharsets.US_ASCII);
    }

    @Override
    public void close() {
        for (ServerSocket socket : listeners) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        workers.shutdownNow();
    }
}
