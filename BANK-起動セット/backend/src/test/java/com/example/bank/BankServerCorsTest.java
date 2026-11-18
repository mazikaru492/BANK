package com.example.bank;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

public class BankServerCorsTest {
    public static void main(String[] args) throws Exception {
        BankStore store=new BankStore(java.nio.file.Files.createTempDirectory("bank-cors-test-"));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/bank", new BankServer.BankHandler(new BankService(store,java.time.Clock.systemUTC()),java.util.Set.of("http://localhost:8000"),false));
        server.start();
        HttpClient client = HttpClient.newHttpClient();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/bank?action=session");
            var allowed = client.send(HttpRequest.newBuilder(uri).header("Origin", "http://localhost:8000").GET().build(), HttpResponse.BodyHandlers.ofString());
            check(allowed.statusCode() == 200, "allowed GET");
            check(allowed.headers().firstValue("Access-Control-Allow-Origin").orElse("").equals("http://localhost:8000"), "exact allowed origin");
            check(allowed.headers().firstValue("Access-Control-Allow-Credentials").orElse("").equals("true"), "credentials allowed");
            check(allowed.headers().firstValue("Vary").orElse("").contains("Origin"), "Vary Origin");
            var preflight = client.send(HttpRequest.newBuilder(uri).header("Origin", "http://localhost:8000").header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "content-type").method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            check(preflight.statusCode() == 204 && preflight.body().isEmpty(), "preflight");
            for (String origin : new String[]{"https://evil.example", "null", "http://localhost:8000.evil.example"}) {
                var denied = client.send(HttpRequest.newBuilder(uri).header("Origin", origin).POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
                check(denied.statusCode() == 403, "deny untrusted origin");
                check(denied.headers().firstValue("Access-Control-Allow-Origin").isEmpty(), "no CORS permission on denial");
            }
            var noOrigin = client.send(HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            check(noOrigin.statusCode() == 403, "POST needs origin");
            var invalidMethod = client.send(HttpRequest.newBuilder(uri).header("Origin", "http://localhost:8000").header("Access-Control-Request-Method", "DELETE").method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            check(invalidMethod.statusCode() == 405, "unsupported preflight method");
            var invalidHeader = client.send(HttpRequest.newBuilder(uri).header("Origin", "http://localhost:8000").header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "X-Untrusted").method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            check(invalidHeader.statusCode() == 403, "unsupported preflight header");
            System.out.println("CORS checks passed");
        } finally { server.stop(0); store.close(); }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
