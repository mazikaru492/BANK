import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class ZenginClient {

    //private static final String SERVER_HOST = "127.0.0.1";     // localhostを示す特殊なアドレス
    private static final String SERVER_HOST = "localhost";     // localhostを示す特殊なアドレス
    private static final int SERVER_PORT = 5020;               // 全銀協のTCP/IP手順では、TCPポート5020を使用する
    private static final Charset CHARSET = Charset.forName("Shift_JIS");

    public static void main(String[] args) throws IOException {
        String host = args.length > 0 ? args[0] : SERVER_HOST;
        int port = args.length > 1 ? Integer.parseInt(args[1]) : SERVER_PORT;
        byte[] requestData = createPaymentData();
        byte[] response = send(requestData, host, port);
        System.out.println("応答バイト数: " + response.length);
        System.out.println("応答内容: " + new String(response, CHARSET));
    }

    
      // サーバへ送信
    private static byte[] send(byte[] requestData, String host, int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 10_000);

            socket.setSoTimeout(60_000);

            try (InputStream in = new BufferedInputStream(socket.getInputStream());
                 OutputStream out = new BufferedOutputStream(socket.getOutputStream())) {

                writeRecord(out, requestData);

                return readRecord(in);
            }
        }
    }

    
    // 送信する電文の作成
    //   実際には、接続先が指定する全銀フォーマットに従って作成します。
    private static byte[] createPaymentData() {
        String record =                 // 合計120文字
                "1210" +                // ヘッダー(1)、総合振込(21)、JISコード(0)
                "1234567890" +          // 委託業者コード  10文字 
                "ｶﾌﾞｼｷｶｲｼｬﾄｳﾜｻｰﾋﾞｽ                       " +    // 委託業者名  40文字
                "1104" +                // 振込月日
                "0157" +                // 仕向銀行コード  4文字
                "ｼｶﾞｷﾞﾝｺｳ       " +     // 仕向銀行名  15文字
                "120" +                 // 仕向支店番号(膳所支店) 3文字
                "ｾﾞｾﾞｼﾃﾝ        " +     // 仕向支店名  15文字
                "1" +                   // 1:普通口座  2:当座口座
                "0456789" +             // 口座番号  7文字
                "                 ";    // ダミー  17文字

        return record.getBytes(CHARSET);
    }

    
    private static void writeRecord(OutputStream out, byte[] data) throws IOException {

        if (data.length > 9999) {
            throw new IOException("送信しようとするデータ長(10Kバイト未満)が大き過ぎます");  }

        String length = String.format(Locale.ROOT, "%04d", data.length);

        out.write(length.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static byte[] readRecord(InputStream in) throws IOException {

        byte[] lengthBytes = readFully(in, 4);

        if (lengthBytes == null) {
            throw new EOFException("応答がありません"); }

        int length = Integer.parseInt(new String(lengthBytes,CHARSET));

        if (length <= 0 || length >= 32768) {                // 7ビットを超える文字数は不正
            throw new IOException("不正な応答長: " + length); }
                
        return readFully(in, length);
    }

    
    private static byte[] readFully(InputStream in,int length) throws IOException {

        byte[] data = new byte[length];
        int offset = 0;
        
        while (offset < length) {
            int read = in.read(data, offset,length - offset);
            if (read == -1) {
                throw new EOFException("データが途中で終了しました");  }
            offset += read;
        }
        return data;
    }
}
