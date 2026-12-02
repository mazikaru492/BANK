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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Starts the practice banks and relay inside the API process. */
public final class BankStartup implements BankServer.ExternalTransfer, AutoCloseable {
    private static final Charset SHIFT_JIS = Charset.forName("Shift_JIS");
    private static final int TIMEOUT = 3_500;
    private record Bank(String name, String kana) {}
    private static final Map<String, Bank> BANKS = Map.of(
        "0001", new Bank("みずほ銀行", "ﾐｽﾞﾎｷﾞﾝｺｳ"),
        "0005", new Bank("三菱UFJ銀行", "ﾐﾂﾋﾞｼﾕｴﾌｼﾞｪｲｷﾞﾝｺｳ"));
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
        Map<String,InetSocketAddress> routes = new LinkedHashMap<>();
        for (String code : BANKS.keySet()) {
            routes.put(code, listen(socket -> receive(socket, code)));
        }
        relay = listen(socket -> ZenginSystemServer.handleOriginServer(socket, routes));
        System.out.println("全銀練習用ネットワークを起動しました（0001、0005）");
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
        return Map.of("0001", BANKS.get("0001").name(), "0005", BANKS.get("0005").name());
    }

    @Override
    public void send(String sourceBank, String sourceBranch, String sourceAccount, String sourceName,
                     String bank, String branch, String account, String recipient, long amount) throws IOException {
        ByteArrayOutputStream packet = new ByteArrayOutputStream(480);
        packet.writeBytes(Message.createHeaderData("21", sourceName, Integer.parseInt(sourceBank),
            "ﾏﾅﾋﾞｷﾞﾝｺｳ", sourceBranch, "", sourceAccount));
        packet.writeBytes(Message.createBodyData(amount, recipient, Integer.parseInt(bank),
            BANKS.get(bank).kana(), branch, "", account, "0000"));
        packet.writeBytes(Message.createTrailerData(1, amount));
        packet.writeBytes(Message.createEndData());
        try (Socket client = new Socket()) {
            client.connect(relay, 1_000);
            client.setSoTimeout(TIMEOUT);
            ZenginSystemServer.writeRecord(client.getOutputStream(), packet.toByteArray());
            byte[] reply = ZenginSystemServer.readRecord(client.getInputStream());
            if (reply == null || reply.length != 800
                    || !ascii(reply, 0, 4).equals("1010") || !ascii(reply, 22, 4).equals(bank)
                    || !ascii(reply, 400, 19).equals(String.format(java.util.Locale.ROOT, "8000001%012d", amount))) {
                throw new EOFException("練習用銀行から有効な受信確認がありません。");
            }
        }
    }

    private static void receive(Socket socket, String bank) throws IOException {
        byte[] request = ZenginSystemServer.readRecord(socket.getInputStream());
        if (request == null || request.length != 480 || !bank.equals(ZenginSystemServer.destinationBankCode(request))) {
            throw new IOException("宛先または電文形式が不正です。");
        }
        String branch = ascii(request, 140, 3);
        String account = ascii(request, 163, 7);
        String amount = ascii(request, 200, 10);
        if (!branch.matches("[0-9]{3}") || !account.matches("[0-9]{7}") || !amount.matches("[0-9]{10}")) {
            throw new IOException("振込明細が不正です。");
        }
        long yen = Long.parseLong(amount);
        String recipient = new String(request, 170, 30, SHIFT_JIS).strip();
        Bank target = BANKS.get(bank);
        ByteArrayOutputStream reply = new ByteArrayOutputStream(800);
        reply.writeBytes(Message.createRcvHeaderData("01", Integer.parseInt(bank), target.kana(),
            Integer.parseInt(branch), "", Integer.parseInt(account), recipient));
        reply.writeBytes(Message.createRcvBodyData(yen, "", "ﾏﾅﾋﾞｷﾞﾝｺｳ", ""));
        reply.writeBytes(Message.createRcvTrailerData(1, yen));
        reply.writeBytes(Message.createRcvEndData());
        ZenginSystemServer.writeRecord(socket.getOutputStream(), reply.toByteArray());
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
