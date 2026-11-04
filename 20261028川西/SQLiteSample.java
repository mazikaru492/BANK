import java.sql.*;
import java.util.Scanner;

public class SQLiteSample {

    
    public static int SelectMenu() {       
          System.out.println("引き出し  1:     入金  2:    残高照会  3:    振込  4:    終了  9:");
          System.out.print("ご希望の番号を入力してください: ");
          Scanner read_Command = new Scanner(System.in);
          String OrderNo_str = read_Command.nextLine();
          if (OrderNo_str.matches(".*\\D.*")) {
            return(9999);                    // 数字以外の文字が含まれていた
          }  
          return(Integer.parseInt(OrderNo_str));    
     }  

    
    public static int CheckNumberOnly(String check_str) {         // 暗証番号が4桁の数字かどうかをチェック
        //check_str = "12a45";

        if (check_str.length() == 4)
          {
            if (check_str.matches(".*\\D.*")) {
               return(-1);                //数字以外の文字が含まれていた
             } else {
                  return(0);              // 数字だけ
                    }
          }
        return(-1);    // 暗証番号が4文字以外だった
     }  

    
    public static String Get_Password(String url,String pass_str,String id_str) throws SQLException {

        String password ="";
        
        Connection conn = DriverManager.getConnection(url);
            // System.out.println("SQLiteに接続しました");        
       

        String sql_query = "SELECT " + pass_str + " FROM account_info WHERE customer_id = " + id_str; 
      
		try (Statement sql_stmt = conn.createStatement();
          ResultSet repeat_set = sql_stmt.executeQuery(sql_query)) {


          while (repeat_set.next()) {
             password = repeat_set.getString(pass_str); 
                 }

         } catch (Exception e) {                      // DBアクセスでエラーが発生した
             e.printStackTrace();
         }

       return(password);    
    }
    
    
    public static void main(String[] args) throws SQLException {

   	/*
    	try {
    	    Class.forName("org.sqlite.JDBC");
    	    System.out.println("Driver OK");

    	    Connection conn =
    	        DriverManager.getConnection(
    	            "jdbc:sqlite:bankdb.db");

    	    System.out.println("Connection OK");
    	}
    	catch(Exception e) {
    		System.out.print("エラー発生 ");
    	    e.printStackTrace();
    	}
     */	
    	
    	
        Scanner read_CommandLine = new Scanner(System.in);

        int i = 0;
        int n = 0;
        while (true)  {
          System.out.print("パスワードを入力してください: ");
          String atm_read_password = read_CommandLine.nextLine();
          int code;
          if ((code =  CheckNumberOnly(atm_read_password)) == 0) {
             String Password = Get_Password("jdbc:sqlite:bankdb.db","atm_password","1000123400010034");     // パスワードが一致した場合
              //System.out.println("DBから読み込んだパスワード:" + Password);
             if (Password.equals(atm_read_password))            // パスワードが一致した場合
                {    // System.out.println("パスワードが一致しました");
                    int Order_No = SelectMenu();
                    switch (Order_No) {
                    case 1:  System.out.println("引き出しが選択されました") ;
                             break;
                    case 2:  System.out.println("入金が選択されました");
                             break;
                    case 3:  System.out.println("残高照会が選択されました");
                             break;
                    case 4:  System.out.println("振込が選択されました");
                             break;
                    case 9:  System.out.println("終了します");
                             break;
                    case 9999:  System.out.println("数字以外の文字が入力されました") ;
                                break;
                    default: System.out.println("誤った番号が選択されました"); 
                             break;
                    }
                    break;  }
                else  {
                  System.out.println("パスワードが一致しません");
                  if (++i >= 3)  {
                     System.out.println("パスワードを3回間違えました");
                     break;      }
                }

          }
          else  {
            System.out.println("パスワードが4桁あるいは数字以外が入力されました Code=" + code);             
            if (++i >= 5)  {
              System.out.println("カードをお返しします");
              break;  }
                }          
        }
    }
    

  }     // このクラスの終わりのカッコ



