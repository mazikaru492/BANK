package com.example.bank;

import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.math.BigDecimal;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

public final class BankStoreTest {
    private static int assertions;
    @SuppressWarnings("try")
    public static void main(String[] args) throws Exception {
        check(Json.parse("123").equals(123L), "integer");
        check(Json.parse("1.25").equals(new BigDecimal("1.25")), "decimal");
        String nested = "{\"a\":[true,null,\"日本語😀\",-12,1.5]}";
        check(Json.stringify(Json.parse(nested)).equals(nested), "roundtrip");
        for (String bad : List.of("{\"a\":1,\"a\":2}", "[1,]", "01", "+1", "1.", "1e", "NaN", "true false", "\"\\uD800\"", "\"\uDC00\"", "{\"a\":null,\"a\":1}")) {
            fails(() -> Json.parse(bad), "bad JSON " + bad);
        }
        fails(() -> Json.parse("[".repeat(130) + "0" + "]".repeat(130)), "depth");
        fails(() -> Json.stringify(Double.NaN), "nonfinite");
        fails(() -> Json.stringify("\uD800"), "invalid string UTF");
        fails(() -> Json.object(List.of()), "object type");
        fails(() -> Json.array(Map.of()), "array type");
        fails(() -> Json.stringify(Map.of(1,"bad")), "non-string object key");
        Path dir = Files.createTempDirectory("bank-store-test-");
        try (BankStore store = new BankStore(dir)) {
            check(store.read(r -> r.get("version")).equals(1L), "initial version");
            fails(() -> { try (BankStore second = new BankStore(dir)) {} catch(IOException ex) { throw new UncheckedIOException(ex); } }, "exclusive process lock");
            store.transact(r -> { Json.object(r.get("accounts")).put("a", new LinkedHashMap<>(Map.of("balance", 10L))); return null; });
            fails(() -> store.transact(r -> { Json.object(r.get("accounts")).clear(); throw new IllegalArgumentException("rollback"); }), "callback rollback");
            check(store.read(r -> Json.object(r.get("accounts")).size()) == 1, "rollback preserved");
            Map<String,Object> snapshot = store.read(r -> r);
            snapshot.clear();
            check(store.read(r -> r.containsKey("accounts")), "read isolation");
            Map<String,Object> result = store.transact(r -> r);
            result.clear();
            check(store.read(r -> r.containsKey("accounts")), "result isolation");
            AtomicReference<Map<String,Object>> leaked = new AtomicReference<>();
            store.transact(r -> { leaked.set(r); return null; });
            leaked.get().clear();
            check(store.read(r -> r.containsKey("accounts")), "callback isolation");
            ExecutorService executor = Executors.newFixedThreadPool(4);
            try {
                List<Future<?>> increments = new ArrayList<>();
                for (int i=0;i<20;i++) increments.add(executor.submit(() -> store.transact(r -> {
                    Map<String,Object> account=Json.object(Json.object(r.get("accounts")).get("a"));
                    account.put("balance",((Number)account.get("balance")).longValue()+1); return null;
                })));
                for (Future<?> increment:increments) increment.get();
                check(store.read(r -> Json.object(Json.object(r.get("accounts")).get("a")).get("balance")).equals(30L), "concurrent increments");
            } finally { executor.shutdownNow(); }
            Path file = dir.resolve("state.json");
            store.transact(r -> {
                Json.object(r.get("accounts")).put("b",new LinkedHashMap<>(Map.of("balance",20L,"name","quote \" comma , braces {} 日本語")));
                return null;
            });
            String saved = Files.readString(file);
            Map<String,Object> persistedAccounts=Json.object(Json.object(Json.parse(saved)).get("accounts"));
            check(persistedAccounts.size()==2 && persistedAccounts.keySet().containsAll(List.of("a","b")),"second registration retains first on disk");
            check(saved.contains("\n    \"a\": {") && saved.contains("\n    \"b\": {"),"accounts start on separate indented lines");
            check(Json.object(persistedAccounts.get("b")).get("name").equals("quote \" comma , braces {} 日本語"),"format preserves string contents");
            Files.delete(file);
            Files.createDirectory(file);
            fails(() -> store.transact(r -> { Json.object(r.get("accounts")).clear(); return null; }), "failed persistence");
            check(store.read(r -> Json.object(r.get("accounts")).size()) == 2, "disk rollback");
            Files.delete(file);
            Files.writeString(file,saved);
        }
        try (BankStore reload = new BankStore(dir)) {
            check(reload.read(r -> Json.object(r.get("accounts")).size()) == 2, "reload keeps both accounts");
            check(reload.read(r -> Json.object(Json.object(r.get("accounts")).get("a")).get("balance")).equals(30L),"first account balance retained after restart");
        }
        for (String bad : List.of("garbage", "{}", "{\"version\":2,\"accounts\":{},\"sessions\":{},\"market\":null,\"legacyMarket\":{}}", "{\"version\":1,\"accounts\":[],\"sessions\":{},\"market\":null,\"legacyMarket\":{}}")) {
            Files.writeString(dir.resolve("state.json"),bad);
            fails(() -> { try (BankStore badStore = new BankStore(dir)) {} catch(IOException ex) { throw new UncheckedIOException(ex); } }, "corrupt state");
        }
        Files.write(dir.resolve("state.json"), new byte[]{(byte)0xc3,(byte)0x28});
        fails(() -> { try (BankStore badStore = new BankStore(dir)) {} catch(IOException ex) { throw new UncheckedIOException(ex); } }, "invalid UTF8");
        System.out.println("BankStoreTest: " + assertions + " assertions passed");
    }
    private static void check(boolean ok,String message) { assertions++; if(!ok) throw new AssertionError(message); }
    private static void fails(Runnable action,String message) { assertions++; try { action.run(); } catch(RuntimeException expected) { return; } throw new AssertionError(message); }
}
