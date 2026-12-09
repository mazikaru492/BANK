package com.example.bank;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Callable;

public class BankServiceTest {
    private static Map<String,Object> map(Object... values) {
        var result = new java.util.LinkedHashMap<String,Object>();
        for (int i=0;i<values.length;i+=2) result.put((String)values[i],values[i+1]);
        return result;
    }
    private static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    private static void fails(int status,Runnable work) {
        try { work.run(); throw new AssertionError("expected " + status); }
        catch(BankException e) { check(e.status == status,"status " + e.status + ":" + e.getMessage()); }
    }
    private static BankService.Result call(BankService service,String method,String action,Map<String,Object> input,String token) {
        if (java.util.Set.of("deposit","withdraw","transfer").contains(action) && !input.containsKey("requestId")) {
            input = new java.util.LinkedHashMap<>(input);
            input.put("requestId", java.util.UUID.randomUUID().toString());
        }
        return service.execute(method,action,input,token,"test-client");
    }
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("bank-service-test-");
        Clock clock = Clock.fixed(Instant.parse("2026-11-11T10:00:00Z"),ZoneId.of("Asia/Tokyo"));
        String savedToken, aId;
        try(BankStore store = new BankStore(directory)) {
            BankService service = new BankService(store,clock);
            check(call(service,"GET","session",map(),null).data().get("account") == null,"initially logged out");
            fails(401,()->call(service,"GET","history",map(),null));
            var registration = call(service,"POST","register",map("name","田中 太郎","nameKana","タナカ タロウ","pin","1234","pinConfirmation","1234"),null);
            String aToken = registration.token();
            var a = Json.object(registration.data().get("account"));
            aId = (String)a.get("id");
            check("0401".equals(a.get("bankCode")), "registered bank code is 0401");
            check(((Number)a.get("balance")).longValue()==0,"zero initial balance");
            check(!Json.stringify(registration.data()).contains("pinHash"),"credentials not exposed");
            check(!Files.readString(directory.resolve("state.json")).contains(aToken),"token not stored raw");
            check(call(service,"GET","session",map(),aToken).data().get("account") != null,"session active");
            var bReg = call(service,"POST","register",map("name","山田 花子","nameKana","ヤマダ ハナコ","pin","5678","pinConfirmation","5678"),null);
            String bToken = bReg.token(); var b=Json.object(bReg.data().get("account"));
            fails(401,()->call(service,"POST","login",map("bankCode",a.get("bankCode"),"branchCode",a.get("branchCode"),"accountNumber",a.get("accountNumber"),"pin","0000"),null));
            var deposit=map("amount",10000L,"requestId",java.util.UUID.randomUUID().toString());
            var depositReceipt=call(service,"POST","deposit",deposit,aToken).data().get("receipt");
            check(depositReceipt.equals(call(service,"POST","deposit",deposit,aToken).data().get("receipt")),"deposit retry uses its original receipt");
            fails(409,()->call(service,"POST","deposit",map("amount",10001L,"requestId",deposit.get("requestId")),aToken));
            fails(400,()->call(service,"POST","deposit",map("amount",1.5),aToken));
            fails(400,()->call(service,"POST","deposit",map("amount","50"),aToken));
            fails(401,()->call(service,"POST","withdraw",map("amount",1L,"pin","0000"),aToken));
            call(service,"POST","settings",map("limit",2000L,"pin","1234"),aToken);
            var withdrawal = map("amount",1000L,"pin","1234","requestId","9a1f40c3-f782-40a1-bceb-4c464cd2543e");
            fails(400,()->service.execute("POST","withdraw",map("amount",1000L,"pin","1234"),aToken,"test-client"));
            var firstWithdrawal = call(service,"POST","withdraw",withdrawal,aToken);
            check(firstWithdrawal.data().get("receipt").equals(call(service,"POST","withdraw",withdrawal,aToken).data().get("receipt")),
                "a withdrawal retry returns the original receipt");
            fails(409,()->call(service,"POST","withdraw",map("amount",1500L,"pin","1234"),aToken));
            var transfer=map("amount",3000L,"pin","1234","bankCode",b.get("bankCode"),"branchCode",b.get("branchCode"),"accountNumber",b.get("accountNumber"));
            transfer.put("requestId","0981f276-dcb5-47cc-830a-06c21067e952");
            var firstTransfer = call(service,"POST","transfer",transfer,aToken);
            check(firstTransfer.data().get("receipt").equals(call(service,"POST","transfer",transfer,aToken).data().get("receipt")),
                "a transfer retry returns the original receipt");
            check(balance(service,aToken)==6000 && balance(service,bToken)==3000,"both transfer balances");
            var bad=map();bad.putAll(transfer);bad.put("recipientName","別人");
            fails(409,()->call(service,"POST","transfer",bad,aToken));
            bad.remove("requestId");
            fails(400,()->call(service,"POST","transfer",bad,aToken));
            check(balance(service,aToken)==6000 && balance(service,bToken)==3000,"failed transfer rolled back");
            var sentIds = new java.util.ArrayList<String>();
            BankServer.ExternalTransfer receivingBank = new BankServer.ExternalTransfer() {
                public Map<String,String> banks() { return Map.of("0001","試験銀行"); }
                public void send(String id,String sourceBank,String sourceBranch,String sourceAccount,String sourceName,
                                 String bank,String branch,String account,String recipient,long amount) throws IOException {
                    sentIds.add(id);
                    check(recipient.isEmpty(), "external transfer accepts omitted recipient name");
                    if (sentIds.size() == 1) throw new IOException("No receipt from receiving bank");
                    throw new BankServer.TransferRejected(404, "Recipient not found");
                }
            };
            BankService unavailableBank = new BankService(store,clock,receivingBank);
            String stateBeforeExternal = Files.readString(directory.resolve("state.json"));
            var external = map("bankCode","0001","branchCode","001","accountNumber","1234567",
                "amount",100L,"pin","1234","requestId",java.util.UUID.randomUUID().toString());
            fails(502,()->call(unavailableBank,"POST","transfer",external,aToken));
            check(balance(unavailableBank,aToken)==6000,"no debit without an external acknowledgement");
            fails(409,()->call(unavailableBank,"POST","withdraw",map("amount",100L,"pin","1234"),aToken));
            var newTransfer = new java.util.LinkedHashMap<>(transfer);
            newTransfer.remove("requestId");
            fails(409,()->call(unavailableBank,"POST","transfer",newTransfer,aToken));
            BankService restarted = new BankService(store,clock,receivingBank);
            fails(404,()->call(restarted,"POST","transfer",external,aToken));
            check(sentIds.size()==2 && sentIds.get(0).equals(sentIds.get(1)), "retries use the persisted transfer ID");
            check(stateBeforeExternal.equals(Files.readString(directory.resolve("state.json"))),
                "no saved ledger changes after definitive rejection");
            fails(400,()->call(service,"POST","card-entry",map("cardType","virtual-card","date","2026-02-30","merchant","書店","amount",100L),aToken));
            var cardEntry=map("cardType","virtual-card","date","2026-11-11","merchant","書店","amount",100L,"pin","0000");
            fails(401,()->call(service,"POST","card-entry",cardEntry,aToken));
            cardEntry.put("pin","1234");
            call(service,"POST","card-entry",cardEntry,aToken);
            check(Json.array(call(service,"GET","statements",map(),aToken).data().get("entries")).size()==1,"entry stored");
            check(Json.array(call(service,"GET","statements",map(),bToken).data().get("entries")).isEmpty(),"entry isolation");
            check(balance(service,aToken)==6000,"card records do not deduct balance");
            var investment=call(service,"GET","investment",map(),aToken);
            long price=((Number)Json.object(investment.data().get("market")).get("price")).longValue();
            call(service,"POST","invest-buy",map("pin","1234","quantity",1L,"price",price),aToken);
            call(service,"POST","invest-sell",map("pin","1234","quantity",1L,"price",price),aToken);
            check(balance(service,aToken)==6000,"legacy investment round trip");
            var stocks=call(service,"GET","stocks",map(),aToken);
            check(Json.object(stocks.data().get("market")).containsKey("quotes"),"stock market");
            var pool=Executors.newFixedThreadPool(4);
            try {
                var tasks = new java.util.ArrayList<Callable<Void>>();
                for(int i=0;i<12;i++) tasks.add(()->{call(service,"POST","deposit",map("amount",1L),aToken);return null;});
                for(var future:pool.invokeAll(tasks)) future.get();
            } finally { pool.shutdownNow(); }
            check(balance(service,aToken)==6012,"concurrent updates serialized");
            fails(409,()->call(service,"POST","deposit",map("amount",9007199254740991L),aToken));
            check(balance(service,aToken)==6012,"overflow rollback");
            call(service,"POST","logout",map(),aToken);
            fails(401,()->call(service,"GET","history",map(),aToken));
            var logged=call(service,"POST","login",map("bankCode",a.get("bankCode"),"branchCode",a.get("branchCode"),"accountNumber",a.get("accountNumber"),"pin","1234"),null);
            savedToken=logged.token();
            fails(400,()->call(service,"POST","delete-account",map("pin","5678","confirmed",false),bToken));
            call(service,"POST","delete-account",map("pin","5678","confirmed",true),bToken);
            fails(401,()->call(service,"GET","history",map(),bToken));
            check(!store.read(root->Json.object(root.get("accounts")).containsKey(b.get("id"))),"account deleted");
        }
        try(BankStore store = new BankStore(directory)) {
            BankService service=new BankService(store,clock);
            check(balance(service,savedToken)==6012,"restart balance/session persistence");
            var replay = call(service,"POST","withdraw",map("amount",1000L,"pin","1234","requestId","9a1f40c3-f782-40a1-bceb-4c464cd2543e"),savedToken);
            check(Json.object(replay.data().get("receipt")).get("before").equals(10000L) && balance(service,savedToken)==6012,
                "withdrawal retries after restart do not change the current balance");
            BankService later=new BankService(store,Clock.offset(clock,java.time.Duration.ofHours(9)));
            check(call(later,"GET","session",map(),savedToken).data().get("account")==null,"session expires");
            fails(401,()->call(later,"GET","history",map(),savedToken));
            check(store.read(root->Json.object(root.get("accounts")).containsKey(aId)),"expiry does not delete account");
        }
        System.out.println("Bank service checks passed");
    }
    private static long balance(BankService service,String token) {
        return ((Number)Json.object(call(service,"GET","session",map(),token).data().get("account")).get("balance")).longValue();
    }
}
