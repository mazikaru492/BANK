package com.example.bank;

import java.io.IOException;
import java.io.UncheckedIOException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Integer-yen educational ledger. The store commits a complete operation or none of it. */
final class BankService {
    static final long MAX = 9007199254740991L;
    static final long SESSION_MS = 8 * 60 * 60 * 1000L;
    private static final int PIN_ITERATIONS = 600000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ZoneId JAPAN = ZoneId.of("Asia/Tokyo");
    private static final String DUMMY_HASH = hashPin("0000");
    private static final long EXTERNAL_TRANSFER_MAX = 9_999_999_999L;
    private static final String PENDING_TRANSFER_MESSAGE = "結果未確定の振込があります。同じ振込内容で再実行してください。";
    private static final String UNKNOWN_TRANSFER_MESSAGE = "振込結果を確定できません。同じ振込内容で再実行すると、二重入金せずに結果を確認できます。";
    private final BankStore store;
    private final Clock clock;
    private final BankServer.ExternalTransfer externalTransfer;
    private final Map<String,Attempt> failures = new LinkedHashMap<>();
    private final Map<String,Attempt> registrations = new LinkedHashMap<>();
    record Result(Map<String,Object> data, String token, boolean clearCookie, int status, PendingTransfer pending) {
        Result(Map<String,Object> data, String token, boolean clearCookie, int status) {
            this(data, token, clearCookie, status, null);
        }
    }
    private record PendingTransfer(String accountId, String id, String sourceBank, String sourceBranch,
                                   String sourceAccount, String sourceName, Map<String,Object> destination,
                                   long amount, String requestId, String fingerprint) {}
    private record Attempt(int count,long expires) {}

    BankService(BankStore store,Clock clock) {
        this(store,clock,null);
    }

    BankService(BankStore store,Clock clock,BankServer.ExternalTransfer externalTransfer) {
        this.store=store; this.clock=clock;
        this.externalTransfer=externalTransfer;
        store.read(root -> { validateState(root); return null; });
    }

