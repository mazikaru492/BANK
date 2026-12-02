import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.*;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public class ZenginSystemServer {

    private static final int DEFAULT_PORT = 5020;
    private static final int RECORD_SIZE = 120;
    private static final int MAX_DETAILS = 40;
    private static final Path BANK_INFO = Path.of("新しいフォルダー", "bankinfo.txt");

    private static void handleOriginServer(Socket socket, Map<String, InetSocketAddress> routes,
                                           InetSocketAddress fixedTarget) {
                LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        String remoteAddress = socket.getRemoteSocketAddress().toString();
        System.out.println(now.format(formatter) + ": 接続 " + remoteAddress);

        try (socket;
             InputStream originInput = new BufferedInputStream(socket.getInputStream());
             OutputStream originOutput = new BufferedOutputStream(socket.getOutputStream())) {
            socket.setSoTimeout(60_000);
            byte[] request = readRecord(originInput);
            if (request == null) {
                return;
            }
            System.out.println("   送信元から受信したバイト数: " + request.length);
            InetSocketAddress target = fixedTarget;
            if (target == null) {
                String bankCode = destinationBankCode(request);
                target = routes.get(bankCode);
                if (target == null) {
                    throw new IOException("転送先が未登録の金融機関コード: " + bankCode);
                }
                System.out.println("   転送先の金融機関コード: " + bankCode);
            }
            byte[] response = sendToTargetBank(request, target, socket.getLocalPort());
            writeRecord(originOutput, response);
            System.out.println("   振込先から受信したバイト数: " + response.length);
        } catch (IOException e) {
            System.err.println(now.format(formatter) + " 通信エラー: " + remoteAddress + " " + e.getMessage());
        } finally {
            System.out.println("          切断 " + remoteAddress);
        }
    }

    private static byte[] sendToTargetBank(byte[] request, InetSocketAddress target, int relayPort)
            throws IOException {
        InetAddress address = InetAddress.getByName(target.getHostString());
        if (target.getPort() == relayPort && (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || NetworkInterface.getByInetAddress(address) != null)) {
            throw new IOException("転送先が中継サーバー自身です: " + target);
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, target.getPort()), 10_000);
            socket.setSoTimeout(60_000);

            try (InputStream input = new BufferedInputStream(socket.getInputStream());
                 OutputStream output = new BufferedOutputStream(socket.getOutputStream())) {
                writeRecord(output, request);
                byte[] response = readRecord(input);
                if (response == null) {
                    throw new EOFException("応答がありません");
                }
                return response;
            }
        } catch (IOException e) {
            throw new IOException("振込先 " + target + " " + e.getMessage(), e);
        }
    }

    // 4桁のASCIIのバイト長に続けて、電文の本文を読み取る。
    private static byte[] readRecord(InputStream in) throws IOException {
        byte[] lengthBytes = in.readNBytes(4);
        if (lengthBytes.length == 0) {
            return null;
        }
        String header = new String(lengthBytes, StandardCharsets.US_ASCII);
        if (!header.matches("[0-9]{4}") || header.equals("0000")) {
            throw new IOException("不正なレコード長");
        }
        int length = Integer.parseInt(header);
        byte[] data = in.readNBytes(length);
        if (data.length != length) {
            throw new EOFException("レコード本文が途中で終了しました");
        }
        return data;
    }

    private static void writeRecord(OutputStream out, byte[] data) throws IOException {
        if (data.length == 0 || data.length > 9999) {
            throw new IOException("不正なレコード長: " + data.length);
        }
        String length = String.format(Locale.ROOT, "%04d", data.length);
        out.write(length.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static String destinationBankCode(byte[] request) throws IOException {
        int detailCount = request.length / RECORD_SIZE - 3;
        if (request.length % RECORD_SIZE != 0 || detailCount < 1 || detailCount > MAX_DETAILS) {
            throw new IOException("120バイトのレコードで構成された振込電文が必要です");
        }
        int trailer = request.length - 2 * RECORD_SIZE;
        if (request[0] != '1' || request[trailer] != '8' || request[trailer + RECORD_SIZE] != '9') {
            throw new IOException("振込電文のレコード種別が不正です");
        }
        String count = new String(request, trailer + 1, 6, StandardCharsets.US_ASCII);
        if (!count.equals(String.format(Locale.ROOT, "%06d", detailCount))) {
            throw new IOException("振込電文の明細件数が一致しません");
        }

        String destination = null;
        for (int offset = RECORD_SIZE; offset < trailer; offset += RECORD_SIZE) {
            String code = new String(request, offset + 1, 4, StandardCharsets.US_ASCII);
            if (request[offset] != '2' || !code.matches("[0-9]{4}")) {
                throw new IOException("振込明細の金融機関コードまたはレコード種別が不正です");
            }
            if (destination != null && !destination.equals(code)) {
                throw new IOException("金融機関コードが異なる明細は、振込先銀行ごとに送信してください");
            }
            destination = code;
        }
        return destination;
    }

    private static Map<String, InetSocketAddress> readBankInfoFile(Path path) throws IOException {
        Map<String, InetSocketAddress> routes = new HashMap<>();
        int lineNumber = 0;
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            lineNumber++;
            if (lineNumber == 1 && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split(",", -1);
            if (fields.length != 5 || !fields[0].trim().matches("[0-9]{4}") || fields[2].isBlank()) {
                throw new IOException("金融機関一覧の形式が不正です: " + path + ":" + lineNumber);
            }
            String code = fields[0].trim();
            int port;
            try {
                port = parseTargetPort(fields[3].trim());
            } catch (IllegalArgumentException e) {
                throw new IOException("金融機関一覧のポートが不正です: " + path + ":" + lineNumber, e);
            }
            InetSocketAddress target = InetSocketAddress.createUnresolved(fields[2].trim(), port);
            if (routes.putIfAbsent(code, target) != null) {
                throw new IOException("金融機関コードが重複しています: " + code);
            }
        }
        if (routes.isEmpty()) {
            throw new IOException("転送先が登録されていません: " + path);
        }
        return Map.copyOf(routes);
    }

    private static int parseTargetPort(String value) {
        int port = Integer.parseInt(value);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("転送先ポートは1〜65535で指定してください");
        }
        return port;
    }

        public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        if (args.length > 3) {
            throw new IllegalArgumentException("使い方: ZenginSystemServer [待受ポート [金融機関一覧 または 転送先ホスト 転送先ポート]]");
        }
        InetSocketAddress fixedTarget = args.length == 3
                ? InetSocketAddress.createUnresolved(args[1], parseTargetPort(args[2])) : null;
        Map<String, InetSocketAddress> routes = fixedTarget == null
                ? readBankInfoFile(args.length == 2 ? Path.of(args[1]) : BANK_INFO) : Map.of();

                LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        ExecutorService pool = Executors.newCachedThreadPool();

        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println(now.format(formatter) + ": 全銀サーバー待受開始 ポート番号= "
                    + serverSocket.getLocalPort() + (fixedTarget == null ? " 登録銀行数=" + routes.size() : " 転送先=" + fixedTarget));

            while (true) {
                Socket socket = serverSocket.accept();   // 銀行からの要求を待ち受ける
                pool.execute(() -> handleOriginServer(socket, routes, fixedTarget));
            }
        } finally {
            pool.shutdown();
        }
    }


}
