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

    private static final int MY_PORT = 5020; 	      // 全銀協のTCP/IP手順では、TCPポート5020を使用する
      // localhostで送信処理を行う場合,衝突を避けるため送金先のサーバのTCPポートに、5021を仮に使用する
    private static String TARGET_BANK_IP = "localhost";     // 送金先のサーバを立てるときは、このIPを変更する
    private static int TARGET_BANK_PORT = 5020;   // localhost（同じPC）の銀行に送信する時、この番号を変更する
 
    public static String[] bankcodeArray = new String[600];
    public static String[] banknameArray = new String[600];
    public static String[] bankIPArray   = new String[600];
    public static String[] bankPortArray = new String[600];
       
    private static final Charset CHARSET = Charset.forName("Shift_JIS");
    
    // 要求元の銀行のサーバーからの受信
    private static void handleOriginServer(Socket socket) {
        
        LocalTime now = LocalTime.now();    // システムの時分秒の取り込むための定義
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss"); 
 
        String remoteAddress = socket.getRemoteSocketAddress().toString();
        System.out.println(now.format(formatter) + ": 接続 " + remoteAddress);    // この時点の時分秒
          // remoteAddressは、送信元のIPアドレスと送信元のポート番号

        int err = 0;
            // remoteaddressで指定されたIPアドレスのサーバーからテキスト（全銀フォーマット）を受信する
        byte[] rcvTextOrgin = null;
        byte[] responseFromTarget = null;
        
        try (socket;
             InputStream inorgin = new BufferedInputStream(socket.getInputStream());
             OutputStream outorgin = new BufferedOutputStream(socket.getOutputStream())) {

            socket.setSoTimeout(60_000);
            rcvTextOrgin = readRecord(inorgin);      // 受信テキストを受け取る
            if (rcvTextOrgin == null) {
                return;  }
            //System.out.println("   送信元サーバから受信したバイト数:" + rcvTextOrgin.length);
            //System.out.println("   送信元サーバから受信したテキスト: " + new String(rcvTextOrgin, CHARSET));
            
            String getText = new String(rcvTextOrgin,CHARSET);
            System.out.println("          受信バイト数 " + getText.length());
        //   System.out.println("          受信したテキスト: " + getText);
        //    System.out.println("          受信したテキスト: ");
            System.out.println("ヘッダ  : " + getText.substring(0, 80));
            System.out.println("データ  : " + getText.substring(120, 200));
        //    System.out.println("3: " + getText.substring(240, 300));
        //    System.out.println("4: " + getText.substring(360, 390));
                
            int[] LenHeader = {4, 10, 40, 4, 4, 15, 3, 15, 1, 7, 17};
            String[] rcvHeader = new String[LenHeader.length];
            int i = 0;
            for (int n = 0;n < LenHeader.length; n++)  {
               rcvHeader[n] = getText.substring(i, i = i + LenHeader[n]);  }
            	//System.out.println(n + ": " + rcvHeader[n] + " : ");}
            
            int[] LenTrailer = {1, 6, 12,101};
            String[] rcvTrailer = new String[LenTrailer.length];
                int p_trai = getText.length() -240;
            i = p_trai;
            for (int n = 0;n < LenTrailer.length; n++)  {
               rcvTrailer[n] = getText.substring(i, i = i + LenTrailer[n]); }
            
            int[] LenEnd = {1, 119};
            String[] rcvEnd = new String[LenEnd.length];
                int p_end = getText.length() -120;
            i = p_end;
            for (int n = 0;n < LenEnd.length; n++)  {
               rcvEnd[n] = getText.substring(i, i = i + LenEnd[n]);  }
            
            int[] LenBody   = {1, 4, 15, 3, 15, 4, 1, 7, 30, 10, 1, 10, 10, 1, 1, 7};
            String[] rcvBody = new String[LenBody.length];
             	
            //for (int j = 0;j < l;j++)  {
               i = 120; 
               for (int n = 0;n < LenBody.length; n++)  {
                  rcvBody[n] = getText.substring(i, i = i + LenBody[n]); }
            //}
             	
            int l = 1;                                      // 振込数
            int bankCode = Integer.parseInt(rcvBody[1]);    // 送信先銀行の金融機関コード
            if (bankCode == 0) {
                err = 1;
                System.out.println("          エラー : 存在しない金融機関コードを指定されました " );
                System.out.println("          送信を中止します" );
                return; }
            TARGET_BANK_IP =   ReadBankInfo.bankIPArray[bankCode];	// 送信先の銀行のIPアドレスを得る
            TARGET_BANK_PORT =  Integer.parseInt(ReadBankInfo.bankPortArray[bankCode]); // 送信先の銀行のPort番号を得る	
                
           if (err == 0)  {
            // リモート（送信元銀行）から受信したテキストをターゲット（仕向け銀行）に送信する 
             ByteArrayOutputStream sendingData = new ByteArrayOutputStream(); 
             sendingData.write(rcvTextOrgin);
             byte[] requestData = sendingData.toByteArray();                     // データを送信とレスポンスを受信

             try {
               responseFromTarget = sendtoTargetBank(requestData);		// 送信処理
               System.out.println("          応答バイト数: " + responseFromTarget.length);
               //System.out.println("応答内容: " + new String(responseFromTarget, CHARSET));
             } catch (IOException e)  {
                 e.printStackTrace(); }
            
             byte[] responseToOrgin = ("ACK" + ",受信結果:正常  振込先から受信したバイト数:" + responseFromTarget.length).getBytes(CHARSET);
             writeRecord(outorgin, responseFromTarget);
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
        System.out.println(now.format(formatter) + ": 切断 " + remoteAddress + "\n");
    }
     
      // 振込先銀行のサーバへ送金元の銀行から受信したテキストの送信
      // 振込先銀行のサーバからレスポンスを受信
    private static byte[] sendtoTargetBank(byte[] requestData) throws IOException {
        
        try (Socket socket2 = new Socket()) {
            socket2.connect(new InetSocketAddress(TARGET_BANK_IP,TARGET_BANK_PORT),10_000);   // 送金先のサーバのアドレスとポート

            socket2.setSoTimeout(60_000);

            try (InputStream inTarget = new BufferedInputStream(socket2.getInputStream());
                 OutputStream outTarget = new BufferedOutputStream(socket2.getOutputStream())) {

                writeRecord(outTarget, requestData);

                return readRecord(inTarget);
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

        if (data.length > 9999) {     // データ長は10K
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
    
    public static void main(String[] args) throws IOException {

        LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        ExecutorService pool = Executors.newCachedThreadPool();
        
        // 金融機関コードとその金融機関のサーバIPアドレスを読み見込む
        ReadBankInfo.readBankInfoFile("bankinfo.txt");

        try (ServerSocket serverSocket = new ServerSocket(MY_PORT)) {
            System.out.println(now.format(formatter) +": 全銀サーバー待受開始 /" + 
                InetAddress.getLocalHost().getHostAddress() + ":" + MY_PORT + "\n");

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
