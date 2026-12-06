import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class ZenginSending {

    //private static final String SERVER_HOST = "127.0.0.1";     // localhostを示す特殊なアドレス
    private static final String SERVER_HOST = "localhost";     // localhostを示す特殊なアドレス
    private static final int SERVER_PORT = 5020;               // 全銀協のTCP/IP手順では、TCPポート5020を使用する
    private static final Charset CHARSET = Charset.forName("Shift_JIS");
    private static String sourceBankCode;
    private static String sBanknameKana;
    private static String targetBankCode;
    private static String banknameKana;
    
      // 全銀システムのサーバへ送信とレスポンス（戻り値）を受信
    private static byte[] sendtoZenginSystem(byte[] requestData) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(SERVER_HOST,SERVER_PORT),10_000);

            socket.setSoTimeout(60_000);

            try (InputStream in = new BufferedInputStream(socket.getInputStream());
                 OutputStream out = new BufferedOutputStream(socket.getOutputStream())) {

                writeRecord(out, requestData);

                return readRecord(in);
            }
        }
    }
    
    /*
    // 送信するヘッダ電文の作成
    //   実際には、接続先が指定する全銀フォーマットに従って作成します。
    private static byte[] createHeaderData() {
        String headerrecord =          // 合計120文字
                "1210" +                // ヘッダー(1)、総合振込(21)、JISコード(0)
                "1234567890" +          // 委託業者コード  10文字 
                addSpacesBefore("ｶﾌﾞｼｷｶｲｼｬﾄｳﾜｻｰﾋﾞｽ", 40) +    // 委託業者名  40文字
                "1104" +                // 振込月日
                "0158" +                // 仕向（送金元:京都銀行）銀行コード  4文字
                addSpacesBefore("ｷｮｳﾄｷﾞﾝｺｳ", 15) +   // 仕向（送金元）銀行名  15文字
                "113" +                 // 仕向支店番号(京都駅前支店) 3文字
                addSpacesBefore("ｷｮｳﾄｴｷﾏｴｼﾃﾝ", 15) +    // 仕向支店名  15文字
                "1" +                   // 1:普通口座  2:当座口座
                "0123451" +             // 口座番号  7文字
                " ".repeat(17);         // ダミー  17文字
      //  System.out.println("Header Record=" + headerrecord.length());
        return headerrecord.getBytes(CHARSET);
    }
   
    // 送信するデータ電文の作成
    private static byte[] createBodyData(String targetBankCode,String bankNameKana) {
        String bodyrecord =            // 合計120文字
                "2" +                   // データレコード(2) 1文字
                targetBankCode +         // 振込先銀行コード  4文字
                addSpacesBefore(bankNameKana, 15) +     // 振込先銀行名  15文字
                "120" +                 // 振込先支店番号(膳所支店) 3文字
                addSpacesBefore("ｾﾞｾﾞｼﾃﾝ", 15) +  // 振込先支店名  15文字
                "0000" +                // 手形交換番号(0000)
                "1" +                   // 1:普通口座  2:当座口座
                "0456789" +             // 口座番号  7文字
                addSpacesBefore("ﾀﾅｶﾀﾛｳ", 30) +       // 受取人名  30文字
                 String.format("%010d", 53000) +        // 振込依頼金額 10桁
                "1" +                   // 第1回振込分  1文字        
                " ".repeat(10) +        // 顧客コード1（今回は使用しない） 10文字        
                " ".repeat(10) +        // 顧客コード2（今回は使用しない） 10文字
              //  " ".repeat(20) +            // EDI情報（今回は使用しない） 20文字 顧客コード1,2とトレードオフ
                "7" +                   // 振込区分 (7:電信振込)  1文字
                " " +                   // 識別表示 (EDI情報を使用しないのでスペース）1文字
                " ".repeat(7);        // ダミー  7文字
        //System.out.println("Body Record=" + bodyrecord.length());
        return bodyrecord.getBytes(CHARSET);
    }
      
    // 送信するデータ電文の作成
    private static byte[] createTrailerData(String total_amount) {
        String trailerrecord =         // 合計120文字
                "8" +                   // 8:トレーラコード 1文字
                String.format("%06d",1)   +    // 振込件数の合計  6桁
                String.format("%012d", 53000) +        // 振込金額の合計 12桁
                " ".repeat(101);        // ダミー  101文字
      // System.out.println("Trailer Record=" + trailerrecord.length());
        return trailerrecord.getBytes(CHARSET);
    }
      
    // 送信するエンド・レコードの作成
    private static byte[] createEndData() {
        String endrecord =             // 合計120文字
                "9" +                   // 9:エンドコード 1文字
                " ".repeat(119);        // ダミー  119文字
       // System.out.println("End Record=" + endrecord.length());
        return endrecord.getBytes(CHARSET);
    }
 */
    public static String addSpacesBefore(String text, int targetLength) {  // 文字列をスペースで埋める
        int spaceCount = targetLength - text.length();
        if (text == null) { text = ""; }
        if (spaceCount <= 0) {
          return text;  }
        return " ".repeat(spaceCount) + text;
}
    
    private static void writeRecord(OutputStream out, byte[] data) throws IOException {

        if (data.length > 9999) {
            throw new IOException("送信しようとするデータ長(最大10Kバイト未満)が大き過ぎます");  }

        String length = String.format("%04d", data.length);

        out.write(length.getBytes(CHARSET));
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
      
    
    public static void main(String[] args) throws IOException {
        
        if (args.length != 2) {
           System.out.println("          エラー: 送金元と送信先の金融機関コードを指定して起動してください\n" +
                              "          例: java ZenginSending 158 159    : 158は送信元, 159が送信先");
           return;  }
        
        if (!args[0].matches("[0-9]{1,4}") || !args[1].matches("[0-9]{1,4}")) {
            throw new IllegalArgumentException("金融機関コードは数字4桁で指定してください");
        }
        int sBankCodeInt = Integer.parseInt(args[0]);
        int bankCodeInt = Integer.parseInt(args[1]);
        if (sBankCodeInt >= ReadBankInfo.banknameKanaArray.length
                || bankCodeInt >= ReadBankInfo.banknameKanaArray.length) {
            throw new IllegalArgumentException("金融機関コードが登録範囲外です");
        }
        ReadBankInfo.readBankInfoFile("bankinfo.txt",sBankCodeInt);
        sBanknameKana = ReadBankInfo.banknameKanaArray[sBankCodeInt];
        banknameKana = ReadBankInfo.banknameKanaArray[bankCodeInt];
        
        if ((sBanknameKana == null) || (banknameKana == null)){
            throw new IllegalArgumentException("指定した送金元または振込先の金融機関コードが未登録です");
        }
        
        ByteArrayOutputStream sendingData = new ByteArrayOutputStream();  // 全銀フォーマットのデータを作成
        sendingData.write(Message.createHeaderData("21","ﾀﾅｶﾀﾛｳ",sBankCodeInt,sBanknameKana,"120","ｵｵｻｶｼﾃﾝ","0564398"));
        sendingData.write(Message.createBodyData(43000,"ﾔﾏﾀﾞｻﾅｴ",bankCodeInt,banknameKana,"125","ｷｮｳﾄｼﾃﾝ","2750881","0000"));
        sendingData.write(Message.createTrailerData(1,43000));
        sendingData.write(Message.createEndData());

        byte[] response = sendtoZenginSystem(sendingData.toByteArray());
        System.out.println("応答バイト数: " + response.length);
        String text = new String(response, CHARSET);
        if (text.length() >= 300) {
            System.out.println("　　ヘッダ: " + text.substring(0, 80));
            System.out.println("　　ボディ: " + text.substring(200, 300));
        }
    }

    
}
