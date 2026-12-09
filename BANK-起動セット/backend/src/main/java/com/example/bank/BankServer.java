package com.example.bank;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Standalone standard-Java API. No default account or default PIN is created. */
public final class BankServer {
    public static void main(String[] args) throws IOException {
        start(null);
    }

    public interface ExternalTransfer {
        Map<String,String> banks();
        void send(String transferId, String sourceBank, String sourceBranch, String sourceAccount, String sourceName,
                  String bank, String branch, String account, String recipient, long amount) throws IOException;
    }

    public static final class TransferRejected extends IOException {
        final int status;
        public TransferRejected(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public static void start(ExternalTransfer externalTransfer) throws IOException {
        Map<String,String> env=System.getenv();
        Set<String> origins=Arrays.stream(env.getOrDefault("BANK_ALLOWED_ORIGINS","http://localhost:8000").split(","))
            .map(String::trim).filter(value->!value.isEmpty()).collect(Collectors.toUnmodifiableSet());
        boolean secure=Boolean.parseBoolean(env.getOrDefault("BANK_COOKIE_SECURE","false"));
        InetAddress bind=InetAddress.getByName(env.getOrDefault("BANK_BIND_ADDRESS","127.0.0.1"));
        String serviceToken=env.getOrDefault("BANK_JAVA_SERVICE_TOKEN","");
        String keyStore=env.getOrDefault("BANK_TLS_KEYSTORE","");
        if (bind.isAnyLocalAddress() || (!bind.isLoopbackAddress() && (keyStore.isEmpty() || serviceToken.isEmpty()))) {
            throw new IllegalArgumentException("A specific LAN address requires TLS and a Java service token");
        }
        if (!serviceToken.isEmpty() && !serviceToken.matches("[A-Za-z0-9_-]{43,128}")) {
            throw new IllegalArgumentException("Invalid BANK_JAVA_SERVICE_TOKEN");
        }
        SSLContext tls=keyStore.isEmpty()?null:loadTls(keyStore,env.getOrDefault("BANK_TLS_PASSWORD",""));
        BankStore store=new BankStore(Path.of(env.getOrDefault("BANK_DATA_DIR","data")));
        HttpServer server=null;
        ThreadPoolExecutor executor=new ThreadPoolExecutor(4,8,60,TimeUnit.SECONDS,new ArrayBlockingQueue<>(64),new ThreadPoolExecutor.CallerRunsPolicy());
        try {
            AuditLog audit=new AuditLog(Path.of(env.getOrDefault("BANK_DATA_DIR","data")).resolve("logs"),Clock.systemUTC());
            BankService service=new BankService(store,Clock.systemUTC(),externalTransfer);
            BankHandler handler=new BankHandler(service,origins,secure,audit,serviceToken);
            int port=Integer.parseInt(env.getOrDefault("BANK_PORT","8080"));
            InetSocketAddress endpoint=new InetSocketAddress(bind,port);
            if (tls==null) server=HttpServer.create(endpoint,64);
            else {
                HttpsServer https=HttpsServer.create(endpoint,64);
                server=https;
                https.setHttpsConfigurator(new HttpsConfigurator(tls));
            }
            server.createContext("/api/bank",handler);
            server.setExecutor(executor);
            HttpServer running=server;
            Runtime.getRuntime().addShutdownHook(new Thread(()->{
                audit.write("server_stopping",Map.of());
                running.stop(1); executor.shutdownNow();
                try { store.close(); } catch(IOException ignored) { System.err.println("Could not release bank data lock"); }
            }));
            server.start();
            System.out.println("Bank API: "+(tls==null?"HTTP ":"HTTPS ")+server.getAddress()+"/api/bank");
            System.out.println("Bank logs: "+audit.directory());
            audit.write("server_started",Map.of("port",server.getAddress().getPort()));
        } catch(IOException|RuntimeException e) {
            if(server!=null) server.stop(0);
            executor.shutdownNow(); store.close(); throw e;
        }
    }

    private static SSLContext loadTls(String file,String secret) throws IOException {
        if (secret.isEmpty()) throw new IllegalArgumentException("BANK_TLS_PASSWORD is required");
        char[] password=secret.toCharArray();
        try (var input=Files.newInputStream(Path.of(file))) {
            KeyStore keys=KeyStore.getInstance("PKCS12");
            keys.load(input,password);
            KeyManagerFactory managers=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keys,password);
            SSLContext tls=SSLContext.getInstance("TLS");
            tls.init(managers.getKeyManagers(),null,null);
            return tls;
        } catch (GeneralSecurityException e) {
            throw new IOException("Could not initialize Java API TLS",e);
        } finally { Arrays.fill(password,'\0'); }
    }

