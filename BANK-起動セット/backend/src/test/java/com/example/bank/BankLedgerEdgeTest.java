package com.example.bank;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.Duration;
import java.util.Map;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

public class BankLedgerEdgeTest {
    static Map<String,Object> map(Object... args) { return BankService.map(args); }
    static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    static BankService.Result call(BankService s,String method,String action,Map<String,Object> body,String token) {
        if (java.util.Set.of("deposit","withdraw","transfer").contains(action) && !body.containsKey("requestId")) {
            body.put("requestId", java.util.UUID.randomUUID().toString());
        }
        return s.execute(method,action,body,token,"edge-peer");
    }
    static BankService.Result register(BankService s,String name) { return call(s,"POST","register",map("name",name,"nameKana","テスト","pin","1234","pinConfirmation","1234"),null); }
    static long balance(BankService s,String token) { return ((Number)Json.object(call(s,"GET","session",map(),token).data().get("account")).get("balance")).longValue(); }
    static void fails(int status,Runnable work) { try { work.run(); throw new AssertionError("expected "+status); } catch(BankException e) { check(e.status==status,"wrong status "+e.status); } }
    public static void main(String[] args) throws Exception {
        Path directory=Files.createTempDirectory("bank-ledger-edge-");
        Clock clock=Clock.fixed(Instant.parse("2026-11-11T14:59:00Z"),ZoneId.of("Asia/Tokyo"));
        try(BankStore store=new BankStore(directory)) {
            BankService s=new BankService(store,clock);
            var a=register(s,"口座A"); var b=register(s,"口座B"); String ta=a.token(),tb=b.token();
            var aa=Json.object(a.data().get("account"));var ba=Json.object(b.data().get("account"));
            call(s,"POST","deposit",map("amount",1000L),ta); call(s,"POST","deposit",map("amount",1000L),tb);
            var executor=Executors.newFixedThreadPool(4);
            try {
                Callable<Integer> withdraw=()->{try{call(s,"POST","withdraw",map("amount",800L,"pin","1234"),ta);return 1;}catch(BankException e){if(e.status!=409)throw e;return 0;}};
                var outcomes=executor.invokeAll(List.of(withdraw,withdraw));
                check(outcomes.get(0).get()+outcomes.get(1).get()==1,"only one competing withdrawal succeeds");
                check(balance(s,ta)==200,"no overdraft");
                var tasks=new java.util.ArrayList<Callable<Void>>();
                for(int i=0;i<8;i++) {
                    boolean fromA=i%2==0;var to=fromA?ba:aa;String from=fromA?ta:tb;
                    tasks.add(()->{call(s,"POST","transfer",map("amount",10L,"pin","1234","bankCode",to.get("bankCode"),"branchCode",to.get("branchCode"),"accountNumber",to.get("accountNumber"),"recipientName",to.get("name")),from);return null;});
                }
                for(var future:executor.invokeAll(tasks)) future.get();
                check(balance(s,ta)+balance(s,tb)==1200,"opposite transfers conserve funds");
            } finally { executor.shutdownNow(); }
            call(s,"POST","deposit",map("amount",10000L),ta);
            var data=call(s,"GET","stocks",map(),ta).data();var market=Json.object(data.get("market"));var quote=Json.object(Json.object(market.get("quotes")).get("7203"));
            long previous=((Number)quote.get("previousClose")).longValue(),limit=Math.max(1,previous-StockEngine.priceLimit(previous));
            var placed=call(s,"POST","stock-order",map("symbol","7203","side","buy","type","limit","quantity",1L,"unit",1L,"limitPrice",limit,"pin","1234"),ta).data();
            var order=Json.object(placed.get("order")); check("open".equals(order.get("status")),"pending reservation");
            long current=balance(s,ta);
            fails(409,()->call(s,"POST","withdraw",map("amount",current,"pin","1234"),ta));
            fails(409,()->call(s,"POST","invest-buy",map("quantity",10L,"price",1000L,"pin","1234"),ta));
            fails(401,()->call(s,"POST","stock-cancel",map("id",order.get("id"),"pin","0000"),ta));
            call(s,"POST","stock-cancel",map("id",order.get("id"),"pin","1234"),ta);
            call(s,"POST","withdraw",map("amount",current,"pin","1234"),ta);
            check(balance(s,ta)==0,"cancel releases reservation");
            String tc=register(s,"口座C").token();
            call(s,"POST","deposit",map("amount",BankService.MAX),tc);
            call(s,"POST","withdraw",map("amount",BankService.MAX,"pin","1234"),tc);
            call(s,"POST","deposit",map("amount",1L),tc);
            fails(409,()->call(s,"POST","withdraw",map("amount",1L,"pin","1234"),tc));
            check(balance(s,tc)==1,"daily aggregate cap rolls back");
            check(((Number)Json.object(call(s,"GET","settings",map(),tc).data().get("settings")).get("used")).longValue()==BankService.MAX,"settings stays representable");
            BankService nextDay=new BankService(store,Clock.offset(clock,Duration.ofMinutes(2)));
            call(nextDay,"POST","withdraw",map("amount",1L,"pin","1234"),tc);
            check(balance(nextDay,tc)==0,"Tokyo date rollover");
            // Another account can advance the shared market without A opening stocks.
            call(s,"POST","deposit",map("amount",5000L),ta);
            call(s,"POST","stock-order",map("symbol","7203","side","buy","type","limit","quantity",1L,"unit",1L,"limitPrice",limit,"pin","1234"),ta);
            store.transact(state->{var m=Json.object(state.get("market"));m.put("tick",329L);m.put("updatedAt",clock.millis()-3000);state.put("market",StockEngine.advanceMarket(m,clock.millis()));return null;});
            call(s,"POST","withdraw",map("amount",5000L,"pin","1234"),ta);
            check(balance(s,ta)==0,"expired reservations release outside stock screen");
        }
        // Auth must not start on persisted domain corruption, even if JSON itself is valid.
        String persisted=Files.readString(directory.resolve("state.json"));
        var root=Json.object(Json.parse(persisted));var first=Json.object(Json.object(root.get("accounts")).values().iterator().next()); first.put("balance",-1L);
        Files.writeString(directory.resolve("state.json"),Json.stringify(root));
        try(BankStore store=new BankStore(directory)) {
            try { new BankService(store,clock); throw new AssertionError("corrupt account accepted"); }
            catch(IllegalStateException expected) { check(expected.getMessage().contains("保存データ"),"corrupt state diagnostic"); }
        }
        System.out.println("Ledger edge checks passed");
    }
}
