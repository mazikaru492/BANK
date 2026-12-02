
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.chrono.JapaneseChronology;
import java.time.chrono.JapaneseDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public class Message {
    
     private static final Charset CHARSET = Charset.forName("Shift_JIS");

    // 送信するヘッダ電文の作成
    //   実際には、接続先が指定する全銀フォーマットに従って作成します。
    public static byte[] createHeaderData(String hdCode,String accountName,int bankCode,String bankName,
       String branchCode,String branchName,String accountNo) {
        String reki = Wareki();
        String headerrecord =                       // 合計120文字
                "1"  +                              // ヘッダー(1)
                 hdCode +                           // 総合振込(21) 残高照会(04) 出金取引(03)
                 "0" +                              // JISコード(0)
                "1234567890" +                      // 委託業者コード  10文字 
                addSpacesBefore(accountName, 40) +  // 振込依頼人名  40文字
                reki.substring(reki.length() -4) +  // (振込)月日
                String.format("%04d", bankCode) +   // 仕向（送金元:京都銀行）銀行コード  4文字
                addSpacesBefore(bankName, 15) +     // 仕向（送金元）銀行名  15文字
                branchCode +                        // 仕向支店番号(京都駅前支店) 3文字
                addSpacesBefore(branchName, 15) +   // 仕向支店名  15文字
                "1" +                               // 1:普通口座  2:当座口座
                accountNo +                         // 口座番号  7文字
                " ".repeat(17);                     // ダミー  17文字
        return headerrecord.getBytes(CHARSET);
    }
   
    // 送信するデータ電文の作成
    public static byte[] createBodyData(int amount,String accountName,int bankCode,String bankName,
       String branchCode,String branchName,String accountNo,String password) {
        String bodyrecord =                         // 合計120文字
                "2" +                               // データレコード(2) 1文字
                String.format("%04d", bankCode) +   // 振込先銀行コード  4文字
                addSpacesBefore(bankName, 15) +     // 振込先銀行名  15文字
                branchCode +                        // 振込先支店番号(梅田中央支店) 3文字
                addSpacesBefore(branchName, 15) +   // 振込先支店名  15文字
                password +                          // 暗証番号(仮)  本来は手形交換番号(0000)
                "1" +                               // 1:普通口座  2:当座口座
                accountNo +                         // 口座番号  7文字
                addSpacesBefore(accountName, 30) +       // 受取人名  30文字
                 String.format("%010d", amount) +        // 振込依頼金額 10桁
                "1" +                               // 第1回振込分  1文字        
                " ".repeat(10) +                    // 顧客コード1（今回は使用しない） 10文字        
                " ".repeat(10) +                    // 顧客コード2（今回は使用しない） 10文字
              //  " ".repeat(20) +                  // EDI情報（今回は使用しない） 20文字 顧客コード1,2とトレードオフ
                "7" +                               // 振込区分 (7:電信振込)  1文字
                " " +                               // 識別表示 (EDI情報を使用しないのでスペース）1文字
                " ".repeat(7);                      // ダミー  7文字
        return bodyrecord.getBytes(CHARSET);
    }
      
    // 送信するデータ電文の作成
    public static byte[] createTrailerData(int totalCount,int totalAmount) {
        String trailerrecord =                      // 合計120文字
                "8" +                               // 8:トレーラコード 1文字
                String.format("%06d",totalCount)   +        // 振込件数の合計  6桁
                String.format("%012d",totalAmount) +        // 振込金額の合計 12桁
                " ".repeat(101);                    // ダミー  101文字
        return trailerrecord.getBytes(CHARSET);
      }
      
    // 送信するエンド・レコードの作成
    public static byte[] createEndData() {
        String endrecord =                          // 合計120文字
                "9" +                               // 9:エンドコード 1文字
                " ".repeat(119);                    // ダミー  119文字
        return endrecord.getBytes(CHARSET);
       }

    // 振込先銀行から受信（返信される）するヘッダ電文の作成
    public  static byte[] createRcvHeaderData(String hdCode,int bankCode,String bankName,
                    int branchCode,String branchName,int accountNo,String accountName) {
        String reki = Wareki();
        String headerrecord =         // 合計200文字
                "1" +                 // ヘッダー(1)
                hdCode +             // 振込入金通知(01) 入出金取引明細(03) 残高照会(04)
                "0" +                 // JISコード(0)
                reki +                // 振込和暦年月日
                reki +                // 開始和暦年月日
                reki +                // 終了和暦年月日
                String.format("%04d", bankCode) +      // 送金先（被仕向：自行）の金融機関コード  4文字
                addSpacesBefore(bankName,15) +     // 送金先銀行名  15文字
                String.format("%03d", branchCode) +                 // 送金先支店番号(膳所支店) 3文字
                addSpacesBefore(branchName,15) +     // 送金先支店名  15文字
                "1" +                   // 送金先銀行の口座種別 1:普通口座  2:当座口座
                String.format("%07d", accountNo) +             // 口座番号  7文字
                addSpacesBefore(accountName,40) +    // 口座名義名  40文字
                " ".repeat(93);         // ダミー  93文字
        return headerrecord.getBytes(CHARSET);
    }
   
    // 送信するデータ電文の作成
    public  static byte[] createRcvBodyData(int amount,String accountName,String bankName,String branchName) {
        String reki = Wareki();
        String bodyrecord =             // 合計200文字
                "2" +                   // データレコード(2) 1文字
                " ".repeat(6) +         // 照会番号（今回は使用しない） 6文字 
                reki +                  // 入金和暦年月日
                reki +                  // 起算年月日
                String.format("%010d",amount) +     // 入金額 10桁       
                "0000000000" +                      // 他店券扱い 10文字       
                "0000000000" +                      // 振込依頼人コード 10文字
                addSpacesBefore(accountName,48) +   // 振込人名  48文字
                addSpacesBefore(bankName,15) +      // 仕向（送金元）銀行名  15文字
                addSpacesBefore(branchName,15) +    // 仕向支店名  15文字
                "0" +                   // 取消(1) 1文字
                " ".repeat(20) +        // EDI情報（今回は使用しない） 20文字
                " ".repeat(52);         // ダミー  52文字
        return bodyrecord.getBytes(CHARSET);
    }
      
    // 送信するデータ電文の作成
    public  static byte[] createRcvTrailerData(int totalCount,int totalAmount) {
        String trailerrecord =         // 合計120文字
                "8" +                   // 8:トレーラコード 1文字
                String.format("%06d",totalCount) +        // 振込件数の合計  6桁
                String.format("%012d",totalAmount) +      // 振込金額の合計 12桁
                String.format("%06d",0) +                 // 取消件数の合計  6桁
                String.format("%012d",0) +                // 取消金額の合計 12桁
                " ".repeat(163);        // ダミー  163文字;
        return trailerrecord.getBytes(CHARSET);
    }
      
    // 送信するエンド・レコードの作成
    public  static byte[] createRcvEndData() {
        String endrecord =             // 合計120文字
                "9" +                   // 9:エンドコード 1文字
                " ".repeat(199);        // ダミー  199文字
        return endrecord.getBytes(CHARSET);
    }
    
    public static String addSpacesBefore(String text, int targetLength) {  // 文字列をスペースで埋める
        int spaceCount = targetLength - text.length();
        if (text == null) { text = ""; }
        if (spaceCount <= 0) {
          return text;  }
        return " ".repeat(spaceCount) + text;
    }

    public static String Wareki() {
        LocalDate date = LocalDate.now();
        JapaneseDate japaneseDate = JapaneseDate.from(date);         // 和暦の日付へ変換
          // 和暦で「081203」のように表示
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyMMdd", Locale.JAPAN);
        String warekiDate = formatter.format(japaneseDate);
        return(warekiDate);
    }

 } 
 