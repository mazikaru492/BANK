package com.example.bank;

import java.nio.file.*;
import java.time.Clock;
import java.util.Map;

public final class ReadableJsonTest {
    static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("bank-readable-test-");
        String compact; Map<String,Object> first;
        try(BankStore store=new BankStore(dir)) {
            BankService service=new BankService(store,Clock.systemUTC());
            first=service.execute("POST","register",BankService.map("name","first","nameKana","テスト","pin","1234","pinConfirmation","1234"),null,"test").data();
            service.execute("POST","register",BankService.map("name","second","nameKana","テスト","pin","5678","pinConfirmation","5678"),null,"test");
            compact=store.read(Json::stringify);
            try { ReadableJson.format(dir); throw new AssertionError("active server lock not respected"); }
            catch(java.io.IOException expected) { }
        }
        Files.writeString(dir.resolve("state.json"),compact);
        Path backup=ReadableJson.format(dir);
        String pretty=Files.readString(dir.resolve("state.json"));
        check(Files.readString(backup).equals(compact),"exact backup");
        check(Json.parse(pretty).equals(Json.parse(compact)),"every value preserved");
        check(pretty.lines().count()>20,"multiline");
        check(Json.object(Json.object(Json.parse(pretty)).get("accounts")).size()==2,"both accounts preserved");
        try(BankStore store=new BankStore(dir)) {
            BankService service=new BankService(store,Clock.systemUTC());
            Map<String,Object> a=Json.object(first.get("account"));
            check(service.execute("POST","login",BankService.map("bankCode",a.get("bankCode"),"branchCode",a.get("branchCode"),"accountNumber",a.get("accountNumber"),"pin","1234"),null,"test").token()!=null,"first account still logs in");
            check(Files.readString(dir.resolve("state.json")).lines().count()>20,"future saves remain multiline");
        }
        Path missing=dir.resolve("missing");
        try { ReadableJson.format(missing); throw new AssertionError("missing state accepted"); }
        catch(java.io.IOException expected) { check(!Files.exists(missing),"missing state not initialized"); }
        System.out.println("Readable JSON backup, lock, two accounts and future save checks passed");
    }
}
