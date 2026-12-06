import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;


public class ReadBankInfo {
    
    public static String[] bankcodeArray = new String[600];
    public static String[] banknameArray = new String[600];
    public static String[] bankIPArray   = new String[600];
    public static String[] bankPortArray = new String[600];
    public static String[] banknameKanaArray = new String[600];
    
    public static void readBankInfoFile(String filePath) {   // 全金融機関コードを外部ファィルから読み込む

        try (BufferedReader reader = Files.newBufferedReader(
                Path.of(filePath),StandardCharsets.UTF_8)) {
            String line;

            while ((line = reader.readLine()) != null) {
                // 空行を読み飛ばす
                if (line.isBlank()) { continue; }
                  // カンマで分割
                String[] data = line.split(",", -1);
                // 5項目ない場合はエラー
                if (data.length != 5) {
                    System.out.println("データ形式が不正です：" + line);
                    continue; }

                try {
                    // 金融機関コードの文字列を番号に変換
                    int number = Integer.parseInt(data[0].trim());
                    // 配列の範囲外を防止
                    if (number < 0 || number >= banknameArray.length) {
                        System.out.println("金融機関コードが配列の範囲外(0600番以内)です：" + number);
                        continue; }
                    // 金融機関名、IPアドレスの文字列を番号の位置に格納
                    banknameArray[number] = data[1].trim();
                    bankIPArray[number] = data[2].trim();
                    bankPortArray[number] = data[3].trim();
                    banknameKanaArray[number] = data[4].trim();
                    
                } catch (NumberFormatException e) {
                    System.out.println("番号が数値ではありません：" + data[0]); }
            }

        } catch (IOException e) {
            System.out.println("ファイルの読み込みに失敗しました。");  }

        // 読み込まれたか確認
        // for (int i = 0; i < nameArray.length; i++) {
        for (int i = 157; i < 163; i++) {
            if (banknameArray[i] != null) {
                System.out.println("金融機関コード：" + i 
                    + " 金融機関名：" + banknameArray[i] 
                	+ " IP：" + bankIPArray[i]
                    + " Port：" + bankPortArray[i]); }
        }
  }

          // 全金融機関コードを外部ファィルから読み込んだ後、指定された金融機関コードの情報を読み込む
    public static void readBankInfoFile(String filePath,int bankCode) {   
        
        try (BufferedReader reader = Files.newBufferedReader(
                Path.of(filePath),StandardCharsets.UTF_8)) {
            String line;

            while ((line = reader.readLine()) != null) {
                // 空行を読み飛ばす
                if (line.isBlank()) { continue; }
                  // カンマで分割
                String[] data = line.split(",", -1);
                // 5項目ない場合はエラー
                if (data.length != 5) {
                    System.out.println("データ形式が不正です：" + line);
                    continue; }

                try {
                    // 金融機関コードの文字列を番号に変換
                    int number = Integer.parseInt(data[0].trim());
                    // 配列の範囲外を防止
                    if (number < 0 || number >= banknameArray.length) {
                        System.out.println("金融機関コードが配列の範囲外(0600番以内)です：" + number);
                        continue; }
                    // 金融機関名、IPアドレスの文字列を番号の位置に格納
                    banknameArray[number] = data[1].trim();
                    bankIPArray[number] = data[2].trim();
                    bankPortArray[number] = data[3].trim();
                    banknameKanaArray[number] = data[4].trim();

                } catch (NumberFormatException e) {
                    System.out.println("番号が数値ではありません：" + data[0]); }
            }

        } catch (IOException e) {
            System.out.println("ファイルの読み込みに失敗しました。");  }
        
  }
 }
  