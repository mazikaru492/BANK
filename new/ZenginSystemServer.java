import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.List;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;


public class ZenginSystemServer {

    private static final int PORT = 5020;       // 全銀協のTCP/IP手順では、TCPポート5020を使用する
      // localhostで送信処理を行う場合,衝突を避けるため送金先のサーバのTCPポートに、5021を仮に使用する
    private static final String TARGETHOST = "localhost";     // 送金先のサーバを立てるときは、このIPを変更する
    private static final int TARGETPORT = 5021;   // 送金先のサーバを立てるときはTCPポートを5020に変更する
    
    private static final Charset CHARSET = Charset.forName("ShiftJIS");
    
    // 金融機関(0999以下とする)を外部ファィルから読み込むための準備
    private static String filePath = "bankinfo.txt";
    private static String[] bankcodeArray = new String[1000];
    private static String[] banknameArray = new String[1000];
    private static String[] bankIPArray = new String[1000];
   
    
    // 要求元の銀行のサーバーからの受信
    private static void handleOriginServer(Socket socket) {
        
        LocalTime now = LocalTime.now();    // システムの時分秒の取り込むための定義
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
   
        String remoteAddress = socket.getRemoteSocketAddress().toString();
        System.out.println(now.format(formatter) + ": 接続 " + remoteAddress);    // この時点の時分秒
          // remoteAddressは、送信元のIPアドレスと送信元のポート番号

        int err = 0;
            // remoteaddressで指定されたIPアドレスのサーバーからテキスト（全銀フォーマット）を受信する
        byte[] rcvtextorgin = null;
        byte[] responsefromtarget = null;
        //InputStream inorgin = null;
        //OutputStream outorgin = null;
        try (socket;
             InputStream inorgin = new BufferedInputStream(socket.getInputStream());
             OutputStream outorgin = new BufferedOutputStream(socket.getOutputStream())) {

            socket.setSoTimeout(60_000);

            rcvtextorgin = readRecord(inorgin);      // 受信テキストを受け取る
            if (rcvtextorgin == null) {
                return;  }
            System.out.println("   送信元サーバから受信したバイト数:" + rcvtextorgin.length);
            System.out.println("   送信元サーバから受信したテキスト: " + new String(rcvtextorgin, CHARSET));

            // 仮の応答
            // byte[] responseorgin = ("ACK" + ",受信結果:正常  受信したバイト数:" + rcvtextorgin.length).getBytes(CHARSET);
            // writeRecord(outorgin, responseorgin);
      /* } catch (SocketTimeoutException e) {
            err = 11;
            System.err.println(now.format(formatter) + "タイムアウト: " + remoteAddress);
        } catch (IOException e) {
            err = 12;
            System.err.println(now.format(formatter) + "通信エラー: " + remoteAddress);
            e.printStackTrace();
        }
        */
        
           if (err == 0)  {
            // リモート（送信元銀行）から受信したテキストをターゲット（仕向け銀行）に送信する 
             ByteArrayOutputStream sendingData = new ByteArrayOutputStream(); 
             sendingData.write(rcvtextorgin);
             byte[] requestData = sendingData.toByteArray();                     // データを送信とレスポンスを受信

             try {
               responsefromtarget = sendtoTargetBank(requestData);
               System.out.println("応答バイト数: " + responsefromtarget.length);
               System.out.println("応答内容: " + new String(responsefromtarget, CHARSET));
             } catch (IOException e)  {
                 e.printStackTrace(); }
            
             byte[] responsetoorgin = ("ACK" + ",受信結果:正常  振込先から受信したバイト数:" + responsefromtarget.length).getBytes(CHARSET);
             writeRecord(outorgin, responsefromtarget);
           } 
        
          } catch (SocketTimeoutException e) {
              err = 21;
              System.err.println(now.format(formatter) + "タイムアウト: " + remoteAddress);
          } catch (IOException e) {
              err = 22;
              System.err.println(now.format(formatter) + "通信エラー: " + remoteAddress);
              e.printStackTrace();
        } 
        
            
        // 要求元の銀行からの通信を切断する
        System.out.println("          切断 " + remoteAddress);
    }
     
      // 振込先銀行のサーバへ送金元の銀行から受信したテキストの送信
      // 振込先銀行のサーバからレスポンスを受信
    private static byte[] sendtoTargetBank(byte[] requestData) throws IOException {
        
        try (Socket socket2 = new Socket()) {
            socket2.connect(new InetSocketAddress(TARGETHOST,TARGETPORT),10_000);   // 送金先のサーバのアドレスとポート

            socket2.setSoTimeout(60_000);

            try (InputStream intarget = new BufferedInputStream(socket2.getInputStream());
                 OutputStream outtarget = new BufferedOutputStream(socket2.getOutputStream())) {

                writeRecord(outtarget, requestData);

                return readRecord(intarget);
            }
        }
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

        String length = String.format("%04d", data.length);
        out.write(length.getBytes(CHARSET));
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

    
    public static void readBankInfoFile() {         //      金融機関コードを学部ファィルから読み込む

        try (BufferedReader reader = Files.newBufferedReader(
                Path.of(filePath),StandardCharsets.UTF8)) {
            String line;

            while ((line = reader.readLine()) != null) {
                // 空行を読み飛ばす
                if (line.isBlank()) { continue; }
                // カンマで分割
                String[] data = line.split(",", -1);
                // 3項目ない場合はエラー
                if (data.length != 3) {
                    System.out.println("データ形式が不正です：" + line);
                    continue; }

                try {
                    // 金融機関コードの文字列を番号に変換
                    int number = Integer.parseInt(data[0].trim());
                    // 配列の範囲外を防止
                    if (number < 0 || number >= banknameArray.length) {
                        System.out.println("金融機関コードが配列の範囲外(0999番以内)です：" + number);
                        continue; }
                    // 金融機関名、IPアドレスの文字列を番号の位置に格納
                    banknameArray[number] = data[1].trim();
                    bankIPArray[number] = data[2].trim();

                } catch (NumberFormatException e) {
                    System.out.println("番号が数値ではありません：" + data[0]); }
            }

        } catch (IOException e) {
            System.out.println("ファイルの読み込みに失敗しました。");
            e.printStackTrace(); }

        // 読み込まれたか確認
        // for (int i = 0; i < nameArray.length; i++) {
        for (int i = 0; i < 20; i++) {
            if (banknameArray[i] != null) {
                System.out.println("金融機関コード：" + i + " 金融機関名：" + banknameArray[i] + " IP：" + bankIPArray[i]);
            }
        }
  }
    
    public static String addSpacesBefore(String text, int targetLength) {  // 文字列をスペースで埋める
        int spaceCount = targetLength - text.length();
        if (text == null) { text = ""; }
        if (spaceCount <= 0) {
          return text;  }
        return " ".repeat(spaceCount) + text;
}
    
    
    public static void main(String[] args) throws IOException {

        LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        ExecutorService pool = Executors.newCachedThreadPool();
        
        // 金融機関コードとその金融機関のサーバIPアドレスを読み見込む
        readBankInfoFile();

        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println(now.format(formatter) +": 全銀サーバー待受開始 ポート番号= " + PORT);

            while (true) {
                Socket socket = serverSocket.accept();   // 銀行からの要求を待ち受ける
                pool.submit(() -> {
                    try {
                        handleOriginServer(socket);     // 銀行から電文を受け取った
                    } catch (Exception e)    {
                        e.printStackTrace();  }
                });
            }
        } finally {
            pool.shutdown();
        }
    }
        

}
