package com.example.bank;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Clock;
import java.util.Set;
import java.util.Map;
import com.sun.net.httpserver.HttpServer;

public class BankHttpTest {
    private static final String ORIGIN="http://localhost:8000";
    private static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    private static HttpResponse<String> send(HttpClient client,URI base,String method,String query,String body,String cookie,String origin,String type) throws Exception {
        var builder=HttpRequest.newBuilder(base.resolve("/api/bank"+query));
        if(cookie!=null) builder.header("Cookie",cookie);
        if(origin!=null) builder.header("Origin",origin);
        if(type!=null) builder.header("Content-Type",type);
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }
    public static void main(String[] args) throws Exception {
        try(BankStore store=new BankStore(Files.createTempDirectory("bank-http-test-"))) {
            BankService service=new BankService(store,Clock.systemUTC());
            var logDirectory=Files.createTempDirectory("bank-audit-test-");
            AuditLog audit=new AuditLog(logDirectory,Clock.systemUTC());
            HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/api/bank",new BankServer.BankHandler(service,Set.of(ORIGIN),false,audit));
            server.start();
            HttpClient client=HttpClient.newHttpClient();
            URI base=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
            try {
                var session=send(client,base,"GET","?action=session",null,null,null,null);
                check(session.statusCode()==200&&Json.object(Json.parse(session.body())).get("account")==null,"logged-out startup");
                check(send(client,base,"GET","?action=history",null,null,null,null).statusCode()==401,"protected read");
                var registration=send(client,base,"POST","?action=register","{\"name\":\"テスト\",\"nameKana\":\"テスト\",\"pin\":\"1234\",\"pinConfirmation\":\"1234\"}",null,ORIGIN,"application/json");
                check(registration.statusCode()==201,"register: "+registration.body());
                String header=registration.headers().firstValue("Set-Cookie").orElseThrow();
                check(header.contains("HttpOnly")&&header.contains("SameSite=Strict")&&header.contains("Max-Age=28800")&&!header.contains("Domain="),"session cookie");
                String cookie=header.split(";",2)[0];
                check(send(client,base,"POST","?action=deposit","{\"amount\":5000,\"requestId\":\""+java.util.UUID.randomUUID()+"\"}",cookie,ORIGIN,"application/json").statusCode()==200,"deposit");
                var logged=send(client,base,"GET","?action=session",null,cookie,null,null);
                check(((Number)Json.object(Json.object(Json.parse(logged.body())).get("account")).get("balance")).longValue()==5000,"session balance");
                String withdrawal = "{\"amount\":2000,\"pin\":\"1234\",\"requestId\":\"9a1f40c3-f782-40a1-bceb-4c464cd2543e\"}";
                var withdrawn = send(client,base,"POST","?action=withdraw",withdrawal,cookie,ORIGIN,"application/json");
                check(withdrawn.statusCode()==200,"withdraw");
                check(withdrawn.body().equals(send(client,base,"POST","?action=withdraw",withdrawal,cookie,ORIGIN,"application/json").body()),"HTTP withdrawal retry");
                check(send(client,base,"POST","?action=deposit","{\"amount\":1,\"amount\":2}",cookie,ORIGIN,"application/json").statusCode()==400,"duplicate JSON key");
                check(send(client,base,"POST","?action=deposit","[]",cookie,ORIGIN,"application/json").statusCode()==400,"object required");
                check(send(client,base,"POST","?action=deposit","{}",cookie,ORIGIN,"text/plain").statusCode()==415,"JSON content type");
                check(send(client,base,"POST","?action=deposit","{\"x\":\""+"x".repeat(17000)+"\"}",cookie,ORIGIN,"application/json").statusCode()==413,"body cap");
                check(send(client,base,"POST","?action=deposit","{}",cookie,"http://evil.example","application/json").statusCode()==403,"CSRF origin");
                check(send(client,base,"POST","?action=deposit","{}",cookie,null,"application/json").statusCode()==403,"missing origin");
                check(send(client,base,"GET","?action=deposit",null,cookie,null,null).statusCode()==405,"wrong method");
                check(send(client,base,"GET","?action=nosuch",null,cookie,null,null).statusCode()==404,"unknown action");
                check(send(client,base,"GET","?action=session&action=deposit",null,cookie,null,null).statusCode()==400,"duplicate action");
                check(send(client,base,"GET","?action=session%FF",null,cookie,null,null).statusCode()==400,"invalid query encoding");
                check(send(client,base,"POST","?action=logout","{}",cookie,ORIGIN,"application/json").headers().firstValue("Set-Cookie").orElse("").contains("Max-Age=0"),"clear cookie");
                check(send(client,base,"GET","?action=history",null,cookie,null,null).statusCode()==401,"logout revocation");
                var credentials=Json.object(Json.object(Json.parse(registration.body())).get("account"));
                credentials.put("pin","1234");
                check(send(client,base,"POST","?action=login",Json.stringify(credentials),null,ORIGIN,"application/json").statusCode()==200,"valid login");
                for(int i=0;i<10;i++) {
                    var failed=send(client,base,"POST","?action=login","{\"bankCode\":\"9999\",\"branchCode\":\"999\",\"accountNumber\":\"9999999\",\"pin\":\"0000\"}",null,ORIGIN,"application/json");
                    check(failed.statusCode()==401,"bad login "+i);
                }
                check(send(client,base,"POST","?action=login","{\"bankCode\":\"9999\",\"branchCode\":\"999\",\"accountNumber\":\"9999999\",\"pin\":\"0000\"}",null,ORIGIN,"application/json").statusCode()==429,"PIN throttling");
                check(!registration.body().contains("pinHash"),"no secret exposure");
                server.stop(1);
                String logs;
                try(var paths=Files.list(logDirectory)) { logs=Files.readString(paths.findFirst().orElseThrow()); }
                var rows=logs.lines().map(line->Json.object(Json.parse(line))).toList();
                check(rows.size()==31,"all 31 requests logged: "+rows.size());
                check(rows.stream().anyMatch(row->"login".equals(row.get("action"))&&((Number)row.get("status")).intValue()==401&&"failure".equals(row.get("outcome"))),"login failure logged");
                for(String operation:new String[]{"register","login","deposit","withdraw","logout"}) check(rows.stream().anyMatch(row->operation.equals(row.get("action"))&&"success".equals(row.get("outcome"))),operation+" success logged");
                check(rows.stream().allMatch(row->row.containsKey("requestId")&&row.containsKey("durationMs")&&row.get("time").toString().endsWith("+09:00")),"request identifiers and Japan timestamps");
                check(!logs.contains("\"pin\"")&&!logs.contains("\"accountNumber\"")&&!logs.contains(cookie)&&!logs.contains("pinHash")&&!logs.contains("テスト"),"no PIN/account/cookie/name leakage");
                System.out.println("HTTP checks passed");
            } finally { server.stop(0); }
        }
    }
}
