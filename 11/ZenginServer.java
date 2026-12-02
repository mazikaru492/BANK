import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.*;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;


public class ZenginServer {

    private static final int PORT = 5020;       // 全銀協のTCP/IP手順では、TCPポート5020を使用する
    private static final Charset CHARSET = Charset.forName("Shift_JIS");
   
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : PORT;
        LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        ExecutorService pool = Executors.newCachedThreadPool();

        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println(now.format(formatter) + ": 全銀サーバー待受開始 ポート番号= " + serverSocket.getLocalPort());

            while (true) {
                Socket socket = serverSocket.accept();
                pool.submit(() -> {
                    try {
                        handleClient(socket);
                    } catch (Exception e)    {
                        e.printStackTrace();  }
                });
            }
        } finally {
            pool.shutdown();
        }
    }

    
    private static void handleClient(Socket socket) {
        
        LocalTime now = LocalTime.now();    // システムの時分秒の取り込むための定義
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
   
        String remoteAddress = socket.getRemoteSocketAddress().toString();
        System.out.println(now.format(formatter) + ": 接続 " + remoteAddress);    // この時点の時分秒
          // remoteAddressは、送信元のIPアドレスと送信元のポート番号

        try (socket;
             InputStream in = new BufferedInputStream(socket.getInputStream());
             OutputStream out = new BufferedOutputStream(socket.getOutputStream())) {

            socket.setSoTimeout(60_000);

            byte[] request = readRecord(in);
            if (request == null) {
                return;  }
            System.out.println("          受信バイト数 " + request.length);
            System.out.println("          受信したテキスト: " + new String(request, CHARSET));

            // 仮の応答
            byte[] response = ("受信結果:正常  受信したバイト数:" + request.length).getBytes(CHARSET);
            writeRecord(out, response);

        } catch (SocketTimeoutException e) {
            System.err.println(now.format(formatter) + "タイムアウト: " + remoteAddress);
        } catch (IOException e) {
            System.err.println(now.format(formatter) + "通信エラー: " + remoteAddress);
            e.printStackTrace();
        }

        System.out.println("          切断 " + remoteAddress);
    }

    
    // 例として4バイトの長さ情報 + 本文を読む。
    private static byte[] readRecord(InputStream in) throws IOException {
        byte[] lengthBytes = readFully(in, 4);

        if (lengthBytes == null) {
            return null;  }

        int length = Integer.parseInt(new String(lengthBytes, CHARSET));
        if (length <= 0 || length >= 32768) {
            throw new IOException("不正なレコード長: " + length);  }

        return readFully(in, length);
    }

    
    private static void writeRecord(OutputStream out, byte[] data)
            throws IOException {

        if (data.length > 9999) {     // 歳代のデータ長は10K
            throw new IOException("データが大きすぎます");  }

        String length = String.format(Locale.ROOT, "%04d", data.length);
        out.write(length.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    
    private static byte[] readFully(InputStream in, int length)
            throws IOException {

        byte[] data = new byte[length];
        int offset = 0;

        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read == -1)  {
                return null;  }
            offset += read;
        }
        return data;
    }
}
