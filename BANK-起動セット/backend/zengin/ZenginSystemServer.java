import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public class ZenginSystemServer {

    private static final int RECORD_SIZE = 120;
    private static final int MAX_DETAILS = 40;

    static void handleOriginServer(Socket socket, Map<String, InetSocketAddress> routes) {
        LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        String remoteAddress = socket.getRemoteSocketAddress().toString();
        System.out.println(now.format(formatter) + ": 接続 " + remoteAddress);

        try (socket;
             InputStream originInput = new BufferedInputStream(socket.getInputStream());
             OutputStream originOutput = new BufferedOutputStream(socket.getOutputStream())) {
            socket.setSoTimeout(2_000);
            byte[] request = readRecord(originInput);
            if (request == null) {
                return;
            }
            System.out.println("   送信元から受信したバイト数: " + request.length);
            String bankCode = destinationBankCode(request);
            InetSocketAddress target = routes.get(bankCode);
            if (target == null) {
                throw new IOException("転送先が未登録の金融機関コード: " + bankCode);
            }
            System.out.println("   転送先の金融機関コード: " + bankCode);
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
            socket.connect(new InetSocketAddress(address, target.getPort()), 1_000);
            socket.setSoTimeout(2_000);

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
    static byte[] readRecord(InputStream in) throws IOException {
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

    static void writeRecord(OutputStream out, byte[] data) throws IOException {
        if (data.length == 0 || data.length > 9999) {
            throw new IOException("不正なレコード長: " + data.length);
        }
        String length = String.format(Locale.ROOT, "%04d", data.length);
        out.write(length.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    static String destinationBankCode(byte[] request) throws IOException {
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

}
