import java.io.*;
import java.net.*;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

import java.util.concurrent.*;
import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.Locale;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.chrono.JapaneseDate;
import java.time.format.DateTimeFormatter;


public class ZenginReplyServer {

    private static int PORT = 5020;       // 全銀協のTCP/IP手順では、TCPポート5020を使用する
    private static final Charset CHARSET = Charset.forName("Shift_JIS");
    private static int bankCode = 0;
    private static String branchname;
    private static String banknameKana;
    
    public static void main(String[] args) throws IOException {
        
        if (args.length == 0) {
           System.out.println("エラー: 金融機関コードを指定して起動してください。（例: java ZenginReplyServer 159）");
           return;  }

        LocalTime now = LocalTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm:ss");
        ExecutorService pool = Executors.newCachedThreadPool();
        
           
        // 金融機関コード(0999以下とする)を外部ファィルから読み込む
 	    bankCode = Integer.parseInt(args[0].trim());
        ReadBankInfo.readBankInfoFile("bankinfo.txt",bankCode);
        PORT = Integer.parseInt(ReadBankInfo.bankPortArray[bankCode].trim());
        String banknameKj = ReadBankInfo.banknameArray[bankCode];
        banknameKana = ReadBankInfo.banknameKanaArray[bankCode];
        
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println(now.format(formatter) + ": " + banknameKj+ "サーバー(全銀手順)待受開始 /" +
                InetAddress.getLocalHost().getHostAddress() + ":" + PORT);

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
            
            String getText= new String(request,CHARSET);
            System.out.println("          受信バイト数 " + getText.length());
            System.out.println("ヘッダ  : " +  getText.substring(0, 80));
            System.out.println("データ  : " +  getText.substring(120, 200));
            //System.out.println("3: " +  getText.substring(240, 300));
            //System.out.println("4: " +  getText.substring(360, 390));
                
            // 受信した全銀フォーマットの電文から各要素のデータを取り出す
            final int[] LEN_HEADER  = {4, 10, 40, 4, 4, 15, 3, 15, 1, 7, 17};
            final int[] LEN_BODY    = {1, 4, 15, 3, 15, 4, 1, 7, 30, 10, 1, 10, 10, 1, 1, 7};
            final int[] LEN_TRAILER = {1, 6, 12, 101};
            final int[] LEN_END     = {1, 119};

            // 1. ヘッダ・トレーラ・エンドを1行ずつで切り出す
            String[] rcvHeader  = sliceRecord(getText, 0, LEN_HEADER);
            String[] rcvTrailer = sliceRecord(getText, getText.length() - 240, LEN_TRAILER);
            String[] rcvEnd     = sliceRecord(getText, getText.length() - 120, LEN_END);

            // 2. データ（Body）の切り出し 
            final int MAX_RECORDS = 40;
            final int BODY_START_POS = 120; 
            int count = Math.min(Integer.parseInt(rcvTrailer[1].trim()), MAX_RECORDS); // 振込数
            String[][] rcvBody = new String[LEN_BODY.length][MAX_RECORDS];

            for (int j = 0; j < count; j++) {
              int pos = BODY_START_POS + 120 * j;
              for (int n = 0; n < LEN_BODY.length; n++) {
                rcvBody[n][j] = getText.substring(pos, pos + LEN_BODY[n]);
                pos += LEN_BODY[n];  }
            }
            for (int j = 0; j < count; j++) {
               System.out.println("          金融機関コード:" + rcvBody[1][0]
                  + "   支店コード:" + rcvBody[3][0] + "   口座番号:" + rcvBody[7][0]
                  + "   ヘッダ:" + rcvHeader[0]);  } 
                
            int targetBankCode = Integer.parseInt(rcvBody[1][0].trim());
            if (bankCode != targetBankCode)  {
                System.err.println(now.format(formatter) + "          金融機関コードが間違っている : " + targetBankCode);
             }  else  {  
//-----------------------------------------------------------------------------------------------------
// DBをアクセスする
//-----------------------------------------------------------------------------------------------------

               // 返信するための全銀フォーマットのデータを作成
               String bankname = rcvBody[2][0];
               ByteArrayOutputStream responseTxt = new ByteArrayOutputStream();  
               try {
                  int amount = 42000;
                  int totalamount = amount; 
                  responseTxt.write(Message.createRcvHeaderData("01",bankCode,banknameKana,188,"ｷｮｳﾄｼﾃﾝ",5398651,"ｱﾒﾐﾔﾘｮｳｼﾞ"));
                  responseTxt.write(Message.createRcvBodyData(amount,"ﾀﾅｶﾀﾛｳ",banknameKana,"ｵｵｻｶｼﾃﾝ"));
                  responseTxt.write(Message.createRcvTrailerData(1,totalamount));
                  responseTxt.write(Message.createRcvEndData());
               } catch (IOException e)   {
                  e.printStackTrace();  }
                
              byte[] response = responseTxt.toByteArray();
                  
                String sendText= new String(response,CHARSET);
                System.out.println("          送信バイト数 " + sendText.length());
                System.out.println("ヘッダ  : " +  sendText.substring(0, 99));
                System.out.println("データ  : " +  sendText.substring(200, 299));
                // System.out.println("3: " +  getText.substring(400, 499));
                // System.out.println("4: " +  getText.substring(600, 699));
                
              writeRecord(out, response);     //  送信元（仕向銀行）へ返信
            }  
         
        } catch (SocketTimeoutException e) {
            System.err.println(now.format(formatter) + "タイムアウト: " + remoteAddress);
        } catch (IOException e) {
            System.err.println(now.format(formatter) + "通信エラー: " + remoteAddress);
            e.printStackTrace();
        }

        System.out.println(now.format(formatter) + ": 切断 " + remoteAddress + "\n");
    }

    // 受信した電文全文を読む。
    private static byte[] readRecord(InputStream in) throws IOException {
        byte[] lengthBytes = readFully(in, 4);

        if (lengthBytes == null) {
            return null;  }
        int length = Integer.parseInt(new String(lengthBytes, CHARSET).trim());
        if (length <= 0 || length >= 32768) {
            throw new IOException("不正なレコード長: " + length);  }

        return readFully(in, length);
    }

    private static void writeRecord(OutputStream out, byte[] data) throws IOException {

        if (data.length > 9999) {     // 最大データ長は10K
            throw new IOException("データが大きすぎます");  }
        String length = String.format("%04d", data.length);
        out.write(length.getBytes(CHARSET));
        out.write(data);
        out.flush();
    }

    private static String[] sliceRecord(String text, int startPos, int[] lengths) {
        var pos = new int[]{startPos};
        return Arrays.stream(lengths)
              .mapToObj(len -> text.substring(pos[0], pos[0] += len))
              .toArray(String[]::new);
    }
                
    private static byte[] readFully(InputStream in, int length) throws IOException {

        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read == -1)  {
                return null;  }
            offset += read;     }
        return data;

} 
}