    static Map<String,Object> map(Object... values) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<values.length;i+=2) result.put((String)values[i],values[i+1]);
        return result;
    }
    private static BankException error(int status,String message) { return new BankException(status,message); }
    private static Map<String,Object> object(Object value) { return Json.object(value); }
    private static List<Object> array(Object value) { return Json.array(value); }
    private static long integer(Object value,long minimum,String label) {
        if(!(value instanceof Number)) throw error(400,label+"は整数で入力してください。");
        try {
            long number=new BigDecimal(value.toString()).longValueExact();
            if(number<minimum||number>MAX) throw new ArithmeticException();
            return number;
        } catch(ArithmeticException|NumberFormatException e) { throw error(400,label+"が取扱範囲外です。"); }
    }
    private static long number(Object value) { return integer(value,0,"保存データ"); }
    private static long add(long a,long b) {
        long result=Math.addExact(a,b);
        if(result<0||result>MAX) throw error(409,"取扱上限を超えています。");
        return result;
    }
    private static long multiply(long a,long b) {
        try { long value=Math.multiplyExact(a,b); if(value>MAX) throw new ArithmeticException(); return value; }
        catch(ArithmeticException e) { throw error(409,"取扱上限を超えています。"); }
    }
    private static String text(Object value,int max,String label) {
        if(!(value instanceof String)) throw error(400,label+"を入力してください。");
        String s=((String)value).trim();
        if(s.isEmpty()||s.codePointCount(0,s.length())>max||s.codePoints().anyMatch(Character::isISOControl)) throw error(400,label+"が不正です。");
        return s;
    }
    private static String digits(Object value,int length,String label) {
        if(!(value instanceof String)||!((String)value).matches("[0-9]{"+length+"}")) throw error(400,label+"を"+length+"桁で入力してください。");
        return (String)value;
    }
    private static String pin(Object value) { return digits(value,4,"暗証番号"); }
    private static String normalizeName(String value) { return Normalizer.normalize(value,Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]",""); }
    private long now() { return clock.millis(); }
    private String today() { return LocalDate.now(clock.withZone(JAPAN)).toString(); }
    private static String random(int count) { byte[] bytes=new byte[count]; RANDOM.nextBytes(bytes); return HexFormat.of().formatHex(bytes); }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static byte[] derive(String pin,byte[] salt) {
        PBEKeySpec spec=new PBEKeySpec(pin.toCharArray(),salt,PIN_ITERATIONS,256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch(java.security.GeneralSecurityException e) { throw new IllegalStateException("PIN hashing unavailable",e); }
        finally { spec.clearPassword(); }
    }
    private static String hashPin(String value) {
        String salt=random(16);
        return "pbkdf2$"+PIN_ITERATIONS+"$"+salt+"$"+HexFormat.of().formatHex(derive(value,HexFormat.of().parseHex(salt)));
    }
    private static boolean matches(String value,String stored) {
        String[] parts=stored.split("\\$");
        return MessageDigest.isEqual(HexFormat.of().parseHex(parts[3]),derive(value,HexFormat.of().parseHex(parts[2])));
    }
    private synchronized void checkLimit(String client,String accountKey) {
        long time=now(); failures.entrySet().removeIf(e->e.getValue().expires<=time);
        if(failures.size()>=10000||failures.getOrDefault("peer:"+client,new Attempt(0,0)).count>=100
            || failures.getOrDefault("account:"+accountKey,new Attempt(0,0)).count>=10) throw error(429,"暗証番号の確認回数が多すぎます。15分後にお試しください。");
    }
    private synchronized void failed(String client,String accountKey) {
        for(String key:List.of("peer:"+client,"account:"+accountKey)) {
            Attempt a=failures.getOrDefault(key,new Attempt(0,now()+15*60*1000L));
            failures.put(key,new Attempt(a.count+1,a.expires));
        }
    }
    private void verify(Map<String,Object> account,Object supplied,String client) {
        String key=(String)account.get("id"); checkLimit(client,key);
        String value=pin(supplied);
        if(!matches(value,(String)account.get("pinHash"))) { failed(client,key); throw error(401,"暗証番号が違います。"); }
    }
    private synchronized void registrationLimit(String client) {
        registrations.entrySet().removeIf(e->e.getValue().expires<=now());
        Attempt a=registrations.getOrDefault(client,new Attempt(0,now()+15*60*1000L));
        if(a.count>=5||registrations.size()>=10000) throw error(429,"新規登録の回数が多すぎます。15分後にお試しください。");
        registrations.put(client,new Attempt(a.count+1,a.expires));
    }

    Result execute(String method,String action,Map<String,Object> input,String token,String client) {
        Set<String> reads=Set.of("session","history","settings","investment","stocks","statements");
        Set<String> writes=Set.of("register","login","logout","delete-account","balance","deposit","withdraw","transfer","settings","invest-buy","invest-sell","stock-order","stock-cancel","card-entry");
        if(!reads.contains(action)&&!writes.contains(action)) throw error(404,"操作が見つかりません。");
        if(!("GET".equals(method)&&reads.contains(action)||"POST".equals(method)&&writes.contains(action))) throw error(405,"この操作には対応していないメソッドです。");
        Function<Map<String,Object>,Result> work=root->executeIn(root,method,action,input,token,client);
        if("GET".equals(method)&&!Set.of("stocks","investment").contains(action)) return store.read(work);
        if ("transfer".equals(action)) {
            synchronized (store) {
                Result result = store.transact(work);
                return result.pending() == null ? result : sendExternal(result.pending());
            }
        }
        return store.transact(work);
    }

    private Result executeIn(Map<String,Object> root,String method,String action,Map<String,Object> input,String token,String client) {
        Map<String,Object> accounts=object(root.get("accounts")), sessions=object(root.get("sessions"));
        if("register".equals(action)) {
            String name=text(input.get("name"),100,"お名前");
            String kana=Normalizer.normalize(text(input.get("nameKana"),100,"フリガナ"),Normalizer.Form.NFKC);
            StringBuilder normalized=new StringBuilder();
            for(char c:kana.toCharArray()) normalized.append(c>='ぁ'&&c<='ゖ'?(char)(c+0x60):c);
            kana=normalized.toString();
            if(kana.codePointCount(0,kana.length())>100||!kana.matches("[ァ-ヺヽヾー・ ]+")||!kana.matches(".*[ァ-ヺ].*")) throw error(400,"フリガナはカタカナで入力してください。");
            String value=pin(input.get("pin"));
            if(!value.equals(input.get("pinConfirmation"))) throw error(400,"確認用の暗証番号が一致しません。");
            registrationLimit(client);
            String accountNumber;
            Set<String> used=new java.util.HashSet<>();
            for(Object row:accounts.values()) used.add((String)object(row).get("accountNumber"));
            if(used.size()>=9000000) throw error(503,"口座番号を発行できません。");
            do { accountNumber=Integer.toString(1000000+RANDOM.nextInt(9000000)); } while(used.contains(accountNumber));
            Map<String,Object> account=map("id",random(16),"bankCode","0000","branchCode","001","accountNumber",accountNumber,"name",name,"nameKana",kana,
                "balance",0L,"pinHash",hashPin(value),"withdrawalLimit",null,"history",new ArrayList<>(),"entries",new ArrayList<>(),"portfolio",StockEngine.emptyPortfolio(),"legacy",map("quantity",0L,"cost",0L));
            accounts.put((String)account.get("id"),account);
            if(token!=null) sessions.remove(digest(token));
            String next=session(sessions,account);
            return new Result(map("account",publicAccount(account)),next,false,201);
        }
        if("login".equals(action)) {
            String bank=digits(input.get("bankCode"),4,"銀行コード"),branch=digits(input.get("branchCode"),3,"支店コード"),no=digits(input.get("accountNumber"),7,"口座番号"),value=pin(input.get("pin"));
            String key=bank+"/"+branch+"/"+no;
            Map<String,Object> found=null;
            for(Object row:accounts.values()) { Map<String,Object> a=object(row); if(bank.equals(a.get("bankCode"))&&branch.equals(a.get("branchCode"))&&no.equals(a.get("accountNumber"))) found=a; }
            // Coordinate and account-ID limits are both checked to cover login and later PIN checks.
            checkLimit(client,key); if(found!=null) checkLimit(client,(String)found.get("id"));
            boolean valid=matches(value,found==null?DUMMY_HASH:(String)found.get("pinHash"));
            if(found==null||!valid) { failed(client,key); if(found!=null) failedAccount((String)found.get("id")); throw error(401,"口座情報または暗証番号が違います。"); }
            if(token!=null) sessions.remove(digest(token));
            return new Result(map("account",publicAccount(found)),session(sessions,found),false,200);
        }
        if("logout".equals(action)) {
            if(token!=null) sessions.remove(digest(token));
            return new Result(map("ok",true),null,true,200);
        }
        Map<String,Object> account=authenticated(accounts,sessions,token);
        if("session".equals(action)) return ok(map("mode","database","account",account==null?null:publicAccount(account),
            "externalBanks",externalTransfer==null?Map.of():externalTransfer.banks()));
        if(account==null) throw error(401,"ログインが必要です。");
        if (account.get("pendingTransfer") != null && !Set.of("transfer", "withdraw").contains(action)
                && !Set.of("history", "statements", "balance").contains(action)
                && !("settings".equals(action) && "GET".equals(method))) {
            throw error(409, PENDING_TRANSFER_MESSAGE);
        }
        releaseExpiredOrders(root,account);
        switch(action) {
            case "delete-account":
                if(!Boolean.TRUE.equals(input.get("confirmed"))) throw error(400,"削除の確認が必要です。");
                verify(account,input.get("pin"),client);
                accounts.remove(account.get("id"));
                sessions.values().removeIf(value->account.get("id").equals(object(value).get("accountId")));
                return new Result(map("ok",true),null,true,200);
            case "history": {
                List<Object> history=array(account.get("history"));
                List<Object> recent=new ArrayList<>(history.subList(Math.max(0,history.size()-20),history.size()));
                java.util.Collections.reverse(recent);
                return ok(map("history",recent));
            }
            case "balance": case "deposit": case "withdraw": case "transfer": return transaction(accounts,account,action,input,client);
            case "settings":
                if("POST".equals(method)) { verify(account,input.get("pin"),client); Object limit=input.get("limit"); if(!input.containsKey("limit")) throw error(400,"上限額が必要です。"); account.put("withdrawalLimit",limit==null?null:integer(limit,0,"上限額")); }
                return ok(map("settings",settings(account)));
            case "statements": return ok(map("entries",account.get("entries")));
            case "card-entry": return cardEntry(account,input,client);
            case "investment": case "invest-buy": case "invest-sell": return legacy(root,account,action,input,client);
            case "stocks": case "stock-order": case "stock-cancel": return stocks(root,account,action,input,client);
            default: throw error(404,"操作が見つかりません。");
        }
    }
    private synchronized void failedAccount(String key) {
        String id="account:"+key; Attempt a=failures.getOrDefault(id,new Attempt(0,now()+15*60*1000L)); failures.put(id,new Attempt(a.count+1,a.expires));
    }
    private Result ok(Map<String,Object> data) { return new Result(data,null,false,200); }
    private void releaseExpiredOrders(Map<String,Object> root,Map<String,Object> account) {
        if(root.get("market")==null) return;
        long day=number(object(root.get("market")).get("day"));
        for(Object value:array(object(account.get("portfolio")).get("orders"))) {
            var order=object(value);
            if("open".equals(order.get("status"))&&number(order.get("day"))!=day) order.put("status","expired");
        }
    }
    private String session(Map<String,Object> sessions,Map<String,Object> account) {
        sessions.values().removeIf(value->number(object(value).get("expiresAt"))<=now());
        List<String> own=new ArrayList<>();
        for(var entry:sessions.entrySet()) if(account.get("id").equals(object(entry.getValue()).get("accountId"))) own.add(entry.getKey());
        while(own.size()>=20) sessions.remove(own.remove(0));
        String token=random(32); sessions.put(digest(token),map("accountId",account.get("id"),"expiresAt",now()+SESSION_MS)); return token;
    }
    private Map<String,Object> authenticated(Map<String,Object> accounts,Map<String,Object> sessions,String token) {
        if(token==null||!token.matches("[a-f0-9]{64}")) return null;
        Object value=sessions.get(digest(token));
        if(value==null||number(object(value).get("expiresAt"))<=now()) return null;
        Object account=accounts.get(object(value).get("accountId")); return account==null?null:object(account);
    }
    private Map<String,Object> publicAccount(Map<String,Object> account) {
        return map("id",account.get("id"),"bankCode",account.get("bankCode"),"branchCode",account.get("branchCode"),"accountNumber",account.get("accountNumber"),"name",account.get("name"),"nameKana",account.get("nameKana"),"balance",account.get("balance"));
    }
    private Map<String,Object> record(Map<String,Object> account,String kind,long amount,String comment) {
        Map<String,Object> entry=map("id",random(16),"date",today(),"kind",kind,"amount",amount,"balance",account.get("balance"),"comment",comment);
        array(account.get("history")).add(entry); return entry;
    }
    private Result transaction(Map<String,Object> accounts,Map<String,Object> account,String action,Map<String,Object> input,String client) {
        long before=number(account.get("balance"));
        if(!"deposit".equals(action)) verify(account,input.get("pin"),client);
        if("balance".equals(action)) return ok(map("account",publicAccount(account),"receipt",map("kind","残高照会","amount",before,"before",before,"date",clock.instant().toString())));
        long amount=integer(input.get("amount"),1,"金額");
        String requestId = null, fingerprint = null;
        Map<String,Object> requests = null;
        boolean transfer = "transfer".equals(action), withdrawal = "withdraw".equals(action);
        String recipientName = transfer && input.containsKey("recipientName")
            ? text(input.get("recipientName"),255,"振込先名義") : "";
        if (!transfer || input.containsKey("requestId")) {
            if (!(input.get("requestId") instanceof String id)
                    || !id.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")) {
                throw error(400, "取引番号が不正です。画面を再読み込みしてください。");
            }
            requestId = id;
            fingerprint = digest(Json.stringify(transfer
                ? List.of(action, amount, digits(input.get("bankCode"),4,"銀行コード"),
                    digits(input.get("branchCode"),3,"支店コード"), digits(input.get("accountNumber"),7,"口座番号"),
                    normalizeName(recipientName))
                : List.of(action, amount)));
            if (account.get("transactionRequests") != null) {
                requests = object(account.get("transactionRequests"));
                if (requests.containsKey(id)) {
                    var previous = object(requests.get(id));
                    if (!fingerprint.equals(previous.get("fingerprint"))) throw error(409, "この取引番号は別の取引に使用されています。");
                    return ok(map("account", publicAccount(account), "receipt", previous.get("receipt")));
                }
            }
        }
        if (withdrawal && account.get("pendingTransfer") != null) throw error(409, PENDING_TRANSFER_MESSAGE);
        Map<String,Object> destination=null,target=null;
        if(transfer) {
            String bank=digits(input.get("bankCode"),4,"銀行コード"),branch=digits(input.get("branchCode"),3,"支店コード"),no=digits(input.get("accountNumber"),7,"口座番号"),name=recipientName;
            if (account.get("pendingTransfer") != null) {
                var pending = object(account.get("pendingTransfer"));
                var saved = object(pending.get("destination"));
                if (!saved.equals(map("bankCode",bank,"branchCode",branch,"accountNumber",no,"recipientName",name))
                        || amount != number(pending.get("amount"))
                        || (pending.get("requestId") != null && !pending.get("requestId").equals(requestId))) {
                    throw error(409, PENDING_TRANSFER_MESSAGE);
                }
                if (externalTransfer == null) throw error(503,"練習用銀行に接続できません。");
                if (requestId != null && pending.get("requestId") == null) {
                    pending.put("requestId", requestId);
                    pending.put("fingerprint", fingerprint);
                }
                return preparedExternal(account, pending);
            }
            for(Object value:accounts.values()) { Map<String,Object> a=object(value); if(bank.equals(a.get("bankCode"))&&branch.equals(a.get("branchCode"))&&no.equals(a.get("accountNumber"))) target=a; }
            if(target!=null) {
                if(requestId==null) throw error(400, "取引番号が不正です。画面を再読み込みしてください。");
                if(target.get("id").equals(account.get("id"))) throw error(400,"同じ口座への振込はできません。");
                if(!name.isEmpty()&&!normalizeName((String)target.get("name")).equals(normalizeName(name))&&!normalizeName((String)target.get("nameKana")).equals(normalizeName(name))) throw error(400,"振込先の口座名義が一致しません。");
            } else if(bank.equals(account.get("bankCode"))||externalTransfer==null||!externalTransfer.banks().containsKey(bank)) {
                throw error(404,"振込先口座または対応する練習用銀行が見つかりません。");
            }
            destination=map("bankCode",bank,"branchCode",branch,"accountNumber",no,"recipientName",target==null?name:target.get("name"));
        }
        boolean deposit="deposit".equals(action);
        if(!deposit&&amount>before-StockEngine.reservedCash(object(account.get("portfolio")))) throw error(409,"残高が不足しているか、注文で資金が拘束されています。");
        if("withdraw".equals(action)) {
            var limits=settings(account);
            // Daily totals are also returned as exact JavaScript-safe integers.
            if(amount>MAX-number(limits.get("used"))) throw error(409,"1日の累計出金額が取扱上限を超えます。");
            if(limits.get("remaining")!=null&&amount>number(limits.get("remaining"))) throw error(409,"1日の引き出し上限を超えます。");
        }
        long after=add(before,deposit?amount:-amount);
        boolean external=destination!=null&&target==null;
        if(external) {
            if(amount>EXTERNAL_TRANSFER_MAX) throw error(400,"他行振込は9,999,999,999円までです。");
            byte[] bytes = new byte[12];
            RANDOM.nextBytes(bytes);
            String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            var pending = map("id", id, "destination", destination, "amount", amount,
                "requestId", requestId, "fingerprint", fingerprint);
            account.put("pendingTransfer", pending);
            return preparedExternal(account, pending);
        }
        if(target!=null) { target.put("balance",add(number(target.get("balance")),amount)); record(target,"振込入金",amount,"振込元: "+account.get("bankCode")+"/"+account.get("branchCode")+"/"+account.get("accountNumber")); }
        account.put("balance",after);
        String kind=deposit?"入金":"withdraw".equals(action)?"出金":"振込";
        Result result = transactionReceipt(account, kind, amount, before, destination);
        saveReceipt(account, requestId, fingerprint, result);
        return result;
    }

    private void saveReceipt(Map<String,Object> account, String requestId, String fingerprint, Result result) {
        if (requestId == null) return;
        var requests = object(account.computeIfAbsent("transactionRequests", key -> new LinkedHashMap<>()));
        requests.put(requestId, map("fingerprint", fingerprint, "receipt", result.data().get("receipt")));
    }

    private Result preparedExternal(Map<String,Object> account, Map<String,Object> pending) {
        return new Result(null, null, false, 202, new PendingTransfer((String)account.get("id"),
            (String)pending.get("id"), (String)account.get("bankCode"), (String)account.get("branchCode"),
            (String)account.get("accountNumber"), (String)account.get("nameKana"),
            object(pending.get("destination")), number(pending.get("amount")),
            (String)pending.get("requestId"), (String)pending.get("fingerprint")));
    }

    private Result sendExternal(PendingTransfer pending) {
        Map<String,Object> destination = pending.destination();
        try {
            externalTransfer.send(pending.id(), pending.sourceBank(), pending.sourceBranch(), pending.sourceAccount(), pending.sourceName(),
                (String)destination.get("bankCode"), (String)destination.get("branchCode"),
                (String)destination.get("accountNumber"), (String)destination.get("recipientName"), pending.amount());
        } catch (BankServer.TransferRejected e) {
            finishExternal(pending, false);
            throw error(e.status, e.getMessage());
        } catch (IllegalArgumentException e) {
            finishExternal(pending, false);
            throw error(400, e.getMessage());
        } catch (IOException e) {
            throw error(502, UNKNOWN_TRANSFER_MESSAGE);
        }
        return finishExternal(pending, true);
    }

    private Result finishExternal(PendingTransfer pending, boolean credited) {
        try {
            return store.transact(root -> {
                var account = object(object(root.get("accounts")).get(pending.accountId()));
                account.remove("pendingTransfer");
                if (!credited) return null;
                long before = number(account.get("balance"));
                account.put("balance", add(before, -pending.amount()));
                Result result = transactionReceipt(account, "他行振込（練習）", pending.amount(), before, pending.destination());
                saveReceipt(account, pending.requestId(), pending.fingerprint(), result);
                return result;
            });
        } catch (UncheckedIOException e) {
            throw error(502, UNKNOWN_TRANSFER_MESSAGE);
        }
    }

    private Result transactionReceipt(Map<String,Object> account, String kind, long amount, long before, Map<String,Object> destination) {
        Map<String,Object> entry=record(account,kind,amount,destination==null?"":"振込先: "+destination.get("bankCode")+"/"+destination.get("branchCode")+"/"+destination.get("accountNumber"));
        return ok(map("account",publicAccount(account),"receipt",map("id",entry.get("id"),"kind",kind,"amount",amount,"before",before,"date",clock.instant().toString(),"destination",destination)));
    }
    private Map<String,Object> settings(Map<String,Object> account) {
        long used=0; String date=today();
        for(Object row:array(account.get("history"))) { var entry=object(row); if("出金".equals(entry.get("kind"))&&date.equals(entry.get("date"))) used=add(used,number(entry.get("amount"))); }
        Object limit=account.get("withdrawalLimit");
        return map("limit",limit,"used",used,"remaining",limit==null?null:Math.max(0,number(limit)-used),"date",date);
    }
    private Result cardEntry(Map<String,Object> account,Map<String,Object> input,String client) {
        String type=text(input.get("cardType"),30,"カード種類");
        if(!Set.of("virtual-card","physical-card").contains(type)) throw error(400,"カードの種類が不正です。");
        String merchant=text(input.get("merchant"),100,"利用先"),date=text(input.get("date"),10,"利用日");
        try { if(!LocalDate.parse(date).toString().equals(date)||date.compareTo("1900-01-01")<0||date.compareTo(today())>0) throw new IllegalArgumentException(); }
        catch(java.time.DateTimeException|IllegalArgumentException e) { throw error(400,"利用日を今日以前の正しい日付で入力してください。"); }
        long amount=integer(input.get("amount"),1,"利用額");
        verify(account,input.get("pin"),client);
        Map<String,Object> entry=map("id",random(16),"cardType",type,"date",date,"merchant",merchant,"amount",amount,"sample",false);
        array(account.get("entries")).add(entry); return ok(map("entry",entry));
    }
    private Result legacy(Map<String,Object> root,Map<String,Object> account,String action,Map<String,Object> input,String client) {
        Map<String,Object> market=object(root.get("legacyMarket")),holding=object(account.get("legacy"));
        if("investment".equals(action)) {
            if(now()-number(market.get("updatedAt"))>=3000) {
                long price=number(market.get("price")); int basis=RANDOM.nextInt(401)-200;
                price=Math.max(1,Math.min(1000000,price+Math.round(price*basis/10000.0)));
                market.put("price",price); market.put("updatedAt",now()); List<Object> prices=array(market.get("prices")); prices.add(price); while(prices.size()>40) prices.remove(0);
            }
            return ok(map("market",market,"holding",holding));
        }
        verify(account,input.get("pin"),client);
        long quantity=integer(input.get("quantity"),1,"数量"),price=integer(input.get("price"),1,"価格"),before=number(account.get("balance"));
        if(price!=number(market.get("price"))) throw error(409,"価格が変わりました。最新の価格を確認してください。");
        long amount=multiply(price,quantity),owned=number(holding.get("quantity")),cost=number(holding.get("cost")); boolean buy="invest-buy".equals(action);
        if(buy&&amount>before-StockEngine.reservedCash(object(account.get("portfolio")))) throw error(409,"買付可能額が不足しています。");
        if(!buy&&quantity>owned) throw error(409,"保有数量が不足しています。");
        long nextQuantity=add(owned,buy?quantity:-quantity);
        long removed=buy?0:BigInteger.valueOf(cost).multiply(BigInteger.valueOf(quantity)).divide(BigInteger.valueOf(owned)).longValueExact();
        holding.put("quantity",nextQuantity); holding.put("cost",buy?add(cost,amount):cost-removed);
        account.put("balance",add(before,buy?-amount:amount));
        String kind=buy?"投資購入":"投資売却"; var entry=record(account,kind,amount,"MANABI インデックス "+quantity+"口 / "+price+"円");
        return ok(map("account",publicAccount(account),"market",market,"holding",holding,"receipt",map("id",entry.get("id"),"kind",kind,"amount",amount,"before",before,"date",clock.instant().toString())));
    }
    private Result stocks(Map<String,Object> root,Map<String,Object> account,String action,Map<String,Object> input,String client) {
        if(!"stocks".equals(action)) verify(account,input.get("pin"),client);
        if(root.get("market")==null) root.put("market",StockEngine.createMarket(now()));
        Map<String,Object> market=StockEngine.advanceMarket(object(root.get("market")),now());
        try {
            Map<String,Object> result=StockEngine.operate(object(account.get("portfolio")),market,number(account.get("balance")),"stock-order".equals(action)?input:null,"stock-cancel".equals(action)?text(input.get("id"),100,"注文番号"):null,now());
            long running=number(account.get("balance"));
            for(Object row:array(result.get("fills"))) { var fill=object(row); boolean buy="buy".equals(fill.get("side")); long amount=number(fill.get("amount")),fee=number(fill.get("fee")); running=add(running,buy?-amount-fee:amount-fee); account.put("balance",running); record(account,buy?"投資購入":"投資売却",amount,fill.get("symbol")+" "+fill.get("quantity")+"株 / 手数料"+fee+"円"); }
            if(running!=number(result.get("balance"))) throw new IllegalStateException("Stock ledger mismatch");
            account.put("portfolio",result.get("state")); root.put("market",market);
            var legacy=object(account.get("legacy"));
            Map<String,Object> data=map("account",publicAccount(account),"market",market,"portfolio",result.get("state"),"fills",result.get("fills"),"legacy",map("quantity",legacy.get("quantity"),"cost",legacy.get("cost"),"price",object(root.get("legacyMarket")).get("price")));
            if(result.get("order")!=null) data.put("order",result.get("order"));
            return ok(data);
        } catch(StockEngine.StockException e) { throw error(e.status,e.getMessage()); }
    }

    private static void validateState(Map<String,Object> root) {
        try {
            Map<String,Object> accounts=object(root.get("accounts")),sessions=object(root.get("sessions")); Set<String> coordinates=new java.util.HashSet<>();
            for(var entry:accounts.entrySet()) {
                var a=object(entry.getValue()); if(!entry.getKey().equals(a.get("id"))) throw new IllegalArgumentException("account id");
                String key=digits(a.get("bankCode"),4,"銀行コード")+digits(a.get("branchCode"),3,"支店コード")+digits(a.get("accountNumber"),7,"口座番号");
                if(!coordinates.add(key)) throw new IllegalArgumentException("duplicate account");
                text(a.get("name"),100,"お名前"); text(a.get("nameKana"),100,"フリガナ"); number(a.get("balance"));
                if(!(a.get("pinHash") instanceof String)||!((String)a.get("pinHash")).matches("pbkdf2\\$600000\\$[a-f0-9]{32}\\$[a-f0-9]{64}")) throw new IllegalArgumentException("credentials");
                if(a.get("withdrawalLimit")!=null) number(a.get("withdrawalLimit"));
                for(Object row:array(a.get("history"))) { var h=object(row); text(h.get("id"),100,"履歴"); LocalDate.parse((String)h.get("date")); number(h.get("amount")); number(h.get("balance")); text(h.get("kind"),30,"区分"); }
                for(Object row:array(a.get("entries"))) { var card=object(row); integer(card.get("amount"),1,"利用額"); text(card.get("merchant"),100,"利用先"); LocalDate.parse((String)card.get("date")); if(!Set.of("virtual-card","physical-card").contains(card.get("cardType"))) throw new IllegalArgumentException("card type"); }
                var legacy=object(a.get("legacy")); number(legacy.get("quantity")); number(legacy.get("cost"));
                if(!StockEngine.validPortfolio(object(a.get("portfolio")))||StockEngine.reservedCash(object(a.get("portfolio")))>number(a.get("balance"))) throw new IllegalArgumentException("portfolio");
                if (a.get("pendingTransfer") != null) {
                    var pending = object(a.get("pendingTransfer"));
                    var destination = object(pending.get("destination"));
                    long amount = integer(pending.get("amount"), 1, "振込金額");
                    if (!text(pending.get("id"), 16, "振込番号").matches("[A-Za-z0-9_-]{16}")
                            || amount > EXTERNAL_TRANSFER_MAX
                            || amount > number(a.get("balance")) - StockEngine.reservedCash(object(a.get("portfolio")))) {
                        throw new IllegalArgumentException("pending transfer");
                    }
                    digits(destination.get("bankCode"), 4, "銀行コード");
                    digits(destination.get("branchCode"), 3, "支店コード");
                    digits(destination.get("accountNumber"), 7, "口座番号");
                    if (!"".equals(destination.get("recipientName"))) text(destination.get("recipientName"), 255, "振込先名義");
                }
            }
            for(var entry:sessions.entrySet()) { var session=object(entry.getValue()); if(!entry.getKey().matches("[a-f0-9]{64}")||!accounts.containsKey(session.get("accountId"))) throw new IllegalArgumentException("session"); number(session.get("expiresAt")); }
            if(root.get("market")!=null&&!StockEngine.validMarket(object(root.get("market")))) throw new IllegalArgumentException("market");
            var market=object(root.get("legacyMarket")); if(number(market.get("price"))<1) throw new IllegalArgumentException("legacy price"); number(market.get("updatedAt")); for(Object price:array(market.get("prices"))) if(number(price)<1) throw new IllegalArgumentException("legacy history");
        } catch(RuntimeException e) { throw new IllegalStateException("保存データが不正です。バックアップを確認してください。",e); }
    }
}
