package com.example.bank;

import java.util.*;
import java.math.BigInteger;
import java.math.BigDecimal;
import java.util.concurrent.ThreadLocalRandom;

/** Server-owned educational stock market and isolated portfolio transactions. */
final class StockEngine {
    static final long MAX = 9007199254740991L;
    static final class StockException extends RuntimeException {
        public final int status;
        StockException(String message, int status) { super(message); this.status=status; }
    }
    private static StockException fail(String message) { return new StockException(message,400); }
    private static StockException conflict(String message) { return new StockException(message,409); }
    @SuppressWarnings("unchecked") static Map<String,Object> map(Object value) { return (Map<String,Object>)value; }
    @SuppressWarnings("unchecked") static List<Object> list(Object value) { return (List<Object>)value; }
    static long number(Object value) {
        if (!(value instanceof Number n)) throw fail("整数を指定してください。");
        long v;
        try { v=n instanceof BigDecimal decimal?decimal.longValueExact():n instanceof BigInteger integer?integer.longValueExact():n.longValue(); }
        catch(ArithmeticException e){throw fail("整数の上限を超えています。");}
        double d=n.doubleValue();
        if (!Double.isFinite(d)||d!=v||v < -MAX||v>MAX) throw fail("整数の上限を超えています。");
        return v;
    }
    static long positive(Object value) { long v=number(value);if(v<1)throw fail("1以上の整数を指定してください。");return v; }
    static long safe(long value) { if(value<0||value>MAX)throw fail("取引上限を超えています。");return value; }
    static long signed(long value) { if(value < -MAX||value>MAX)throw fail("取引上限を超えています。");return value; }
    static long multiply(long a,long b) { try{return safe(Math.multiplyExact(a,b));}catch(ArithmeticException e){throw fail("取引上限を超えています。");} }
    static Map<String,Object> obj(Object... pairs) { var m=new LinkedHashMap<String,Object>(); for(int i=0;i<pairs.length;i+=2)m.put((String)pairs[i],pairs[i+1]);return m; }
    static Object copy(Object value) {
        if(value instanceof Map<?,?> m){var c=new LinkedHashMap<String,Object>();m.forEach((k,v)->c.put((String)k,copy(v)));return c;}
        if(value instanceof List<?> l){var c=new ArrayList<Object>();l.forEach(v->c.add(copy(v)));return c;}
        return value;
    }
    static long feeFor(long amount) { return Math.max(1,(amount+1999)/2000); }
    static long priceLimit(long base) {
        long[][] limits={{100,30},{200,50},{500,80},{700,100},{1000,150},{1500,300},{2000,400},{3000,500},{5000,700},{7000,1000},{10000,1500},{15000,3000},{20000,4000},{30000,5000},{50000,7000},{70000,10000},{100000,15000},{150000,30000},{200000,40000},{300000,50000},{500000,70000},{700000,100000},{1000001,150000}};
        for(var limit:limits)if(base<limit[0])return limit[1];return 150000;
    }
    static Long bookPrice(Map<String,Object> quote, boolean buy) {
        long p=number(quote.get("price")),prev=number(quote.get("previousClose")),low=Math.max(1,prev-priceLimit(prev)), high=Math.min(1000000,prev+priceLimit(prev));
        if(buy?p==high:p==low)return null;
        long spread=Math.max(1,Math.round(p*.0007));return buy?Math.min(high,p+spread):Math.max(low,p-spread);
    }
    static Map<String,Object> emptyPortfolio() { return obj("version",1L,"holdings",obj(),"orders",new ArrayList<>(),"realized",0L); }
    static Map<String,Object> createMarket(long now) {
        var market=obj("version",1L,"day",1L,"tick",0L,"updatedAt",now,"news",new ArrayList<>(List.of(obj("day",1L,"tick",0L,"text","練習市場が開始。価格・出来高・ニュースはすべて架空です。"))),"quotes",obj());
        for(var c:StockCatalog.COMPANIES){long p=c.initialPrice();map(market.get("quotes")).put(c.id(),obj("price",p,"previousClose",p,"open",p,"high",p,"low",p,"volume",0L,"candles",new ArrayList<>(List.of(obj("open",p,"high",p,"low",p,"close",p,"volume",0L,"day",1L,"tick",0L)))));}
        for(int i=0;i<24;i++)market=advanceMarket(market,now+(i+1)*3000);
        market.put("updatedAt",now);return market;
    }
    static Map<String,Object> advanceMarket(Map<String,Object> value,long now) {
        if(now-number(value.get("updatedAt"))<3000)return map(copy(value));
        var m=map(copy(value));boolean nextDay=number(m.get("tick"))>=329;long day=safe(number(m.get("day"))+(nextDay?1:0)),tick=nextDay?0:number(m.get("tick"))+1;
        m.put("day",day);m.put("tick",tick);m.put("updatedAt",now);
        var r=ThreadLocalRandom.current();double common=(r.nextDouble()-.5)*.003;
        var sectors=new LinkedHashMap<String,Double>();for(var c:StockCatalog.COMPANIES)sectors.computeIfAbsent(c.sector(),s->(r.nextDouble()-.5)*.004);
        String event=tick%20==0?StockCatalog.COMPANIES.get(r.nextInt(StockCatalog.COMPANIES.size())).sector():null;
        double shock=event==null?0:(r.nextBoolean()?1:-1)*(.008+r.nextDouble()*.018);
        if(event!=null){var news=list(m.get("news"));news.add(0,obj("day",day,"tick",tick,"text","【架空ニュース】"+event+"業界の需要見通しが"+(shock>0?"改善":"悪化")+"。関連銘柄に"+(shock>0?"買い":"売り")+"が広がる。"));while(news.size()>5)news.remove(news.size()-1);}
        for(var c:StockCatalog.COMPANIES){var q=map(map(m.get("quotes")).get(c.id()));long open=number(q.get("price"));
            if(nextDay){q.put("previousClose",open);q.put("open",open);q.put("high",open);q.put("low",open);q.put("volume",0L);}
            long prev=number(q.get("previousClose")),low=Math.max(1,prev-priceLimit(prev)),high=Math.min(1000000,prev+priceLimit(prev));
            double move=common+sectors.get(c.sector())+(r.nextDouble()-.5)*c.volatility()+(c.sector().equals(event)?shock:0);
            long close=Math.max(low,Math.min(high,Math.round(open*(1+move)))),wick=Math.max(1,Math.round(open*r.nextDouble()*c.volatility()*.25));
            long volume=(10+r.nextInt(300)+Math.round(Math.abs(move)*20000))*100;
            var candle=obj("open",open,"close",close,"high",Math.min(high,Math.max(open,close)+wick),"low",Math.max(low,Math.min(open,close)-wick),"volume",volume,"day",day,"tick",tick);
            q.put("price",close);q.put("high",Math.max(number(q.get("high")),number(candle.get("high"))));q.put("low",Math.min(number(q.get("low")),number(candle.get("low"))));q.put("volume",safe(number(q.get("volume"))+volume));
            var candles=list(q.get("candles"));candles.add(candle);while(candles.size()>90)candles.remove(0);
        }return m;
    }
    static long reservedCash(Map<String,Object> state) {
        long total=0;for(Object v:list(state.get("orders"))){var o=map(v);if("open".equals(o.get("status"))&&"buy".equals(o.get("side"))){long amount=multiply(positive(o.get("limitPrice")),positive(o.get("quantity")));total=safe(total+safe(amount+feeFor(amount)));}}return total;
    }
    static long reservedShares(Map<String,Object> state,String symbol) {
        long total=0;for(Object v:list(state.get("orders"))){var o=map(v);if("open".equals(o.get("status"))&&"sell".equals(o.get("side"))&&symbol.equals(o.get("symbol")))total=safe(total+positive(o.get("quantity")));}return total;
    }
    private static long nonnegative(Object value) { return safe(number(value)); }
    static boolean validPortfolio(Map<String,Object> state) {
        try {
            if (number(state.get("version"))!=1) return false;
            number(state.get("realized"));
            for (var entry:map(state.get("holdings")).entrySet()) {
                if(!StockCatalog.contains(entry.getKey()))return false;
                var h=map(entry.getValue());long q=nonnegative(h.get("quantity")),cost=nonnegative(h.get("cost"));
                if(q==0&&cost!=0)return false;
            }
            var orders=list(state.get("orders"));if(orders.size()>200)return false;
            var ids=new HashSet<String>();int open=0;
            for(Object value:orders){var o=map(value);
                if(!(o.get("symbol") instanceof String symbol)||!StockCatalog.contains(symbol)||!(o.get("id") instanceof String id)||id.isEmpty()||!ids.add(id))return false;
                if(!List.of("buy","sell").contains(o.get("side"))||!List.of("market","limit").contains(o.get("type"))||!List.of("open","filled","cancelled","expired").contains(o.get("status")))return false;
                long q=positive(o.get("quantity")),unit=positive(o.get("unit")),limit=nonnegative(o.get("limitPrice"));
                if(q>100000||(unit!=1&&unit!=100)||q%unit!=0||positive(o.get("day"))<1)return false;
                nonnegative(o.get("createdAt"));
                if(o.containsKey("budget")&&(!"buy".equals(o.get("side"))||positive(o.get("budget"))<1))return false;
                if("limit".equals(o.get("type"))?(limit<1||limit>1000000):limit!=0)return false;
                if("open".equals(o.get("status"))){
                    if(!"limit".equals(o.get("type")))return false;
                    if("buy".equals(o.get("side"))&&o.containsKey("budget")){
                        long maximum=multiply(limit,q);
                        if(safe(maximum+feeFor(maximum))>positive(o.get("budget")))return false;
                    }
                    open++;
                }
                if("filled".equals(o.get("status"))){long price=positive(o.get("price")),amount=nonnegative(o.get("amount")),fee=positive(o.get("fee"));if(price>1000000||multiply(price,q)!=amount||feeFor(amount)!=fee)return false;if(o.containsKey("budget")&&safe(amount+fee)>positive(o.get("budget")))return false;nonnegative(o.get("filledAt"));number(o.get("profit"));}
            }
            if(open>50)return false;
            reservedCash(state);
            for(String symbol:map(state.get("holdings")).keySet())if(reservedShares(state,symbol)>number(map(map(state.get("holdings")).get(symbol)).get("quantity")))return false;
            for(Object value:orders){var o=map(value);if("open".equals(o.get("status"))&&"sell".equals(o.get("side"))&&!map(state.get("holdings")).containsKey(o.get("symbol")))return false;}
            return true;
        }catch(RuntimeException e){return false;}
    }
    static boolean validMarket(Map<String,Object> market) {
        try {
            if(number(market.get("version"))!=1||positive(market.get("day"))<1||nonnegative(market.get("tick"))>329)return false;
            nonnegative(market.get("updatedAt"));
            var news=list(market.get("news"));if(news.size()>5)return false;
            for(Object value:news){var item=map(value);positive(item.get("day"));if(nonnegative(item.get("tick"))>329||!(item.get("text") instanceof String))return false;}
            var quotes=map(market.get("quotes"));if(quotes.size()!=StockCatalog.COMPANIES.size())return false;
            for(var c:StockCatalog.COMPANIES){var q=map(quotes.get(c.id()));
                for(String key:List.of("price","previousClose","open","high","low"))if(positive(q.get(key))>1000000)return false;
                long previous=number(q.get("previousClose")),dailyLow=Math.max(1,previous-priceLimit(previous)),dailyHigh=Math.min(1000000,previous+priceLimit(previous));
                for(String key:List.of("price","open","high","low"))if(number(q.get(key))<dailyLow||number(q.get(key))>dailyHigh)return false;
                if(number(q.get("low"))>Math.min(number(q.get("open")),number(q.get("price")))||number(q.get("high"))<Math.max(number(q.get("open")),number(q.get("price"))))return false;
                nonnegative(q.get("volume"));var candles=list(q.get("candles"));if(candles.isEmpty()||candles.size()>90)return false;
                for(Object value:candles){var b=map(value);for(String key:List.of("open","high","low","close"))if(positive(b.get(key))>1000000)return false;
                    nonnegative(b.get("volume"));positive(b.get("day"));if(nonnegative(b.get("tick"))>329||number(b.get("low"))>Math.min(number(b.get("open")),number(b.get("close")))||number(b.get("high"))<Math.max(number(b.get("open")),number(b.get("close"))))return false;
                }
            }return true;
        }catch(RuntimeException e){return false;}
    }
    private static long fill(Map<String,Object> state,Map<String,Object> order,long price,long balance,long now) {
        long quantity=positive(order.get("quantity")),amount=multiply(price,quantity),fee=feeFor(amount),cost=safe(amount+fee);boolean buy="buy".equals(order.get("side"));String symbol=(String)order.get("symbol");
        var holdings=map(state.get("holdings"));var h=map(holdings.getOrDefault(symbol,obj("quantity",0L,"cost",0L)));long held=number(h.get("quantity")),basis=number(h.get("cost"));
        if(buy&&cost>balance)throw conflict("買付可能額が不足しています。");
        if(buy&&order.containsKey("budget")&&cost>positive(order.get("budget")))throw conflict("手数料を含む買付額が投資金額を超えています。");
        if(!buy&&quantity>held)throw conflict("保有株数が不足しています。");
        long removed=buy?0:quantity==held?basis:BigInteger.valueOf(basis).multiply(BigInteger.valueOf(quantity)).divide(BigInteger.valueOf(held)).longValueExact();
        long profit=buy?0:amount-fee-removed;long nextBalance=safe(balance+(buy?-cost:amount-fee));
        holdings.put(symbol,obj("quantity",safe(held+(buy?quantity:-quantity)),"cost",safe(buy?basis+cost:basis-removed)));
        state.put("realized",signed(number(state.get("realized"))+profit));order.putAll(obj("status","filled","price",price,"amount",amount,"fee",fee,"filledAt",now,"profit",profit));return nextBalance;
    }
    static Map<String,Object> operate(Map<String,Object> portfolio,Map<String,Object> market,long balance,Map<String,Object> input,String cancelId,long now) {
        safe(balance);var state=map(copy(portfolio));var orders=list(state.get("orders"));var fills=new ArrayList<Object>();var quotes=map(market.get("quotes"));
        for(Object v:orders){var o=map(v);if(!"open".equals(o.get("status")))continue;
            if(number(o.get("day"))!=number(market.get("day"))){o.put("status","expired");continue;}
            boolean buy="buy".equals(o.get("side"));Long price=bookPrice(map(quotes.get(o.get("symbol"))),buy);long limit=number(o.get("limitPrice"));
            if(price==null||(buy?price>limit:price<limit))continue;
            long amount=multiply(price,positive(o.get("quantity")));if(buy&&safe(amount+feeFor(amount))>balance){o.put("status","cancelled");continue;}
            balance=fill(state,o,price,balance,now);fills.add(o);
        }
        if(cancelId!=null){Map<String,Object> found=null;for(Object v:orders){var o=map(v);if(cancelId.equals(o.get("id"))&&"open".equals(o.get("status"))){found=o;break;}}if(found==null)throw conflict("取消できる未約定注文が見つかりません。");found.put("status","cancelled");}
        Map<String,Object> order=null;
        if(input!=null){String symbol=input.get("symbol") instanceof String s?s:"",side=input.get("side") instanceof String s?s:"",type=input.get("type") instanceof String s?s:"";
            if(!StockCatalog.contains(symbol))throw fail("銘柄が不正です。");if(!List.of("buy","sell").contains(side)||!List.of("market","limit").contains(type))throw fail("注文区分が不正です。");
            boolean buy=side.equals("buy");long quantity=positive(input.get("quantity")),unit=positive(input.get("unit"));if((unit!=1&&unit!=100)||quantity>100000||quantity%unit!=0)throw fail("数量は売買単位の整数倍（最大100,000株）で入力してください。");
            if(input.containsKey("budget")){if(!buy)throw fail("投資金額は買付時に指定してください。");positive(input.get("budget"));}
            var q=map(quotes.get(symbol));long limit=0;if(type.equals("limit")){limit=positive(input.get("limitPrice"));long prev=number(q.get("previousClose"));if(limit<Math.max(1,prev-priceLimit(prev))||limit>Math.min(1000000,prev+priceLimit(prev)))throw fail("指値は本日の値幅制限内にしてください。");}
            Long price=bookPrice(q,buy);if(type.equals("market")){long expected=positive(input.get("expectedPrice"));if(price==null||price!=expected)throw conflict("気配値が変わったか、反対側の注文がありません。再確認してください。");}
            if(orders.stream().filter(v->"open".equals(map(v).get("status"))).count()>=50)throw fail("未約定注文は50件までです。");
            long amount=multiply(type.equals("limit")?limit:price,quantity),cost=safe(amount+feeFor(amount));
            if(buy&&input.containsKey("budget")&&cost>positive(input.get("budget")))throw conflict("手数料を含む買付額が投資金額を超えています。");
            if(buy&&cost>balance-reservedCash(state))throw conflict("買付可能額が不足しています。未約定注文の拘束額も確認してください。");
            if(!buy){long held=map(state.get("holdings")).containsKey(symbol)?number(map(map(state.get("holdings")).get(symbol)).get("quantity")):0;if(quantity>held-reservedShares(state,symbol))throw conflict("売却可能な保有株数が不足しています。");}
            order=obj("id",UUID.randomUUID().toString(),"symbol",symbol,"side",side,"type",type,"quantity",quantity,"unit",unit,"limitPrice",limit,"status","open","day",market.get("day"),"createdAt",now);
            if(input.containsKey("budget"))order.put("budget",positive(input.get("budget")));
            boolean crosses=price!=null&&(type.equals("market")||(buy?price<=limit:price>=limit));if(crosses){balance=fill(state,order,price,balance,now);fills.add(order);}orders.add(order);
            while(orders.size()>200){for(int i=0;i<orders.size();i++)if(!"open".equals(map(orders.get(i)).get("status"))){orders.remove(i);break;}}
        }
        var result=obj("state",state,"balance",balance,"fills",fills);if(order!=null)result.put("order",order);return result;
    }
}