    static final class BankHandler implements HttpHandler {
        private static final int MAX_BODY=16384;
        private final BankService service;
        private final Set<String> allowedOrigins;
        private final boolean secure;
        private final AuditLog audit;
        private final byte[] serviceToken;

        BankHandler(BankService service,Set<String> allowedOrigins,boolean secure) {
            this(service,allowedOrigins,secure,null);
        }
        BankHandler(BankService service,Set<String> allowedOrigins,boolean secure,AuditLog audit) {
            this(service,allowedOrigins,secure,audit,"");
        }
        BankHandler(BankService service,Set<String> allowedOrigins,boolean secure,AuditLog audit,String serviceToken) {
            this.service=service; this.allowedOrigins=Set.copyOf(allowedOrigins); this.secure=secure;
            this.audit=audit;
            this.serviceToken=serviceToken.getBytes(StandardCharsets.US_ASCII);
            if(allowedOrigins.isEmpty()) throw new IllegalArgumentException("At least one frontend origin is required");
            for(String origin:allowedOrigins) {
                URI uri=URI.create(origin);
                if(!Set.of("http","https").contains(uri.getScheme()==null?"":uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null
                    ||(uri.getRawPath()!=null&&!uri.getRawPath().isEmpty())||uri.getRawQuery()!=null||uri.getRawFragment()!=null) {
                    throw new IllegalArgumentException("BANK_ALLOWED_ORIGINS must contain exact HTTP(S) origins");
                }
            }
        }
        private String clientAddress(HttpExchange exchange) throws IOException {
            if (serviceToken.length != 0) {
                var tokens=exchange.getRequestHeaders().getOrDefault("X-Bank-Service-Token",java.util.List.of());
                if (tokens.size()!=1 || !MessageDigest.isEqual(serviceToken,tokens.get(0).getBytes(StandardCharsets.UTF_8))) {
                    throw new BankException(401,"中継サーバーの認証が必要です。");
                }
                var addresses=exchange.getRequestHeaders().getOrDefault("X-Bank-Client-Address",java.util.List.of());
                if (addresses.size()==1) {
                    String address=addresses.get(0);
                    if (address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") || (address.contains(":") && address.matches("[0-9A-Fa-f:.]{2,45}"))) {
                        try { return InetAddress.getByName(address).getHostAddress(); }
                        catch (java.net.UnknownHostException e) { throw new BankException(400,"接続元が不正です。"); }
                    }
                    throw new BankException(400,"接続元が不正です。");
                }
                if (!addresses.isEmpty()) throw new BankException(400,"接続元が不正です。");
            }
            return exchange.getRemoteAddress().getAddress().getHostAddress();
        }
        private void send(HttpExchange exchange,int status,Map<String,Object> value) throws IOException {
            byte[] bytes=Json.stringify(value).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json; charset=UTF-8");
            exchange.sendResponseHeaders(status,bytes.length);
            try(OutputStream output=exchange.getResponseBody()) { output.write(bytes); }
        }
        private void cookie(HttpExchange exchange,String token,int seconds) {
            exchange.getResponseHeaders().set("Set-Cookie","bank_session="+token+"; HttpOnly; SameSite=Strict; Path=/; Max-Age="+seconds+(secure?"; Secure":""));
        }
        private String token(HttpExchange exchange) {
            String token=null;
            for(String header:exchange.getRequestHeaders().getOrDefault("Cookie",java.util.List.of())) {
                for(String entry:header.split(";")) {
                    String value=entry.trim();
                    if(value.startsWith("bank_session=")) {
                        if(token!=null) throw new BankException(400,"セッションCookieが重複しています。");
                        token=value.substring("bank_session=".length());
                    }
                }
            }
            return token;
        }
        private String action(HttpExchange exchange) {
            String query=exchange.getRequestURI().getRawQuery();
            if(query==null||query.isEmpty()) return "session";
            if(query.length()>2048) throw new BankException(400,"クエリが長すぎます。");
            String action=null;
            try {
                for(String pair:query.split("&")) {
                    String[] parts=pair.split("=",2);
                    String key=URLDecoder.decode(parts[0],StandardCharsets.UTF_8);
                    if("action".equals(key)) {
                        if(action!=null) throw new BankException(400,"操作が重複しています。");
                        action=parts.length==2?URLDecoder.decode(parts[1],StandardCharsets.UTF_8):"";
                        if(!action.matches("[a-z-]+")) throw new BankException(400,"操作が不正です。");
                    }
                }
            } catch(IllegalArgumentException e) { throw new BankException(400,"クエリが不正です。"); }
            return action==null?"session":action;
        }
        private Map<String,Object> body(HttpExchange exchange) throws IOException {
            String type=exchange.getRequestHeaders().getFirst("Content-Type");
            if(type==null||!"application/json".equalsIgnoreCase(type.split(";",2)[0].trim())) throw new BankException(415,"JSON形式で送信してください。");
            byte[] bytes=exchange.getRequestBody().readNBytes(MAX_BODY+1);
            if(bytes.length>MAX_BODY) throw new BankException(413,"リクエストが大きすぎます。");
            try {
                String value=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                return Json.object(Json.parse(value));
            } catch(IllegalArgumentException|java.nio.charset.CharacterCodingException e) { throw new BankException(400,"JSONの内容が不正です。"); }
        }
        @Override public void handle(HttpExchange exchange) throws IOException {
            long started=System.nanoTime();
            String requestId=java.util.UUID.randomUUID().toString();
            String operation="invalid",reason="ok";
            exchange.getResponseHeaders().set("X-Bank-Request-Id",requestId);
            exchange.getResponseHeaders().set("Cache-Control","no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options","nosniff");
            exchange.getResponseHeaders().set("Vary","Origin");
            try {
                if(!"/api/bank".equals(exchange.getRequestURI().getRawPath())) throw new BankException(404,"APIが見つかりません。");
                String client=clientAddress(exchange);
                String origin=exchange.getRequestHeaders().getFirst("Origin"),method=exchange.getRequestMethod();
                if(exchange.getRequestHeaders().getOrDefault("Origin",java.util.List.of()).size()>1
                    ||(origin!=null&&!allowedOrigins.contains(origin))||(!"GET".equals(method)&&origin==null)) throw new BankException(403,"この送信元からは操作できません。");
                if(origin!=null) {
                    exchange.getResponseHeaders().set("Access-Control-Allow-Origin",origin);
                    exchange.getResponseHeaders().set("Access-Control-Allow-Credentials","true");
                }
                if(!Set.of("GET","POST","OPTIONS").contains(method)) throw new BankException(405,"GETまたはPOSTで送信してください。");
                if("OPTIONS".equals(method)) {
                    String requested=exchange.getRequestHeaders().getFirst("Access-Control-Request-Method");
                    if(!Set.of("GET","POST").contains(requested==null?"":requested)) throw new BankException(405,"このメソッドは利用できません。");
                    String headers=exchange.getRequestHeaders().getFirst("Access-Control-Request-Headers");
                    if(headers!=null&&Arrays.stream(headers.split(",")).anyMatch(h->!h.trim().equalsIgnoreCase("Content-Type"))) throw new BankException(403,"許可されていないヘッダーです。");
                    exchange.getResponseHeaders().set("Access-Control-Allow-Methods","GET, POST, OPTIONS");
                    exchange.getResponseHeaders().set("Access-Control-Allow-Headers","Content-Type");
                    exchange.sendResponseHeaders(204,-1); return;
                }
                String action=action(exchange);
                operation=Set.of("session","register","login","logout","delete-account","history","settings","investment","stocks","stock-order","stock-cancel","invest-buy","invest-sell","statements","card-entry","deposit","withdraw","transfer","balance").contains(action)?action:"unknown";
                Map<String,Object> input="POST".equals(method)?body(exchange):new LinkedHashMap<>();
                BankService.Result result=service.execute(method,action,input,token(exchange),client);
                if(result.token()!=null) cookie(exchange,result.token(),28800);
                if(result.clearCookie()) cookie(exchange,"",0);
                send(exchange,result.status(),result.data());
            } catch(BankException e) { reason=e.getMessage(); send(exchange,e.status,BankService.map("error",e.getMessage())); }
            catch(RuntimeException e) {
                reason="internal_error:"+e.getClass().getSimpleName();
                System.err.println("Bank request failed: "+e.getClass().getSimpleName());
                send(exchange,503,BankService.map("error","処理できませんでした。操作を再送せず、残高と取引履歴を確認してください。"));
            } catch(IOException e) { reason="connection_io_error"; throw e; }
            finally {
                if(audit!=null) {
                    int status=exchange.getResponseCode();
                    audit.write("api_request",BankService.map("requestId",requestId,"method",Set.of("GET","POST","OPTIONS").contains(exchange.getRequestMethod())?exchange.getRequestMethod():"OTHER",
                        "action",operation,"status",status,"outcome",status>=200&&status<400&&"ok".equals(reason)?"success":"failure",
                        "reason",reason,"peer",exchange.getRemoteAddress().getAddress().getHostAddress(),"durationMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)));
                }
                exchange.close();
            }
        }
    }
}
